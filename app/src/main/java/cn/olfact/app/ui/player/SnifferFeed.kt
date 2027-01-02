package cn.olfact.app.ui.player

import cn.olfact.core.api.MediaItem
import cn.olfact.core.api.MediaType

/**
 * In-memory results keyed by the originating tab and page, never by media URL alone.
 *
 * 全资源嗅探（对齐 cat-catch）：任何资源都可能进来——媒体、图片、文档、脚本、样式、XHR 接口等；
 * 同一条 URL 多次命中（网络请求、页面钩子、响应探测）时合并信息：已有字段保留，新到的更具体字段
 * （MIME / 大小 / 类型 / 标题）覆盖，extras 取并集。条目上限按「最近使用」淘汰，内存有界。
 *
 * 「最近嗅探」（A6）：另外保留最近 [RECENT_LIMIT] 条与具体标签页无关的结果，供切页/重启后
 * 回看。这里刻意只保留界面需要的字段（不含 Cookie / Authorization 等请求头），
 * 真正落盘由 app 层 `SnifferRecentStore` 通过 [onChange] 接管——本对象保持纯 Kotlin，
 * 便于离线 JVM 测试与复用。
 */
object SnifferFeed {
    private const val MAX_ITEMS = 500

    /** 最近嗅探的条数上限（有界持久化，避免浏览痕迹无限增长）。 */
    const val RECENT_LIMIT = 30

    private data class Key(val tabId: Long, val pageUrl: String, val url: String)

    /**
     * 插入序（accessOrder = false）而不是访问序：`find()`（播放页/probe 读）与
     * `applyMetadata()`（探测补齐时长/大小）都会碰条目，访问序会让「最新在前」变成
     * 「最近被访问在前」，列表顺序和选集编号随机跳动（审计 2026-12-22 P2）。
     * 「最近命中」由 [add] 自己 remove + put 到末尾维护，淘汰仍然取最久没更新的那条。
     */
    private val byKey = LinkedHashMap<Key, MediaItem>(64, 0.75f, false)

    /** 最近嗅探：按时间升序保存，末尾最新。 */
    private val recent = ArrayList<RecentItem>()

