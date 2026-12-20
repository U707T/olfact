package cn.olfact.app.ui.ai

import android.os.Looper
import cn.olfact.core.api.BrowserSurface
import cn.olfact.core.api.BrowserSurfaceHost
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * AI 总结抓正文的线程回归。
 *
 * 真机日志：`A WebView method was called on thread 'DefaultDispatcher-worker-1'` →
 * `WebView.getUrl` 在 `AiActions.capturePageContext` 的 `withContext(Dispatchers.Default)`
 * 里被调用，抛 `WebViewMethodCalledOnWrongThreadViolation`，被 runCatching 吞成 null，
 * 用户看到「没有读取到网页正文」，AI 总结/整页翻译/划词翻译全部起不来。
 *
 * 锁住：抓正文过程中 `surface.url()` 必须在主线程（创建 WebView 的线程）调用，
 * 且能带着该地址完成正文抽取。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiCaptureThreadTest {

    private class FakeSurface(private val html: String) : BrowserSurface {
        @Volatile var urlThread: Thread? = null
        @Volatile var scriptThread: Thread? = null

        override fun createView(host: BrowserSurfaceHost) = throw UnsupportedOperationException()
        override fun view() = null
        override fun loadUrl(url: String) {}
        override fun reload() {}
        override fun stopLoading() {}
        override fun canGoBack() = false
        override fun goBack() {}
        override fun canGoForward() = false
        override fun goForward() {}
        override fun title(): String? = null
        override fun url(): String? {
            urlThread = Thread.currentThread()
            // 模拟真实 WebView：非主线程访问直接抛错。
            check(Looper.myLooper() == Looper.getMainLooper()) { "WebView.getUrl called off main thread" }
            return "https://example.com/article"
        }
        override fun destroy() {}
        override fun findAll(text: String) {}
        override fun findNext(forward: Boolean) {}
        override fun clearFind() {}
        override fun evaluateJavascript(script: String, callback: (String) -> Unit) {
            scriptThread = Thread.currentThread()
            callback(JSONObject.quote(html))
        }
    }

    private val html = """
        <html><head><title>线程回归文章</title></head><body>
        <article>
          <p>第一段正文：这是用于验证 AI 总结正文抽取流程可以正常完成的内容，长度足够通过抽取器的门槛。</p>
          <p>第二段正文：抓取过程中读取页面地址必须发生在主线程，不能从后台协程直接访问 WebView。</p>
        </article></body></html>
    """.trimIndent()

    @Test
    fun summaryCaptureReadsUrlOnMainThreadAndExtractsText() = runBlocking {
        val surface = FakeSurface(html)
        val context = AiActions.capturePageContext(surface, AiMode.SUMMARY, seedText = null)
        assertSame("读取页面地址必须在主线程", Looper.getMainLooper().thread, surface.urlThread)
        assertNotNull("抓到 HTML 后应成功抽出正文，而不是被吞成 null", context)
        assertTrue("正文应包含第一段：$context", context!!.contains("第一段正文"))
        assertTrue("正文应包含第二段：$context", context.contains("第二段正文"))
    }

    @Test
    fun translatePageCaptureReturnsVisibleText() = runBlocking {
        val surface = FakeSurface(html)
        val context = AiActions.capturePageContext(surface, AiMode.TRANSLATE_PAGE, seedText = null)
        assertSame(Looper.getMainLooper().thread, surface.scriptThread)
        assertNotNull(context)
        assertTrue(context!!.contains("第一段正文"))
    }
}
