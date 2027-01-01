package cn.olfact.app.data

import android.content.Context
import cn.olfact.app.ui.history.HistoryDayLabels
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * 历史热路径微基准 + 实际写入口径回归（可保留、可重复执行）。
 *
 * 为什么单独放一份：`HistoryStore` 的两处优化（可记录 URL 的前缀判定、日期键的整数运算）
 * 的「改造前」实现是旧代码；这里把旧实现原样保留为 reference，与当前生产函数在同一批数据上
 * 计时，改造前后数字可复现（不设时间断言，避免慢机器误报；等价性由 `HistoryUrlRuleTest` /
 * `HistoryListModelTest` 断言）。
 *
 * 运行：`app/tools/test-app-data.ps1`（纯 JVM，内存 SharedPreferences 替身；不是 Android 真机数字）。
 * 注意：`JSONObject` 这里是测试依赖里的 JSON-java；Android 运行时是平台自带 org.json，
 * 绝对耗时不可直接换算，但「同一次运行内旧/新对照」的相对差距与算法开销可比。
 */
class HistoryHotPathPerfTest {

    private lateinit var context: Context

    @Before
    fun setup() {
        context = Context()
        AppSettings.reset()
        HistoryStore.clear(context)
    }

    @After
    fun cleanup() {
        HistoryStore.clear(context)
        AppSettings.reset()
    }

    // ------------------------------------------------------------------ 等价性（实际写入）

    @Test
    fun recordUsesSameRecordableRuleAndKeepsNewestFirst() {
        listOf(
            "https://example.com/a",
            "javascript:alert(1)",
            "file:///sdcard/x.html",
            "HTTPS://Example.com/B",
            "   ",
            "ftp://example.com/x",
            "http://example.com/no space",
            " http://example.com/leading-space",
            "mailto:a@b.c",
            "http://example.com/中文"
        ).forEach { HistoryStore.record(context, "t", it) }
        // 只有 http/https/file 被记录，按访问顺序倒序；含空格/中文的 http(s) URL 也能被记录
        // （旧实现：URI 解析失败后退回冒号前缀，仍是 http）；带前导空格的地址前缀是 " http"，不记录。
        assertEquals(
            listOf(
                "http://example.com/中文",
                "http://example.com/no space",
                "HTTPS://Example.com/B",
                "file:///sdcard/x.html",
                "https://example.com/a"
            ),
            HistoryStore.items.map { it.url }
        )
    }

    // ------------------------------------------------------------------ 微基准

    private fun legacyRecordable(url: String): Boolean {
        if (url.isBlank() || url.length > 16_384) return false
        val scheme = runCatching { java.net.URI(url).scheme }.getOrNull()
            ?: url.substringBefore(':', "").takeIf { it.isNotBlank() }
        return scheme?.lowercase(Locale.ROOT) in setOf("http", "https", "file")
    }

    private fun legacyDayKey(timeZone: TimeZone, at: Long): Long {
        val calendar = Calendar.getInstance(timeZone, Locale.CHINA)
        calendar.timeInMillis = at
        return calendar.get(Calendar.YEAR) * 10000L +
            (calendar.get(Calendar.MONTH) + 1) * 100L +
            calendar.get(Calendar.DAY_OF_MONTH)
    }

