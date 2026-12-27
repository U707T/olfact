package cn.olfact.ai

import cn.olfact.ai.error.AiError
import cn.olfact.ai.net.ChatClient
import cn.olfact.ai.testutil.MiniHttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** GET {base}/models 的请求形态、解析与错误映射（走真实 loopback HTTP）。 */
class ModelListTest {

    private fun client(): ChatClient = ChatClient(
        OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build()
    )

    @Test
    fun `listModels sends GET to v1 models with bearer key and parses data ids`() = runBlocking {
        val seen = AtomicReference<MiniHttpServer.Request>()
        val server = MiniHttpServer { request ->
            seen.set(request)
            MiniHttpServer.Response(
                code = 200,
                body = """{"object":"list","data":[{"id":"gpt-4o-mini"},{"id":" deepseek-chat "},{"id":"gpt-4o-mini"},{"id":""}]}"""
                    .toByteArray(),
                headers = mapOf("Content-Type" to "application/json"),
            )
        }.start()
        try {
            val provider = AiProvider("test", "Test", server.baseUrl + "/v1", "model")
            val models = client().listModels(provider, "secret")
            assertEquals(listOf("gpt-4o-mini", "deepseek-chat"), models)
            val request = seen.get()
            assertEquals("GET", request.method)
            assertEquals("/v1/models", request.path)
            assertEquals("Bearer secret", request.headers["authorization"])
        } finally {
            server.close()
        }
    }

    @Test
    fun `listModels normalizes base url without v1 and omits auth for loopback`() = runBlocking {
        val seen = AtomicReference<MiniHttpServer.Request>()
        val server = MiniHttpServer { request ->
            seen.set(request)
            MiniHttpServer.Response(
                code = 200,
                body = """{"data":[{"id":"qwen2.5:7b"}]}""".toByteArray(),
            )
        }.start()
        try {
            val provider = AiProvider("local", "Local", server.baseUrl, "qwen2.5:7b")
            assertEquals(listOf("qwen2.5:7b"), client().listModels(provider, null))
            assertEquals("/v1/models", seen.get().path)
            assertNull(seen.get().headers["authorization"])
        } finally {
            server.close()
        }
    }

    @Test
    fun `listModels maps http errors like normal requests`() = runBlocking {
        val server = MiniHttpServer {
            MiniHttpServer.Response(
                code = 401,
                body = """{"error":{"message":"bad key"}}""".toByteArray(),
            )
        }.start()
        try {
            val provider = AiProvider("test", "Test", server.baseUrl + "/v1", "model")
            val error = runCatching { client().listModels(provider, "wrong") }.exceptionOrNull()
            assertTrue("expected Unauthorized, got $error", error is AiError.Unauthorized)
            assertEquals("bad key", error!!.message)
        } finally {
            server.close()
        }
    }

    @Test
    fun `listModels returns empty list when response has no usable models`() = runBlocking {
        val server = MiniHttpServer {
            MiniHttpServer.Response(code = 200, body = """{"data":[]}""".toByteArray())
        }.start()
        try {
            val provider = AiProvider("test", "Test", server.baseUrl + "/v1", "model")
            assertEquals(emptyList<String>(), client().listModels(provider, "secret"))
        } finally {
            server.close()
        }
    }

    @Test
    fun `listModels rejects invalid base url and disabled provider without network`() = runBlocking {
        val invalid = AiProvider("test", "Test", "not a url", "model")
        val invalidError = runCatching { client().listModels(invalid, "secret") }.exceptionOrNull()
        assertTrue("expected ProviderNotConfigured, got $invalidError", invalidError is AiError.ProviderNotConfigured)

        val disabled = AiProvider("test", "Test", "http://127.0.0.1/v1", "model", enabled = false)
        val disabledError = runCatching { client().listModels(disabled, null) }.exceptionOrNull()
        assertTrue("expected ProviderNotConfigured, got $disabledError", disabledError is AiError.ProviderNotConfigured)
    }
}
