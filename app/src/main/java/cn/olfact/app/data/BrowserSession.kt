package cn.olfact.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Tab(
    val id: Long,
    var url: String = "",
    var title: String = "",
    val incognito: Boolean = false
)

/**
 * 最近关闭的标签。只保留标题与地址，不保留原标签 id 与无痕属性；
 * 恢复时按普通标签重新打开（无痕标签不进入该列表）。
 */
data class ClosedTab(
    val url: String,
    val title: String
)

/**
 * 从地址取域名（去掉 `www.` 前缀），非 `scheme://host` 形式的地址返回空串。
 *
 * 纯 JVM 实现，覆盖层展示与标签搜索共用，便于单测；不依赖 `android.net.Uri`。
 */
fun hostOfUrl(url: String): String {
    val trimmed = url.trim()
    val schemeEnd = trimmed.indexOf("://")
    if (schemeEnd < 0) return ""
    val authority = trimmed.substring(schemeEnd + 3)
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
        .substringAfterLast('@')
    if (authority.isEmpty()) return ""
    val host = if (authority.startsWith("[")) {
        authority.substringBefore(']') + "]"
    } else {
        authority.substringBefore(':')
    }
    return host.removePrefix("www.")
}

/** 多窗口搜索：标题（含兜底文案）或域名包含 [query] 即命中，不区分大小写；空查询恒命中。 */
fun labelMatchesQuery(title: String, url: String, query: String): Boolean {
    val needle = query.trim()
    if (needle.isEmpty()) return true
    val displayTitle = title.ifBlank { url.ifBlank { "主页" } }
    return displayTitle.contains(needle, ignoreCase = true) ||
        hostOfUrl(url).contains(needle, ignoreCase = true)
}

fun tabMatchesQuery(tab: Tab, query: String): Boolean =
    labelMatchesQuery(tab.title, tab.url, query)

/** 覆盖层列表的实时过滤：空查询返回全部，保持原有顺序。 */
fun filterTabs(tabs: List<Tab>, query: String): List<Tab> {
    if (query.isBlank()) return tabs
    return tabs.filter { tabMatchesQuery(it, query) }
}

/**
 * 标签页会话。跨 Fragment 共享，进程内单例。
 *
 * 不变式：只要会话被界面使用，就至少有一个标签页。首页不是标签页，但底栏的
 * 「1」与原版一致，标签页里也不会出现「0 个标签」和角标 1 打架的情况。
 *
 * 「启动时恢复标签」= always/manual 时把上次的标签写进 prefs，冷启动读回。
 */
object BrowserSession {

    private const val KEY = "tabs"
    private const val SELECTED_KEY = "tabs_selected"

    /** 与原版 web 内核的 TabManager 对齐：最多 24 个，超出淘汰最早的标签。 */
    const val MAX_TABS = 24
    /** 最近关闭列表的上限：只保留最近若干条，避免无限增长。 */
    const val MAX_RECENTLY_CLOSED = 10
    private var nextId = 1L
    /** 本进程里用户主动关过普通标签（单个 / 其它 / 全部）：空白会话才允许覆盖上次快照。 */
    private var closedSinceLaunch = false
    private val issuedIds = mutableSetOf<Long>()
    private val restoredOrigins = mutableMapOf<Pair<Long, String>, Long>()
    private val closedTabs = mutableListOf<ClosedTab>()

    val tabs = mutableListOf<Tab>()
    var currentId: Long? = null
        private set

    /** 最近关闭的标签，最近的在前；无痕与空白标签不入列。 */
    val recentlyClosed: List<ClosedTab>
        get() = closedTabs.toList()

    /**
     * 打开标签页。
     *
     * [selectNew] = false 用于「在后台标签页打开」：只新增标签，不抢当前页。
     * 之前所有调用都会改 currentId，导致地址栏显示 A、会话却指向 B。
     */
    fun open(
        url: String?,
        title: String = "",
        incognito: Boolean = false,
        selectNew: Boolean = true
    ): Tab {
        while (tabs.size >= MAX_TABS) {
            // 先淘汰最早的、且不是当前正在看的标签
            val victim = tabs.firstOrNull { it.id != currentId } ?: tabs.first()
            tabs.remove(victim)
        }
        val tab = Tab(issueId(), url.orEmpty(), title, incognito)
        tabs.add(tab)
        if (selectNew) currentId = tab.id
        return tab
    }

    /** 页面派生的后台标签继承来源无痕属性，避免私密页面创建普通持久化标签。 */
    fun openDerived(
        sourceTabId: Long?,
        url: String?,
        title: String = "",
        selectNew: Boolean = false
    ): Tab {
        val inheritedIncognito = sourceTabId?.let { id -> tabs.firstOrNull { it.id == id }?.incognito } == true
        return open(url, title, incognito = inheritedIncognito, selectNew = selectNew)
    }

