package cn.olfact.core.backup

import cn.olfact.core.script.GmValueStore
import cn.olfact.core.script.ScriptStore
import cn.olfact.core.script.UserScript
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * v6 新增 GM 值段的备份回归：往返、旧档兼容、恢复合并、已删除脚本不复活、坏数据跳过。
 * 全部纯 JVM（临时目录 + zip 字节）。
 */
class GmValueBackupTest {

    private val root: File = Files.createTempDirectory("olfact-backup-gm").toFile()

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun script(id: String) = UserScript(
        id = id,
        name = "脚本 $id",
        matches = listOf("*://*/*"),
        enabled = true,
        updatedAt = 1_000L
    )

    private fun stores(name: String): Pair<ScriptStore, GmValueStore> {
        val base = File(root, name)
        return ScriptStore(File(base, "userscripts")) to GmValueStore(File(base, "gm"))
    }

    private fun pipeline(scripts: ScriptStore, gm: GmValueStore) = BackupPipeline(
        workDir = root,
        providers = BackupProviders(
            scripts = ScriptBackupSection(scripts),
            gmValues = GmValueBackupSection(scripts, gm)
        ),
        targetProvider = { BackupTarget.Local(File(root, "out")) }
    )

    @Test
    fun `GM 值随脚本写出并原样读回`() {
        val (store, gm) = stores("roundtrip")
        store.restoreOne(script("s1"), "console.log(1)")
        gm.set("s1", "token", "\"abc\"")
        gm.set("s1", "count", "3")
        gm.set("s1", "prefs", "{\"night\":true}")
        gm.set("s1", "nothing", "null")
        // 已删除脚本残留的孤儿 GM 文件不进入备份。
        gm.set("orphan", "k", "1")

        val data = pipeline(store, gm).collect()
        assertEquals(1, data.gmValues.size)
        assertEquals("s1", data.gmValues.single().scriptId)
        assertEquals(4, data.gmValues.single().values.size)
        assertFalse("GM 值非空时备份不算空", data.isEmpty)

        val out = ByteArrayOutputStream()
        val manifest = BackupWriter().write(data, out, "1.0.0-rc43")
        assertEquals(BackupManifest.VERSION, manifest.version)
        assertEquals(6, manifest.version)
        assertEquals(1, manifest.counts["gmValues"])

        val archive = BackupReader().read(out.toByteArray())
        assertEquals(6, archive.manifest.version)
        assertEquals(data.gmValues, archive.data.gmValues)
        assertEquals("{\"night\":true}", archive.data.gmValues.single().values["prefs"])
        assertEquals("null", archive.data.gmValues.single().values["nothing"])
    }

    @Test
    fun `恢复把 GM 值写回恢复后的脚本并保留本机未涉及的值`() = runBlocking<Unit> {
        val (source, sourceGm) = stores("source")
        source.restoreOne(script("keep"), "keep()")
        sourceGm.set("keep", "token", "\"fromBackup\"")
        sourceGm.set("keep", "count", "7")
        val backup = pipeline(source, sourceGm).exportBytes()

        val (target, targetGm) = stores("target")
        target.restoreOne(script("other"), "other()")
        targetGm.set("other", "local", "\"untouched\"")
        targetGm.set("keep", "count", "1")
        targetGm.set("keep", "localOnly", "\"keep\"")
        targetGm.set("keep", "token", "\"old\"")

        val result = pipeline(target, targetGm).importBytes(backup)
        assertNull(result.error)
        assertNotNull("脚本应在脚本段恢复", target.find("keep"))
        assertEquals("\"fromBackup\"", targetGm.get("keep", "token"))
        assertEquals("7", targetGm.get("keep", "count"))
        assertEquals("本机已有但备份未涉及的键要保留", "\"keep\"", targetGm.get("keep", "localOnly"))
        assertEquals("备份未提到的脚本不能被改动", "\"untouched\"", targetGm.get("other", "local"))

        val gmReport = result.merged.single { it.section == "gmValues" }
        assertEquals(0, gmReport.added)
        assertEquals(2, gmReport.updated)
        assertEquals(0, gmReport.skipped)
    }

