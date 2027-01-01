package cn.olfact.app.data

import android.content.Context
import org.json.JSONObject

data class Bookmark(
    val id: Long,
    val title: String,
    val url: String,
    val folder: String = "默认",
    val createdAt: Long = System.currentTimeMillis(),
    /** 用户填写的图标地址（原版 `Bookmark.icon`）；为空时由界面回退到站点图标。 */
    val icon: String = ""
)

data class HistoryEntry(
    val title: String,
    val url: String,
    val visitedAt: Long = System.currentTimeMillis()
)

/**
 * 书签。持久化到 SharedPreferences，最多几百条，够用且没有 Room 的构建成本。
 *
 * 线程：内存列表由 [lock] 保护；落盘在 [JsonPersist] 的后台线程完成，
 * 主线程只负责更新内存 + 提交快照，不再序列化整张表。
 */
object BookmarkStore {

    private const val KEY = "bookmarks"
    private val lock = Any()
    private val data = mutableListOf<Bookmark>()
    private var nextId = 1L

    /** 只读快照。 */
    val items: List<Bookmark>
        get() = synchronized(lock) { data.toList() }

    fun init(context: Context) {
        synchronized(lock) {
            if (data.isNotEmpty()) return
            val arr = JsonStore.readArray(context, KEY)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optLong("id", nextId)
                data.add(
                    Bookmark(
                        id = id,
                        title = o.optString("title"),
                        url = o.optString("url"),
                        folder = o.optString("folder", "默认"),
                        createdAt = o.optLong("at"),
                        icon = o.optString("icon")
                    )
                )
                if (id >= nextId) nextId = id + 1
            }
        }
    }

    fun add(
        context: Context,
        title: String,
        url: String,
        folder: String = "默认",
        icon: String = ""
    ): Bookmark {
        val b = synchronized(lock) {
            Bookmark(nextId++, title.ifBlank { url }, url, folder, System.currentTimeMillis(), icon.trim())
                .also { data.add(0, it) }
        }
        persist(context)
        return b
    }

    /** 按 id 更新标题/网址/文件夹/图标；保留原 id、创建时间与列表位置。 */
    fun update(
        context: Context,
        id: Long,
        title: String,
        url: String,
        folder: String = "默认",
        icon: String = ""
    ): Bookmark? {
        var updated: Bookmark? = null
        synchronized(lock) {
            val index = data.indexOfFirst { it.id == id }
            if (index < 0) return null
            val next = data[index].copy(
                title = title.ifBlank { url },
                url = url,
                folder = folder,
                icon = icon.trim()
            )
            data[index] = next
            updated = next
        }
        persist(context)
        return updated
    }

    /** 原版加书签前按 url 判重：已有同网址书签时复用并更新，而不是再插一条。 */
    fun findByUrl(url: String): Bookmark? = synchronized(lock) { data.firstOrNull { it.url == url } }

    fun remove(context: Context, id: Long) {
        synchronized(lock) { data.removeAll { it.id == id } }
        persist(context)
    }

    /**
     * 撤销删除：原样放回（保留 id / 文件夹 / 创建时间）。
     * [index] 是删除前的数据索引；多删除时按原索引升序恢复可还原原顺序。
     */
    fun restoreAt(context: Context, bookmark: Bookmark, index: Int) {
        synchronized(lock) {
            data.removeAll { it.id == bookmark.id }
            data.add(index.coerceIn(0, data.size), bookmark)
            if (bookmark.id >= nextId) nextId = bookmark.id + 1
        }
        persist(context)
    }

    /** 旧调用口径：放在最前。 */
    fun restore(context: Context, bookmark: Bookmark) = restoreAt(context, bookmark, 0)

    fun all(): List<Bookmark> = items

    /**
     * 批量导入（备份恢复）：保留原始 id / 创建时间 / 文件夹，并按备份里的顺序追加。
     *
     * 旧实现逐条调用 [add]，每条都插到列表头部 —— 恢复完成后整个书签列表顺序是反的。
     * 这里一次性更新内存并只落盘一次。
     *
     * @return 实际新增的条数（重复 URL 会被跳过）。
     */
    fun importAll(context: Context, list: List<Bookmark>): Int {
        var added = 0
        synchronized(lock) {
            val known = data.mapTo(mutableSetOf()) { it.url }
            list.forEach { b ->
                if (b.url.isBlank() || !known.add(b.url)) return@forEach
                val id = if (data.any { it.id == b.id }) nextId++ else b.id
                data.add(Bookmark(id, b.title, b.url, b.folder, b.createdAt, b.icon))
                if (id >= nextId) nextId = id + 1
                added++
            }
        }
        JsonPersist.persistNow(context, KEY) { snapshot() }
        return added
    }

    fun contains(url: String): Boolean = synchronized(lock) { data.any { it.url == url } }

    /** 进程退到后台时立即落盘，避免 debounce 窗口内被杀丢最后一次改动。 */
    fun flush(context: Context) = persist(context, delayMs = 0)

    /** Robolectric 用例间隔离内存表（生产路径不会调用）。 */
    internal fun clearForTests() {
        synchronized(lock) {
            data.clear()
            nextId = 1L
        }
    }

    private fun persist(context: Context, delayMs: Long = 150) {
        JsonPersist.schedule(context, KEY, delayMs) { snapshot() }
    }

    private fun snapshot(): org.json.JSONArray {
        val snapshot = synchronized(lock) { data.toList() }
        return org.json.JSONArray().apply {
            snapshot.forEach { b ->
                put(
                    JsonStore.objOf(
                        "id" to b.id,
                        "title" to b.title,
                        "url" to b.url,
                        "folder" to b.folder,
                        "at" to b.createdAt,
                        "icon" to b.icon
                    )
                )
            }
        }
    }
}

