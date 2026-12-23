package cn.olfact.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerMathTest {

    @Test
    fun `ended playback restarts at zero and non-ended playback keeps toggle behavior`() {
        assertEquals(0L, PlayerMath.replayPositionIfEnded(true))
        assertEquals(null, PlayerMath.replayPositionIfEnded(false))
    }

    @Test
    fun `时间格式化`() {
        assertEquals("00:00", PlayerMath.formatDuration(0))
        assertEquals("00:07", PlayerMath.formatDuration(7_400))
        assertEquals("01:05", PlayerMath.formatDuration(65_000))
        assertEquals("1:02:03", PlayerMath.formatDuration(3_723_000))
    }

    @Test
    fun `seek 夹在 0 和时长之间`() {
        assertEquals(0L, PlayerMath.seekTarget(2_000, 600_000, -10_000))
        assertEquals(600_000L, PlayerMath.seekTarget(595_000, 600_000, 10_000))
        assertEquals(15_000L, PlayerMath.seekTarget(5_000, 600_000, 10_000))
    }

    @Test
    fun `时长未知时不设上限`() {
        assertEquals(120_000L, PlayerMath.seekTarget(110_000, 0, 10_000))
    }

    @Test
    fun `跳片头只在片头区间显示`() {
        assertTrue(PlayerMath.shouldShowSkipIntro(30_000, 600_000, 90_000))
        assertFalse(PlayerMath.shouldShowSkipIntro(95_000, 600_000, 90_000))
        assertFalse(PlayerMath.shouldShowSkipIntro(10_000, 600_000, 0))
        // 片头秒数不小于总时长时不显示（否则误点直接跳到结尾）
        assertFalse(PlayerMath.shouldShowSkipIntro(10_000, 60_000, 90_000))
        assertFalse(PlayerMath.shouldShowSkipIntro(10_000, 90_000, 90_000))
        assertFalse(PlayerMath.shouldShowSkipIntro(89_500, 90_000, 89_900))
        // 时长未知（直播/未就绪）时仍按片头区间判断
        assertTrue(PlayerMath.shouldShowSkipIntro(10_000, 0, 90_000))
    }

    @Test
    fun `跳片尾按剩余时间判断`() {
        assertTrue(PlayerMath.shouldShowSkipOutro(560_000, 600_000, 60_000))
        assertFalse(PlayerMath.shouldShowSkipOutro(400_000, 600_000, 60_000))
        assertFalse(PlayerMath.shouldShowSkipOutro(599_000, 600_000, 0))
        assertFalse(PlayerMath.shouldShowSkipOutro(0, 0, 60_000))
        assertFalse(PlayerMath.shouldShowSkipOutro(1_000, 30_000, 60_000))
        assertFalse(PlayerMath.shouldShowSkipOutro(1_000, 60_000, 60_000))
    }

    @Test
    fun `进度百分比边界`() {
        assertEquals(50, PlayerMath.progressPercent(500, 1000))
        assertEquals(0, PlayerMath.progressPercent(-5, 1000))
        assertEquals(100, PlayerMath.progressPercent(2000, 1000))
        assertEquals(0, PlayerMath.progressPercent(100, 0))
    }

    @Test
    fun `倍速标签与夹取`() {
        assertEquals(0.5f, PlayerPrefs.clampSpeed(0.1f))
        assertEquals(3.0f, PlayerPrefs.clampSpeed(9f))
        assertEquals("1.0x", PlayerPrefs.speedLabel(1f))
        assertEquals("1.5x", PlayerPrefs.speedLabel(1.5f))
        assertEquals("2.0x", PlayerPrefs.speedLabel(2f))
    }

    @Test
    fun `异常宽高返回 null`() {
        assertEquals(1920 to 1080, PlayerMath.safeAspect(1920, 1080))
        assertEquals(null, PlayerMath.safeAspect(0, 1080))
        assertEquals(null, PlayerMath.safeAspect(1920, -1))
    }

    @Test
    fun `定时停止分钟换算与到点判断`() {
        assertEquals(0L, PlayerMath.sleepTimerMs(0))
        assertEquals(15 * 60_000L, PlayerMath.sleepTimerMs(15))
        assertEquals(PlayerMath.MAX_SLEEP_MINUTES * 60_000L, PlayerMath.sleepTimerMs(Int.MAX_VALUE))
        assertFalse(PlayerMath.shouldStopBySleepTimer(0, 0))
        assertFalse(PlayerMath.shouldStopBySleepTimer(59_000, 60_000))
        assertTrue(PlayerMath.shouldStopBySleepTimer(60_000, 60_000))
        assertTrue(PlayerMath.shouldStopBySleepTimer(61_000, 60_000))
        assertFalse(PlayerMath.shouldStopBySleepTimer(61_000, 0))
    }

    @Test
    fun `定时停止剩余时间`() {
        assertEquals(0L, PlayerMath.sleepRemainingMs(10_000, 0))
        assertEquals(50_000L, PlayerMath.sleepRemainingMs(10_000, 60_000))
        assertEquals(0L, PlayerMath.sleepRemainingMs(70_000, 60_000))
    }

    @Test
    fun `跳片头目标不超过总时长`() {
        assertEquals(90_000L, PlayerMath.skipIntroTarget(600_000, 90_000))
        // 短视频：目标停在结尾前 1 秒，不落到末尾直接结束
        assertEquals(29_000L, PlayerMath.skipIntroTarget(30_000, 90_000))
        assertEquals(0L, PlayerMath.skipIntroTarget(600_000, 0))
        assertEquals(90_000L, PlayerMath.skipIntroTarget(0, 90_000))
        assertEquals(500L, PlayerMath.skipIntroTarget(1_500, 90_000))
    }

    @Test
    fun `队列按钮只有多于一条时可用`() {
        assertFalse(PlayerMath.queueAvailable(0))
        assertFalse(PlayerMath.queueAvailable(1))
        assertTrue(PlayerMath.queueAvailable(2))
    }
}
