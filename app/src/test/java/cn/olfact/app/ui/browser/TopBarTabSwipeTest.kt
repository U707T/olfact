package cn.olfact.app.ui.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 顶栏滑动切标签的纯逻辑回归（阈值/方向/边界/误触）。 */
class TopBarTabSwipeTest {

    private fun target(
        index: Int,
        count: Int,
        dx: Float,
        dy: Float = 0f,
        threshold: Float = 84f
    ) = TopBarTabSwipe.targetIndex(index, count, dx, dy, threshold)

    @Test
    fun `左滑切到下一个标签 右滑切到上一个标签`() {
        assertEquals(2, target(index = 1, count = 3, dx = -100f))
        assertEquals(0, target(index = 1, count = 3, dx = 100f))
    }

    @Test
    fun `到达两端时不循环`() {
        assertNull("最后一个标签继续左滑不应回到第一个", target(index = 2, count = 3, dx = -200f))
        assertNull("第一个标签继续右滑不应跳到最后一个", target(index = 0, count = 3, dx = 200f))
    }

    @Test
    fun `只有一页或位移不足时不切换`() {
        assertNull(target(index = 0, count = 1, dx = -150f))
        assertNull(target(index = 0, count = 3, dx = -83.9f, threshold = 84f))
        assertEquals(1, target(index = 0, count = 3, dx = -84f, threshold = 84f))
    }

    @Test
    fun `竖向位移占优时不误触`() {
        // 横向刚过阈值但纵向更大：视为竖向拖动，不切标签。
        assertNull(target(index = 1, count = 3, dx = 100f, dy = 120f))
        assertNull(target(index = 1, count = 3, dx = -100f, dy = 100f))
        // 横向明显占优才生效。
        assertEquals(2, target(index = 1, count = 3, dx = -130f, dy = 60f))
    }

    @Test
    fun `非法下标或阈值不切换`() {
        assertNull(target(index = -1, count = 3, dx = -150f))
        assertNull(target(index = 3, count = 3, dx = -150f))
        assertNull(target(index = 1, count = 3, dx = -150f, threshold = 0f))
    }
}
