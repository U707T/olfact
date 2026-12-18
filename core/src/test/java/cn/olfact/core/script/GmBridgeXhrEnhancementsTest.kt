package cn.olfact.core.script

import cn.olfact.core.testutil.MiniHttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import okhttp3.OkHttpClient
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class GmBridgeXhrEnhancementsTest {

    private fun args(vararg items: JsonElement): String = JsonArray(items.toList()).toString()

    private fun waitFor(timeoutMs: Long = 5000, hit: () -> String?): String? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            hit()?.let { return it }
            Thread.sleep(30)
        }
        return null
    }

    @Test
    fun `XHR 支持对象数据 Cookie JSON 响应和按调用 emit`() {
        val dir = Files.createTempDirectory("olfact-gm-xhr-rich").toFile()
        val received = AtomicReference<MiniHttpServer.Request?>()
        val server = MiniHttpServer { request ->
            received.set(request)
            MiniHttpServer.Response(
                200,
                "{\"ok\":true}".toByteArray(),
                mapOf("Content-Type" to "application/json")
            )
        }.start()
        val constructed = CopyOnWriteArrayList<String>()
        val routed = CopyOnWriteArrayList<String>()
        val bridge = GmBridge(
            values = GmValueStore(dir),
            http = OkHttpClient(),
            emit = { constructed += it },
            cookies = { "sid=abc" }
        )
        try {
            val details = """{"url":"${server.baseUrl}/data","method":"POST","data":{"a":1},"headers":{"Content-Type":"application/json"},"responseType":"json"}"""
            bridge.dispatch(
                "script-xhr",
                "call-1",
                "xhr",
                args(Json.parseToJsonElement(details)),
                emit = { routed += it }
            )
            val reply = waitFor { routed.firstOrNull { it.contains("ok") } }
            assertNotNull("JSON 响应应回传给本次 emit", reply)
            assertTrue(reply!!.contains("response"))
            assertTrue("显式指定 emit 时不能走构造时的默认 sink", constructed.none { it.contains("ok") })

            val request = received.get()
            assertNotNull(request)
            assertEquals("POST", request!!.method)
            assertEquals("{\"a\":1}", String(request.body, Charsets.UTF_8))
            assertEquals("sid=abc", request.headers["cookie"])
            assertTrue(request.headers["content-type"].orEmpty().startsWith("application/json"))
        } finally {
            bridge.shutdown()
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun `XHR 超时错误带 timeout 标记`() {
        val dir = Files.createTempDirectory("olfact-gm-xhr-timeout").toFile()
        val server = MiniHttpServer {
            Thread.sleep(800)
            MiniHttpServer.Response(200, "late".toByteArray())
        }.start()
        val emitted = CopyOnWriteArrayList<String>()
        val bridge = GmBridge(
            values = GmValueStore(dir),
            http = OkHttpClient.Builder().readTimeout(2, TimeUnit.SECONDS).build(),
            emit = { emitted += it }
        )
        try {
            val details = """{"url":"${server.baseUrl}/slow","timeout":80}"""
            bridge.dispatch(
                "script-slow",
                "call-slow",
                "xhr",
                args(Json.parseToJsonElement(details))
            )
            val reply = waitFor { emitted.firstOrNull { it.contains("timeout") } }
            assertNotNull("超时应回传带 timeout:true 的错误 payload", reply)
            assertTrue(reply!!.contains("true"))
            assertFalse(reply.contains("late"))
        } finally {
            bridge.shutdown()
            server.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun `anonymous 请求不附加原生 Cookie`() {
        val dir = Files.createTempDirectory("olfact-gm-xhr-anon").toFile()
        val received = AtomicReference<MiniHttpServer.Request?>()
        val server = MiniHttpServer { request ->
            received.set(request)
            MiniHttpServer.Response(200, "ok".toByteArray())
        }.start()
        val emitted = CopyOnWriteArrayList<String>()
        val bridge = GmBridge(
            values = GmValueStore(dir),
            http = OkHttpClient(),
            emit = { emitted += it },
            cookies = { "sid=must-not-be-sent" }
        )
        try {
            val details = """{"url":"${server.baseUrl}/anon","anonymous":true}"""
            bridge.dispatch(
                "script-anon",
                "call-anon",
                "xhr",
                args(Json.parseToJsonElement(details))
            )
            assertNotNull(waitFor { emitted.firstOrNull { it.contains("ok") } })
            assertEquals(null, received.get()?.headers?.get("cookie"))
        } finally {
            bridge.shutdown()
            server.close()
            dir.deleteRecursively()
        }
    }
}
