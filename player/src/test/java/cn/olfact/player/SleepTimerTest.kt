package cn.olfact.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 控制条「更多 → 定时停止」（M-P1）：截止时间计算、剩余时间、到点判断与取消。
 *
 * 全是纯计算（elapsedRealtime 由调用方传入），所以不需要 Robolectric。
 */
class SleepTimerTest {

    @Test
    fun `选择分钟数得到从现在起算的绝对截止时间`() {
        val now = 1_000_000L
        assertEquals(now + 15 * 60_000L, PlayerMath.sleepDeadline(now, PlayerMath.sleepTimerMs(15)))
        assertEquals(now + 90 * 60_000L, PlayerMath.sleepDeadline(now, PlayerMath.sleepTimerMs(90)))
    }

    @Test
    fun `取消定时把截止时间归零`() {
        assertEquals(0L, PlayerMath.sleepDeadline(1_000_000L, 0L))
        assertEquals(0L, PlayerMath.sleepDeadline(1_000_000L, -5L))
        assertFalse(PlayerMath.sleepTimerActive(0L, 1_000_000L))
    }

    @Test
    fun `剩余时间随现在往后走而减少`() {
        val deadline = 1_000_000L + 30 * 60_000L
        assertEquals(30 * 60_000L, PlayerMath.sleepRemainingUntil(deadline, 1_000_000L))
        assertEquals(10 * 60_000L, PlayerMath.sleepRemainingUntil(deadline, 2_200_000L))
        assertEquals(0L, PlayerMath.sleepRemainingUntil(deadline, deadline))
        assertEquals(0L, PlayerMath.sleepRemainingUntil(deadline, deadline + 1))
    }

    @Test
    fun `未设置定时时没有剩余时间`() {
        assertEquals(0L, PlayerMath.sleepRemainingUntil(0L, 5_000L))
        assertFalse(PlayerMath.sleepTimerActive(0L, 5_000L))
    }

    @Test
    fun `到点边界`() {
        assertTrue(PlayerMath.sleepTimerActive(10_000L, 9_999L))
        assertFalse(PlayerMath.sleepTimerActive(10_000L, 10_000L))
        assertFalse(PlayerMath.sleepTimerActive(10_000L, 10_001L))
    }

    @Test
    fun `剩余时间文案与进度条同一套格式`() {
        assertEquals("12:34", PlayerMath.formatSleepRemaining(754_000L))
        assertEquals("00:05", PlayerMath.formatSleepRemaining(5_000L))
        assertEquals("1:02:03", PlayerMath.formatSleepRemaining(3_723_000L))
        // 已到点/负数：显示 00:00，不抛异常。
        assertEquals("00:00", PlayerMath.formatSleepRemaining(0L))
        assertEquals("00:00", PlayerMath.formatSleepRemaining(-1_000L))
    }

    @Test
    fun `分钟档与原版播放页一致且升序`() {
        assertEquals(listOf(15, 30, 45, 60, 90), PlayerMath.SLEEP_MINUTE_OPTIONS)
        assertTrue(PlayerMath.SLEEP_MINUTE_OPTIONS.zipWithNext().all { (a, b) -> a < b })
        // 每一档都能换算成合法毫秒（不会被 MAX_SLEEP_MINUTES 夹掉）。
        PlayerMath.SLEEP_MINUTE_OPTIONS.forEach {
            assertEquals(it * 60_000L, PlayerMath.sleepTimerMs(it))
        }
    }
}
