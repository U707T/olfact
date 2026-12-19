package cn.olfact.core.backup

import cn.olfact.core.script.UserScript
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class BackupRoundTripTest {

    private fun sampleData() = BackupData(
        settings = mapOf("theme" to "dark", "fontSize" to "16"),
        bookmarks = listOf(
            BookmarkRecord("b1", "Olfact", "https://olfact.cn", updatedAt = 100, icon = "https://olfact.cn/icon.png"),
            BookmarkRecord("b2", "Example", "https://example.com", updatedAt = 200)
        ),
        history = listOf(HistoryRecord("h1", "页面", "https://example.com/p", visitedAt = 300, visitCount = 3)),
        scripts = listOf(
            ScriptRecord(
                meta = UserScript(id = "abc123", name = "去广告", version = "1.0", updatedAt = 400),
                body = "document.querySelectorAll('.ad').forEach(e => e.remove());"
            )
        ),
        subscriptions = listOf(SubscriptionRecord("builtin-ublite", "uBO Lite 内置", enabled = true)),
        adblockWhitelist = listOf("example.com", "olfact.cn")
    )

    @Test
    fun `写出的备份能原样读回`() {
        val data = sampleData()
        val out = ByteArrayOutputStream()
        val manifest = BackupWriter().write(data, out, "0.1.0")
        val bytes = out.toByteArray()

        assertEquals(BackupManifest.FORMAT, manifest.format)
        assertEquals(2, manifest.counts["bookmarks"])
        assertTrue(BackupReader.isLikelyBackup(bytes))

        val archive = BackupReader().read(bytes)
        assertEquals(manifest.sha256, archive.manifest.sha256)
        assertEquals(data.settings, archive.data.settings)
        assertEquals(data.bookmarks, archive.data.bookmarks)
        assertEquals(data.history, archive.data.history)
        assertEquals(data.subscriptions, archive.data.subscriptions)
        assertEquals(data.adblockWhitelist, archive.data.adblockWhitelist)
        assertEquals(1, archive.data.scripts.size)
        assertEquals("去广告", archive.data.scripts[0].meta.name)
        assertEquals(data.scripts[0].body, archive.data.scripts[0].body)
    }

    @Test
    fun `旧备份没有书签图标字段时按空值恢复`() {
        val data = """{"bookmarks":[{"id":"b1","title":"旧书签","url":"https://example.com"}]}""".toByteArray()
        val hash = BackupWriter.sha256Hex(data)
        val json = """{"format":"olfact-backup","version":3,"sha256":"$hash"}""".toByteArray()
        val out = ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write(json)
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("data.json"))
                zip.write(data)
                zip.closeEntry()
            }
        }.toByteArray()
        val archive = BackupReader().read(out)
        assertEquals("旧书签", archive.data.bookmarks.single().title)
        assertEquals("", archive.data.bookmarks.single().icon)
    }

    @Test
    fun `data json 被篡改会被拒绝`() {
        val dataJson = """{"settings":{"a":"1"}}""".toByteArray()
        val manifest = """{"format":"olfact-backup","version":1,"createdAt":1,"appVersion":"t","sha256":"deadbeef","counts":{}}"""
        val bytes = zipOf(
            "manifest.json" to manifest.toByteArray(),
            "data.json" to dataJson
        )
        try {
            BackupReader().read(bytes)
            fail("应当抛出 BackupFormatException")
        } catch (e: BackupFormatException) {
            assertTrue(e.message!!.contains("校验失败"))
        }
    }

    @Test
    fun `zip slip 与非法条目名被拒绝`() {
        val manifest = """{"format":"olfact-backup","version":1,"createdAt":1,"appVersion":"t","sha256":"","counts":{}}"""
        val bytes = zipOf(
            "manifest.json" to manifest.toByteArray(),
            "data.json" to """{"settings":{}}""".toByteArray(),
            "../evil.sh" to "rm -rf /".toByteArray()
        )
        try {
            BackupReader().read(bytes)
            fail("应当拒绝包含 ../ 的条目")
        } catch (e: BackupFormatException) {
            assertTrue(e.message!!.contains("非法条目名"))
        }
    }

    @Test
    fun `版本过高会被拒绝`() {
        val manifest = """{"format":"olfact-backup","version":99,"createdAt":1,"appVersion":"t","sha256":"","counts":{}}"""
        val bytes = zipOf(
            "manifest.json" to manifest.toByteArray(),
            "data.json" to """{}""".toByteArray()
        )
        try {
            BackupReader().read(bytes)
            fail("应拒绝未知版本")
        } catch (e: BackupFormatException) {
            assertTrue(e.message!!.contains("不受支持"))
        }
    }

    @Test
    fun `合并只增不减且按更新时间取舍`() {
        val current = listOf(BookmarkRecord("b1", "旧标题", "https://a.com", updatedAt = 100))
        val incoming = listOf(
            BookmarkRecord("b1", "新标题", "https://a.com", updatedAt = 200),
            BookmarkRecord("b2", "新增", "https://b.com", updatedAt = 150),
            BookmarkRecord("b3", "更旧", "https://c.com", updatedAt = 50)
        )
        val (merged, report) = BackupMerger.mergeById(
            current, incoming, { it.id }, { it.updatedAt }, "bookmarks", preferIncoming = true
        )
        assertEquals(3, merged.size)
        assertEquals(2, report.added)
        assertEquals(1, report.updated)
        assertEquals(0, report.skipped)
        assertEquals("新标题", merged.first { it.id == "b1" }.title)
        assertEquals("旧标题", current[0].title) // 原列表未被修改
    }

    @Test
    fun `设置默认只补缺不覆盖`() {
        val current = mapOf("a" to "1", "b" to "2")
        val incoming = mapOf("a" to "9", "c" to "3")
        val (keep, report) = BackupMerger.mergeSettings(current, incoming, overwrite = false)
        assertEquals("1", keep["a"])
        assertEquals("3", keep["c"])
        assertEquals(1, report.added)
        assertEquals(1, report.skipped)

        val (over, _) = BackupMerger.mergeSettings(current, incoming, overwrite = true)
        assertEquals("9", over["a"])
        assertEquals("2", over["b"])
    }

    @Test
    fun `目录条目里的数据仍计入解压上限`() {
        val bytes = zipOf("skip/" to ByteArray(1024))
        val failure = runCatching { BackupReader(maxEntryBytes = 256).read(bytes) }.exceptionOrNull()
        assertTrue(failure is BackupFormatException && failure.message!!.contains("条目过大"))
    }

    @Test
    fun `旧备份未提供脚本正文时跳过而不是清空原脚本`() {
        val data = """{"scripts":[{"meta":{"id":"s","name":"脚本","updatedAt":1000},"body":""}]}""".toByteArray()
        val manifest = """{"format":"olfact-backup","version":2,"sha256":"${BackupWriter.sha256Hex(data)}"}""".toByteArray()
        val archive = BackupReader().read(zipOf("manifest.json" to manifest, "data.json" to data))
        assertTrue(archive.data.scripts.isEmpty())
    }

    @Test
    fun `新备份明确保存合法的空脚本`() {
        val data = BackupData(scripts = listOf(ScriptRecord(UserScript(id = "s", name = "空脚本"))))
        val bytes = ByteArrayOutputStream().also { BackupWriter().write(data, it) }.toByteArray()
        assertEquals(data.scripts, BackupReader().read(bytes).data.scripts)
    }

    @Test
    fun `新版备份必须带摘要且订阅标识必须合法`() {
        val data = """{"subscriptions":[{"id":"not/valid","title":"测试"}]}""".toByteArray()
        fun readWithHash(hash: String) = runCatching {
            val manifest = """{"format":"olfact-backup","version":2,"sha256":"$hash"}""".toByteArray()
            BackupReader().read(zipOf("manifest.json" to manifest, "data.json" to data))
        }.exceptionOrNull()
        assertTrue(readWithHash("")?.message.orEmpty().contains("校验失败"))
        assertTrue(readWithHash(BackupWriter.sha256Hex(data))?.message.orEmpty().contains("订阅标识"))
    }

    @Test
    fun `v3备份缺少脚本条目判为坏档而不静默跳过`() {
        val data = BackupData(
            scripts = listOf(
                ScriptRecord(
                    meta = UserScript(id = "v3-script", name = "v3 脚本", updatedAt = 100),
                    body = "console.log('must survive');"
                )
            )
        )
        val zip = ByteArrayOutputStream().also { BackupWriter().write(data, it) }.toByteArray()
        val withoutScript = ByteArrayOutputStream()
        ZipInputStream(ByteArrayInputStream(zip)).use { input ->
            ZipOutputStream(withoutScript).use { output ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    val bytes = input.readBytes()
                    if (!entry.name.startsWith(BackupWriter.SCRIPT_DIR)) {
                        output.putNextEntry(ZipEntry(entry.name))
                        output.write(bytes)
                        output.closeEntry()
                    }
                }
            }
        }
        val failure = runCatching { BackupReader().read(withoutScript.toByteArray()) }.exceptionOrNull()
        assertTrue("缺脚本条目的 v3 备份应被拒绝，实际：$failure", failure is BackupFormatException)
        assertTrue(failure!!.message.orEmpty().contains("缺少脚本正文条目"))
    }

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