    /**
     * 最近条目在**本进程内**的请求头（Cookie/Authorization/Referer）。
     *
     * [RecentItem] 刻意不持久化请求头（凭据不落盘）；但「最近嗅探」里直接点播放时，
     * 会员 m3u8 仍需要这些头。这里只保留进程内存中的旁路表，按 URL 取用，
     * 进程结束即丢失，不进入 [RecentItem]、不写 JSON、不导出备份。
     */
    private val liveHeaders = object : LinkedHashMap<String, Map<String, String>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<String, String>>?): Boolean =
            size > 64
    }

    /** 落盘回调；`SnifferRecentStore` 安装后接管，未安装时保持纯内存。 */
    var onChange: ((List<RecentItem>) -> Unit)? = null

    /**
     * 一条「最近嗅探」。字段是 [MediaItem] 的子集：
     * 不包含 `headers`，这是持久化原则（凭据不落盘，重放/下载时按 URL 现取）。
     * [extras] 只保存无凭据的分类信息（category/ext/detectedBy/mime/mse/frame 等）。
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
        val foundAt: Long,
        val extras: Map<String, String> = emptyMap()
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
            headers = emptyMap(),
            extras = extras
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
                foundAt = foundAt,
                extras = safeExtras(item.extras)
            )
        }
    }

    /** 合并同一条资源的两次上报：后到的非空字段覆盖，请求头只在原来没有时补。 */
    internal fun merge(old: MediaItem, new: MediaItem): MediaItem {
        val extras = LinkedHashMap(old.extras)
        extras.putAll(new.extras)
        // 响应头探测给出 Content-Disposition 文件名时优先用它：请求侧已经用 URL 末段填过 title，
        // 不覆盖的话探测补全的文件名永远显示不出来。见 ResponseProbe 写入的 probeTitle。
        val probedTitle = new.extras["probeTitle"]?.takeIf { it.isNotBlank() }
        val title = when {
            probedTitle != null -> new.title?.takeIf { it.isNotBlank() } ?: probedTitle
            else -> old.title?.takeIf { it.isNotBlank() } ?: new.title
        }
        return old.copy(
            type = if (new.type != MediaType.OTHER) new.type else old.type,
            title = title,
            pageUrl = old.pageUrl?.takeIf { it.isNotBlank() } ?: new.pageUrl,
            pageTitle = old.pageTitle?.takeIf { it.isNotBlank() } ?: new.pageTitle,
            mimeType = new.mimeType?.takeIf { it.isNotBlank() } ?: old.mimeType,
            contentLength = new.contentLength ?: old.contentLength,
            durationMs = new.durationMs ?: old.durationMs,
            // 后到的请求头（如刷新后的新 Cookie/Authorization）优先；页面钩子上报不带请求头时保留旧值。
            headers = if (new.headers.isNotEmpty()) new.headers else old.headers,
            isEncrypted = old.isEncrypted || new.isEncrypted,
            extras = extras
        )
    }

    /** 不落盘的 extras 键（潜在敏感信息）。 */
    private val UNSAFE_EXTRAS = setOf("cookie", "authorization", "token", "referer", "origin")

    private fun safeExtras(extras: Map<String, String>): Map<String, String> {
        if (extras.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for ((k, v) in extras) {
            if (k.lowercase() in UNSAFE_EXTRAS) continue
            if (k.length > 24 || v.length > 200) continue
            out[k] = v
        }
        return out
    }

    @Synchronized
    fun add(tabId: Long, item: MediaItem, persist: Boolean = true) {
        val page = item.pageUrl?.takeIf { it.isNotBlank() } ?: return
        if (item.url.isBlank()) return
        val key = Key(tabId, page, item.url)
        val merged = byKey[key]?.let { merge(it, item) } ?: item
        byKey.remove(key)
        byKey[key] = merged
        if (merged.headers.isNotEmpty()) {
            synchronized(liveHeaders) { liveHeaders[merged.url] = LinkedHashMap(merged.headers) }
        }
        while (byKey.size > MAX_ITEMS) {
            val eldest = byKey.keys.firstOrNull() ?: break
            byKey.remove(eldest)
        }
        // 无痕标签的结果只留在当前渲染器内存里，不进入「最近嗅探」，避免把浏览痕迹带出会话。
        if (persist) recordRecent(merged)
    }

    /** 本进程内最近一次看到的请求头；没有就返回空 Map（不会落盘）。 */
    @Synchronized
    fun headersFor(url: String): Map<String, String> =
        liveHeaders[url]?.let { LinkedHashMap(it) } ?: emptyMap()

    /** 页面钩子自带发现时的文档地址；只接受限长文本，空值才回退当前标签地址。 */
    internal fun resolveReportedPageUrl(reportedPageUrl: String?, currentPageUrl: String?): String? =
        reportedPageUrl?.trim()?.take(4096)?.takeIf { it.isNotBlank() }
            ?: currentPageUrl?.takeIf { it.isNotBlank() }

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

    /** 从当前页列表移除一条（只影响内存，不动最近记录）。 */
    @Synchronized
    fun remove(tabId: Long, pageUrl: String, url: String): Boolean = byKey.remove(Key(tabId, pageUrl, url)) != null

    /** 从「最近嗅探」移除（[pageUrl] 为空时按 URL 删除全部匹配）。 */
    @Synchronized
    fun removeRecent(url: String, pageUrl: String? = null): Boolean {
        val before = recent.size
        recent.removeAll { it.url == url && (pageUrl == null || it.pageUrl == pageUrl) }
        if (recent.size == before) return false
        onChange?.invoke(recent.toList())
        return true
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

/** 本层只补 HLS 时长；普通媒体 MIME/大小由 web 的 ResponseProbe 统一补齐。 */
internal fun needsSnifferHlsProbe(item: MediaItem): Boolean {
    val duration = item.durationMs
    return item.type == MediaType.HLS && (duration == null || duration <= 0L) &&
        (item.url.startsWith("http://", true) || item.url.startsWith("https://", true))
}

/**
 * MediaInfoProbe 的纯 Kotlin 并发门闩：进行中/完成 TTL 去重，代次失效后旧任务不得完成或写回。
 * 执行器有界与 Android Handler 留在 MediaInfoProbe，本类可直接进 app 纯 JVM 套件。
 */
internal class MediaProbeGate(
    private val ttlMs: Long = 5L * 60L * 1000L,
    private val capacity: Int = 256,
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    init {
        require(ttlMs > 0L)
        require(capacity > 0)
    }

    data class Claim internal constructor(val key: String, val generation: Long)

    private val inFlight = HashSet<String>()
    private val completed = object : LinkedHashMap<String, Long>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean = size > capacity
    }
    private var generation = 0L

    @Synchronized
    fun start(key: String): Claim? {
        if (key.isBlank() || key in inFlight) return null
        val completedAt = completed[key]
        val elapsed = if (completedAt == null) null else now() - completedAt
        if (elapsed != null && elapsed >= 0L && elapsed < ttlMs) return null
        completed.remove(key)
        inFlight += key
        return Claim(key, generation)
    }

    @Synchronized
    fun isCurrent(claim: Claim): Boolean = claim.generation == generation && claim.key in inFlight

    @Synchronized
    fun isCurrentGeneration(value: Long): Boolean = value == generation

    @Synchronized
    fun finish(claim: Claim): Boolean {
        if (!isCurrent(claim)) return false
        inFlight.remove(claim.key)
        completed[claim.key] = now()
        return true
    }

    @Synchronized
    fun cancel(claim: Claim) {
        if (isCurrent(claim)) inFlight.remove(claim.key)
    }

    @Synchronized
    fun invalidate() {
        generation++
        inFlight.clear()
        completed.clear()
    }
}
