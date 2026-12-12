package cn.olfact.ai.summarize

import cn.olfact.ai.AiProvider
import cn.olfact.ai.net.ChatClient
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
