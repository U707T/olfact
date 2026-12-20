package cn.olfact.app.ui.history

import cn.olfact.app.data.HistoryEntry
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 历史页的纯数据逻辑：搜索过滤与「删除时间范围」的目标集合。
 *
 * 单独拆出来便于纯 JVM 回归；同时避免把「当前搜索词」误当成删除范围——
 * 页头「删除 → 过去一小时/24 小时/一周/所有时间」针对的是全部历史，
 * 不是搜索过滤后的可见子集。
 */
internal object HistoryListModel {

    /** 搜索过滤：标题或网址包含关键字（忽略大小写）；空白查询返回全部。 */
    fun filter(entries: List<HistoryEntry>, query: String): List<HistoryEntry> {
        if (query.isBlank()) return entries
        return entries.filter {
            it.title.contains(query, ignoreCase = true) || it.url.contains(query, ignoreCase = true)
        }
    }

    /**
     * 按时间范围删除的目标：`hours < 0` 表示「所有时间」，否则删除 `visitedAt > now - hours` 的记录。
     * 原版 `deleteByTime(hours)` 遍历的是全部历史 `rules`，与搜索框内容无关。
     */
    fun deleteTargets(all: List<HistoryEntry>, hours: Int, now: Long): List<HistoryEntry> {
        if (hours < 0) return all
        val threshold = now - hours * 3600_000L
        return all.filter { it.visitedAt > threshold }
    }
}

/**
 * 历史日期分组：按自然日聚合，同一自然日只格式化一次并缓存标签。
 *
 * 原版 `lambda$loadData$19` 用 `SimpleDateFormat("yyyy年M月d日 EEEE", Locale.CHINA)` 格式化，
 * 与「今天」的格式化结果相同时写「今天」；没有「昨天」档。
 *
 * 旧实现每次 `render()` 都为每一条记录 `format(Date(visitedAt))`（逐字输入搜索也会整表重算），
 * 1000 条历史下是明显的主线程热点。这里按「年-月-日」数值键缓存标签，最近使用淘汰。
 */
internal class HistoryDayLabels(
    now: Long = System.currentTimeMillis(),
    locale: Locale = Locale.CHINA,
    timeZone: TimeZone = TimeZone.getDefault()
) {
    private val format = SimpleDateFormat("yyyy年M月d日 EEEE", locale).apply {
        this.timeZone = timeZone
    }
    private val calendar = Calendar.getInstance(timeZone, locale)
    private var todayKey = dayKey(now)
    private val cache = object : LinkedHashMap<Long, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, String>?): Boolean =
            size > CACHE_LIMIT
    }

    /** 自然日键（yyyyMMdd）：只做整数运算，避免为每条记录创建 `Date`。 */
    fun dayKey(at: Long): Long {
        calendar.timeInMillis = at
        return calendar.get(Calendar.YEAR) * 10000L +
            (calendar.get(Calendar.MONTH) + 1) * 100L +
            calendar.get(Calendar.DAY_OF_MONTH)
    }

    /** 分组头文案：今天 → 「今天」，其余 → `yyyy年M月d日 EEEE`。 */
    fun label(at: Long): String {
        val key = dayKey(at)
        if (key == todayKey) return "今天"
        return cache.getOrPut(key) { format.format(Date(at)) }
    }

    /** 跨过午夜后重新判定「今天」；只有日期真的变了才清掉旧标签缓存。 */
    fun syncToday(now: Long = System.currentTimeMillis()) {
        val key = dayKey(now)
        if (key != todayKey) {
            todayKey = key
            cache.clear()
        }
    }

    /** 按输入顺序（已按访问时间倒序）聚合为「分组头 → 记录」，保持首次出现的日期顺序。 */
    fun group(entries: List<HistoryEntry>): LinkedHashMap<String, MutableList<HistoryEntry>> {
        val groups = LinkedHashMap<String, MutableList<HistoryEntry>>()
        entries.forEach { entry ->
            groups.getOrPut(label(entry.visitedAt)) { ArrayList() }.add(entry)
        }
        return groups
    }

    companion object {
        const val CACHE_LIMIT = 64
    }
}