    /** 旧 `HistoryStore.init` 的等价模拟：JSON 解析 + 旧 URI 规则 + 倒序排序。 */
    private fun legacyInit(json: String): Int {
        val arr = JSONArray(json)
        val data = ArrayList<HistoryEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val o: JSONObject = arr.optJSONObject(i) ?: continue
            val url = o.optString("url")
            if (legacyRecordable(url)) {
                data.add(HistoryEntry(o.optString("title"), url, o.optLong("at")))
            }
        }
        data.sortByDescending { it.visitedAt }
        return data.size
    }

    private fun parseHistory(json: String): Int {
        val arr = JSONArray(json)
        var count = 0
        for (i in 0 until arr.length()) {
            val o: JSONObject = arr.optJSONObject(i) ?: continue
            o.optString("title")
            o.optString("url")
            o.optLong("at")
            count++
        }
        return count
    }

    private fun millisPerRun(runs: Int, block: () -> Unit): Double {
        val started = System.nanoTime()
        repeat(runs) { block() }
        return (System.nanoTime() - started) / runs / 1_000_000.0
    }

    private fun seedHistoryPrefs(json: String) {
        // 先清内存并等排队的旧快照落完，再把测试数据写进内存 prefs，保证 init 读到的是这份种子。
        HistoryStore.clear(context)
        JsonPersist.persistNow(context, "bench-barrier") { JSONArray() }
        JsonStore.writeArray(context, "history", JSONArray(json))
    }

    @Test
    fun microBenchmarkHistoryHotPaths() {
        val urls = (0 until 1000).map { i ->
            "https://www.example${i % 50}.com/path/to/article-$i?utm_source=test&q=olfact%20browser&id=${100_000 + i}#section-${i % 7}"
        }
        repeat(3) {
            urls.forEach {
                legacyRecordable(it)
                isRecordableHistoryUrl(it)
            }
        }
        val legacyRule = millisPerRun(20) { urls.forEach { legacyRecordable(it) } }
        val fastRule = millisPerRun(20) { urls.forEach { isRecordableHistoryUrl(it) } }

        val zone = TimeZone.getDefault()
        val now = 1_800_000_000_000L
        val labels = HistoryDayLabels(now = now, timeZone = zone)
        val times = (0 until 1000).map { now - it * 300_000L }
        repeat(3) { times.forEach { legacyDayKey(zone, it); labels.dayKey(it) } }
        val legacyDays = millisPerRun(40) { times.forEach { legacyDayKey(zone, it) } }
        val fastDays = millisPerRun(40) { times.forEach { labels.dayKey(it) } }

        // 1000 条历史（与真实存储同构：title/url/at）。
        val array = JSONArray()
        for (i in 0 until 1000) {
            array.put(
                JSONObject()
                    .put("title", "Article title number $i - example site")
                    .put("url", "https://www.example${i % 50}.com/path/to/article-$i?utm_source=test&id=${100_000 + i}")
                    .put("at", now - i * 60_000L)
            )
        }
        val json = array.toString()
        val jsonBytes = json.toByteArray(Charsets.UTF_8).size
        repeat(3) { parseHistory(json) }
        val jsonParse = millisPerRun(10) { parseHistory(json) }

        // 旧 init 模拟 vs 新 init（真实 HistoryStore.init：读内存 prefs → JSON → 新规则 → 排序）。
        repeat(2) { legacyInit(json) }
        val legacyInitMs = millisPerRun(8) { legacyInit(json) }
        seedHistoryPrefs(json)
        HistoryStore.init(context)
        assertEquals(1000, HistoryStore.items.size)
        var timings = 0.0
        var runs = 0
        repeat(8) {
            seedHistoryPrefs(json)
            val started = System.nanoTime()
            HistoryStore.init(context)
            timings += (System.nanoTime() - started) / 1_000_000.0
            runs++
        }
        assertEquals(1000, HistoryStore.items.size)
        val newInitMs = timings / runs

        println("===== history hot-path microbenchmark (JDK ${System.getProperty("java.version")}, JSON-java) =====")
        println("[1] recordable URL check x1000   : legacy URI=%.3f ms, prefix=%.3f ms (%.1fx)".format(legacyRule, fastRule, legacyRule / fastRule))
        println("[2] dayKey x1000                 : legacy Calendar=%.3f ms, epoch-day=%.3f ms (%.1fx)".format(legacyDays, fastDays, legacyDays / fastDays))
        println("[3] history JSON parse+scan x1000: %.3f ms (%d bytes, unchanged)".format(jsonParse, jsonBytes))
        println("[4] HistoryStore.init (1000 rows) : legacy simulated=%.3f ms, current=%.3f ms (%.1fx)".format(legacyInitMs, newInitMs, legacyInitMs / newInitMs))
        println("======================================================================================")
    }
}
