package cn.olfact.app.link

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 地址栏在线联想词。
 *
 * 原版地址栏输入后会按「搜索建议来源」拉取联想词；此前 olfact 只显示本地历史/链接，
 * 设置页却写着「在线建议来源」（审计 B-P1-6）。这里补上百度/必应/Google 三个来源，
 * 失败/超时一律静默回退本地候选，不阻塞地址栏。
 *
 * 纯解析函数单独暴露，便于 JVM 单测；网络只允许 http(s)，不跟随到 file/content。
 */
object SearchSuggestions {

    /** 与设置页 `ui.suggest_source` 的取值一致；off 不请求。 */
    fun sourceName(source: String): String? = when (source) {
        "bing" -> "必应"
        "google" -> "Google"
        "off" -> null
        else -> "百度"
    }

    /**
     * 同步拉取（调用方放在后台线程）。返回去重、去空、最多 [limit] 条。
     * 任何异常都返回空列表。
     */
    fun fetch(source: String, query: String, limit: Int = 6): List<String> {
        val q = query.trim()
        if (q.isEmpty() || source == "off") return emptyList()
        return runCatching {
            val url = when (source) {
                "bing" -> "https://api.bing.com/osjson.aspx?query=${enc(q)}"
                "google" -> "https://suggestqueries.google.com/complete/search?client=firefox&q=${enc(q)}"
                else -> "https://suggestion.baidu.com/su?wd=${enc(q)}&cb=cb"
            }
            val body = get(url, if (source == "baidu" || source == "off") "GBK" else "UTF-8")
            when (source) {
                "bing" -> parseJsonArraySecond(body)
                "google" -> parseJsonArraySecond(body)
                else -> parseBaidu(body)
            }
        }.getOrDefault(emptyList())
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.length <= 80 }
            .distinct()
            .take(limit)
            .toList()
    }

    /** 百度 `cb({q:"...",s:["a","b"]})` 或裸 JSON。 */
    internal fun parseBaidu(body: String): List<String> {
        val start = body.indexOf('{')
        val end = body.lastIndexOf('}')
        if (start < 0 || end <= start) return emptyList()
        return runCatching {
            val obj = org.json.JSONObject(body.substring(start, end + 1))
            val arr = obj.optJSONArray("s") ?: return emptyList()
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
        }.getOrDefault(emptyList())
    }

    /** Bing/Google 的 `["query",["a","b"]]` 或 `["query",["a"],["b"]]`。 */
    internal fun parseJsonArraySecond(body: String): List<String> {
        val start = body.indexOf('[')
        val end = body.lastIndexOf(']')
        if (start < 0 || end <= start) return emptyList()
        return runCatching {
            val root = JSONArray(body.substring(start, end + 1))
            val second = root.optJSONArray(1) ?: return emptyList()
            (0 until second.length()).mapNotNull { second.optString(it).takeIf { s -> s.isNotBlank() } }
        }.getOrDefault(emptyList())
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun get(url: String, charset: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 1_500
            readTimeout = 1_500
            requestMethod = "GET"
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
            setRequestProperty("Accept", "application/json,text/javascript,*/*")
        }
        return try {
            if (conn.responseCode !in 200..299) return ""
            conn.inputStream.use { it.readBytes().toString(charsetOf(charset)) }
        } finally {
            conn.disconnect()
        }
    }

    private fun charsetOf(name: String) = runCatching { java.nio.charset.Charset.forName(name) }
        .getOrDefault(Charsets.UTF_8)
}
