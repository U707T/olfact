package cn.olfact.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** 控制条「更多 → 选集」/「列表」弹层（M-P1）：标签与「点哪一条才换集」的纯逻辑。 */
class QueuePickerTest {

    private fun item(url: String, title: String? = null) = PlaybackQueueItem(url = url, title = title)

    private fun queueOf(vararg urls: String, index: Int = 0): PlaybackQueue =
        PlaybackQueue(ArrayList(urls.map { item(it) }), index)

    @Test
    fun `当前条带播放箭头，其余按序号`() {
        val queue = PlaybackQueue(
            ArrayList(listOf(item("a", "第 1 集"), item("b", "第 2 集"), item("c", "第 3 集"))),
            index = 1
        )
        assertEquals(
            listOf("1. 第 1 集", "▶ 2. 第 2 集", "3. 第 3 集"),
            QueuePicker.labels(queue)
        )
    }

    @Test
    fun `没有标题时退回 URL 末段`() {
        val queue = queueOf("https://cdn.example.com/video.mp4", index = 0)
        assertEquals(listOf("▶ 1. video.mp4"), QueuePicker.labels(queue))
    }

    @Test
    fun `空队列没有标签`() {
        assertEquals(emptyList<String>(), QueuePicker.labels(null))
        assertEquals(emptyList<String>(), QueuePicker.labels(PlaybackQueue.EMPTY))
    }

    @Test
    fun `点别的条目返回切到该条的队列`() {
        val queue = queueOf("a", "b", "c", index = 0)
        val picked = QueuePicker.select(queue, 2) ?: error("missing selection")
        assertEquals(2, picked.index)
        assertEquals("c", picked.current?.url)
        // 原队列不能被就地改掉（播放器在切集失败时要继续用旧的）。
        assertEquals(0, queue.index)
        assertEquals(queue.size, picked.size)
    }

    @Test
    fun `点当前条目不需要换集`() {
        assertNull(QueuePicker.select(queueOf("a", "b", index = 1), 1))
    }

    @Test
    fun `单条队列点自己也不换集`() {
        assertNull(QueuePicker.select(queueOf("a"), 0))
    }

    @Test
    fun `越界下标不换集`() {
        val queue = queueOf("a", "b")
        assertNull(QueuePicker.select(queue, -1))
        assertNull(QueuePicker.select(queue, 2))
    }

    @Test
    fun `空队列不换集`() {
        assertNull(QueuePicker.select(null, 0))
        assertNull(QueuePicker.select(PlaybackQueue.EMPTY, 0))
    }

    @Test
    fun `切集后队列仍是同一批条目`() {
        val queue = queueOf("a", "b", "c", index = 2)
        val picked = QueuePicker.select(queue, 0) ?: error("missing selection")
        assertSame(queue.items, picked.items)
    }
}
