package cn.olfact.app.ui.history

import cn.olfact.app.data.HistoryEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * 历史页纯数据逻辑回归：
 * - 搜索过滤（标题/网址、忽略大小写、空白返回全部）；
 * - 「删除时间范围」按全部历史计算，不受搜索词影响；
 * - 日期分组：今天 → 「今天」，同日只格式一次，跨午夜刷新「今天」标签。
 */
class HistoryListModelTest {

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int = 0): Long =
        Calendar.getInstance(TimeZone.getDefault(), Locale.CHINA).apply {
            clear()
            set(year, month - 1, day, hour, minute, 0)
        }.timeInMillis

    private val today = at(2026, 12, 20, 10, 0)
    private val yesterday = at(2026, 12, 19, 23, 30)
    private val lastWeek = at(2026, 12, 10, 8, 0)

    private val entries = listOf(
        HistoryEntry("Kotlin 协程指南", "https://kotlinlang.org/docs/coroutines.html", today),
        HistoryEntry("GitHub · olfact", "https://github.com/U707T/olfact", yesterday),
        HistoryEntry("旧文章", "https://example.com/archive", lastWeek)
    )

    @Test
    fun filterMatchesTitleOrUrlIgnoringCase() {
        assertEquals(1, HistoryListModel.filter(entries, "github").size)
        assertEquals(1, HistoryListModel.filter(entries, "KOTLINLANG").size)
        assertEquals(1, HistoryListModel.filter(entries, "协程").size)
        assertTrue(HistoryListModel.filter(entries, "no-such-keyword").isEmpty())
        assertEquals("空白查询返回全部", entries, HistoryListModel.filter(entries, "   "))
    }

    @Test
    fun deleteByRangeUsesAllHistoryNotSearchFilteredSubset() {
        val all = entries
        // 即使搜索词只匹配「今天」那条，过去 24 小时仍应删掉今天与昨天两条。
        val visible = HistoryListModel.filter(all, "协程")
        assertEquals(1, visible.size)
        val last24h = HistoryListModel.deleteTargets(all, hours = 24, now = today + 60_000L)
        assertEquals(setOf("https://kotlinlang.org/docs/coroutines.html", "https://github.com/U707T/olfact"),
            last24h.mapTo(HashSet()) { it.url })
        assertEquals("所有时间删除全部", all.size, HistoryListModel.deleteTargets(all, hours = -1, now = today).size)
        assertEquals("过去一小时只删一小时内", 1,
            HistoryListModel.deleteTargets(all, hours = 1, now = today + 60_000L).size)
    }

    @Test
    fun groupLabelsTodayAndDateHeadersKeepInputOrder() {
        val labels = HistoryDayLabels(now = today)
        val groups = labels.group(entries)
        assertEquals(listOf("今天", "2026年12月19日 星期六", "2026年12月10日 星期四"), groups.keys.toList())
        assertEquals(entries[0], groups["今天"]!!.single())
        assertEquals(entries[1], groups["2026年12月19日 星期六"]!!.single())
    }

    @Test
    fun sameDayEntriesShareOneHeaderAndCrossMidnightResyncsToday() {
        val morning = HistoryEntry("上午", "https://a.example", at(2026, 12, 20, 8, 0))
        val night = HistoryEntry("晚上", "https://b.example", at(2026, 12, 20, 23, 50))
        val labels = HistoryDayLabels(now = today)
        val grouped = labels.group(listOf(night, morning))
        assertEquals(listOf("今天"), grouped.keys.toList())
        assertEquals(2, grouped["今天"]!!.size)

        // 同一自然日缓存复用：不同时刻得到同一标签。
        assertEquals(labels.label(at(2026, 12, 19, 0, 5)), labels.label(at(2026, 12, 19, 23, 55)))

        // 跨过午夜：以 19 日为「今天」时 20 日应格式化为完整日期；把「今天」推进到 20 日后，
        // 同一批记录的分组头要跟着变，不能继续用旧标签。
        val beforeMidnight = HistoryDayLabels(now = at(2026, 12, 19, 23, 59))
        assertEquals("2026年12月20日 星期日", beforeMidnight.label(morning.visitedAt))
        assertEquals("今天", beforeMidnight.label(yesterday))
        beforeMidnight.syncToday(at(2026, 12, 20, 0, 1))
        assertEquals("今天", beforeMidnight.label(morning.visitedAt))
        assertEquals("今天", beforeMidnight.label(night.visitedAt))
        assertEquals("2026年12月19日 星期六", beforeMidnight.label(yesterday))
    }
}
