package cn.olfact.app.ui.browser

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BrowserSession
import cn.olfact.core.api.OlfactServices
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 渲染器地址/标题的跨线程读取回归。
 *
 * WebView.getUrl()/getTitle() 只能在主线程调用；后台线程直接访问会抛
 * `WebViewMethodCalledOnWrongThreadViolation`。surface.url() 改成主线程回调缓存后，
 * 后台线程（AI 抓正文协程、脚本菜单等）应能安全读到最近一次主文档地址。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SurfaceThreadAccessTest {

    private val appContext: Context get() = ApplicationProvider.getApplicationContext()
    private var originalFactory: cn.olfact.core.api.BrowserSurfaceFactory? = null

    @Before
    fun setUp() {
        AppSettings.init(appContext)
        AppSettings.reset()
        originalFactory = OlfactServices.browserSurfaceFactory
        BrowserSession.resetForTest()
    }

    @After
    fun tearDown() {
        BrowserSession.resetForTest()
        OlfactServices.browserSurfaceFactory = originalFactory
        AppSettings.reset()
    }

    @Test
    fun webSurfaceUrlCanBeReadFromBackgroundThreadWithoutTouchingWebView() {
        val surface = WebBrowserSurface(appContext)
        surface.loadUrl("https://example.com/article")
        var got: String? = null
        var failure: Throwable? = null
        val reader = Thread {
            try {
                got = surface.url()
            } catch (t: Throwable) {
                failure = t
            }
        }
        reader.start()
        reader.join(5_000)
        assertNull("后台线程读取地址不应抛异常：$failure", failure)
        assertEquals("后台线程应读到主线程回调缓存的最近地址", "https://example.com/article", got)
    }

    @Test
    fun defaultSurfaceUrlCanBeReadFromBackgroundThread() {
        val surface = DefaultBrowserSurface(appContext)
        surface.loadUrl("https://example.com/fallback")
        var got: String? = null
        var failure: Throwable? = null
        val reader = Thread {
            try {
                got = surface.url()
            } catch (t: Throwable) {
                failure = t
            }
        }
        reader.start()
        reader.join(5_000)
        assertNull("后台线程读取兜底渲染器地址不应抛异常：$failure", failure)
        assertEquals("https://example.com/fallback", got)
    }
}
