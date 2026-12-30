package cn.olfact.app.ui.settings

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.widget.doOnTextChanged
import androidx.fragment.app.Fragment
import cn.olfact.app.R
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.settings.pages.AboutFragment
import cn.olfact.app.ui.settings.pages.AdBlockFragment
import cn.olfact.app.ui.settings.pages.AiFragment
import cn.olfact.app.ui.settings.pages.BackupFragment
import cn.olfact.app.ui.settings.pages.DohFragment
import cn.olfact.app.ui.settings.pages.HelpFragment
import cn.olfact.app.ui.settings.pages.ScriptFragment
import cn.olfact.app.ui.settings.pages.UaFragment
import cn.olfact.app.ui.tools.ToolsFragment
import cn.olfact.core.uikit.SheetPageView

/**
 * 设置首页：复刻原版 6.82 的「设置面板页」（`view_more_setting_menu` + 截图
 * `docs/refs/08-设置页分区.jpg`）。
 *
 * 原版形态：面板顶 194dp、灰底 `#F2F2F2`（仅顶部 16dp 圆角）、**无标题无返回箭头**
 * （关闭靠点遮罩 / 系统返回）；面板内是 3 张白卡片（10dp 圆角、左右 15dp、间距 15dp、
 * 卡内上下 5dp），卡里是 46dp 行（8dp + 30dp 图标 + 8dp）、行间 7dp。
 *
 * 与规定的偏差（有意）：
 * 1. 保留搜索（原版没有）：面板顶部一条 28dp / 14dp 圆角紧凑搜索条，是既有功能（可匹配
 *    入口标题与子页设置项）。搜索条底色改成白色 —— 外壳搜索条底色 `#F2F2F2` 与灰面板同色，
 *    不改就看不出有搜索框。
 * 2. 入口去重后保留真实可用项：原版 10 条里移除已裁剪的小程序等价入口，自有入口单独成卡。
 */
class SettingsFragment : Fragment() {

    private var content: LinearLayout? = null
    private val searchHandler = Handler(Looper.getMainLooper())
    private var pendingQuery = ""
    private val searchRunnable = Runnable { render(pendingQuery) }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()

