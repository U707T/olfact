package cn.olfact.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 撤销删除的插回位置：列表按时间从新到旧，不能一律塞到顶部。
 *
 * 历史页按「今天 / 昨天 / 具体日期」分组，收藏按收藏时间倒序；
 * `add(0, item)` 会让一条旧记录跳进「今天」，或让旧收藏跑到最前面。
 */
class NewestFirstOrderTest {

    private val items = listOf(1000L, 900L, 500L, 100L)

    private fun indexOf(value: Long) = newestFirstInsertIndex(items, { it }, value)

    @Test
    fun `newer than everything goes first`() {
        assertEquals(0, indexOf(2000L))
    }

    @Test
    fun `older than everything goes last`() {
        assertEquals(items.size, indexOf(1L))
    }

    @Test
    fun `middle timestamp is placed between its neighbours`() {
        assertEquals(1, indexOf(950L))
        assertEquals(2, indexOf(700L))
        assertEquals(3, indexOf(300L))
    }

    @Test
    fun `equal timestamp goes after the existing ones`() {
        assertEquals(1, indexOf(1000L))
        assertEquals(2, indexOf(900L))
        assertEquals(items.size, indexOf(100L))
    }

    @Test
    fun `empty list accepts anything at zero`() {
        assertEquals(0, newestFirstInsertIndex(emptyList<Long>(), { it }, 42L))
    }

    @Test
    fun `resulting list stays sorted newest first`() {
        val restored = items.toMutableList()
        restored.add(indexOf(700L), 700L)
        assertEquals(listOf(1000L, 900L, 700L, 500L, 100L), restored)
    }
}
