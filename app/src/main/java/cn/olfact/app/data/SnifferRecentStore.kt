package cn.olfact.app.data

import android.content.Context
import cn.olfact.app.ui.player.SnifferFeed
import cn.olfact.core.api.MediaType
import org.json.JSONArray
import org.json.JSONObject

/**
 * 「最近嗅探」的有界持久化（A6）。
 *
 * 只落 [SnifferFeed.RecentItem] 的白名单字段：URL、类型、标题、页面地址、MIME、大小、
 * 时长、是否加密、发现时间。**不落 Cookie/Authorization/Referer 等请求头**——与 🔴-1
 * 的持久化原则一致，重放/下载时按 URL 从 CookieManager 现取。
 *
 * 存储量：最多 [SnifferFeed.RECENT_LIMIT] 条，SharedPreferences 里一个 JSON 数组；
 * 写入走 [JsonPersist] 的 debounce 后台线程，不阻塞嗅探回调所在线程。
 */
object SnifferRecentStore {

    private const val KEY = "sniffer_recent"

    @Volatile
    private var installed = false

    /** 启动时调用一次：读回落盘结果，并把后续变化交给后台 debounce 落盘。 */
    fun install(context: Context) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        SnifferFeed.onChange = { entries -> persist(app, entries) }
        SnifferFeed.restore(load(app))
        // P0-3 嗅探提示：借这里拿到 Application 后注册一次前台 Activity 回调，
        // 不再需要改 OlfactApp / MainActivity（那是 E/B 组的文件）。
        cn.olfact.app.ui.player.SnifferTip.install(app)
    }

    /**
     * 退出清数据：取消尚未写入的快照、清内存，并同步删 key（commit 回执）。
     * 与历史/播放断点一样要求进程随后被杀也不会读到旧数据。
     */
    fun clearPersisted(context: Context) {
        val app = context.applicationContext
        JsonPersist.cancelPending(KEY)
        SnifferFeed.clearRecent(notify = false)
        runCatching { JsonStore.removeConfirmed(app, KEY) }
            .onFailure { AppLog.w("sniff", "退出清数据：最近嗅探清理失败：${it.message}") }
    }

    private fun persist(context: Context, entries: List<SnifferFeed.RecentItem>) {
        JsonPersist.schedule(context, KEY, delayMs = 800L) { encode(entries) }
    }

    private fun encode(entries: List<SnifferFeed.RecentItem>): JSONArray = JSONArray().apply {
        entries.takeLast(SnifferFeed.RECENT_LIMIT).forEach { entry ->
            put(
                JSONObject().apply {
                    put("url", entry.url)
                    put("type", entry.type.name)
                    // 只写非空字段，避免 org.json 对 null 的处理因平台版本而异。
                    entry.title?.let { put("title", it) }
                    entry.pageUrl?.let { put("page", it) }
                    entry.mimeType?.let { put("mime", it) }
                    entry.contentLength?.let { put("length", it) }
                    entry.durationMs?.let { put("duration", it) }
                    put("encrypted", entry.isEncrypted)
                    put("at", entry.foundAt)
                    if (entry.extras.isNotEmpty()) {
                        val extras = JSONObject()
                        entry.extras.forEach { (k, v) -> extras.put(k, v) }
                        put("extras", extras)
                    }
                }
            )
        }
    }

    /** 只接受短小的分类元数据（category/ext/detectedBy/mime/frame 等），其它字段丢弃。 */
    private fun readExtras(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val out = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k.length > 24) continue
            val v = obj.optString(k)
            if (v.length > 200) continue
            if (k.lowercase() in setOf("cookie", "authorization", "token", "referer", "origin")) continue
            out[k] = v
        }
        return out
    }

    private fun load(context: Context): List<SnifferFeed.RecentItem> = runCatching {
        val array = JsonStore.readArray(context, KEY)
        buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val url = item.optString("url").trim()
                if (url.isEmpty()) continue
                add(
                    SnifferFeed.RecentItem(
                        url = url,
                        type = MediaType.entries.firstOrNull { it.name == item.optString("type") }
                            ?: MediaType.OTHER,
                        title = item.optString("title").takeIf { it.isNotBlank() },
                        pageUrl = item.optString("page").takeIf { it.isNotBlank() },
                        mimeType = item.optString("mime").takeIf { it.isNotBlank() },
                        contentLength = item.optLong("length", -1L).takeIf { it >= 0L },
                        durationMs = item.optLong("duration", -1L).takeIf { it >= 0L },
                        isEncrypted = item.optBoolean("encrypted", false),
                        foundAt = item.optLong("at", 0L),
                        extras = readExtras(item.optJSONObject("extras"))
                    )
                )
            }
        }.takeLast(SnifferFeed.RECENT_LIMIT)
    }.getOrElse { emptyList() }
}