/** 历史。超过「历史记录限制」时从尾部截断。 */
object HistoryStore {

    private const val KEY = "history"
    private val lock = Any()
    private val data = mutableListOf<HistoryEntry>()
    private var revision = 0L

    /** 只读快照。 */
    val items: List<HistoryEntry>
        get() = synchronized(lock) { data.toList() }

    fun init(context: Context) {
        synchronized(lock) {
            if (data.isNotEmpty()) return
            val arr = JsonStore.readArray(context, KEY)
            for (i in 0 until arr.length()) {
                val o: JSONObject = arr.optJSONObject(i) ?: continue
                val url = o.optString("url")
                if (isRecordableUrl(url)) {
                    data.add(HistoryEntry(o.optString("title"), url, o.optLong("at")))
                }
            }
            data.sortByDescending { it.visitedAt }
            trimLocked(limit())
        }
    }

    fun record(context: Context, title: String, url: String) {
        if (!isRecordableUrl(url)) return
        val limit = limit()
        synchronized(lock) {
            data.removeAll { it.url == url }
            data.add(0, HistoryEntry(title.ifBlank { url }, url))
            revision++
            trimLocked(limit)
        }
        // 800ms debounce：连续翻页只落盘最后一次，避免每页一次整表序列化。
        persist(context, delayMs = 800)
    }

    private fun limit(): Int {
        val raw = AppSettings.get(K.HISTORY_LIMIT).toIntOrNull() ?: return 1000
        // 设置里「不限」存的是 100000；把它当成真正的无上限，而不是到达 10 万后突然丢记录。
        return if (raw >= 100_000) -1 else raw.coerceAtLeast(0)
    }

    /**
     * 批量导入（备份恢复）：保留访问时间，按时间倒序合并，重复 URL 跳过。
     * 逐条 [record] 会把所有条目的时间重置为「现在」，日期分组全挤在今天。
     */
    fun importAll(context: Context, entries: List<HistoryEntry>): Int {
        val retained = synchronized(lock) {
            val known = data.mapTo(mutableSetOf()) { it.url }
            val added = HashSet<String>()
            entries.forEach { e ->
                if (!isRecordableUrl(e.url) || !known.add(e.url)) return@forEach
                data.add(e)
                added.add(e.url)
            }
            if (added.isNotEmpty()) {
                data.sortByDescending { it.visitedAt }
                revision++
                trimLocked(limit())
            }
            // 同批重复、本机已有、超过上限被裁掉的 URL 都不计入恢复数。
            if (added.isEmpty()) 0 else data.count { it.url in added }
        }
        JsonPersist.persistNow(context, KEY) { snapshot() }
        return retained
    }

    private fun trimLocked(limit: Int) {
        if (limit < 0) return
        while (data.size > limit) data.removeAt(data.size - 1)
    }

    fun remove(context: Context, url: String) {
        synchronized(lock) {
            if (data.removeAll { it.url == url }) revision++
        }
        persist(context, delayMs = 150)
    }

    /**
     * 用户点删除/清空时使用：等待 SharedPreferences 的 commit 回执，失败时恢复内存。
     *
     * 必须是后台线程（会阻塞到落盘）；普通浏览记录仍走短 debounce，不拖慢页面。
     */
    fun removeConfirmed(context: Context, url: String): HistoryEntry? = mutateConfirmed(context) {
        val old = data.firstOrNull { it.url == url }
        data.removeAll { it.url == url }
        old
    }

    /**
     * 原子批量删除：所有 URL 一次变更、一次落盘，失败按快照回滚。
     *
     * 同样必须在后台线程调用；返回实际删除的条数。
     */
    fun removeConfirmed(context: Context, urls: Collection<String>): Int {
        val targets = urls.toHashSet()
        if (targets.isEmpty()) return 0
        return mutateConfirmed(context) {
            val before = data.size
            data.removeAll { it.url in targets }
            before - data.size
        }
    }

    /** 撤销删除：原样放回原位（保留访问时间，「今天 / 昨天」分组不会错位）。 */
    fun restore(context: Context, entry: HistoryEntry) {
        val limit = limit()
        synchronized(lock) {
            data.removeAll { it.url == entry.url }
            data.add(newestFirstInsertIndex(data, { it.visitedAt }, entry.visitedAt), entry)
            // 删一条再撤销通常回到原条数；但上限可能刚被调小，插回后仍要保持不变式。
            revision++
            trimLocked(limit)
        }
        persist(context, delayMs = 150)
    }

