package cn.olfact.web.doh

import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone

/**
 * DoH 运行统计：平均解析耗时 / 缓存命中率 / 失败数 / 今日查询数。
 * 全部方法线程安全，开销是几次原子操作。
 */
class DohStats(
    private val clock: () -> Long = { System.currentTimeMillis() },
    /**
     * 计算「今日」所用的时区；默认跟随设备时区，测试可注入固定时区。
     *
     * 不用 java.time：模块 minSdk 24 且未开启 core library desugaring，
     * API 24/25 上 java.time 会直接崩（与 `M3u8Parser` 的取舍一致）。
     */
    private val zone: TimeZone = TimeZone.getDefault()
) {

    data class Snapshot(
        val avgLatencyMs: Long,
        val cacheHitRate: Double,
        val failures: Long,
        val todayQueries: Long,
        val totalQueries: Long
    )

    private var dayIndex: Long = dayIndexOf(clock())
    private var todayQueries: Long = 0L
    private var totalQueries: Long = 0L
    private var failures: Long = 0L
    private var hits: Long = 0L
    private var misses: Long = 0L
    private var latencyEmaMs: Long = -1L

    @Synchronized
    fun onQuery(latencyMs: Long, cacheHit: Boolean, failed: Boolean) {
        rollDayIfNeeded()
        todayQueries++
        totalQueries++
        if (cacheHit) {
            hits++
        } else {
            misses++
            if (!failed && latencyMs > 0) {
                latencyEmaMs = if (latencyEmaMs < 0) latencyMs else (latencyEmaMs * 3 + latencyMs) / 4
            }
        }
        if (failed) failures++
    }

    @Synchronized
    fun onFailure() {
        rollDayIfNeeded()
        failures++
    }

    @Synchronized
    fun snapshot(): Snapshot {
        rollDayIfNeeded()
        val cacheTotal = hits + misses
        val hitRate = if (cacheTotal == 0L) 0.0 else hits.toDouble() / cacheTotal
        return Snapshot(
            avgLatencyMs = latencyEmaMs.coerceAtLeast(0L),
            cacheHitRate = hitRate,
            failures = failures,
            todayQueries = todayQueries,
            totalQueries = totalQueries
        )
    }

    @Synchronized
    fun reset() {
        todayQueries = 0
        totalQueries = 0
        failures = 0
        hits = 0
        misses = 0
        latencyEmaMs = -1
        dayIndex = dayIndexOf(clock())
    }

    private fun rollDayIfNeeded() {
        val index = dayIndexOf(clock())
        if (index != dayIndex) {
            dayIndex = index
            todayQueries = 0
        }
    }

    /**
     * 本地日序号：按 [zone] 的日历日归并，避免 UTC 日界在东八区把「今日」当成 08:00 重置。
     * 用年 + 年内第几天编码，跨年/闰日/夏令时都不会撞号。
     */
    private fun dayIndexOf(nowMillis: Long): Long {
        val calendar = GregorianCalendar(zone)
        calendar.timeInMillis = nowMillis
        return calendar.get(Calendar.YEAR) * 1_000L + calendar.get(Calendar.DAY_OF_YEAR)
    }
}
