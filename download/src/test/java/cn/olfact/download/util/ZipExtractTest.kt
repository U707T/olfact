package cn.olfact.download.util

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * ZIP 解压内核：正常解压 / Zip Slip / 压缩炸弹（单文件、总量、条目数）/ 坏包降级 / 失败清理。
 * 纯 JVM，只碰临时文件。
 */
class ZipExtractTest {

    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("olfact-zip").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun `正常解压包含子目录`() {
        val zip = zipOf(
            "a.txt" to "hello".toByteArray(),
            "dir/" to ByteArray(0),
            "dir/b.txt" to "嵌套".toByteArray(Charsets.UTF_8)
        )
        val dest = File(dir, "out")
        val result = ZipExtract.extract(zip, dest)

        assertEquals(2, result.files)
        // "hello"(5) + "嵌套"(UTF-8 6 字节)
        assertEquals(11L, result.totalBytes)
        assertEquals("hello", File(dest, "a.txt").readText())
        assertEquals("嵌套", File(dest, "dir/b.txt").readText(Charsets.UTF_8))
        assertTrue(dest.isDirectory)
    }

    @Test
    fun `Zip Slip 向上跳转被拒绝且不留半成品`() {
        val zip = zipOf(
            "ok.txt" to "fine".toByteArray(),
            "../escape.txt" to "evil".toByteArray()
        )
        val dest = File(dir, "out")
        try {
            ZipExtract.extract(zip, dest)
            fail("包含 .. 的压缩包必须被拒绝")
        } catch (e: ZipExtract.ZipExtractException) {
            assertTrue("错误提示要说清是路径非法：${e.message}", e.message!!.contains("向上跳转"))
        }
        assertFalse("失败后解压目录必须被清理", dest.exists())
        assertFalse("不能写到目标目录之外", File(dir, "escape.txt").exists())
    }

    @Test
    fun `绝对路径条目被拒绝`() {
        val zip = zipOf("/etc/passwd" to "x".toByteArray())
        try {
            ZipExtract.extract(zip, File(dir, "out"))
            fail("绝对路径条目必须被拒绝")
        } catch (e: ZipExtract.ZipExtractException) {
            assertTrue(e.message!!.contains("绝对路径"))
        }
    }

    @Test
    fun `盘符路径条目被拒绝`() {
        val zip = zipOf("C:/windows/x.txt" to "x".toByteArray())
        try {
            ZipExtract.extract(zip, File(dir, "out"))
            fail("盘符路径条目必须被拒绝")
        } catch (e: ZipExtract.ZipExtractException) {
            assertTrue(e.message!!.contains("盘符"))
        }
    }

    @Test
    fun `单文件超限被拒绝并清理`() {
        val zip = zipOf("big.bin" to ByteArray(8 * 1024) { 1 })
        val dest = File(dir, "out")
        try {
            ZipExtract.extract(zip, dest, ZipExtract.Limits(maxFileBytes = 1024))
            fail("单文件超过上限必须被拒绝")
        } catch (e: ZipExtract.ZipExtractException) {
            assertTrue(e.message!!.contains("单个文件超过上限"))
        }
        assertFalse(dest.exists())
    }

    @Test
    fun `总大小超限被拒绝`() {
        val zip = zipOf(
            "a.bin" to ByteArray(600) { 1 },
            "b.bin" to ByteArray(600) { 2 }
        )
        val dest = File(dir, "out")
        try {
            ZipExtract.extract(zip, dest, ZipExtract.Limits(maxFileBytes = 1024, maxTotalBytes = 1000))
            fail("解压总量超过上限必须被拒绝")
        } catch (e: ZipExtract.ZipExtractException) {
            assertTrue(e.message!!.contains("总大小超过上限"))
        }
        assertFalse(dest.exists())
    }

    @Test
    fun `条目数上限`() {
        val entries = (1..5).map { "f$it.txt" to "x".toByteArray() }.toTypedArray()
        val zip = zipOf(*entries)
        val dest = File(dir, "out")
        try {
            ZipExtract.extract(zip, dest, ZipExtract.Limits(maxEntries = 3))
            fail("条目数超过上限必须被拒绝")
        } catch (e: ZipExtract.ZipExtractException) {
            assertTrue(e.message!!.contains("条目过多"))
        }
        assertFalse(dest.exists())
    }

    @Test
    fun `坏包降级为中文错误而不是崩溃`() {
        val broken = File(dir, "broken.zip").apply { writeBytes(ByteArray(256) { 0x7f }) }
        try {
            ZipExtract.extract(broken, File(dir, "out"))
            fail("非 ZIP 内容必须被拒绝")
        } catch (e: ZipExtract.ZipExtractException) {
            assertTrue("必须是可读的中文提示：${e.message}", e.message!!.contains("ZIP"))
        }
    }

    @Test
    fun `空文件与不存在文件被拒绝`() {
        val empty = File(dir, "empty.zip").apply { createNewFile() }
        assertThrows { ZipExtract.extract(empty, File(dir, "out1")) }
        assertThrows { ZipExtract.extract(File(dir, "missing.zip"), File(dir, "out2")) }
    }

    @Test
    fun `目标目录非空时拒绝避免混入旧文件`() {
        val zip = zipOf("a.txt" to "x".toByteArray())
        val dest = File(dir, "out").also { it.mkdirs() }
        File(dest, "old.txt").writeText("old")
        try {
            ZipExtract.extract(zip, dest)
            fail("非空目录必须被拒绝")
        } catch (e: ZipExtract.ZipExtractException) {
            assertTrue(e.message!!.contains("不为空"))
        }
        // 调用方目录不是本次创建的，清理时也不能删掉用户的旧文件。
        assertTrue(File(dest, "old.txt").isFile)
    }

    @Test
    fun `条目名规范化`() {
        assertEquals("a/b.txt", ZipExtract.safeEntryPath("a/b.txt"))
        assertEquals("a/b.txt", ZipExtract.safeEntryPath("./a//b.txt"))
        assertEquals("a\\b.txt".replace('\\', '/'), ZipExtract.safeEntryPath("a\\b.txt"))
        assertEquals(null, ZipExtract.safeEntryPath("   "))
        assertEquals("dir", ZipExtract.safeEntryPath("dir/"))
    }

    @Test
    fun `canonical 目录内校验`() {
        val root = File(dir, "root").also { it.mkdirs() }
        assertTrue(ZipExtract.isInside(root, File(root, "a/b.txt")))
        assertTrue(ZipExtract.isInside(root, root))
        assertFalse(ZipExtract.isInside(root, File(dir, "root2/x")))
        assertFalse(ZipExtract.isInside(root, File(dir, "outside.txt")))
    }

    // ---------------- helpers ----------------

    private fun zipOf(vararg entries: Pair<String, ByteArray>): File {
        val zip = File(dir, "test-${System.nanoTime()}.zip")
        ZipOutputStream(zip.outputStream().buffered()).use { out ->
            entries.forEach { (name, bytes) ->
                out.putNextEntry(ZipEntry(name))
                if (bytes.isNotEmpty()) out.write(bytes)
                out.closeEntry()
            }
        }
        return zip
    }

    private fun assertThrows(block: () -> Unit) {
        try {
            block()
            fail("应当抛出 ZipExtractException")
        } catch (e: ZipExtract.ZipExtractException) {
            assertTrue("错误信息不能为空", !e.message.isNullOrBlank())
        }
    }
}
