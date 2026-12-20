package cn.olfact.web.browser

import cn.olfact.core.backup.SiteConfigRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 站点配置 ↔ 备份记录 / DataStore JSON 的纯函数回归：
 * 编码解码往返、导出/导回、按 host 合并（同 host 更新、缺失保留、不删除）。
 *
 * 不碰 DataStore / Android（那部分只是把这里的结果写进 `olfact_sites`），
 * 所以纯 JVM 就能覆盖备份包里的真实数据形状。
 */
class SiteConfigBackupTest {

    private fun sites() = mapOf(
        "example.com" to SiteConfig(
            host = "example.com",
            javaScriptEnabled = false,
            imagesEnabled = false,
            nightMode = true,
            uaPreset = "windows",
            dohEnabled = true
        ),
        "news.example.com" to SiteConfig(host = "news.example.com", imagesEnabled = true),
        "mobile.example.com" to SiteConfig(host = "mobile.example.com", desktopMode = false, customUa = "Olfact/1.0")
    )

    @Test
    fun `DataStore JSON 编解码往返`() {
        val raw = SiteConfigBackup.encodeJson(sites().values)
        assertEquals(sites(), SiteConfigBackup.decodeJson(raw))
        // 坏档降级为空映射，不让启动失败。
        assertTrue(SiteConfigBackup.decodeJson("{ 不是 JSON").isEmpty())
        assertTrue(SiteConfigBackup.decodeJson(null).isEmpty())
    }

    @Test
    fun `导出记录再导回得到同样的站点配置`() {
        val records = SiteConfigBackup.toRecords(sites().values)
        assertEquals(3, records.size)
        val (merged, report) = SiteConfigBackup.merge(emptyMap(), records)
        assertEquals(sites(), merged)
        assertEquals(3, report.added)
        assertEquals(0, report.updated)
        assertEquals(0, report.skipped)
        assertEquals("siteConfigs", report.section)
    }

    @Test
    fun `备份记录缺省字段按跟随全局处理`() {
        // 只给 host 的记录等价于「跟随全局」，不应被当成一条真实站点配置。
        assertNull(SiteConfigBackup.toSiteConfig(SiteConfigRecord(host = "example.com")))
        assertNull(SiteConfigBackup.toSiteConfig(SiteConfigRecord(host = "   ")))
        // host 会规范化（大写/带协议/带路径都归一到域名）。
        assertEquals(
            "www.example.com",
            SiteConfigBackup.toSiteConfig(SiteConfigRecord(host = "HTTPS://WWW.Example.com:8443/x", nightMode = true))?.host
        )
        assertTrue(SiteConfigBackup.toRecords(listOf(SiteConfig("example.com"))).isEmpty())
    }

    @Test
    fun `合并同 host 以备份为准且保留本机独有站点`() {
        val current = mapOf(
            "keep.example.com" to SiteConfig(host = "keep.example.com", nightMode = true),
            "example.com" to SiteConfig(host = "example.com", imagesEnabled = true)
        )
        val records = listOf(
            SiteConfigRecord(host = "example.com", javaScriptEnabled = false),
            SiteConfigRecord(host = "new.example.com", dohEnabled = true)
        )
        val (merged, report) = SiteConfigBackup.merge(current, records)
        assertEquals(3, merged.size)
        assertEquals(SiteConfig(host = "example.com", javaScriptEnabled = false), merged["example.com"])
        assertEquals(SiteConfig(host = "keep.example.com", nightMode = true), merged["keep.example.com"])
        assertEquals(SiteConfig(host = "new.example.com", dohEnabled = true), merged["new.example.com"])
        assertEquals(1, report.added)
        assertEquals(1, report.updated)
        assertEquals(0, report.skipped)
    }

    @Test
    fun `内容相同的条目不重复写`() {
        val current = mapOf("example.com" to SiteConfig(host = "example.com", nightMode = true))
        val (merged, report) = SiteConfigBackup.merge(
            current,
            listOf(SiteConfigRecord(host = "example.com", nightMode = true))
        )
        assertEquals(current, merged)
        assertEquals(0, report.changed)
        assertEquals(1, report.skipped)
    }

    @Test
    fun `preferIncoming 为 false 时保留本机值`() {
        val current = mapOf("example.com" to SiteConfig(host = "example.com", nightMode = true))
        val (merged, report) = SiteConfigBackup.merge(
            current,
            listOf(SiteConfigRecord(host = "example.com", nightMode = false)),
            preferIncoming = false
        )
        assertEquals(current, merged)
        assertEquals(1, report.skipped)
    }
}
