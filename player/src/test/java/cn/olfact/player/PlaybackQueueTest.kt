package cn.olfact.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播放列表前进/后退（P0-4）：从嗅探结果连播 3 条不能回退，靠的就是这套纯计算。 */
class PlaybackQueueTest {

    private fun item(url: String, title: String? = null) =
        PlaybackQueueItem(url = url, title = title)

    private fun queueOf(vararg urls: String, index: Int = 0): PlaybackQueue =
        PlaybackQueue(ArrayList(urls.map { item(it) }), index)

    @Test
    fun `从头开始向下走三条`() {
        val queue = queueOf("a", "b", "c", "d")
        assertEquals(0, queue.index)
        val second = queue.next(loop = false) ?: error("missing next")
        assertEquals(1, second.index)
        assertEquals("b", second.current?.url)
        assertEquals(3, second.next(loop = false)!!.next(loop = false)!!.index)
        assertEquals("d", second.next(loop = false)!!.next(loop = false)!!.current?.url)
    }

    @Test
    fun `走到末尾不循环时返回 null`() {
        val queue = queueOf("a", "b", index = 1)
        assertNull(queue.next(loop = false))
        assertFalse(queue.hasNext)
    }

    @Test
    fun `列表循环时首尾相接`() {
        val atEnd = queueOf("a", "b", index = 1)
        assertEquals(0, atEnd.next(loop = true)?.index)
        val atStart = queueOf("a", "b", index = 0)
        assertEquals(1, atStart.previous(loop = true)?.index)
    }

    @Test
    fun `上一个在第一条时不循环返回 null`() {
        val queue = queueOf("a", "b", "c", index = 0)
        assertNull(queue.previous(loop = false))
        assertFalse(queue.hasPrevious)
    }

    @Test
    fun `中途前后都可用`() {
        val queue = queueOf("a", "b", "c", index = 1)
        assertTrue(queue.hasPrevious)
        assertTrue(queue.hasNext)
        assertEquals("a", queue.previous(loop = false)?.current?.url)
        assertEquals("c", queue.next(loop = false)?.current?.url)
    }

    @Test
    fun `选中非法下标不切换`() {
        val queue = queueOf("a", "b")
        assertNull(queue.select(-1))
        assertNull(queue.select(2))
        assertEquals(1, queue.select(1)?.index)
    }

    @Test
    fun `序号标签只有一条时不显示`() {
        assertEquals("2/3", queueOf("a", "b", "c", index = 1).positionLabel)
        assertNull(queueOf("a").positionLabel)
        assertNull(PlaybackQueue().positionLabel)
    }

    @Test
    fun `按 URL 构造队列会把当前项定位到正确下标`() {
        val queue = PlaybackQueue.of(
            listOf(item("a"), item("b"), item("c")),
            currentUrl = "c"
        )
        assertEquals(2, queue.index)
        assertEquals("c", queue.current?.url)
    }

    @Test
    fun `当前 URL 不在列表里时补到末尾`() {
        val queue = PlaybackQueue.of(listOf(item("a"), item("b")), currentUrl = "z")
        assertEquals(3, queue.size)
        assertEquals(2, queue.index)
        assertEquals("z", queue.current?.url)
    }

    @Test
    fun `重复 URL 只保留一条`() {
        val queue = PlaybackQueue.of(listOf(item("a"), item("a"), item("b")), currentUrl = "a")
        assertEquals(2, queue.size)
    }

    @Test
    fun `队列有上限并保留当前项`() {
        val many = (1..10).map { item("u$it") }
        val queue = PlaybackQueue.of(many, currentUrl = "u1", maxItems = 3)
        assertEquals(3, queue.size)
        assertEquals(0, queue.index)
        assertEquals("u1", queue.current?.url)
    }

    @Test
    fun `超出队列上限的当前项仍保留来源和直播状态`() {
        val source = PlaybackSource("b", pageUrl = "page", referer = "ref", live = true, userAgent = "UA", isPrivate = true)
        val queue = PlaybackQueue.of(listOf(item("a"), PlaybackQueueItem.of(source)), "b", maxItems = 1)
        val restored = queue.current!!.toSource()
        assertEquals(source.resumeKey, restored.resumeKey)
        assertTrue(restored.live)
        assertEquals("UA", restored.userAgent)
    }

    @Test
    fun `换片后条目字段能还原成播放源`() {
        val original = PlaybackSource(
            url = "https://cdn.example.com/a.m3u8",
            kind = MediaKind.HLS,
            title = "第 1 集",
            pageUrl = "https://example.com/play",
            referer = "https://example.com/play",
            headers = mapOf("Cookie" to "sid=1"),
        )
        val restored = PlaybackQueueItem.of(original).toSource()
        assertEquals(original.url, restored.url)
        assertEquals(MediaKind.HLS, restored.kind)
        assertEquals("第 1 集", restored.title)
        assertEquals("sid=1", restored.headers["Cookie"])
    }

    @Test
    fun `空队列的边界`() {
        val empty = PlaybackQueue.EMPTY
        assertTrue(empty.isEmpty)
        assertNull(empty.current)
        assertNull(empty.next(loop = true))
        assertNull(empty.previous(loop = true))
        assertEquals(0, empty.size)
    }

    @Test
    fun `无序号的单条队列替换当前条目`() {
        val single = PlaybackQueue(ArrayList(listOf(item("a"))), 0)
        val replaced = single.replaceCurrent(item("a", "新标题"))
        assertEquals("新标题", replaced.current?.title)
        assertEquals(1, replaced.size)
    }
}
