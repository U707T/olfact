package cn.olfact.player

import org.junit.Assert.assertEquals
import org.junit.Test

/** 控制条「更多 → 画面比例」（M-P1）：循环顺序必须与设置页的 5 个取值一致。 */
class PlayerAspectTest {

    @Test
    fun `循环顺序是 自适应 铺满 拉伸 16比9 4比3`() {
        assertEquals(
            listOf(
                PlayerAspect.FIT,
                PlayerAspect.FILL,
                PlayerAspect.STRETCH,
                PlayerAspect.RATIO_16_9,
                PlayerAspect.RATIO_4_3
            ),
            PlayerAspect.CYCLE
        )
    }

    @Test
    fun `点一次切到下一档`() {
        assertEquals(PlayerAspect.FILL, PlayerAspect.next(PlayerAspect.FIT))
        assertEquals(PlayerAspect.STRETCH, PlayerAspect.next(PlayerAspect.FILL))
        assertEquals(PlayerAspect.RATIO_16_9, PlayerAspect.next(PlayerAspect.STRETCH))
        assertEquals(PlayerAspect.RATIO_4_3, PlayerAspect.next(PlayerAspect.RATIO_16_9))
    }

    @Test
    fun `最后一档回到第一档`() {
        assertEquals(PlayerAspect.FIT, PlayerAspect.next(PlayerAspect.RATIO_4_3))
    }

    @Test
    fun `连续点五次回到原档`() {
        var current = PlayerAspect.FIT
        repeat(PlayerAspect.CYCLE.size) { current = PlayerAspect.next(current) }
        assertEquals(PlayerAspect.FIT, current)
    }

    @Test
    fun `循环顺序与设置键的取值同序`() {
        // 设置页写入 K.PLAYER_ASPECT 的是 key；读回 fromKey 必须还能对上同一档。
        assertEquals(PlayerAspect.CYCLE, PlayerAspect.CYCLE.map { PlayerAspect.fromKey(it.key) })
        assertEquals("16:9", PlayerAspect.RATIO_16_9.key)
        assertEquals("4:3", PlayerAspect.RATIO_4_3.key)
    }

    @Test
    fun `固定比例只有后两档`() {
        assertEquals(null, PlayerAspect.FIT.fixedRatio)
        assertEquals(null, PlayerAspect.FILL.fixedRatio)
        assertEquals(null, PlayerAspect.STRETCH.fixedRatio)
        assertEquals(16f / 9f, PlayerAspect.RATIO_16_9.fixedRatio)
        assertEquals(4f / 3f, PlayerAspect.RATIO_4_3.fixedRatio)
    }
}
