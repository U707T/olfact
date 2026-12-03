package cn.olfact.app.data

import android.content.Context
import org.json.JSONObject

data class Bookmark(
    val id: Long,
    val title: String,
    val url: String,
    val folder: String = "默认",
    val createdAt: Long = System.currentTimeMillis()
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
                data.add(Bookmark(id, o.optString("title"), o.optString("url"), o.optString("folder", "默认"), o.optLong("at")))
                if (id >= nextId) nextId = id + 1
            }
        }
    }

    fun add(context: Context, title: String, url: String, folder: String = "默认"): Bookmark {
        val b = synchronized(lock) {
            Bookmark(nextId++, title.ifBlank { url }, url, folder).also { data.add(0, it) }
        }
        persist(context)
        return b
    }

    fun remove(context: Context, id: Long) {
        synchronized(lock) { data.removeAll { it.id == id } }
        persist(context)
    }

    /** 撤销删除：原样放回（保留 id / 文件夹 / 创建时间）。 */
    fun restore(context: Context, bookmark: Bookmark) {
        synchronized(lock) {
            data.removeAll { it.id == bookmark.id }
            data.add(0, bookmark)
            if (bookmark.id >= nextId) nextId = bookmark.id + 1
        }
        persist(context)
    }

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
                data.add(Bookmark(id, b.title, b.url, b.folder, b.createdAt))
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

    private fun persist(context: Context, delayMs: Long = 150) {
        JsonPersist.schedule(context, KEY, delayMs) { snapshot() }
    }

    private fun snapshot(): org.json.JSONArray {
        val snapshot = synchronized(lock) { data.toList() }
        return org.json.JSONArray().apply {
            snapshot.forEach { b ->
                put(JsonStore.objOf("id" to b.id, "title" to b.title, "url" to b.url, "folder" to b.folder, "at" to b.createdAt))
            }
        }
    }
}

/** 历史。超过「历史记录限制」时从尾部截断。 */
object HistoryStore {

    private const val KEY = "history"
    private val lock = Any()
    private val data = mutableListOf<HistoryEntry>()

    /** 只读快照。 */
    val items: List<HistoryEntry>
        get() = synchronized(lock) { data.toList() }

    fun init(context: Context) {
        synchronized(lock) {
            if (data.isNotEmpty()) return
            val arr = JsonStore.readArray(context, KEY)
            for (i in 0 until arr.length()) {
                val o: JSONObject = arr.optJSONObject(i) ?: continue
                data.add(HistoryEntry(o.optString("title"), o.optString("url"), o.optLong("at")))
            }
        }
    }

    fun record(context: Context, title: String, url: String) {
        if (url.isBlank() || url.startsWith("about:")) return
        val limit = limit()
        synchronized(lock) {
            data.removeAll { it.url == url }
            data.add(0, HistoryEntry(title.ifBlank { url }, url))
            trimLocked(limit)
        }
        // 800ms debounce：连续翻页只落盘最后一次，避免每页一次整表序列化。
        persist(context, delayMs = 800)
    }

    private fun limit(): Int =
        AppSettings.get(K.HISTORY_LIMIT).toIntOrNull()?.coerceAtLeast(0) ?: 1000

    /**
     * 批量导入（备份恢复）：保留访问时间，按时间倒序合并，重复 URL 跳过。
     * 逐条 [record] 会把所有条目的时间重置为「现在」，日期分组全挤在今天。
     */
    fun importAll(context: Context, entries: List<HistoryEntry>): Int {
        var added = 0
        synchronized(lock) {
            val known = data.mapTo(mutableSetOf()) { it.url }
            entries.forEach { e ->
                if (e.url.isBlank() || e.url.startsWith("about:") || !known.add(e.url)) return@forEach
                data.add(e)
                added++
            }
            if (added > 0) {
                data.sortByDescending { it.visitedAt }
                trimLocked(limit())
            }
        }
        JsonPersist.persistNow(context, KEY) { snapshot() }
        return added
    }

    private fun trimLocked(limit: Int) {
        while (data.size > limit) data.removeAt(data.size - 1)
    }

    fun remove(context: Context, url: String) {
        synchronized(lock) { data.removeAll { it.url == url } }
        persist(context, delayMs = 150)
    }

    /** 撤销删除：原样放回原位（保留访问时间，「今天 / 昨天」分组不会错位）。 */
    fun restore(context: Context, entry: HistoryEntry) {
        val limit = limit()
        synchronized(lock) {
            data.removeAll { it.url == entry.url }
            data.add(newestFirstInsertIndex(data, { it.visitedAt }, entry.visitedAt), entry)
            // 删一条再撤销通常回到原条数；但上限可能刚被调小，插回后仍要保持不变式。
            trimLocked(limit)
        }
        persist(context, delayMs = 150)
    }

    fun clear(context: Context) {
        synchronized(lock) { data.clear() }
        persist(context, delayMs = 0)
    }

    /**
     * 退出清数据用：同步清空并等待 commit 回执。
     *
     * 普通 [clear] 走 `delayMs = 0` 的后台排程，`onDestroy` 返回后进程若很快被杀，
     * 下次启动仍可能读到旧历史 —— 隐私开关的承诺不能建立在"进程活得够久"上。
     */
    fun clearNow(context: Context) {
        synchronized(lock) { data.clear() }
        JsonPersist.persistNow(context, KEY) { snapshot() }
    }

    /** 设置里把「历史记录限制」调小后立即裁剪一次，不用等下一次记录。 */
    fun trim(context: Context) {
        val limit = limit()
        synchronized(lock) { trimLocked(limit) }
        persist(context, delayMs = 150)
    }

    /** 首页「最近访问」用：按 host 去重，最多 n 条。 */
    fun recent(n: Int): List<HistoryEntry> {
        val seen = HashSet<String>()
        return items.filter { e ->
            val host = runCatching { java.net.URI(e.url).host }.getOrNull() ?: e.url
            seen.add(host)
        }.take(n)
    }

    fun search(query: String, limit: Int = 5): List<HistoryEntry> =
        items.filter { it.title.contains(query, true) || it.url.contains(query, true) }.take(limit)

    /** 进程退到后台时立即落盘，避免 debounce 窗口内被杀丢最后一次记录。 */
    fun flush(context: Context) = persist(context, delayMs = 0)

    private fun persist(context: Context, delayMs: Long = 800) {
        JsonPersist.schedule(context, KEY, delayMs) { snapshot() }
    }

    private fun snapshot(): org.json.JSONArray {
        val snapshot = synchronized(lock) { data.toList() }
        return org.json.JSONArray().apply {
            snapshot.forEach { e ->
                put(JsonStore.objOf("title" to e.title, "url" to e.url, "at" to e.visitedAt))
            }
        }
    }
}
