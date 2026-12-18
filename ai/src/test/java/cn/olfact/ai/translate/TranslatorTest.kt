package cn.olfact.ai.translate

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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslatorTest {

    private val provider = AiProvider("test", "Test", "http://127.0.0.1/v1", "model")

    private fun translatorReturning(sse: String): Translator {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(sse.toResponseBody("text/event-stream".toMediaType())).build()
        }.build()
        return Translator(ChatClient(client))
    }

    private fun sse(finishReason: String): String =
        """data: {"choices":[{"delta":{"content":"前半段译文"},"finish_reason":null}]}""" + "\n\n" +
            """data: {"choices":[{"delta":null,"finish_reason":"$finishReason"}]}""" + "\n\n" +
            "data: [DONE]"

    @Test
    fun `finish_reason length reports truncation and completion is not the ordinary success`() = runBlocking {
        var truncatedCallbacks = 0
        val chunks = translatorReturning(sse("length"))
            .translate(provider, null, "long selection", "简体中文", onTruncated = { truncatedCallbacks++ })
            .toList()

        assertEquals("前半段译文", chunks.joinToString(""))
        assertEquals(1, truncatedCallbacks)
        val status = translationCompletionStatus(truncated = true)
        assertTrue(status.contains("达到输出上限"))
        assertTrue(status.contains("可能被截断"))
        assertNotEquals(translationCompletionStatus(truncated = false), status)
        assertTrue(translationDisplayText("前半段译文", truncated = true).contains("前半段译文"))
        assertTrue(translationDisplayText("前半段译文", truncated = true).contains("提示："))
    }

    @Test
    fun `stop keeps ordinary completion and does not report truncation`() = runBlocking {
        var truncatedCallbacks = 0
        val chunks = translatorReturning(sse("stop"))
            .translate(provider, null, "short selection", "简体中文", onTruncated = { truncatedCallbacks++ })
            .toList()

        assertEquals("前半段译文", chunks.joinToString(""))
        assertEquals(0, truncatedCallbacks)
        assertEquals("完成 · 可长按复制", translationCompletionStatus(truncated = false))
        assertFalse(translationCompletionStatus(truncated = false).contains("截断"))
        assertEquals("前半段译文", translationDisplayText("前半段译文", truncated = false))
    }
}
