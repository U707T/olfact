package cn.olfact.app.ui.player

import cn.olfact.core.api.MediaItem
import cn.olfact.core.api.MediaType

/**
 * In-memory results keyed by the originating tab and page, never by media URL alone.
 *
 * 「最近嗅探」（A6）：另外保留最近 [RECENT_LIMIT] 条与具体标签页无关的结果，供切页/重启后
 * 回看。这里刻意只保留界面需要的字段（不含 Cookie / Authorization 等请求头），
 * 真正落盘由 app 层 `SnifferRecentStore` 通过 [onChange] 接管——本对象保持纯 Kotlin，
 * 便于离线 JVM 测试与复用。
 */
object SnifferFeed {
    private const val MAX_ITEMS = 200

    /** 最近嗅探的条数上限（有界持久化，避免浏览痕迹无限增长）。 */
    const val RECENT_LIMIT = 30

    private data class Key(val tabId: Long, val pageUrl: String, val url: String)
    private val byKey = LinkedHashMap<Key, MediaItem>()

    /** 最近嗅探：按时间升序保存，末尾最新。 */
    private val recent = ArrayList<RecentItem>()

    /** 落盘回调；`SnifferRecentStore` 安装后接管，未安装时保持纯内存。 */
    var onChange: ((List<RecentItem>) -> Unit)? = null

    /**
     * 一条「最近嗅探」。字段是 [MediaItem] 的白名单子集：
     * 不包含 `headers`，这是 🔴-1 的持久化原则（凭据不落盘，重放/下载时按 URL 现取）。
     */
    data class RecentItem(
        val url: String,
        val type: MediaType,
        val title: String?,
        val pageUrl: String?,
        val mimeType: String?,
        val contentLength: Long?,
        val durationMs: Long?,
        val isEncrypted: Boolean,
        val foundAt: Long
    ) {
        fun toMediaItem(): MediaItem = MediaItem(
            url = url,
            type = type,
            title = title,
            pageUrl = pageUrl,
            mimeType = mimeType,
            contentLength = contentLength,
            durationMs = durationMs,
            isEncrypted = isEncrypted,
            headers = emptyMap()
        )

        companion object {
            fun of(item: MediaItem, foundAt: Long): RecentItem = RecentItem(
                url = item.url,
                type = item.type,
                title = item.title,
                pageUrl = item.pageUrl,
                mimeType = item.mimeType,
                contentLength = item.contentLength,
                durationMs = item.durationMs,
                isEncrypted = item.isEncrypted,
                foundAt = foundAt
            )
        }
    }

    @Synchronized
    fun add(tabId: Long, item: MediaItem, persist: Boolean = true) {
        val page = item.pageUrl?.takeIf { it.isNotBlank() } ?: return
        val key = Key(tabId, page, item.url)
        byKey.remove(key)
        byKey[key] = item
        if (byKey.size > MAX_ITEMS) byKey.remove(byKey.keys.first())
        // 无痕标签的结果只留在当前渲染器内存里，不进入「最近嗅探」，避免把浏览痕迹带出会话。
        if (persist) recordRecent(item)
    }

    @Synchronized
    fun forPage(tabId: Long, pageUrl: String): List<MediaItem> = byKey.entries
        .filter { (key, _) -> key.tabId == tabId && key.pageUrl == pageUrl }
        .map { it.value }
        .asReversed()

    @Synchronized
    fun find(tabId: Long, pageUrl: String, url: String): MediaItem? = byKey[Key(tabId, pageUrl, url)]

    @Synchronized
    fun clearTab(tabId: Long) {
        byKey.keys.removeAll { it.tabId == tabId }
    }

    /** 最近嗅探，最新的在前。 */
    @Synchronized
    fun recentEntries(limit: Int = RECENT_LIMIT): List<RecentItem> =
        recent.takeLast(limit.coerceAtLeast(0)).asReversed()

    /** 启动时恢复落盘结果（由 `SnifferRecentStore` 读盘后调用）。 */
    @Synchronized
    fun restore(entries: List<RecentItem>) {
        recent.clear()
        recent.addAll(entries.takeLast(RECENT_LIMIT))
    }

    /**
     * 补齐某条媒体的时长/大小（由 `MediaInfoProbe` 异步探测后回调）。
     *
     * 探测是按 URL 发起的，结果可能晚于「切走页面/关闭面板」，所以这里只更新
     * 仍然存在的那条，不新建记录；同一个 URL 可能在多个页面出现，全部一起补。
     */
    @Synchronized
    fun applyMetadata(url: String, pageUrl: String?, durationMs: Long?, contentLength: Long?) {
        if (durationMs == null && contentLength == null) return
        var changed = false
        for (entry in byKey.entries.toList()) {
            val item = entry.value
            if (item.url != url) continue
            if (pageUrl != null && entry.key.pageUrl != pageUrl) continue
            byKey[entry.key] = item.copy(
                durationMs = durationMs ?: item.durationMs,
                contentLength = contentLength ?: item.contentLength
            )
            changed = true
        }
        var recentChanged = false
        for (index in recent.indices) {
            val entry = recent[index]
            if (entry.url != url) continue
            if (pageUrl != null && entry.pageUrl != pageUrl) continue
            val updated = entry.copy(
                durationMs = durationMs ?: entry.durationMs,
                contentLength = contentLength ?: entry.contentLength
            )
            if (updated != entry) {
                recent[index] = updated
                recentChanged = true
            }
        }
        if (changed || recentChanged) onChange?.invoke(recent.toList())
    }

    /** 清除最近嗅探；[notify] 为 false 时只清内存（落盘由调用方直接删）。 */
    @Synchronized
    fun clearRecent(notify: Boolean = true) {
        recent.clear()
        if (notify) onChange?.invoke(emptyList())
    }

    private fun recordRecent(item: MediaItem) {
        val page = item.pageUrl?.takeIf { it.isNotBlank() } ?: return
        recent.removeAll { it.url == item.url && it.pageUrl == page }
        recent += RecentItem.of(item, System.currentTimeMillis())
        while (recent.size > RECENT_LIMIT) recent.removeAt(0)
        onChange?.invoke(recent.toList())
    }
}
