package cn.olfact.core.backup

import cn.olfact.core.adblock.CosmeticRuleStore
import cn.olfact.core.adblock.ManualFilterStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * v5 新增四段（首页快捷方式 / 手动网址过滤 / 元素隐藏规则 / 网站配置）的备份回归：
 * 序列化往返、v4 旧档兼容、恢复合并而非覆盖。
 *
 * 全部纯 JVM（临时文件 + zip 字节），不依赖 Android / DataStore。
 */
class BackupFourSectionsTest {

    private val root: File = Files.createTempDirectory("olfact-backup-v5").toFile()

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun sampleData() = BackupData(
        settings = mapOf("theme" to "s:dark"),
        homeShortcuts = listOf(
            HomeShortcutRecord("custom-1", "主页", "https://example.com", "star", "DEFAULT"),
            HomeShortcutRecord("custom-2", "诗词", "苏轼", "", "POETRY")
        ),
        manualFilters = listOf(
            ManualFilterRecord("||ads.example.com^"),
            ManualFilterRecord("/adserver/"),
            ManualFilterRecord("https://tracker.example.net/p.gif")
        ),
        cosmeticRules = listOf(
            CosmeticRuleRecord("example.com", listOf(".ad-banner", "#top-ad")),
            CosmeticRuleRecord("news.example.com", listOf(".sponsor"))
        ),
        siteConfigs = listOf(
            SiteConfigRecord(
                host = "example.com",
                javaScriptEnabled = false,
                imagesEnabled = false,
                nightMode = true,
                desktopMode = null,
                customUa = null,
                uaPreset = "windows",
                dohEnabled = true
            ),
            SiteConfigRecord(host = "news.example.com", imagesEnabled = true)
        )
    )

    @Test
    fun `四段数据能写进备份并原样读回`() {
        val data = sampleData()
        val out = ByteArrayOutputStream()
        val manifest = BackupWriter().write(data, out, "1.0.0-rc35")

        assertEquals(BackupManifest.VERSION, manifest.version)
        assertEquals(2, manifest.counts["homeShortcuts"])
        assertEquals(3, manifest.counts["manualFilters"])
        assertEquals(2, manifest.counts["cosmeticRules"])
        assertEquals(2, manifest.counts["siteConfigs"])
        assertFalse(data.isEmpty)

        val archive = BackupReader().read(out.toByteArray())
        assertEquals(BackupManifest.VERSION, archive.manifest.version)
        assertEquals(data.homeShortcuts, archive.data.homeShortcuts)
        assertEquals(data.manualFilters, archive.data.manualFilters)
        assertEquals(data.cosmeticRules, archive.data.cosmeticRules)
        assertEquals(data.siteConfigs, archive.data.siteConfigs)
    }

    @Test
    fun `空备份的 isEmpty 仍为 true`() {
        assertTrue(BackupData().isEmpty)
        // 只有旧字段为空、四段也为空时依旧是"没有内容"的备份。
        val onlyOldEmpty = BackupData(
            homeShortcuts = emptyList(),
            manualFilters = emptyList(),
            cosmeticRules = emptyList(),
            siteConfigs = emptyList()
        )
        assertTrue(onlyOldEmpty.isEmpty)
    }

    @Test
    fun `v4 旧备份缺四段按空处理且不误删本机数据`() = runBlocking<Unit> {
        // v4 的 data.json：没有 homeShortcuts/manualFilters/cosmeticRules/siteConfigs 四个键。
        val dataJson = """
            {"settings":{"theme":"s:light"},
             "bookmarks":[{"id":"b1","title":"旧书签","url":"https://example.com"}]}
        """.trimIndent().toByteArray()
        val manifest = """
            {"format":"olfact-backup","version":4,"sha256":"${BackupWriter.sha256Hex(dataJson)}"}
        """.trimIndent().toByteArray()
        val zip = ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { output ->
                output.putNextEntry(ZipEntry("manifest.json"))
                output.write(manifest)
                output.closeEntry()
                output.putNextEntry(ZipEntry("data.json"))
                output.write(dataJson)
                output.closeEntry()
            }
        }.toByteArray()

