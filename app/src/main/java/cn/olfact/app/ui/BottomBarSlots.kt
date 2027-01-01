package cn.olfact.app.ui

import cn.olfact.app.R
import cn.olfact.core.uikit.BottomBar

/**
 * 底栏槽位表。
 *
 * 默认变体对齐 Via 7.6.1 的五个槽位：
 * `[后退] [前进] [主页] [标签数] [菜单]`，没有标题胶囊，五格等宽。
 * 第三格在 Via 新版里是主页/退出当前网页；早期把源码的“新建”直译过来会变成
 * 一个只加标签、不离开当前页的加号，用户无法一键退回主页。
 * 其余变体保留原版 6.82 的布局作为可选外观，避免老用户找不到自己熟悉的排列。
 *
 * 原版是 4 份 layout；这里用「一份槽位定义 + 每个变体的 id 顺序」表达，
 * 避免三段 `listOf(BottomBar.Item(...))` 复制粘贴漂移。
 */
internal object BottomBarSlots {

    /** 原版容器左右 padding 10dp：第一个槽位的 marginStart 与最后一个的 marginEnd 都要吃它。 */
    private const val EDGE_START = 10f
    private const val EDGE_END = 10f

    // ---------------- 原版 6.82 槽位（固定 36dp，非等宽） ----------------

    private val HOME = BottomBar.Item(
        id = "home", icon = R.drawable.orig_b_home, description = "首页", marginStart = 18f
    )
    private val REFRESH = BottomBar.Item(
        id = "refresh", icon = R.drawable.orig_b_refresh, description = "刷新或前进",
        marginStart = 15f, marginEnd = 18f
    )

    /** `back` 变体的第二格固定是「前进」（原版 bottom3）：同一个 id，换图标与播报。 */
    private val FORWARD = BottomBar.Item(
        id = "refresh", icon = R.drawable.orig_b_forward, description = "前进或刷新",
        marginStart = 15f, marginEnd = 18f
    )
    private val BACK = BottomBar.Item(
        id = "back", icon = R.drawable.orig_b_back, description = "后退", marginStart = 10f
    )
    private val SEARCH = BottomBar.Item(
        id = "search", label = "主页", kind = BottomBar.Kind.PILL, description = "地址与搜索",
        marginStart = 5f, marginEnd = 5f
    )
    private val TABS = BottomBar.Item(
        id = "tabs", kind = BottomBar.Kind.COUNT, description = "标签页", marginStart = 18f
    )
    private val MENU = BottomBar.Item(
        id = "menu", icon = R.drawable.orig_b_menu, description = "菜单",
        marginStart = 15f, marginEnd = 10f
    )

    // ---------------- Via 7.6.1 五槽（weight=1 等宽，全部居中对齐） ----------------

    private val VIA_BACK = BottomBar.Item(
        id = "back", icon = R.drawable.orig_b_back,
        description = "后退，长按回到页面顶部",
        marginStart = EDGE_START, weight = 1f
    )
    private val VIA_FORWARD = BottomBar.Item(
        id = "refresh", icon = R.drawable.orig_b_forward,
        description = "前进，无前进历史时刷新；长按回到页面底部",
        weight = 1f
    )
    private val VIA_HOME = BottomBar.Item(
        id = "home", icon = R.drawable.orig_b_home,
        description = "主页，退出当前网页；已在主页时回到顶部",
        weight = 1f
    )
    private val VIA_TABS = BottomBar.Item(
        id = "tabs", kind = BottomBar.Kind.COUNT,
        description = "标签页，长按新建标签",
        weight = 1f
    )
    private val VIA_MENU = BottomBar.Item(
        id = "menu", icon = R.drawable.orig_b_menu,
        description = "菜单，长按关闭当前标签",
        marginEnd = EDGE_END, weight = 1f
    )

    /** 变体 id → 槽位顺序。`default` 是 Via 五槽；`via` 是同排列的显式别名。 */
    private val ORDERS: Map<String, List<BottomBar.Item>> = mapOf(
        "default" to listOf(VIA_BACK, VIA_FORWARD, VIA_HOME, VIA_TABS, VIA_MENU),
        "via" to listOf(VIA_BACK, VIA_FORWARD, VIA_HOME, VIA_TABS, VIA_MENU),
        "icon" to listOf(VIA_BACK, VIA_FORWARD, VIA_HOME, VIA_TABS, VIA_MENU),
        "back" to listOf(BACK, FORWARD, SEARCH, TABS, MENU),
        "pill" to listOf(HOME, REFRESH, SEARCH, TABS, MENU),
        "tabs_left" to listOf(TABS, REFRESH, SEARCH, HOME, MENU),
    )

    fun of(variant: String): List<BottomBar.Item> {
        val items = ORDERS[variant] ?: ORDERS.getValue("default")
        return items.mapIndexed { index, item ->
            when {
                index == 0 -> item.copy(marginStart = EDGE_START)
                index == items.lastIndex -> item.copy(marginEnd = EDGE_END)
                else -> item
            }
        }
    }

    /** 是否使用 Via 五槽（默认 / icon / via 三个变体）。 */
    fun isViaVariant(variant: String?): Boolean =
        variant == null || variant == "default" || variant == "via" || variant == "icon"

    /** 「前进后退」变体：第二格恒为前进箭头，不随历史变化。 */
    fun isForwardVariant(variant: String?): Boolean = variant == "back" || isViaVariant(variant)
}
