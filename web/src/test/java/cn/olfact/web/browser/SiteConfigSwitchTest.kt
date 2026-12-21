package cn.olfact.web.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 站点级开关（审计 P1-3）的纯逻辑回归：
 * - `mergeInto` 对进 [BrowserConfig] 的项（定位 / 强制新窗口）正反双向覆盖；
 * - 「是否执行某动作」类开关的判定口径（广告拦截 / 用户脚本 / 嗅探提示）；
 * - `isDefault` 必须认识新字段，否则只改了新开关的站点会被当成空配置删掉。
 *
 * 消费点：`BrowserClient`（广告拦截 / 强制新窗口）、`WebBrowserSurface`（用户脚本）、
 * `SnifferTip`（嗅探提示）。判定函数与真机共用 [SiteConfig] 的 companion 实现。
 */
class SiteConfigSwitchTest {

    private val base = BrowserConfig()

    // ---------------------------------------------------------------- mergeInto

    @Test
    fun `站点允许定位覆盖全局关闭`() {
        val merged = SiteConfig("example.com", allowLocation = true).mergeInto(base)
        assertTrue("站点显式开启定位应覆盖全局默认关闭", merged.allowLocation)
        assertEquals(base.copy(allowLocation = true), merged)
    }

    @Test
    fun `站点禁止定位覆盖全局开启 且 null 跟随全局`() {
        val globalOn = base.copy(allowLocation = true)
        assertFalse(
            "站点显式关闭定位应覆盖全局开启",
            SiteConfig("example.com", allowLocation = false).mergeInto(globalOn).allowLocation
        )
        assertTrue(
            "null = 跟随全局",
            SiteConfig("example.com").mergeInto(globalOn).allowLocation
        )
    }

    @Test
    fun `强制新窗口双向覆盖全局`() {
        assertTrue(
            SiteConfig("example.com", forceNewWindow = true).mergeInto(base).forceNewWindow
        )
        assertFalse(
            SiteConfig("example.com", forceNewWindow = false)
                .mergeInto(base.copy(forceNewWindow = true))
                .forceNewWindow
        )
        // 其余字段仍保持全局基线，不因新开关被连带改写。
        assertEquals(base.copy(forceNewWindow = true), SiteConfig("example.com", forceNewWindow = true).mergeInto(base))
    }

    @Test
    fun `不进 BrowserConfig 的开关不改变渲染配置`() {
        val site = SiteConfig(
            host = "example.com",
            adBlockEnabled = false,
            userscriptEnabled = false,
            sniffTipEnabled = false,
            webConfirmDownload = true,
            openApp = false,
            backNoReload = false
        )
        assertEquals(
            "这些开关由调用点直接读 SiteConfig，不应混进 WebView 的渲染配置",
            base,
            site.mergeInto(base)
        )
    }

    // ------------------------------------------------------------------ 判定口径

    @Test
    fun `站点关闭广告拦截时跳过拦截判定`() {
        assertTrue("没有站点配置 = 跟随全局（全局由管理器判断）", SiteConfig.shouldApplyAdBlock(null))
        assertTrue(SiteConfig.shouldApplyAdBlock(SiteConfig("example.com")))
        assertTrue(SiteConfig.shouldApplyAdBlock(SiteConfig("example.com", adBlockEnabled = true)))
        assertFalse(
            "站点显式关闭广告拦截：请求拦截与元素隐藏都要跳过",
            SiteConfig.shouldApplyAdBlock(SiteConfig("example.com", adBlockEnabled = false))
        )
    }

    @Test
    fun `用户脚本与全局开关取交集`() {
        assertTrue(SiteConfig.shouldInjectUserScripts(null, globalEnabled = true))
        assertTrue(SiteConfig.shouldInjectUserScripts(SiteConfig("example.com"), globalEnabled = true))
        assertFalse(
            "站点关闭用户脚本",
            SiteConfig.shouldInjectUserScripts(SiteConfig("example.com", userscriptEnabled = false), true)
        )
        assertFalse(
            "全局总开关关闭时站点开启也不注入",
            SiteConfig.shouldInjectUserScripts(SiteConfig("example.com", userscriptEnabled = true), false)
        )
        assertFalse(SiteConfig.shouldInjectUserScripts(null, globalEnabled = false))
    }

    @Test
    fun `嗅探提示与全局开关取交集`() {
        assertTrue(SiteConfig.shouldShowSniffTip(null, globalEnabled = true))
        assertFalse(
            "站点关闭嗅探提示：仍记录结果，只是不弹提示",
            SiteConfig.shouldShowSniffTip(SiteConfig("example.com", sniffTipEnabled = false), true)
        )
        assertFalse(
            "全局关闭时站点开启也不弹",
            SiteConfig.shouldShowSniffTip(SiteConfig("example.com", sniffTipEnabled = true), false)
        )
    }

    @Test
    fun `悬浮嗅探浮球与全局开关取交集`() {
        assertTrue(SiteConfig.shouldShowFloatingSniff(null, globalEnabled = true))
        assertFalse(
            "站点关闭浮球",
            SiteConfig.shouldShowFloatingSniff(
                SiteConfig("example.com", floatingSniffEnabled = false),
                globalEnabled = true
            )
        )
        assertFalse(
            "全局关闭时站点开启也不显示",
            SiteConfig.shouldShowFloatingSniff(
                SiteConfig("example.com", floatingSniffEnabled = true),
                globalEnabled = false
            )
        )
    }

    // ---------------------------------------------------------------- 空配置判定

    @Test
    fun `只设新开关的站点不是空配置`() {
        listOf(
            SiteConfig("example.com", adBlockEnabled = false),
            SiteConfig("example.com", userscriptEnabled = false),
            SiteConfig("example.com", sniffTipEnabled = false),
            SiteConfig("example.com", webConfirmDownload = true),
            SiteConfig("example.com", openApp = false),
            SiteConfig("example.com", allowLocation = true),
            SiteConfig("example.com", backNoReload = false),
            SiteConfig("example.com", forceNewWindow = true)
        ).forEach { site ->
            assertFalse("${site.host} 只改了新开关，不能被当成空配置丢弃", site.isDefault())
        }
        assertTrue("全部 null 仍是空配置", SiteConfig("example.com").isDefault())
    }
}