        val sheet = SheetPageView(ctx).apply {
            panelTopDp = 194
            panelBackgroundRes = cn.olfact.core.R.drawable.uikit_bg_sheet_gray
            // 原版设置首页没有页头；但整页唯一的出口是顶部那块灰遮罩，用户常常找不到怎么退（UI 复核）。
            // 这里保留原版的灰面板观感，只在页头补「← 设置」：返回热区 44dp，标题也能说明当前在哪。
            header.visibility = View.VISIBLE
            header.title = "设置"
            // 页头动作统一在右侧（与历史/下载等面板一致）；「返回」比只有一个遮罩可点更明确。
            header.addTextAction("返回") { Nav.pop() }
            onBack = { Nav.pop() }
        }
        val search = sheet.searchBelow("搜索设置", heightDp = 28, radiusDp = 14)
        search.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 14f * resources.displayMetrics.density
            setColor(ContextCompat.getColor(ctx, R.color.settings_card_bg))
        }
        search.input.doOnTextChanged { text, _, _, _ ->
            // 输入时 150ms 防抖，避免每按一个键就整页 removeAllViews
            pendingQuery = text?.toString().orEmpty()
            searchHandler.removeCallbacks(searchRunnable)
            searchHandler.postDelayed(searchRunnable, 150)
        }
        search.input.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                val imm = requireContext().getSystemService(InputMethodManager::class.java)
                imm?.hideSoftInputFromWindow(v.windowToken, 0)
                v.clearFocus()
                searchHandler.removeCallbacks(searchRunnable)
                searchRunnable.run()
                true
            } else {
                false
            }
        }
        // 从子页返回会重建本页 View，但 pendingQuery 还在：把关键词写回输入框，
        // 否则界面只剩过滤后的几项、搜索框却是空的（用户会以为设置项丢了）。
        if (pendingQuery.isNotEmpty()) {
            search.input.setText(pendingQuery)
            search.input.setSelection(pendingQuery.length)
        }

        val scroll = ScrollView(ctx).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            clipToPadding = false
        }
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            // 原版 `view_more_setting_menu` 的内容容器 paddingTop = 2dp
            setPadding(0, ctx.dp(2), 0, 0)
        }
        scroll.addView(
            column,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )
        sheet.body.addView(
            scroll,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        content = column
        reserveBottomInset(sheet, scroll)
        return sheet
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        render(pendingQuery)
    }

    /**
     * 底部预留导航栏 inset。
     *
     * 设置首页不是 [cn.olfact.app.nav.ChromeAware]，底栏隐藏后 MainActivity 会给容器补
     * `bottomInset`（此时本页已经让出了导航栏，这里算出重叠为 0，不会重复留白）；
     * 若宿主把面板铺到屏幕底（edge-to-edge），重叠量就是导航栏高度，这里自己补上。
     * 用「面板底边 + 导航栏 - 窗口高」求重叠，两种宿主方式都对。
     */
    private fun reserveBottomInset(sheet: View, scroll: ScrollView) {
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val nav = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            // 用页面根视图算重叠：面板自身有 220ms 上移动画，滚动容器的窗口位置会跟着动。
            val overlap = bottomOverlap(sheet, nav)
            if (v.paddingBottom != overlap) {
                v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, overlap)
            }
            insets
        }
        // 首次 inset 分发往往早于布局（此时拿不到高度），布局完成后再要一次。
        scroll.doOnLayout { it.requestApplyInsets() }
    }

    private fun bottomOverlap(view: View, nav: Int): Int {
        if (nav <= 0 || view.height <= 0) return 0
        val loc = IntArray(2)
        view.getLocationInWindow(loc)
        val windowHeight = view.rootView.height
        if (windowHeight <= 0) return 0
        return (loc[1] + view.height + nav - windowHeight).coerceIn(0, nav)
    }

    // ------------------------------------------------------------------ 渲染

    private fun render(query: String) {
        val column = content ?: return
        val ctx = requireContext()
        val needle = query.trim()
        // 多词查询（「WebDAV 密码」「站点 UA」）按空格拆 token：每个 token 都要能命中
        // （可分布在不同字段），否则整串 contains 永远搜不到。
        val tokens = needle.split(Regex("\\s+")).filter { it.isNotEmpty() }
        column.removeAllViews()
        var added = 0
        var cardIndex = 0
        groups().forEach { rows ->
            val filtered = rows.mapNotNull { row ->
                if (tokens.isEmpty()) return@mapNotNull row to null
                val pageTitles = pageRowTitles(row.pageId)
                var hit: String? = null
                val matched = tokens.all { token ->
                    when {
                        row.title.contains(token, ignoreCase = true) -> {
                            hit = hit ?: row.title
                            true
                        }
                        row.keywords.any { it.contains(token, ignoreCase = true) } -> {
                            hit = hit ?: row.keywords.first { it.contains(token, ignoreCase = true) }
                            true
                        }
                        else -> {
                            val pageHit = pageTitles.firstOrNull {
                                it.contains(token, ignoreCase = true)
                            }
                            if (pageHit != null) hit = pageHit
                            pageHit != null
                        }
                    }
                }
                (row to hit).takeIf { matched }
            }
            if (filtered.isEmpty()) return@forEach
            column.addView(
                buildCard(filtered),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = ctx.dp(16)
                    marginEnd = ctx.dp(16)
                    bottomMargin = ctx.dp(12)
                    if (cardIndex == 0) topMargin = ctx.dp(12)
                }
            )
            cardIndex++
            added += filtered.size
        }
        if (added == 0) {
            column.addView(TextView(ctx).apply {
                text = "没有匹配的设置"
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_hint))
                gravity = android.view.Gravity.CENTER
                setPadding(0, ctx.dp(48), 0, 0)
            })
        }
    }

    /** 墨笺卡片：暖纸底、18dp 圆角、卡内上下 6dp；行与行之间 6dp。 */
    private fun buildCard(rows: List<Pair<Row, String?>>): LinearLayout {
        val ctx = requireContext()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = ctx.dp(18).toFloat()
                setColor(ContextCompat.getColor(ctx, R.color.settings_card_bg))
            }
            // 让行按压波纹跟随卡片 10dp 圆角裁切
            clipToOutline = true
            setPadding(0, ctx.dp(6), 0, ctx.dp(6))
        }
        rows.forEachIndexed { index, (row, hit) ->
            val item = SettingsRowView(ctx).apply {
                title = row.title
                setIcon(row.icon)
                summary = hit?.let { "包含：$it" }
                // 搜索命中的子页项：进子页后直接滚到那一行并高亮（审计 APP-P2-07），
                // 而不是把用户丢在页首自己找。普通入口仍走原来的 action。
                onClickAction = {
                    val pageId = row.pageId
                    if (hit != null && pageId != null) {
                        Nav.push(SettingsPageFragment.newInstance(pageId, hit))
                    } else {
                        row.action()
                    }
                }
            }
            card.addView(
                item,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (index < rows.lastIndex) bottomMargin = ctx.dp(6)
                }
            )
        }
        return card
    }

    /** 子页里第一条命中的设置项标题。 */
    /** 子页里所有设置项的标题（缓存一次，避免每个 token 重复 build 规格）。 */
    private val pageTitlesCache = HashMap<String, List<String>>()

    private fun pageRowTitles(pageId: String?): List<String> {
        if (pageId == null) return emptyList()
        return pageTitlesCache.getOrPut(pageId) {
            SettingsSpecs.build(pageId).sections.flatMap { section ->
                section.rows.map { rowTitle(it) }
            }
        }
    }

    private fun rowTitle(row: cn.olfact.app.ui.settings.Row): String = when (row) {
        is cn.olfact.app.ui.settings.Row.Toggle -> row.title
        is cn.olfact.app.ui.settings.Row.Choice -> row.title
        is cn.olfact.app.ui.settings.Row.IntChoice -> row.title
        is cn.olfact.app.ui.settings.Row.LongChoice -> row.title
        is cn.olfact.app.ui.settings.Row.Value -> row.title
        is cn.olfact.app.ui.settings.Row.TextInput -> row.title
        is cn.olfact.app.ui.settings.Row.Action -> row.title
        is cn.olfact.app.ui.settings.Row.Nav -> row.title
    }

    /**
     * 入口分组：按原版 3 卡的思路（5 / 3 / 2）重排，项目自有入口单独成第 4 张卡。
     *
     * 卡1 = 原版组1 的 5 条（逐条同位）；卡2 = 原版组2 的
     * 「奇妙工具箱 / 数据备份」（原版 `06` 精简掉无效的小程序等价入口）；
     * 卡3 = 原版组3 的「更多设置 / 关于」；
     * 卡4 = 项目自有入口（加密 DNS / 脚本管理 / AI 供应商 / UA 管理 / 隐私与安全 / 帮助中心）。
     * 前 3 卡只放原版项，自有项不再插进原版第 2 卡里打乱视觉对齐。
     */
    private fun groups() = listOf(
        // 卡1：原版组1（5）
        listOf(
            // 每页都补关键词：搜索只匹配「入口行标题 + keywords」，只写页名的话
            // 用户搜「夜间 / 护眼 / 多窗口 / 画中画」一个都命中不了（UI 复核）。
            Row(
                "基本设置",
                R.drawable.mj_ic_basic,
                pageId = "basic",
                keywords = listOf("主页", "首页", "启动", "标签页", "搜索", "网页", "内容", "缓存")
            ) { Nav.push(SettingsPageFragment.newInstance("basic")) },
            Row(
                "外观/手势",
                R.drawable.mj_ic_appearance,
                pageId = "appearance",
                keywords = listOf("夜间", "护眼", "深色", "主题", "字号", "字体", "壁纸", "底部栏", "手势", "全屏")
            ) { Nav.push(SettingsPageFragment.newInstance("appearance")) },
            Row(
                "下载相关",
                R.drawable.mj_ic_download,
                pageId = "download",
                keywords = listOf("下载", "线程", "目录", "引擎", "APK", "断点", "提示")
            ) { Nav.push(SettingsPageFragment.newInstance("download")) },
            Row("广告拦截", R.drawable.mj_ic_adblock_check, keywords = listOf("广告", "拦截", "订阅", "白名单", "规则")) { Nav.push(AdBlockFragment()) },
            Row(
                "嗅探和播放器",
                R.drawable.mj_ic_sniff,
                pageId = "sniffer",
                keywords = listOf("嗅探", "播放", "播放器", "倍速", "悬浮", "画中画", "小窗", "自动播放")
            ) { Nav.push(SettingsPageFragment.newInstance("sniffer")) }
        ),
        // 卡2：工具与数据入口（原版组2 去掉已裁剪的小程序）
        listOf(
            Row("奇妙工具箱", R.drawable.mj_ic_toolbox, keywords = listOf("工具", "二维码", "扫码", "运行日志")) { Nav.push(ToolsFragment()) },
            Row("数据备份", R.drawable.mj_ic_backup, keywords = listOf("备份", "恢复", "WebDAV")) { Nav.push(BackupFragment()) }
        ),
        // 卡3：原版组3（2）
        listOf(
            Row(
                "更多设置",
                R.drawable.mj_ic_more,
                pageId = "more",
                keywords = listOf("语言", "开发者", "日志", "网站配置", "清除数据", "翻译接口", "文件管理")
            ) { Nav.push(SettingsPageFragment.newInstance("more")) },
            Row("关于", R.drawable.mj_ic_about, keywords = listOf("版本", "协议", "反馈", "许可", "帮助")) { Nav.push(AboutFragment()) }
        ),
        // 卡4：项目自有入口（原版没有），不混进前 3 卡
        listOf(
            Row("加密 DNS", R.drawable.mj_ic_doh, keywords = listOf("DNS", "DoH", "加密", "上游")) { Nav.push(DohFragment()) },
            Row("脚本管理", R.drawable.mj_ic_plugin, keywords = listOf("脚本", "油猴", "userscript", "GM")) { Nav.push(ScriptFragment()) },
            // AI 图标已由 AI 组统一成 24dp 单色可 tint 图标，这里走普通 setIcon，不再保留原版彩色字标。
            Row("AI 供应商", R.drawable.mj_ic_ai, keywords = listOf("AI", "供应商", "总结", "翻译", "模型")) { Nav.push(AiFragment()) },
            // 「UA 管理」入口文案沿用原版；目标页是 Via 式简洁「UA 切换」面板页（UaFragment）。
            Row("UA 管理", R.drawable.mj_ic_ua, keywords = listOf("UA", "UA 切换", "预设", "自定义", "桌面模式")) { Nav.pushOverlay(UaFragment()) },
            Row(
                "隐私与安全",
                R.drawable.mj_ic_privacy,
                pageId = "privacy",
                keywords = listOf("隐私", "无痕", "清除", "Cookie", "权限", "定位", "WebRTC", "密码", "退出清空")
            ) { Nav.push(SettingsPageFragment.newInstance("privacy")) },
            Row(
                "帮助中心",
                R.drawable.mj_ic_help,
                keywords = listOf("帮助", "使用说明", "常见问题", "新手引导", "教程")
            ) { Nav.push(HelpFragment()) }
        )
    )

    private data class Row(
        val title: String,
        val icon: Int,
        val pageId: String? = null,
        val keywords: List<String> = emptyList(),
        val action: () -> Unit
    )

    override fun onDestroyView() {
        searchHandler.removeCallbacks(searchRunnable)
        content = null
        super.onDestroyView()
    }
}