    @Test
    fun `备份里已删除的脚本不会被 GM 值复活`() = runBlocking<Unit> {
        val (target, targetGm) = stores("no-revive")
        target.restoreOne(script("alive"), "alive()")
        val data = BackupData(
            gmValues = listOf(
                GmValueRecord("gone", mapOf("token" to "\"dead\"")),
                GmValueRecord("alive", mapOf("token" to "\"ok\""))
            )
        )
        val bytes = pipeline(target, targetGm).exportBytes(data)
        val result = pipeline(target, targetGm).importBytes(bytes)

        assertNull(result.error)
        assertNull("GM 值段不能创建脚本", target.find("gone"))
        assertFalse("不能为不存在的脚本落盘 GM 文件", File(root, "no-revive/gm/gone.json").exists())
        assertEquals("\"ok\"", targetGm.get("alive", "token"))
        assertTrue(result.merged.single { it.section == "gmValues" }.skipped >= 1)
    }

    @Test
    fun `坏 GM 数据逐条跳过且不影响同批有效值`() = runBlocking<Unit> {
        val (store, gm) = stores("bad")
        store.restoreOne(script("s1"), "x()")
        val data = BackupData(
            gmValues = listOf(
                GmValueRecord("", mapOf("k" to "\"v\"")),
                GmValueRecord("no-such-script", mapOf("k" to "\"v\"")),
                GmValueRecord(
                    "s1",
                    mapOf(
                        "ok" to "\"good\"",
                        "badJson" to "not-json",
                        "missing" to GmValueStore.MISSING,
                        "" to "\"blank-key\""
                    )
                )
            )
        )
        val result = pipeline(store, gm).importBytes(pipeline(store, gm).exportBytes(data))

        assertNull(result.error)
        assertEquals("\"good\"", gm.get("s1", "ok"))
        assertEquals(GmValueStore.MISSING, gm.get("s1", "badJson"))
        assertEquals(GmValueStore.MISSING, gm.get("s1", "missing"))
        assertEquals(GmValueStore.MISSING, gm.get("s1", ""))
        assertFalse(File(root, "bad/gm/no-such-script.json").exists())
        val report = result.merged.single { it.section == "gmValues" }
        assertEquals(1, report.added)
        assertTrue("坏数据应计入 skipped：$report", report.skipped >= 5)
    }

    @Test
    fun `重复恢复同一份 GM 值不重复写盘`() = runBlocking<Unit> {
        val (store, gm) = stores("idempotent")
        store.restoreOne(script("s1"), "x()")
        val data = BackupData(gmValues = listOf(GmValueRecord("s1", mapOf("k" to "\"v\""))))
        val bytes = pipeline(store, gm).exportBytes(data)

        val first = pipeline(store, gm).importBytes(bytes)
        assertEquals(1, first.merged.single { it.section == "gmValues" }.added)
        val second = pipeline(store, gm).importBytes(bytes)
        assertNull(second.error)
        assertEquals(0, second.changed)
    }

    @Test
    fun `v5 旧备份没有 GM 段时按空读取且不误删本机 GM 值`() = runBlocking<Unit> {
        val dataJson = """
            {"scripts":[{"meta":{"id":"s1","name":"脚本","updatedAt":1000},"body":""}]}
        """.trimIndent().toByteArray()
        val manifest = """
            {"format":"olfact-backup","version":5,"sha256":"${BackupWriter.sha256Hex(dataJson)}"}
        """.trimIndent().toByteArray()
        val zip = ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { output ->
                output.putNextEntry(ZipEntry("manifest.json"))
                output.write(manifest)
                output.closeEntry()
                output.putNextEntry(ZipEntry("data.json"))
                output.write(dataJson)
                output.closeEntry()
                output.putNextEntry(ZipEntry(BackupWriter.scriptEntry("s1")))
                output.write(ByteArray(0))
                output.closeEntry()
            }
        }.toByteArray()

        val archive = BackupReader().read(zip)
        assertEquals(5, archive.manifest.version)
        assertTrue(archive.data.gmValues.isEmpty())

        val (store, gm) = stores("v5-target")
        store.restoreOne(script("s1"), "local()")
        gm.set("s1", "localKey", "\"keep\"")
        val result = pipeline(store, gm).importBytes(zip)

        assertNull(result.error)
        assertEquals("\"keep\"", gm.get("s1", "localKey"))
        assertEquals(0, result.merged.single { it.section == "gmValues" }.changed)
        assertEquals("local()", store.body("s1"))
    }
}
