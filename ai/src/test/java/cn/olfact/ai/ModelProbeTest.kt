package cn.olfact.ai

import cn.olfact.ai.error.AiError
import cn.olfact.ai.net.ChatClient
import cn.olfact.ai.net.ModelProbe
import cn.olfact.ai.testutil.MiniHttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** 连通性测试：流式首字/完整用时、超时、空流与错误映射。 */
class ModelProbeTest {

    private val textFrame = """data: {"choices":[{"delta":{"content":"你"},"finish_reason":null}],"usage":null}""" + "\n\n"
    private val textFrame2 = """data: {"choices":[{"delta":{"content":"好"},"finish_reason":null}],"usage":null}""" + "\n\n"
    private val finishFrame = """data: {"choices":[{"delta":null,"finish_reason":"stop"}]}""" + "\n\n"
    private val sse = textFrame + textFrame2 + finishFrame + "data: [DONE]\n\n"

    private fun client(): ChatClient = ChatClient(
        OkHttpClient.Builder().readTimeout(10, TimeUnit.SECONDS).build()
    )

    @Test
    fun `probe streams once and reports first token and total elapsed`() = runBlocking {
        val seen = AtomicReference<MiniHttpServer.Request>()
        val requests = AtomicInteger()
        val server = MiniHttpServer { request ->
            seen.set(request)
            requests.incrementAndGet()
            MiniHttpServer.Response(
                code = 200,
                body = sse.toByteArray(),
                headers = mapOf("Content-Type" to "text/event-stream"),
            )
        }.start()
        try {
            // started=0ns; 首个正文增量=200ms; 结束=1500ms
            val times = longArrayOf(0L, 200_000_000L, 1_500_000_000L)
            var calls = 0
            val probe = ModelProbe(client(), clock = { times[calls++] })
            val provider = AiProvider("test", "Test", server.baseUrl + "/v1", "model")
            val result = probe.probe(provider, "secret", "ping")
            assertEquals("你好", result.reply)
            assertEquals(200L, result.firstTokenMs)
            assertEquals(1500L, result.totalMs)
            assertEquals(1, requests.get())
            val request = seen.get()
            assertEquals("POST", request.method)
            assertEquals("/v1/chat/completions", request.path)
            assertEquals("Bearer secret", request.headers["authorization"])
            val body = String(request.body, Charsets.UTF_8)
            assertTrue("stream 必须为 true：$body", body.contains("\"stream\":true"))
            assertTrue("应使用测试提示词：$body", body.contains("\"content\":\"ping\""))
            assertTrue("模型字段：$body", body.contains("\"model\":\"model\""))
        } finally {
            server.close()
        }
    }

    @Test
    fun `blank prompt falls back to default greeting`() = runBlocking {
        val seen = AtomicReference<MiniHttpServer.Request>()
        val server = MiniHttpServer { request ->
            seen.set(request)
            MiniHttpServer.Response(code = 200, body = sse.toByteArray())
        }.start()
        try {
            val probe = ModelProbe(client())
            val provider = AiProvider("test", "Test", server.baseUrl + "/v1", "model")
            probe.probe(provider, "secret", "   ")
            val body = String(seen.get().body, Charsets.UTF_8)
            assertTrue("空提示词应使用默认问候：$body", body.contains("\"content\":\"${ModelProbe.DEFAULT_PROMPT}\""))
        } finally {
            server.close()
        }
    }

    @Test
    fun `empty stream fails and is not retried`() = runBlocking {
        val requests = AtomicInteger()
        val server = MiniHttpServer {
            requests.incrementAndGet()
            MiniHttpServer.Response(
                code = 200,
                body = (finishFrame + "data: [DONE]\n\n").toByteArray(),
                headers = mapOf("Content-Type" to "text/event-stream"),
            )
        }.start()
        try {
            val probe = ModelProbe(client())
            val provider = AiProvider("test", "Test", server.baseUrl + "/v1", "model")
            val error = runCatching { probe.probe(provider, "secret") }.exceptionOrNull()
            assertTrue("expected AiError.Unknown, got $error", error is AiError.Unknown)
            assertTrue(error!!.message!!.contains("空"))
            assertEquals("空流不能重试", 1, requests.get())
        } finally {
            server.close()
        }
    }

    @Test
    fun `http errors map through AiErrorMapper without retry`() = runBlocking {
        val requests = AtomicInteger()
        val server = MiniHttpServer {
            requests.incrementAndGet()
            MiniHttpServer.Response(
                code = 401,
                body = """{"error":{"message":"bad key"}}""".toByteArray(),
            )
        }.start()
        try {
            val probe = ModelProbe(client())
            val provider = AiProvider("test", "Test", server.baseUrl + "/v1", "model")
            val error = runCatching { probe.probe(provider, "wrong") }.exceptionOrNull()
            assertTrue("expected Unauthorized, got $error", error is AiError.Unauthorized)
            assertEquals("bad key", error!!.message)
            assertEquals("认证失败不能重试", 1, requests.get())
        } finally {
            server.close()
        }
    }

    @Test
    fun `probe reports Timeout when the stream stalls past the probe timeout`() = runBlocking {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val testServer = thread(isDaemon = true, name = "ai-probe-stalled") {
                runCatching {
                    server.accept().use { socket ->
                        socket.soTimeout = 8_000
                        val reader = socket.getInputStream().bufferedReader()
                        var length = 0
                        while (true) {
                            val line = reader.readLine() ?: return@thread
                            if (line.isEmpty()) break
                            if (line.startsWith("content-length:", ignoreCase = true)) {
                                length = line.substringAfter(':').trim().toInt()
                            }
                        }
                        repeat(length) { reader.read() }
                        val output = socket.getOutputStream()
                        output.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n\r\n".toByteArray())
                        output.flush()
                        // 不发任何数据，直到超时后客户端主动断开。
                        while (reader.read() != -1) {
                            // keep the stalled stream open
                        }
                    }
                }
            }
            val probe = ModelProbe(client(), defaultTimeoutMs = 300)
            val provider = AiProvider("test", "Test", "http://127.0.0.1:${server.localPort}/v1", "model")
            val started = System.nanoTime()
            val error = runCatching { probe.probe(provider, null) }.exceptionOrNull()
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("expected Timeout, got $error", error is AiError.Timeout)
            assertTrue("probe 应在超时附近返回，实际 ${elapsedMs}ms", elapsedMs < 3_000)
            testServer.join(500)
        }
    }

    @Test
    fun `provider check failures map without any request`() = runBlocking {
        val probe = ModelProbe(client())
        val provider = AiProvider("test", "Test", "https://example.invalid/v1", "model")
        val error = runCatching { probe.probe(provider, null) }.exceptionOrNull()
        assertTrue("expected ProviderNotConfigured, got $error", error is AiError.ProviderNotConfigured)
    }
}
