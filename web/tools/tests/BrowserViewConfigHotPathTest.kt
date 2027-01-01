package cn.olfact.web.browser

import android.content.Context
import android.webkit.WebView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 导航热路径回归（平台边界替身，真机 WebView 行为仍以 CI/设备为准）：
 * 1. `onMainFrameStarted` 每次导航只合成一次「全局基线 + 站点覆盖」（旧实现 3 次）；
 * 2. 没有站点自定义 CSS 时不再每页 evaluate 一条 remove 脚本；
 * 3. 站点 CSS 真的注入过之后，清空时仍会补一次 remove，且之后不再重复发；
 * 4. 资源钩子脚本按 WebView 的接口名/capability 缓存构建（`evaluateJavascript` 不重复拼脚本）。
 */
class BrowserViewConfigHotPathTest {

    @Test
    fun `main frame navigation computes site config once`() {
        val view = BrowserView(Context())
        var calls = 0
        view.siteConfigProvider = {
            calls++
            SiteConfig(host = "host.example")
        }
        calls = 0
        view.onMainFrameStarted("https://host.example/page")
        assertEquals("单次导航只应合成一次站点配置", 1, calls)

        // 后续导航同样一次；连续导航不应累积旧实现里的 2 次多余合成。
        calls = 0
        view.onMainFrameStarted("https://host.example/next")
        assertEquals(1, calls)
    }

    @Test
    fun `blank custom css sends no remove script on navigation`() {
        val view = BrowserView(Context())
        view.loadUrl("https://host.example/a")
        view.reload()
        assertTrue(view.evaluatedScripts.none { it.contains("olfact-custom-css") })
    }

    @Test
    fun `custom css is injected then removed once when cleared`() {
        val view = BrowserView(Context())
        view.siteConfigProvider = { SiteConfig(host = "host.example", customCss = ".ad{display:none}") }
        // 设置 provider 自身会立即应用一次（url 仍为空）；从这里开始只数 loadUrl 之后的脚本。
        view.evaluatedScripts.clear()
        view.loadUrl("https://host.example/a")
        val injected = view.evaluatedScripts.count { it.contains("olfact-custom-css") && it.contains(".ad{display:none}") }
        assertEquals("有站点自定义 CSS 时必须注入", 1, injected)
        assertFalse(view.evaluatedScripts.any { it.contains("s.remove()") && it.contains("olfact-custom-css") })

        // 清空站点 CSS（站点配置跟随全局）：同一文档要把旧样式摘掉，只摘一次。
        view.siteConfigProvider = { SiteConfig(host = "host.example") }
        val removed = view.evaluatedScripts.count { it.contains("s.remove()") && it.contains("olfact-custom-css") }
        assertEquals(1, removed)
        // 之后再次应用/刷新不再重复发 remove。
        view.reload()
        view.applyConfig(BrowserConfig())
        assertEquals(1, view.evaluatedScripts.count { it.contains("s.remove()") && it.contains("olfact-custom-css") })
    }

    @Test
    fun `loadUrl and reload also compute site config once`() {
        val view = BrowserView(Context())
        var calls = 0
        view.siteConfigProvider = {
            calls++
            SiteConfig(host = "host.example")
        }
        calls = 0
        view.loadUrl("https://host.example/a")
        assertEquals("loadUrl 只应合成一次站点配置", 1, calls)
        calls = 0
        view.reload()
        assertEquals("reload 只应合成一次站点配置", 1, calls)
    }
}