    /**
     * 首页搜索 / 最近访问：直接在当前标签里导航，避免每搜一次就多一个标签。
     * 没有标签时先建一个。
     */
    fun openInCurrent(url: String?, title: String = ""): Tab {
        val tab = current() ?: return open(url, title)
        if (url != null && tab.url != url) {
            tab.url = url
            tab.title = ""
        }
        if (title.isNotBlank()) tab.title = title
        return tab
    }

    /**
     * 新建标签页。
     *
     * [reuseBlank] = true（默认）时，当前标签本来就是空白页就直接复用，避免隐式路径
     * （外部链接、冷启动）叠出一串「新标签页」。用户**显式**点「新建窗口」时传 false，
     * 因为原版就是每次都开一个新窗口，复用它会让用户觉得「点了没反应」。
     */
    fun openBlank(reuseBlank: Boolean = true): Tab {
        val tab = current()
        if (reuseBlank && tab != null && tab.url.isBlank() && !tab.incognito) return tab
        return open(null)
    }

    /** 外部链接/书签：有空白当前页就复用，否则新开标签。 */
    fun openOrReuseBlank(url: String, title: String = ""): Tab {
        val tab = current()
        if (tab != null && tab.url.isBlank() && !tab.incognito) {
            tab.url = url
            if (title.isNotBlank()) tab.title = title
            return tab
        }
        return open(url, title)
    }

    /** 启动/兜底：保证至少有一个标签页。 */
    fun ensureTab(): Tab = current() ?: open(null)

    fun select(id: Long) {
        if (tabs.any { it.id == id }) currentId = id
    }

    fun current(): Tab? = tabs.firstOrNull { it.id == currentId } ?: tabs.lastOrNull()

    /** 只给单测用：清空会话状态（生产代码不要调用）。 */
    @androidx.annotation.VisibleForTesting
    internal fun resetForTest() {
        tabs.clear()
        currentId = null
        nextId = 1L
        closedSinceLaunch = false
        issuedIds.clear()
        restoredOrigins.clear()
        closedTabs.clear()
    }

    fun close(id: Long) {
        val idx = tabs.indexOfFirst { it.id == id }
        if (idx < 0) return
        val closing = tabs[idx]
        // 只把「关掉普通标签」算作用户想清空会话；关无痕标签不该影响上次会话。
        if (!closing.incognito) closedSinceLaunch = true
        recordClosed(closing)
        tabs.removeAt(idx)
        if (currentId == id) {
            currentId = tabs.getOrNull(idx.coerceAtMost(tabs.size - 1))?.id
        }
        // 原版至少保留一个窗口：关掉最后一个时补一个空白页。
        if (tabs.isEmpty()) currentId = open(null).id
    }

    fun closeOthers(id: Long) {
        val keep = tabs.firstOrNull { it.id == id } ?: return
        val closing = tabs.filter { it.id != id }
        if (closing.any { !it.incognito }) closedSinceLaunch = true
        // 倒序入栈后，最近关闭列表仍按标签栏原有顺序排列。
        closing.asReversed().forEach { recordClosed(it) }
        tabs.clear()
        tabs.add(keep)
        currentId = keep.id
    }

    fun closeAll() {
        if (tabs.any { !it.incognito }) closedSinceLaunch = true
        tabs.asReversed().forEach { recordClosed(it) }
        tabs.clear()
        currentId = open(null).id
    }

    /**
     * 恢复最近关闭的第 [index] 个标签（[recentlyClosed] 的下标）。
     *
     * 新开一个普通标签并选中，同时把它从最近关闭列表移除；越界返回 null。
     */
    fun reopenClosed(index: Int): Tab? {
        val closed = closedTabs.getOrNull(index) ?: return null
        closedTabs.removeAt(index)
        return open(closed.url, closed.title, incognito = false, selectNew = true)
    }

    /**
     * 记录一个被关闭的标签。无痕标签按现有规则不留痕，空白页没有可恢复的内容，都跳过。
     * 同一地址/标题重复关闭时只保留最新一条，避免列表被重复项挤满。
     */
    private fun recordClosed(tab: Tab) {
        if (tab.incognito || tab.url.isBlank()) return
        val entry = ClosedTab(tab.url, tab.title)
        closedTabs.removeAll { it.url == entry.url && it.title == entry.title }
        closedTabs.add(0, entry)
        while (closedTabs.size > MAX_RECENTLY_CLOSED) closedTabs.removeAt(closedTabs.lastIndex)
    }