        val archive = BackupReader().read(zip)
        assertEquals(4, archive.manifest.version)
        assertTrue(archive.data.homeShortcuts.isEmpty())
        assertTrue(archive.data.manualFilters.isEmpty())
        assertTrue(archive.data.cosmeticRules.isEmpty())
        assertTrue(archive.data.siteConfigs.isEmpty())

        // 本机已有手动规则/元素规则/快捷方式：空段恢复必须保持原样。
        val manualFile = File(root, "adblock/manual_filters.json")
        val cosmeticFile = File(root, "adblock/cosmetic_rules.json")
        manualFile.parentFile?.mkdirs()
        val manual = ManualFilterStore(manualFile).also { it.add("local.example.com") }
        val cosmetic = CosmeticRuleStore(cosmeticFile).also { it.add("local.example.com", ".keep") }
        val shortcuts = File(root, "home_shortcuts.json").also {
            it.writeText("""[{"id":"local-1","name":"本机","url":"https://local.example.com","type":"DEFAULT"}]""")
        }
        val pipeline = BackupPipeline(
            workDir = root,
            providers = BackupProviders(
                manualFilters = ManualFilterBackupSection(manual),
                cosmeticRules = CosmeticRuleBackupSection(cosmetic)
            ),
            targetProvider = { BackupTarget.Local(File(root, "out")) }
        )

