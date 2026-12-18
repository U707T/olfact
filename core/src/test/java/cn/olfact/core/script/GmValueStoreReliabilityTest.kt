package cn.olfact.core.script

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.nio.file.Files

class GmValueStoreReliabilityTest {

    @Test
    fun `损坏的 GM 文件先归档再允许重建`() {
        val dir = Files.createTempDirectory("olfact-gm-corrupt").toFile()
        try {
            val id = "script-corrupt"
            val target = java.io.File(dir, "$id.json")
            target.writeText("{broken-json")
            val store = GmValueStore(dir)

            store.set(id, "fresh", "\"value\"")

            assertFalse("损坏原文件不能继续占据正式路径", target.readText().contains("broken-json"))
            val archive = dir.listFiles().orEmpty().firstOrNull { it.name.startsWith("$id.json.corrupt.") }
            assertTrue("损坏原文件必须归档保留", archive != null && archive.readText() == "{broken-json")
            assertEquals("\"value\"", store.get(id, "fresh"))
            assertEquals("\"value\"", GmValueStore(dir).get(id, "fresh"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `写盘失败时回滚内存并抛出而不是假装成功`() {
        val dir = Files.createTempDirectory("olfact-gm-rollback").toFile()
        var failWrites = false
        try {
            val store = GmValueStore(dir, writer = { file, text ->
                if (failWrites) throw IOException("disk full")
                cn.olfact.core.b4.StoreFiles.writeAtomic(file, text)
            })
            store.set("s", "k", "1")
            failWrites = true

            var failed = false
            try {
                store.set("s", "k", "2")
            } catch (_: IOException) {
                failed = true
            }
            assertTrue("写盘失败必须向调用方抛出", failed)
            assertEquals("1", store.get("s", "k"))
            assertEquals("1", GmValueStore(dir).get("s", "k"))

            failed = false
            try {
                store.delete("s", "k")
            } catch (_: IOException) {
                failed = true
            }
            assertTrue("删除写盘失败也要抛出", failed)
            assertEquals("1", store.get("s", "k"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
