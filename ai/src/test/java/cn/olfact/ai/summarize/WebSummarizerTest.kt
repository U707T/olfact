package cn.olfact.ai.summarize

import cn.olfact.ai.AiProvider
import cn.olfact.ai.error.AiError
import cn.olfact.ai.net.ChatClient
import cn.olfact.ai.testutil.MiniHttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 审计 🟡-5：摘要被输出上限截断时不能静默显示"完成"。 */
class WebSummarizerTest {

    private val provider = AiProvider("test", "Test", "http://127.0.0.1/v1", "model")
    private val article = Article("长文标题", "这是正文内容，".repeat(20))

    private fun summarizerReturning(sse: String): WebSummarizer {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(sse.toResponseBody("text/event-stream".toMediaType())).build()
        }.build()
        return WebSummarizer(ChatClient(client))
    }

    private fun sse(finishReason: String): String =
        """data: {"choices":[{"delta":{"content":"- 要点A"},"finish_reason":null}]}""" + "\n\n" +
            """data: {"choices":[{"delta":{"content":"- 要点B"},"finish_reason":null}]}""" + "\n\n" +
            """data: {"choices":[{"delta":null,"finish_reason":"$finishReason"}]}""" + "\n\n" +
            "data: [DONE]"

    @Test
    fun `成稿被输出上限截断时结果带 truncated 标记`() = runBlocking {
        val events = summarizerReturning(sse("length")).summarize(provider, null, article).toList()
        val done = events.filterIsInstance<SummaryEvent.Done>().single()
        assertTrue("finish_reason=length 必须让结果可见", done.result.truncated)
        // 流式增量按原样拼接：断言已收到的正文都保留（换行由 delta 自己携带）。
        assertEquals("- 要点A- 要点B", done.result.markdown)
    }

    @Test
    fun `正常结束时 truncated 为 false`() = runBlocking {
        val events = summarizerReturning(sse("stop")).summarize(provider, null, article).toList()
        val done = events.filterIsInstance<SummaryEvent.Done>().single()
        assertFalse(done.result.truncated)
    }

    private val longArticle = Article(
        "长文标题",
        "ZERO" + "a".repeat(25) + "。" + "\n\n" + "ONE" + "b".repeat(25) + "。",
    )
    private val longParams = SummarizeParams(chunkChars = 40)

    private fun completion(content: String): String =
        """{"choices":[{"message":{"role":"assistant","content":"$content"},"finish_reason":"stop"}]}"""

    private fun json(code: Int, body: String): MiniHttpServer.Response = MiniHttpServer.Response(
        code = code,
        body = body.toByteArray(Charsets.UTF_8),
        headers = mapOf("Content-Type" to "application/json"),
    )

    private fun finalSse(): MiniHttpServer.Response = MiniHttpServer.Response(
        code = 200,
        body = sse("stop").toByteArray(Charsets.UTF_8),
        headers = mapOf("Content-Type" to "text/event-stream"),
    )

    private fun assertTwoChunks() {
        val chunks = TextChunker.chunk(longArticle.text, longParams.chunkChars)
        assertEquals(2, chunks.size)
        assertTrue(chunks[0].contains("ZERO"))
        assertTrue(chunks[1].contains("ONE"))
        assertFalse(chunks[1].contains("ZERO"))
    }

    private fun testClient(retryDelay: suspend (Long) -> Unit = {}): ChatClient =
        ChatClient(
            OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build(),
            retryDelay = retryDelay,
        )

    @Test
    fun `分块请求使用供应商设置且仅保留一块时不会发送全文`() = runBlocking {
        val bodies = Collections.synchronizedList(mutableListOf<String>())
        val server = MiniHttpServer { request ->
            val body = String(request.body, Charsets.UTF_8)
            bodies += body
            if (body.contains("\"stream\":true")) finalSse() else json(200, completion("要点"))
        }.start()
        try {
            val configured = provider.copy(baseUrl = "${server.baseUrl}/v1", maxTokens = 1536)
            val summarizer = WebSummarizer(testClient())
            summarizer.summarize(configured, null, longArticle, longParams).toList()
            assertEquals(3, bodies.size)
            assertTrue(bodies.all { it.contains("\"max_tokens\":1536") })
            val events = summarizer.summarize(configured, null, longArticle, longParams.copy(maxChunks = 1)).toList()
            assertTrue(events.filterIsInstance<SummaryEvent.Done>().single().result.inputTruncated)
            assertTrue(bodies.last().contains("ZERO"))
            assertFalse(bodies.last().contains("ONE"))
        } finally {
            server.close()
        }
    }

    private suspend fun recoversAfterSecondChunkStatus(retryStatus: Int) {
        assertTwoChunks()
        val kinds = Collections.synchronizedList(mutableListOf<String>())
        val chunk2Requests = AtomicInteger()
        val finalBodies = Collections.synchronizedList(mutableListOf<String>())
        val server = MiniHttpServer { request ->
            val body = String(request.body, Charsets.UTF_8)
            when {
                body.contains("ZERO") -> {
                    kinds += "chunk-1"
                    json(200, completion("- 第一块摘要"))
                }
                body.contains("ONE") -> {
                    kinds += "chunk-2"
                    if (chunk2Requests.incrementAndGet() == 1) {
                        json(retryStatus, """{"error":{"message":"try later"}}""")
                    } else {
                        json(200, completion("- 第二块摘要"))
                    }
                }
                body.contains("\"stream\":true") -> {
                    kinds += "final"
                    finalBodies += body
                    finalSse()
                }
                else -> {
                    kinds += "unexpected"
                    json(500, """{"error":{"message":"unexpected request"}}""")
                }
            }
        }.start()
        try {
            val events = withTimeout(10_000) {
                WebSummarizer(testClient()).summarize(
                    provider.copy(baseUrl = "${server.baseUrl}/v1"),
                    null,
                    longArticle,
                    longParams,
                ).toList()
            }
            assertTrue(events.filterIsInstance<SummaryEvent.Failed>().isEmpty())
            val done = events.filterIsInstance<SummaryEvent.Done>().single()
            assertEquals(2, done.result.chunkCount)
            assertEquals("- 要点A- 要点B", done.result.markdown)
            assertEquals(listOf("chunk-1", "chunk-2", "chunk-2", "final"), kinds.toList())
            assertEquals(2, chunk2Requests.get())
            val finalBody = finalBodies.single()
            assertTrue(finalBody.contains("第一块摘要"))
            assertTrue(finalBody.contains("第二块摘要"))
        } finally {
            server.close()
        }
    }

    @Test
    fun `第二块先 429 后 200 时只重发第二块并最终成功`() = runBlocking {
        recoversAfterSecondChunkStatus(429)
    }

    @Test
    fun `第二块先 500 后 200 时只重发第二块并最终成功`() = runBlocking {
        recoversAfterSecondChunkStatus(500)
    }

    @Test
    fun `第二块 400 不可重试时直接失败且不请求成稿`() = runBlocking {
        assertTwoChunks()
        val kinds = Collections.synchronizedList(mutableListOf<String>())
        val server = MiniHttpServer { request ->
            val body = String(request.body, Charsets.UTF_8)
            when {
                body.contains("ZERO") -> {
                    kinds += "chunk-1"
                    json(200, completion("- 第一块摘要"))
                }
                body.contains("ONE") -> {
                    kinds += "chunk-2"
                    json(400, """{"error":{"message":"bad request"}}""")
                }
                body.contains("\"stream\":true") -> {
                    kinds += "final"
                    finalSse()
                }
                else -> {
                    kinds += "unexpected"
                    json(500, "{}")
                }
            }
        }.start()
        try {
            val events = withTimeout(10_000) {
                WebSummarizer(testClient()).summarize(
                    provider.copy(baseUrl = "${server.baseUrl}/v1"),
                    null,
                    longArticle,
                    longParams,
                ).toList()
            }
            assertEquals(listOf("chunk-1", "chunk-2"), kinds.toList())
            val failed = events.filterIsInstance<SummaryEvent.Failed>().single()
            assertTrue(failed.error is AiError.Unknown)
            assertEquals("bad request", failed.error.message)
            assertTrue(events.none { it is SummaryEvent.Done })
        } finally {
            server.close()
        }
    }

    @Test
    fun `第二块持续 503 时重试耗尽后最终失败且不请求成稿`() = runBlocking {
        assertTwoChunks()
        val kinds = Collections.synchronizedList(mutableListOf<String>())
        val server = MiniHttpServer { request ->
            val body = String(request.body, Charsets.UTF_8)
            when {
                body.contains("ZERO") -> {
                    kinds += "chunk-1"
                    json(200, completion("- 第一块摘要"))
                }
                body.contains("ONE") -> {
                    kinds += "chunk-2"
                    json(503, """{"error":{"message":"upstream down"}}""")
                }
                body.contains("\"stream\":true") -> {
                    kinds += "final"
                    finalSse()
                }
                else -> {
                    kinds += "unexpected"
                    json(500, "{}")
                }
            }
        }.start()
        try {
            val events = withTimeout(10_000) {
                WebSummarizer(testClient()).summarize(
                    provider.copy(baseUrl = "${server.baseUrl}/v1"),
                    null,
                    longArticle,
                    longParams,
                ).toList()
            }
            assertEquals(
                listOf("chunk-1", "chunk-2", "chunk-2", "chunk-2"),
                kinds.toList(),
            )
            val failed = events.filterIsInstance<SummaryEvent.Failed>().single()
            assertTrue(failed.error is AiError.ServerError)
            assertEquals(503, (failed.error as AiError.ServerError).code)
            assertTrue(events.none { it is SummaryEvent.Done })
        } finally {
            server.close()
        }
    }

    @Test
    fun `总结等待重试退避时取消会传播且不发出 Failed`() = runBlocking {
        assertTwoChunks()
        val kinds = Collections.synchronizedList(mutableListOf<String>())
        val backoffStarted = CompletableDeferred<Unit>()
        val server = MiniHttpServer { request ->
            val body = String(request.body, Charsets.UTF_8)
            when {
                body.contains("ZERO") -> {
                    kinds += "chunk-1"
                    json(200, completion("- 第一块摘要"))
                }
                body.contains("ONE") -> {
                    kinds += "chunk-2"
                    json(500, """{"error":{"message":"busy"}}""")
                }
                else -> {
                    kinds += "unexpected"
                    json(500, "{}")
                }
            }
        }.start()
        try {
            val client = testClient {
                backoffStarted.complete(Unit)
                awaitCancellation()
            }
            val events = Collections.synchronizedList(mutableListOf<SummaryEvent>())
            val job = async(Dispatchers.IO) {
                WebSummarizer(client).summarize(
                    provider.copy(baseUrl = "${server.baseUrl}/v1"),
                    null,
                    longArticle,
                    longParams,
                ).collect { events += it }
            }
            try {
                withTimeout(5_000) { backoffStarted.await() }
                withTimeout(5_000) { job.cancelAndJoin() }
                assertTrue(job.isCancelled)
                assertTrue(events.none { it is SummaryEvent.Failed })
                assertEquals(listOf("chunk-1", "chunk-2"), kinds.toList())
            } finally {
                job.cancelAndJoin()
            }
        } finally {
            server.close()
        }
    }
}
