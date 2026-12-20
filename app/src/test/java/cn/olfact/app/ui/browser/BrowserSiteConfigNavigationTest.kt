package cn.olfact.app.ui.browser

import android.app.Activity
import android.os.Looper
import android.webkit.WebView
import cn.olfact.web.browser.BrowserConfig
import cn.olfact.web.browser.BrowserView
import cn.olfact.web.browser.SiteConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 浏览器壳三个高价值修复的回归（P1-1 / P1-2）：
 *
 * - P1-1：站点配置此前只在 `BrowserView.loadUrl` 应用，点链接/JS 跳转/刷新都不会重算，
 *   于是「从搜索结果点进目标站」时目标站的 JS / 无图 / UA 全都不生效。这里锁住
 *   `onMainFrameStarted`（`BrowserClient.onPageStarted` 的入口）会按新地址应用配置，
 *   并为「只能在文档开始前生效」的项补**恰好一次**重载（不能自激成死循环）；
 *   以及 `reload()` 会先应用当前地址的站点配置（手动刷新 / 保存配置返回后生效）。
 * - P1-2：`setSupportMultipleWindows(false)` 时内核不回调 `onCreateWindow`，
 *   页面里的「在新窗口打开」会把当前页导航走。锁住多窗口与 JS 开窗开关已打开
 *   （准入过滤在 `BrowserChromeClient` + `NewWindowPolicy`）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserSiteConfigNavigationTest {

    private fun idleMain() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun reloads(view: BrowserView): Int = shadowOf(view as WebView).reloadInvocations

    /**
     * provider 的入参是**页面地址**（与 `WebBrowserSurface` 一致：交给
     * `SiteConfigStore.configFor` 自己归一化 host），所以这里按 URL 的 host 判断。
     */
    private fun siteConfigProvider(jsDisabled: Boolean = true, imagesDisabled: Boolean = true): (String?) -> SiteConfig? =
        { url ->
            val host = url?.let { runCatching { android.net.Uri.parse(it).host }.getOrNull() }
            when (host) {
                "b.example" -> SiteConfig(
                    host = host,
                    javaScriptEnabled = !jsDisabled,
                    imagesEnabled = !imagesDisabled
                )
                else -> null
            }
        }

    private fun newView(activity: Activity): BrowserView {
        val view = BrowserView(activity)
        view.siteConfigProvider = siteConfigProvider()
        view.applyConfig(BrowserConfig())
        return view
    }

    @Test
    fun `跨站导航到站点配置页时应用 JS 与无图并只重载一次`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = newView(activity)
        assertTrue("基线允许 JS", view.settings.javaScriptEnabled)
        assertFalse("基线允许图片", view.settings.blockNetworkImage)

        view.onMainFrameStarted("https://b.example/article")
        assertFalse("本站关了 JS 必须当次生效", view.settings.javaScriptEnabled)
        assertTrue("本站关了图片必须当次生效", view.settings.blockNetworkImage)
        idleMain()
        assertEquals("文档已带旧配置开始加载，需要补一次重载", 1, reloads(view))

        // 重载后的 onPageStarted：配置已经一致，不能再排重载（否则就是死循环）。
        view.onMainFrameStarted("https://b.example/article")
        idleMain()
        assertEquals("同一页只允许一次文档级重载", 1, reloads(view))
    }

    @Test
    fun `从站点配置页跳到普通站点时恢复全局配置`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = newView(activity)

        view.onMainFrameStarted("https://b.example/")
        idleMain()
        assertEquals(1, reloads(view))

        view.onMainFrameStarted("https://c.example/")
        assertTrue("离开关 JS 的站点后必须恢复全局 JS", view.settings.javaScriptEnabled)
        assertFalse("离开关图片的站点后必须恢复图片", view.settings.blockNetworkImage)
        idleMain()
        assertEquals("配置变化同样需要一次重载", 2, reloads(view))
    }

    @Test
    fun `手动刷新先应用当前地址的站点配置`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        // 模拟「打开页面后才在网站配置里关掉 JS 并保存」：provider 的值在加载后变化。
        var jsDisabled = false
        val view = BrowserView(activity).apply {
            siteConfigProvider = { url ->
                val host = url?.let { runCatching { android.net.Uri.parse(it).host }.getOrNull() }
                if (host == "b.example") {
                    SiteConfig(host = host, javaScriptEnabled = !jsDisabled)
                } else {
                    null
                }
            }
            applyConfig(BrowserConfig())
            loadUrl("https://b.example/page")
        }
        assertTrue("加载时还没关 JS", view.settings.javaScriptEnabled)

        jsDisabled = true
        view.reload()

        assertFalse("刷新必须先应用站点配置，否则保存完看起来没生效", view.settings.javaScriptEnabled)
        assertEquals(1, reloads(view))
        idleMain()
        assertEquals("刷新本身不应再触发额外的站点重载", 1, reloads(view))
    }

    @Test
    fun `页面 target=_blank 与 window_open 的多窗口能力已打开`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = BrowserView(activity)
        assertTrue(
            "必须开启多窗口，否则 WebChromeClient.onCreateWindow 永不回调，target=_blank 会把当前页导航走",
            view.settings.supportMultipleWindows()
        )
        assertTrue(
            "开启 JS 自动开窗，让 window.open 统一走 onCreateWindow 的手势过滤",
            view.settings.javaScriptCanOpenWindowsAutomatically
        )
    }
}