        val result = pipeline.importBytes(zip)
        assertNull(result.error)
        assertEquals(listOf("local.example.com"), manual.rules())
        assertEquals(listOf(".keep"), cosmetic.list("local.example.com"))
        // 两个已注册的数据段都会给出报告，但空段不产生任何改动。
        assertEquals(
            setOf("manualFilters", "cosmeticRules"),
            result.merged.map { it.section }.toSet()
        )
        assertEquals(0, result.changed)
        assertTrue(shortcuts.isFile)
        assertEquals(1, shortcuts.readText().split("\"id\"").size - 1)
    }

    @Test
    fun `手动规则与元素规则备份后清数据能恢复并立即生效`() = runBlocking<Unit> {
        val manualFile = File(root, "adblock/manual_filters.json")
        val cosmeticFile = File(root, "adblock/cosmetic_rules.json")
        manualFile.parentFile?.mkdirs()
        val manual = ManualFilterStore(manualFile)
        val cosmetic = CosmeticRuleStore(cosmeticFile)
        manual.add("||ads.example.com^")
        manual.add("/adserver/")
        manual.add("https://tracker.example.net/p.gif")
        cosmetic.add("example.com", ".ad-banner")
        cosmetic.add("news.example.com", ".sponsor")

        val pipeline = BackupPipeline(
            workDir = root,
            providers = BackupProviders(
                manualFilters = ManualFilterBackupSection(manual),
                cosmeticRules = CosmeticRuleBackupSection(cosmetic)
            ),
            targetProvider = { BackupTarget.Local(File(root, "out")) }
        )
        val bytes = pipeline.exportBytes()
        assertEquals(3, BackupReader().read(bytes).data.manualFilters.size)
        assertEquals(2, BackupReader().read(bytes).data.cosmeticRules.size)

        // 模拟「清除数据」：删掉两个 JSON 并换新实例（也不能预读旧内存）。
        manualFile.delete()
        cosmeticFile.delete()
        val freshManual = ManualFilterStore(manualFile)
        val freshCosmetic = CosmeticRuleStore(cosmeticFile)
        val restore = BackupPipeline(
            workDir = root,
            providers = BackupProviders(
                manualFilters = ManualFilterBackupSection(freshManual),
                cosmeticRules = CosmeticRuleBackupSection(freshCosmetic)
            ),
            targetProvider = { BackupTarget.Local(File(root, "out")) }
        ).importBytes(bytes)

        assertNull(restore.error)
        assertEquals(5, restore.changed)
        assertEquals(
            listOf("||ads.example.com^", "/adserver/", "https://tracker.example.net/p.gif"),
            freshManual.rules()
        )
        assertTrue(freshManual.matches("https://ads.example.com/banner.js"))
        assertTrue(freshManual.matches("https://a.com/adserver/x"))
        assertEquals(listOf(".ad-banner"), freshCosmetic.list("example.com"))
        assertEquals(listOf(".sponsor"), freshCosmetic.list("news.example.com"))
        assertTrue(freshCosmetic.selectorsFor("example.com").contains(".ad-banner"))
    }

    @Test
    fun `恢复对四类数据是合并而不是覆盖`() = runBlocking<Unit> {
        val manualFile = File(root, "adblock/manual_filters.json")
        val cosmeticFile = File(root, "adblock/cosmetic_rules.json")
        manualFile.parentFile?.mkdirs()
        val manual = ManualFilterStore(manualFile).also {
            it.add("||ads.example.com^")
            it.add("/adserver/")
        }
        val cosmetic = CosmeticRuleStore(cosmeticFile).also {
            it.add("example.com", ".ad-banner")
            it.add("news.example.com", ".sponsor")
        }
        val backup = BackupData(
            manualFilters = listOf(
                ManualFilterRecord("||ads.example.com^"),
                ManualFilterRecord("/adserver/"),
                ManualFilterRecord("local-brand.example.com")
            ),
            cosmeticRules = listOf(
                CosmeticRuleRecord("example.com", listOf(".ad-banner", ".new-ad")),
                CosmeticRuleRecord("local.example.com", listOf(".keep"))
            )
        )
        val pipeline = BackupPipeline(
            workDir = root,
            providers = BackupProviders(
                manualFilters = ManualFilterBackupSection(manual),
                cosmeticRules = CosmeticRuleBackupSection(cosmetic)
            ),
            targetProvider = { BackupTarget.Local(File(root, "out")) }
        )
        val result = pipeline.importBytes(pipeline.exportBytes(backup))
        assertNull(result.error)
        val manualReport = result.merged.single { it.section == "manualFilters" }
        assertEquals(1, manualReport.added)
        assertEquals(0, manualReport.updated)
        assertEquals(2, manualReport.skipped)
        val cosmeticReport = result.merged.single { it.section == "cosmeticRules" }
        assertEquals(2, cosmeticReport.added)
        assertEquals(1, cosmeticReport.skipped)

        // 同 key 更新 + 缺失保留：原规则不丢，新规则追加。
        assertEquals(
            listOf("||ads.example.com^", "/adserver/", "local-brand.example.com"),
            manual.rules()
        )
        assertEquals(listOf(".ad-banner", ".new-ad"), cosmetic.list("example.com"))
        assertEquals(listOf(".sponsor"), cosmetic.list("news.example.com"))
        assertEquals(listOf(".keep"), cosmetic.list("local.example.com"))

        // 再恢复一次：已存在，全部跳过，不重复写。
        val again = pipeline.importBytes(pipeline.exportBytes(backup))
        assertNull(again.error)
        assertEquals(0, again.changed)
    }

    @Test
    fun `非法的元素规则与手动规则被跳过而不是写坏数据`() = runBlocking<Unit> {
        val manualFile = File(root, "adblock/manual_filters.json")
        val cosmeticFile = File(root, "adblock/cosmetic_rules.json")
        manualFile.parentFile?.mkdirs()
        val manual = ManualFilterStore(manualFile)
        val cosmetic = CosmeticRuleStore(cosmeticFile)
        val backup = BackupData(
            manualFilters = listOf(ManualFilterRecord("# 注释"), ManualFilterRecord("  ")),
            cosmeticRules = listOf(
                CosmeticRuleRecord("bad host", listOf(".x")),
                CosmeticRuleRecord("ok.example.com", listOf(".a{color:red}", ".ok"))
            )
        )
        val pipeline = BackupPipeline(
            workDir = root,
            providers = BackupProviders(),
            targetProvider = { BackupTarget.Local(File(root, "out")) }
        )
        val restore = BackupPipeline(
            workDir = root,
            providers = BackupProviders(
                manualFilters = ManualFilterBackupSection(manual),
                cosmeticRules = CosmeticRuleBackupSection(cosmetic)
            ),
            targetProvider = { BackupTarget.Local(File(root, "out")) }
        ).importBytes(pipeline.exportBytes(backup))

        assertNull(restore.error)
        assertTrue(manual.rules().isEmpty())
        assertEquals(listOf(".ok"), cosmetic.list("ok.example.com"))
        assertEquals(listOf("ok.example.com"), cosmetic.hosts())
        assertTrue(
            "非法记录应计入 skipped：${restore.merged}",
            restore.merged.single { it.section == "cosmeticRules" }.skipped >= 1
        )
    }
}
