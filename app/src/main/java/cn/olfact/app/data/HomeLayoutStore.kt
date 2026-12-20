package cn.olfact.app.data

import android.content.Context

/**
 * 首页布局的「隐藏集合」（原版 6.82 首页编辑态 `shortcut_del` 的落盘）。
 *
 * 原版首页是固定结构（5 圆 + 诗词 + 统计/壁纸 + 自定义项），编辑态点 × 只是把这一项
 * 从渲染里去掉，并不会删除数据：所以这里单独存一份隐藏集合，而不是复用
 * `HomeShortcutStore`（那里面是用户真实创建的自定义快捷方式，× 掉就该删除）。
 *
 * 存储：`SharedPreferences("home_layout")` 里的一个字符串集合，键名是稳定 id
 * （见 [FIXED_ENTRIES] / [CARD_ITEMS]）。用 id 而不是下标，后续新增/调整顺序不会串位。
 *
 * 本类只做读写，不持有 View；首页每次构建都会重新读一次，所以「恢复默认布局」清空后
 * 下一次 `onResume`/重建立即生效。
 */
object HomeLayoutStore {

    /** 原版首页一排 5 个固定圆形入口：书签 / 下载 / 历史 / 设置 / 小程序。 */
    const val BOOKMARK = "bookmark"
    const val DOWNLOAD = "download"
    const val HISTORY = "history"
    const val SETTINGS = "settings"
    const val MINIPROGRAM = "miniprogram"

    /** 首页两张固定卡片：诗词卡、统计卡、右侧壁纸卡。 */
    const val QUOTE = "quote"
    const val STATS = "stats"
    const val WALLPAPER = "wallpaper"

    /** 一排 5 个固定入口，顺序即原版顺序（`02-home-baseline` / `04-home-shortcut-edit-mode`）。 */
    val FIXED_ENTRIES: List<String> = listOf(BOOKMARK, DOWNLOAD, HISTORY, SETTINGS, MINIPROGRAM)

    /** 卡片类可隐藏项。壁纸卡是统计卡右侧那格 1:1 图，单独可删。 */
    val CARD_ITEMS: List<String> = listOf(QUOTE, STATS, WALLPAPER)

    /** 所有已知的可隐藏 id；[hide] 只接受这些值，避免写进无意义字符串。 */
    val KNOWN_IDS: Set<String> = (FIXED_ENTRIES + CARD_ITEMS).toSet()

    const val PREFS_NAME = "home_layout"
    private const val KEY_HIDDEN = "hidden_items"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 当前隐藏的项（返回副本：SharedPreferences 的 Set 不允许调用方改动）。 */
    fun hidden(context: Context): Set<String> {
        val raw = runCatching { prefs(context).getStringSet(KEY_HIDDEN, emptySet()) }.getOrNull()
            ?: return emptySet()
        return raw.filterTo(LinkedHashSet()) { it in KNOWN_IDS }
    }

    fun isHidden(context: Context, id: String): Boolean = id in hidden(context)

    /** 隐藏一项；已经隐藏（或 id 未知）时返回 false，不重复写盘。 */
    fun hide(context: Context, id: String): Boolean {
        if (id !in KNOWN_IDS) return false
        val current = hidden(context)
        if (id in current) return false
        val next = LinkedHashSet(current).apply { add(id) }
        return write(context, next)
    }

    /** 只清隐藏集合；用户自己创建的自定义快捷方式保留（任务书明确要求）。 */
    fun clearHidden(context: Context): Boolean {
        if (hidden(context).isEmpty()) return false
        return write(context, emptySet())
    }

    /** 按隐藏集合过滤 id 列表，保持传入顺序（首页固定入口顺序的纯逻辑部分）。 */
    fun visible(entries: List<String>, hidden: Set<String>): List<String> =
        entries.filterNot { it in hidden }

    /** 首页固定入口里还需要渲染的 id，顺序同 [FIXED_ENTRIES]。 */
    fun visibleFixedEntries(context: Context): List<String> =
        visible(FIXED_ENTRIES, hidden(context))

    private fun write(context: Context, next: Set<String>): Boolean = runCatching {
        prefs(context).edit()
            .putStringSet(KEY_HIDDEN, if (next.isEmpty()) emptySet() else LinkedHashSet(next))
            .commit()
    }.getOrDefault(false).also { ok ->
        if (ok) {
            AppLog.i("home", "首页布局隐藏项 → ${next.ifEmpty { setOf("（无）") }.joinToString(",")}")
        } else {
            AppLog.w("home", "保存首页布局隐藏项失败")
        }
    }
}