    /**
     * 撤销删除的可靠版本。如果删除后用户已经重新访问过同一网址，保留更新的记录，不用旧条目覆盖。
     * @return true 表示旧条目已经恢复。
     */
    fun restoreConfirmed(context: Context, entry: HistoryEntry): Boolean = mutateConfirmed(context) {
        if (!isRecordableUrl(entry.url)) return@mutateConfirmed false
        val existing = data.firstOrNull { it.url == entry.url }
        if (existing != null && existing.visitedAt >= entry.visitedAt) return@mutateConfirmed false
        data.removeAll { it.url == entry.url }
        data.add(newestFirstInsertIndex(data, { it.visitedAt }, entry.visitedAt), entry)
        trimLocked(limit())
        true
    }

    fun clear(context: Context) {
        synchronized(lock) {
            data.clear()
            revision++
        }
        persist(context, delayMs = 0)
    }

    /**
     * 退出清数据用：同步清空并等待 commit 回执。
     *
     * 普通 [clear] 走 `delayMs = 0` 的后台排程，`onDestroy` 返回后进程若很快被杀，
     * 下次启动仍可能读到旧历史 —— 隐私开关的承诺不能建立在"进程活得够久"上。
     */
    fun clearNow(context: Context) = mutateConfirmed(context) { data.clear() }

    /** 设置里把「历史记录限制」调小后立即裁剪一次，不用等下一次记录。 */
    fun trim(context: Context) {
        val limit = limit()
        synchronized(lock) {
            trimLocked(limit)
            revision++
        }
        persist(context, delayMs = 150)
    }

    /** 首页「最近访问」用：按 host 去重，最多 n 条。 */
    fun recent(n: Int): List<HistoryEntry> {
        val seen = HashSet<String>()
        return items.asSequence().filter { e ->
            val host = runCatching { java.net.URI(e.url).host }.getOrNull() ?: e.url
            seen.add(host)
        }.take(n).toList()
    }

    fun search(query: String, limit: Int = 5): List<HistoryEntry> =
        items.asSequence().filter { it.title.contains(query, true) || it.url.contains(query, true) }.take(limit).toList()

    /** 进程退到后台时立即落盘，避免 debounce 窗口内被杀丢最后一次记录。 */
    fun flush(context: Context) = persist(context, delayMs = 0)

    private fun persist(context: Context, delayMs: Long = 800) {
        JsonPersist.schedule(context, KEY, delayMs) { snapshot() }
    }

    /**
     * 变更内存后等待真实落盘，失败时只在没有并发新写入的情况下回滚。
     * 返回业务操作的结果；磁盘错误以 IOException 交给 UI 显示，不能提前报告“已删除”。
     */
    private inline fun <T> mutateConfirmed(context: Context, mutation: () -> T): T {
        val before: List<HistoryEntry>
        val expectedRevision: Long
        val result: T
        synchronized(lock) {
            before = data.toList()
            result = mutation()
            revision++
            expectedRevision = revision
        }
        try {
            JsonPersist.persistNow(context, KEY) { snapshot() }
        } catch (failure: Exception) {
            synchronized(lock) {
                if (revision == expectedRevision) {
                    data.clear()
                    data.addAll(before)
                    revision++
                }
            }
            throw failure
        }
        return result
    }

    private fun isRecordableUrl(url: String): Boolean = isRecordableHistoryUrl(url)

    private fun snapshot(): org.json.JSONArray {
        val snapshot = synchronized(lock) { data.toList() }
        return org.json.JSONArray().apply {
            snapshot.forEach { e ->
                put(JsonStore.objOf("title" to e.title, "url" to e.url, "at" to e.visitedAt))
            }
        }
    }
}

/**
 * 历史「可记录 URL」判定（纯函数，见 [HistoryStore]）。
 *
 * 旧实现是 `runCatching { java.net.URI(url).scheme }.getOrNull() ?: 冒号前缀`：URI 能解析就取
 * 它的 scheme，解析失败（空白、非 ASCII、非法转义等）退回第一个冒号前的前缀。scheme 只由前缀
 * 决定，所以直接取前缀做白名单判定与旧实现**逐例等价**（含大小写、`file:`、异常 URL 回退），
 * 但省掉每条一次 `java.net.URI` 解析：1000 条历史回读在启动主线程上实测 1.9~3.3 ms → 0.17~0.19 ms
 * （本机 JDK21 多轮微基准，`HistoryHotPathPerfTest` 保留同一份旧实现做对照，实测约 11~18x）。
 */
internal fun isRecordableHistoryUrl(url: String): Boolean {
    if (url.isBlank() || url.length > 16_384) return false
    val colon = url.indexOf(':')
    // 无冒号 / 冒号在首字符：旧实现回落为空 scheme，判否。
    if (colon <= 0) return false
    return when (url.substring(0, colon).lowercase(java.util.Locale.ROOT)) {
        "http", "https", "file" -> true
        else -> false
    }
}
