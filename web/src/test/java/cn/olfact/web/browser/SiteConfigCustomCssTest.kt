package cn.olfact.web.browser

import cn.olfact.core.backup.SiteConfigRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 站点级自定义 CSS 的纯逻辑回归：
 * 合成/默认值、DataStore JSON 短键（`css`）往返、备份记录往返与旧数据兼容。
 *
 * 真正的 DOM 注入在 [BrowserView] 里（固定 id `olfact-custom-css`，空值移除），
 * 这里锁住它依赖的数据层语义，保证「保存 → 备份 → 恢复 → 注入」不丢样式。
 */
class SiteConfigCustomCssTest {

    private val css = ".banner{display:none}\n\nmain {\n  color: #333;\n}\n"

    @Test
    fun `自定义 CSS 并入生效配置且空白视同未设置`() {
        val merged = SiteConfig(host = "example.com", customCss = css).mergeInto(BrowserConfig())
        assertEquals(css, merged.customCss)

        assertNull(
            "空白 CSS 不应覆盖（也没有全局基线可回落）",
            SiteConfig(host = "example.com", customCss = "  \n\t ").mergeInto(BrowserConfig()).customCss
        )
        assertNull(SiteConfig(host = "example.com").mergeInto(BrowserConfig()).customCss)
    }

    @Test
    fun `只有自定义 CSS 的站点不算默认配置`() {
        assertFalse(SiteConfig(host = "example.com", customCss = css).isDefault())
        assertTrue(SiteConfig(host = "example.com", customCss = "   ").isDefault())
        assertTrue(SiteConfig(host = "example.com").isDefault())
    }

    @Test
    fun `DataStore JSON 用 css 短键往返并保留换行`() {
        val site = SiteConfig(host = "example.com", customCss = css)
        val raw = SiteConfigBackup.encodeJson(listOf(site))
        assertTrue("JSON 应包含 css 短键，实际=$raw", raw.contains("\"css\":"))
        assertEquals(mapOf(site.host to site), SiteConfigBackup.decodeJson(raw))
    }

    @Test
    fun `旧 JSON 没有 css 键时读作不注入`() {
        val legacy = """[{"host":"legacy.example.com","js":false,"night":true}]"""
        val config = SiteConfigBackup.decodeJson(legacy).getValue("legacy.example.com")
        assertNull(config.customCss)
        // 显式 null 不能被 org.json 读成字符串 "null"（否则会注入一段名为 null 的样式）。
        val explicitNull = """[{"host":"null.example.com","css":null}]"""
        assertNull(SiteConfigBackup.decodeJson(explicitNull).getValue("null.example.com").customCss)
    }

    @Test
    fun `备份记录携带自定义 CSS 且往返不丢`() {
        val site = SiteConfig(host = "example.com", customCss = css)
        val record = SiteConfigBackup.toRecords(listOf(site)).single()
        assertEquals(css, record.customCss)
        assertEquals(site, SiteConfigBackup.toSiteConfig(record))
    }

    @Test
    fun `只有自定义 CSS 的站点也会导出到备份`() {
        assertEquals(
            1,
            SiteConfigBackup.toRecords(listOf(SiteConfig("css.example.com", customCss = css))).size
        )
        assertTrue(
            "空白 CSS 不应导出成真实站点配置",
            SiteConfigBackup.toRecords(listOf(SiteConfig("blank.example.com", customCss = "  "))).isEmpty()
        )
    }

    @Test
    fun `恢复备份时自定义 CSS 随同 host 更新`() {
        val current = mapOf("example.com" to SiteConfig(host = "example.com", nightMode = true))
        val incoming = listOf(SiteConfigRecord(host = "example.com", customCss = css))
        val (merged, report) = SiteConfigBackup.merge(current, incoming)
        // 同 host 以备份条目整体为准（站点配置没有字段级合并）。
        assertEquals(SiteConfig(host = "example.com", customCss = css), merged.getValue("example.com"))
        assertEquals(1, report.updated)
    }

    @Test
    fun `旧备份记录缺 CSS 时映射为未设置`() {
        val record = SiteConfigRecord(host = "example.com", nightMode = true)
        assertNull(record.customCss)
        assertNull(SiteConfigBackup.toSiteConfig(record)?.customCss)
    }
}
