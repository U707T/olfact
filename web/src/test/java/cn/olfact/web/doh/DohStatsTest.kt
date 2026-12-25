package cn.olfact.web.doh

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.TimeZone

class DohStatsTest {

    private val shanghai = TimeZone.getTimeZone("Asia/Shanghai")

    /** 用固定时区把本地时间换算成 epoch millis（UTC+8，无夏令时）。 */
    private fun local(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        java.time.LocalDateTime.of(year, month, day, hour, minute)
            .atZone(java.time.ZoneId.of("Asia/Shanghai"))
            .toInstant()
            .toEpochMilli()

    @Test fun `today count is not reset at UTC midnight in east eight zone`() {
        var now = local(2026, 1, 2, 7, 59)
        val stats = DohStats(clock = { now }, zone = shanghai)
        stats.onQuery(10, cacheHit = true, failed = false)
        assertEquals(1L, stats.snapshot().todayQueries)

        // 07:59 → 08:01 跨过了 UTC 日界，但仍是同一个本地日（1 月 2 日），不应清零。
        now = local(2026, 1, 2, 8, 1)
        stats.onQuery(10, cacheHit = true, failed = false)
        assertEquals(2L, stats.snapshot().todayQueries)
        assertEquals(2L, stats.snapshot().totalQueries)
    }

    @Test fun `today count resets at local midnight`() {
        var now = local(2026, 1, 2, 23, 59)
        val stats = DohStats(clock = { now }, zone = shanghai)
        stats.onQuery(10, cacheHit = true, failed = false)
        assertEquals(1L, stats.snapshot().todayQueries)

        now = local(2026, 1, 3, 0, 1)
        assertEquals(0L, stats.snapshot().todayQueries)
        assertEquals(1L, stats.snapshot().totalQueries)
        stats.onQuery(10, cacheHit = true, failed = false)
        assertEquals(1L, stats.snapshot().todayQueries)
    }

    @Test fun `reset clears today count and rebases the local day`() {
        var now = local(2026, 1, 2, 23, 59)
        val stats = DohStats(clock = { now }, zone = shanghai)
        stats.onQuery(10, cacheHit = false, failed = true)
        stats.reset()
        val snapshot = stats.snapshot()
        assertEquals(0L, snapshot.todayQueries)
        assertEquals(0L, snapshot.totalQueries)
        assertEquals(0L, snapshot.failures)

        now = local(2026, 1, 3, 0, 1)
        stats.onQuery(10, cacheHit = true, failed = false)
        assertEquals(1L, stats.snapshot().todayQueries)
    }
}
