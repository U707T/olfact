package cn.olfact.web.browser

import cn.olfact.core.backup.SiteConfigRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 站点级开关（审计 P1-3）的持久化 / 备份回归。
 *
 * 新增 8 个开关用短键（`ab/us/st/wc/oa/al/bn/fn`）写进 DataStore JSON；
 * 备份 v5 的 `SiteConfigRecord` 只是**加字段**（默认 null），因此：
 * - 旧 JSON / 旧 v5 备份缺键 → 读成 null（跟随全局），行为与升级前一致；
 * - 新备份多出的键旧版本会忽略（`ignoreUnknownKeys`），不必升 [cn.olfact.core.backup.BackupManifest.VERSION]。
 */
class SiteConfigBackupSwitchTest {

    /** 覆盖全部 8 个新开关的站点配置。 */
    private fun switchSite() = SiteConfig(
        host = "switch.example.com",
        adBlockEnabled = false,
        userscriptEnabled = false,
        sniffTipEnabled = false,
        webConfirmDownload = true,
        openApp = false,
        allowLocation = true,
        eyeCareEnabled = false,
        backNoReload = false,
        forceNewWindow = true
    )

    @Test
    fun `DataStore JSON 短键编解码往返`() {
        val site = switchSite()
        val raw = SiteConfigBackup.encodeJson(listOf(site))
        // 短键是存储契约：改了键名就等于让老用户的配置读不出来。
        listOf("\"ab\":false", "\"us\":false", "\"st\":false", "\"wc\":true",
            "\"oa\":false", "\"al\":true", "\"ec\":false", "\"bn\":false", "\"fn\":true").forEach { pair ->
            assertTrue("JSON 应包含短键 $pair，实际=$raw", raw.contains(pair))
        }
        assertEquals(mapOf(site.host to site), SiteConfigBackup.decodeJson(raw))
    }

    @Test
    fun `旧 JSON 缺新键时按跟随全局读取`() {
        // 升级前的 DataStore 内容：只有 host/js/night。
        val legacy = """[{"host":"legacy.example.com","js":false,"night":true}]"""
        val config = SiteConfigBackup.decodeJson(legacy).getValue("legacy.example.com")
        assertEquals(false, config.javaScriptEnabled)
        assertEquals(true, config.nightMode)
        // 新字段全部 null = 跟随全局，开关行为与升级前一致。
        assertNull(config.adBlockEnabled)
        assertNull(config.userscriptEnabled)
        assertNull(config.sniffTipEnabled)
        assertNull(config.webConfirmDownload)
        assertNull(config.openApp)
        assertNull(config.allowLocation)
        assertNull(config.eyeCareEnabled)
        assertNull(config.backNoReload)
        assertNull(config.forceNewWindow)
    }

    @Test
    fun `备份记录映射新字段且往返不丢`() {
        val site = switchSite()
        val record = SiteConfigBackup.toRecords(listOf(site)).single()
        // 备份契约字段名（core 的 SiteConfigRecord）必须逐项带上。
        assertEquals(false, record.adBlockEnabled)
        assertEquals(false, record.userscriptEnabled)
        assertEquals(false, record.sniffTipEnabled)
        assertEquals(true, record.webConfirmDownload)
        assertEquals(false, record.openApp)
        assertEquals(true, record.allowLocation)
        assertEquals(false, record.eyeCareEnabled)
        assertEquals(false, record.backNoReload)
        assertEquals(true, record.forceNewWindow)
        assertEquals(site, SiteConfigBackup.toSiteConfig(record))
    }

    @Test
    fun `只设新开关的站点也会导出到备份`() {
        // isDefault 漏掉新字段时，这里会静默丢条目（用户换机后站点开关消失）。
        val records = SiteConfigBackup.toRecords(
            listOf(
                SiteConfig("s1.example.com", adBlockEnabled = false),
                SiteConfig("s2.example.com", forceNewWindow = true)
            )
        )
        assertEquals(2, records.size)
    }

    @Test
    fun `合并 v5 备份里的新字段`() {
        val current = mapOf(
            "example.com" to SiteConfig(host = "example.com", nightMode = true)
        )
        val incoming = listOf(
            SiteConfigRecord(
                host = "example.com",
                nightMode = true,
                adBlockEnabled = false,
                webConfirmDownload = false
            ),
            SiteConfigRecord(host = "new.example.com", openApp = false, backNoReload = false)
        )
        val (merged, report) = SiteConfigBackup.merge(current, incoming)
        assertEquals(
            SiteConfig(host = "example.com", nightMode = true, adBlockEnabled = false, webConfirmDownload = false),
            merged["example.com"]
        )
        assertEquals(
            SiteConfig(host = "new.example.com", openApp = false, backNoReload = false),
            merged["new.example.com"]
        )
        assertEquals(1, report.added)
        assertEquals(1, report.updated)
    }

    @Test
    fun `旧 v5 记录不带新键时不影响已有配置`() {
        // 旧备份只有 v5 原有字段：恢复时不能把本机已有的新开关清成 null。
        val current = mapOf(
            "example.com" to SiteConfig(host = "example.com", adBlockEnabled = false)
        )
        val (merged, report) = SiteConfigBackup.merge(
            current,
            listOf(SiteConfigRecord(host = "other.example.com", nightMode = true))
        )
        assertEquals(
            "本机独有的新开关不能被旧备份条目覆盖",
            SiteConfig(host = "example.com", adBlockEnabled = false),
            merged["example.com"]
        )
        assertFalse(merged.containsKey("example.com") && merged["example.com"]?.adBlockEnabled == true)
        assertEquals(1, report.added)
    }
}
