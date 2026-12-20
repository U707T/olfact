package cn.olfact.web.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P1-1 站点配置应用点的纯逻辑回归：判断「导航后是否需要补一次文档级重载」。
 *
 * 真机侧由 [BrowserView.onMainFrameStarted] 调用；这里只锁规则——
 * JS / 无图 / UA 变了必须重载，夜间/字号这类可以当场应用的项不能造成无谓重载
 * （否则每次跨站都会白刷一遍，甚至来回重载）。
 */
class SiteConfigNavigationTest {

    private val base = BrowserConfig()

    @Test
    fun `相同配置不需要重载`() {
        assertFalse(siteConfigRequiresDocumentRestart(base, base.copy()))
    }

    @Test
    fun `站点关 JS 必须重载文档`() {
        assertTrue(
            siteConfigRequiresDocumentRestart(
                base,
                base.copy(javaScriptEnabled = false)
            )
        )
    }

    @Test
    fun `站点关图片必须重载文档`() {
        assertTrue(
            siteConfigRequiresDocumentRestart(
                base,
                base.copy(imagesEnabled = false)
            )
        )
    }

    @Test
    fun `站点 UA 变化必须重载文档`() {
        assertTrue(
            "UA 已写进主文档请求头，只能靠重载生效",
            siteConfigRequiresDocumentRestart(base, base.copy(uaMode = UaMode.DESKTOP))
        )
        assertTrue(
            siteConfigRequiresDocumentRestart(base, base.copy(customUa = "SiteUA/1.0"))
        )
        assertTrue(
            siteConfigRequiresDocumentRestart(base, base.copy(uaPreset = UaManager.PRESET_WINDOWS))
        )
    }

    @Test
    fun `夜间模式与字号可以当场应用 不触发重载`() {
        assertFalse(siteConfigRequiresDocumentRestart(base, base.copy(nightMode = true)))
        assertFalse(siteConfigRequiresDocumentRestart(base, base.copy(textZoom = 130)))
    }

    @Test
    fun `站点覆盖合成后按合成结果判断`() {
        val global = BrowserConfig()
        val siteOffJs = SiteConfig(host = "example.com", javaScriptEnabled = false).mergeInto(global)
        val siteOnImages = SiteConfig(host = "example.com", imagesEnabled = false).mergeInto(global)
        assertTrue(siteConfigRequiresDocumentRestart(global, siteOffJs))
        assertTrue(siteConfigRequiresDocumentRestart(global, siteOnImages))
        assertFalse(
            "站点只改夜间时不需要重载",
            siteConfigRequiresDocumentRestart(
                global,
                SiteConfig(host = "example.com", nightMode = true).mergeInto(global)
            )
        )
    }
}
