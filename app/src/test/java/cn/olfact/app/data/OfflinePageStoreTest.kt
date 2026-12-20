package cn.olfact.app.data

import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 离线页面 Store：落盘格式、往返读取、上限淘汰、坏索引/坏记录容错、URL/HTML 校验。
 *
 * 对应用户可见行为（审计 P1-5）：
 * - 「保存网页」写 `<id>.html` + `index.json`，列表能打开、能删；
 * - 最多 100 条，第 101 条起删最旧的那份文件和索引；
 * - 索引被改坏 / HTML 被删掉时列表照常可用（跳过坏数据），不能崩。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class OfflinePageStoreTest {

    private lateinit var dir: File
    private lateinit var store: OfflinePageStore

    @Before
    fun setUp() {
        dir = File(
            System.getProperty("java.io.tmpdir"),
            "olfact-offline-test-${System.nanoTime()}"
        )
        dir.mkdirs()
        store = OfflinePageStore(dir)
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun clockStore(start: Long = 1_000L): Pair<OfflinePageStore, () -> Long> {
        var now = start
        return OfflinePageStore(dir) { now++ } to { now }
    }

    // ---------------------------------------------------------------- 往返

    @Test
    fun saveWritesHtmlAndIndexAndReadsBack() {
        val html = "<!doctype html><html><body><h1>你好，离线页面</h1></body></html>"
        val page = store.save("  示例 文章 ", "https://example.com/post/1?q=1", html)
        assertNotNull("合法 URL + 非空 HTML 应保存成功", page)
        page!!

        assertEquals("标题首尾空白被清掉", "示例 文章", page.title)
        assertEquals("https://example.com/post/1?q=1", page.url)
        assertTrue("保存时间应为正数", page.savedAt > 0L)
        assertEquals(
            "大小按 UTF-8 落盘字节数记",
            html.toByteArray(Charsets.UTF_8).size.toLong(),
            page.size
        )

        val index = File(dir, "index.json")
        assertTrue("索引文件应存在", index.isFile)
        assertTrue("HTML 文件应存在", File(dir, "${page.id}.html").isFile)
        assertEquals("读回内容必须与写入一致", html, store.read(page.id))

        val all = store.all()
        assertEquals(1, all.size)
        assertEquals(page, all.single())

        // 索引字段固定：id/title/url/savedAt/size（方便 adb pull 排查，也方便备份后续接入）。
        val obj = JSONArray(index.readText()).getJSONObject(0)
        assertEquals(
            setOf("id", "title", "url", "savedAt", "size"),
            obj.keys().asSequence().toSet()
        )
    }

    @Test
    fun allReturnsNewestFirst() {
        val (timed, _) = clockStore()
        val first = timed.save("一", "https://a.example/1", "<html>1</html>")!!
        val second = timed.save("二", "https://b.example/2", "<html>2</html>")!!
        val third = timed.save("三", "https://c.example/3", "<html>3</html>")!!
        assertEquals(listOf(third.id, second.id, first.id), timed.all().map { it.id })
    }

    @Test
    fun decodeRoundTripsEncode() {
        val pages = listOf(
            OfflinePage("op-1", "一", "https://one.example/a", 111L, 10L),
            OfflinePage("op-2", "二", "https://two.example/b", 222L, 20L)
        )
        assertEquals(pages, OfflinePageStore.decode(OfflinePageStore.encode(pages)))
    }

    // ---------------------------------------------------------------- 上限淘汰

    @Test
    fun overflowEvictsOldestAndDeletesFiles() {
        val (timed, _) = clockStore()
        val saved = (0 until OfflinePageStore.MAX + 3).map { index ->
            timed.save("页$index", "https://example.com/$index", "<html>$index</html>")
                ?: error("第 $index 页应保存成功")
        }
        assertEquals("上限之外的多余页面必须被淘汰", OfflinePageStore.MAX, timed.all().size)

        val evicted = saved.take(3)
        evicted.forEach { page ->
            assertFalse("被淘汰的页面不应还在列表里", timed.all().any { it.id == page.id })
            assertFalse("被淘汰的 HTML 文件必须删掉", File(dir, "${page.id}.html").exists())
            assertNull("被淘汰的页面不能再读出内容", timed.read(page.id))
        }
        // 新的一定都在，且顺序为新 → 旧。
        assertEquals(
            saved.drop(3).map { it.id }.reversed(),
            timed.all().map { it.id }
        )
    }

    @Test
    fun savingAtTheLimitKeepsAllNewestPages() {
        val (timed, _) = clockStore()
        repeat(OfflinePageStore.MAX) { index ->
            timed.save("页$index", "https://example.com/$index", "<html>$index</html>")
        }
        assertEquals(OfflinePageStore.MAX, timed.all().size)
        val newest = timed.save("最后一页", "https://example.com/last", "<html>last</html>")
        assertNotNull(newest)
        assertEquals(OfflinePageStore.MAX, timed.all().size)
        assertTrue(timed.all().any { it.id == newest!!.id })
    }

    // ---------------------------------------------------------------- 坏数据容错

    @Test
    fun corruptIndexIsTreatedAsEmptyAndSaveRebuildsIt() {
        File(dir, "index.json").writeText("{ 这不是 JSON")
        assertTrue("坏索引按空列表处理，不能崩", store.all().isEmpty())
        assertNull(store.read("anything"))

        val page = store.save("恢复", "https://recover.example/a", "<html>ok</html>")
        assertNotNull("坏索引后仍可保存并重建索引", page)
        assertEquals(listOf(page!!.id), store.all().map { it.id })
        assertEquals("<html>ok</html>", store.read(page.id))
    }

    @Test
    fun brokenIndexRecordsAreSkippedWithoutLosingGoodOnes() {
        File(dir, "good.html").writeText("<html>good</html>")
        File(dir, "index.json").writeText(
            """
            [
              {"id":"good","title":"可用","url":"https://a.example/x","savedAt":100,"size":17},
              {"id":"bad-url","title":"坏地址","url":"javascript:alert(1)","savedAt":101,"size":1},
              {"id":"","title":"缺 id","url":"https://b.example","savedAt":102,"size":1},
              {"id":"../escape","title":"路径穿越","url":"https://c.example","savedAt":103,"size":1},
              {"id":"no-time","title":"缺时间","url":"https://d.example","savedAt":0,"size":1},
              {"id":"dup","title":"重复一","url":"https://e.example","savedAt":104,"size":1},
              {"id":"dup","title":"重复二","url":"https://f.example","savedAt":105,"size":1},
              {"id":"ghost","title":"文件丢了","url":"https://g.example","savedAt":106,"size":1}
            ]
            """.trimIndent()
        )
        val all = store.all()
        assertEquals("只有字段合法且文件存在的记录可见", listOf("good"), all.map { it.id })
        assertEquals("<html>good</html>", store.read("good"))
        assertNull("坏 URL 记录不可读", store.read("bad-url"))
        assertNull("路径穿越 id 不可读", store.read("../escape"))
        assertNull("缺时间记录不可读", store.read("no-time"))
        assertNull("HTML 文件丢失的记录不可读", store.read("ghost"))
    }

    @Test
    fun missingHtmlFileIsSkippedButIndexStillUsable() {
        val page = store.save("标题", "https://example.com/a", "<html>a</html>")!!
        File(dir, "${page.id}.html").delete()
        assertTrue("HTML 文件丢失时列表跳过该记录", store.all().isEmpty())
        assertNull(store.read(page.id))
        // 索引本身没坏：再存一页不会把它带回来，也不会崩。
        val next = store.save("标题2", "https://example.com/b", "<html>b</html>")
        assertNotNull(next)
        assertEquals(listOf(next!!.id), store.all().map { it.id })
    }

    @Test
    fun fileThatIsNotReadableAsTextDoesNotCrashRead() {
        val page = store.save("标题", "https://example.com/a", "<html>a</html>")!!
        // 用目录占位模拟「HTML 路径被别的东西占了」：read 必须返回 null 而不是抛。
        File(dir, "${page.id}.html").delete()
        File(dir, "${page.id}.html").mkdirs()
        assertNull(store.read(page.id))
        assertTrue(store.all().isEmpty() || store.all().none { it.id == page.id })
    }

    // ---------------------------------------------------------------- 删除

    @Test
    fun deleteRemovesFileAndIndexEntry() {
        val (timed, _) = clockStore()
        val first = timed.save("一", "https://a.example/1", "<html>1</html>")!!
        val second = timed.save("二", "https://b.example/2", "<html>2</html>")!!

        assertTrue(timed.delete(first.id))
        assertFalse("重复删除返回 false", timed.delete(first.id))
        assertFalse(File(dir, "${first.id}.html").exists())
        assertEquals(listOf(second.id), timed.all().map { it.id })
        assertNull(timed.read(first.id))

        assertFalse("不存在的 id 删除返回 false", timed.delete("op-not-exist"))
        assertFalse("非法 id 不删文件", timed.delete("../index"))
        assertTrue(File(dir, "index.json").isFile)
    }

    // ---------------------------------------------------------------- URL / HTML 校验

    @Test
    fun rejectsInvalidUrlAndEmptyHtml() {
        assertNull("javascript 地址不能保存", store.save("标题", "javascript:alert(1)", "<html>x</html>"))
        assertNull("data 地址不能保存", store.save("标题", "data:text/html,hi", "<html>x</html>"))
        assertNull("file 地址不能保存", store.save("标题", "file:///sdcard/a.html", "<html>x</html>"))
        assertNull("空白 HTML 不能保存", store.save("标题", "https://a.example", "   \n\t "))
        assertNull("空 HTML 不能保存", store.save("标题", "https://a.example", ""))
        assertTrue("全部拒绝后目录里不应留下记录", store.all().isEmpty())
        assertEquals(0, dir.listFiles()?.count { it.name.endsWith(".html") } ?: 0)
    }

    @Test
    fun normalizeUrlAcceptsOnlyHttpAndHttpsWithHost() {
        assertEquals("https://example.com/a?q=1", OfflinePageStore.normalizeUrl("  https://example.com/a?q=1  "))
        assertEquals("http://example.com", OfflinePageStore.normalizeUrl("http://example.com"))
        assertEquals(
            "域名大小写保留",
            "https://Example.com/A",
            OfflinePageStore.normalizeUrl("https://Example.com/A")
        )
        assertNull(OfflinePageStore.normalizeUrl(""))
        assertNull(OfflinePageStore.normalizeUrl("about:blank"))
        assertNull(OfflinePageStore.normalizeUrl("www.example.com"))
        assertNull(OfflinePageStore.normalizeUrl("https://"))
        assertNull("含空白不是干净网址", OfflinePageStore.normalizeUrl("https://a.example/a b"))
    }

    @Test
    fun validateGivesUserFacingReason() {
        assertEquals(
            "只支持保存 http/https 网页",
            OfflinePageStore.validate("about:blank", "<html>x</html>")
        )
        assertEquals(
            "页面内容为空，无法保存",
            OfflinePageStore.validate("https://a.example", "  ")
        )
        assertNull(
            "合法页面没有错误原因",
            OfflinePageStore.validate("https://a.example", "<html>x</html>")
        )
        val tooLarge = "a".repeat(OfflinePageStore.MAX_HTML_CHARS + 1)
        val reason = OfflinePageStore.validate("https://a.example", tooLarge)
        assertNotNull("超大页面应拒绝", reason)
        assertTrue("原因里要有大小说明", reason!!.contains("MB"))
        assertNotNull(
            "正好到上限可以保存",
            OfflinePageStore.prepareHtml("a".repeat(OfflinePageStore.MAX_HTML_CHARS))
        )
    }

    @Test
    fun titleFallsBackToHostAndIsTruncated() {
        assertEquals(
            "空标题回退成 host",
            "example.com",
            OfflinePageStore.sanitizeTitle("  \n\t ", "https://example.com/a")
        )
        assertEquals(
            "标题里的换行压成空格",
            "a b",
            OfflinePageStore.sanitizeTitle("a\nb", "https://example.com")
        )
        val long = OfflinePageStore.sanitizeTitle("x".repeat(500), "https://example.com")
        assertEquals("标题上限 120 字符", 120, long.length)
        // 落盘后标题同样按清洗规则保存。
        val page = store.save("  ", "https://fallback.example/x", "<html>x</html>")!!
        assertEquals("fallback.example", page.title)
    }

    // ---------------------------------------------------------------- 展示格式

    @Test
    fun formatsSavedTimeAndSize() {
        val now = 1_700_000_000_000L
        assertEquals("刚刚", OfflinePageStore.formatSavedAt(now - 1_000L, now))
        assertEquals("5 分钟前", OfflinePageStore.formatSavedAt(now - 5 * 60_000L, now))
        assertEquals("2 小时前", OfflinePageStore.formatSavedAt(now - 2 * 60 * 60_000L, now))
        assertEquals("昨天", OfflinePageStore.formatSavedAt(now - 30 * 60 * 60_000L, now))
        assertTrue(
            "更早的时间显示绝对时间",
            OfflinePageStore.formatSavedAt(now - 10L * 24 * 60 * 60_000L, now).matches(
                Regex("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}")
            )
        )
        assertEquals("860 B", OfflinePageStore.formatSize(860))
        assertEquals("1.0 KB", OfflinePageStore.formatSize(1024))
        assertEquals("1.5 MB", OfflinePageStore.formatSize(1024L * 1024L * 3 / 2))
    }
}