    fun save(context: Context) {
        // 只有确实有内容（或用户自己关过标签）才落盘；否则保留上次会话，别拿空白页覆盖它。
        val saved = tabSnapshotForSave(
            mode = AppSettings.get(K.RESTORE_TABS),
            tabs = tabs,
            closedSinceLaunch = closedSinceLaunch
        ) ?: return
        val arr = JSONArray()
        saved.forEach { t ->
            arr.put(JsonStore.objOf("id" to t.id, "url" to t.url, "title" to t.title, "incognito" to false))
        }
        JsonStore.writeArray(context, KEY, arr)
        val selected = saved.firstOrNull { it.id == currentId } ?: saved.lastOrNull()
        JsonStore.writeArray(context, SELECTED_KEY, JSONArray().apply { selected?.let { put(it.id) } })
    }

    /** 「启动时恢复标签」：always 自动恢复；manual 由用户在标签页里手动恢复。 */
    fun restoreIfNeeded(context: Context) {
        val mode = AppSettings.get(K.RESTORE_TABS)
        if (mode == "always") restore(context)
    }

    /**
     * 「退出时清除数据」用：同步删除已落盘的标签会话。
     *
     * 不这么做的话，退出路径会先把当前标签 URL/标题写进会话文件，下次启动
     * `always`/`manual` 又把刚清掉的历史地址恢复成标签，开关承诺当场落空。
     */
    fun clearSaved(context: Context) {
        JsonStore.removeConfirmed(context, KEY)
        JsonStore.removeConfirmed(context, SELECTED_KEY)
    }

    /** 上次落盘的标签数量（没有则为 0）。 */
    fun savedCount(context: Context): Int =
        if (AppSettings.get(K.RESTORE_TABS) == "never") 0 else JsonStore.readArray(context, KEY).length()

    /**
     * 恢复上次的标签。
     *
     * 与旧实现的区别：不再因为「启动时已经有 1 个空白标签」就直接返回；
     * 只有一个空白页时会先替换掉它，避免手动恢复永远无效。
     *
     * @return 实际恢复的标签数量。
     */
    fun restore(context: Context): Int {
        if (AppSettings.get(K.RESTORE_TABS) == "never") return 0
        val arr = JsonStore.readArray(context, KEY)
        val saved = (0 until arr.length()).mapNotNull { i ->
            val o: JSONObject = arr.optJSONObject(i) ?: return@mapNotNull null
            if (o.optBoolean("incognito", false)) return@mapNotNull null
            Tab(o.optLong("id", 0L), o.optString("url"), o.optString("title"))
        }
        val selected = JsonStore.readArray(context, SELECTED_KEY).optLong(0, -1L)
        return mergeRestored(saved, selected)
    }

    internal fun mergeRestored(saved: List<Tab>, selectedId: Long?): Int {
        if (saved.isEmpty()) return 0
        val onlyBlank = tabs.size <= 1 && tabs.all { it.url.isBlank() && !it.incognito }
        val previous = currentId
        if (onlyBlank) {
            tabs.clear()
            currentId = null
        }
        restoredOrigins.entries.removeAll { (origin, id) -> tabs.none { it.id == id && it.url == origin.second } }
        var added = 0
        for (savedTab in saved) {
            if (tabs.size >= MAX_TABS) break
            if (savedTab.incognito) continue
            val origin = savedTab.id to savedTab.url
            if (restoredOrigins[origin] != null) continue
            val existing = tabs.firstOrNull { it.id == savedTab.id }
            if (existing != null && existing.url == savedTab.url && !existing.incognito) continue
            val id = issueId(savedTab.id)
            tabs.add(savedTab.copy(id = id))
            restoredOrigins[origin] = id
            added++
        }
        if (tabs.isEmpty()) open(null)
        currentId = when {
            !onlyBlank && tabs.any { it.id == previous } -> previous
            else -> saved.firstOrNull { it.id == selectedId && !it.incognito }?.let { selected ->
                restoredOrigins[selected.id to selected.url]
                    ?: tabs.firstOrNull { it.id == selectedId && it.url == selected.url && !it.incognito }?.id
            } ?: tabs.lastOrNull()?.id
        }
        return added
    }

    /** ID 稳定且进程内不复用（已关闭的标签可能仍有迟到回调）。 */
    private fun issueId(preferred: Long = 0L): Long {
        if (preferred in 1L until Long.MAX_VALUE && issuedIds.add(preferred)) {
            if (preferred >= nextId) nextId = preferred + 1L
            return preferred
        }
        while (true) {
            val id = nextId
            nextId = if (id == Long.MAX_VALUE) 1L else id + 1L
            if (issuedIds.add(id)) return id
        }
    }
}
