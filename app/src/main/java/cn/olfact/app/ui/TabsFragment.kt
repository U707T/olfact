package cn.olfact.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import cn.olfact.app.R
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.ClosedTab
import cn.olfact.app.data.Tab
import cn.olfact.app.data.filterTabs
import cn.olfact.app.data.hostOfUrl
import cn.olfact.app.data.labelMatchesQuery
import cn.olfact.app.databinding.FragmentTabsBinding
import cn.olfact.app.nav.ChromeAware
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.browser.BrowserFragment
import cn.olfact.core.uikit.AnchoredMenu
import cn.olfact.core.uikit.accentSoftColor
import cn.olfact.core.uikit.accentTextColor
import cn.olfact.core.uikit.dpF

/**
 * 多窗口列表：Via 7.6.1 风格底部抽屉（对照 `defpackage/yh3.java`、`jw.java` 与真机截图）。
 *
 * - 底部抽屉：底栏保留在抽屉外；顶部按标题/域名实时过滤，底部居中新建标签。
 * - 面板高度按内容自适应：Via 的标签抽屉只有两个标签时约占屏高 20%（贴内容），
 *   标签多了才长高；[applyPanelHeight] 按行数计算比例，上限 0.68，最小高度/矮屏夹取由
 *   BottomDrawerLayout 保留。旧实现固定 68%，两个标签时会留下大片空白。
 * - 标签行：48dp 单行、左侧站点标识 22dp、标题 15sp、右侧 × 关闭；当前标签用主题色高亮。
 * - 选中标签只 pop 回浏览器并换绑标签（[Nav.switchToTab]），不再 `Nav.root`，
 *   避免每次切标签都把首页与返回栈重建一遍。
 *
 * 交互细节：
 * 1. 关闭按钮热区 44dp，与整行点击分离——点偏到行上只会切换标签，点进按钮区才关闭；
 * 2. 长按行给「关闭 / 关闭其它 / 复制链接」快捷菜单，危险项用红色；
 * 3. 关闭/新建后保留列表滚动位置；
 * 4. 「最近关闭」区域列出 [BrowserSession.recentlyClosed]，点击即恢复为普通标签；
 *    无痕与空白标签不入列（见 BrowserSession.recordClosed）。
 */
class TabsFragment : Fragment(R.layout.fragment_tabs), ChromeAware {

    /** 抽屉压在内容区上，底栏留在外面：和 Via 的标签抽屉一致。 */
    override val showsBottomBar: Boolean = true
    override val barId: String = "tabs"
    override val barTitle: String = "标签页"

    private var binding: FragmentTabsBinding? = null

    /** 关闭/新建后要恢复的滚动位置：重建行之前先记下来。 */
    private var lastScrollY = 0

    /** 顶部搜索词：按标题 / 域名实时过滤标签；空串显示全部。 */
    private var query: String = ""

    /** 当前列表内容高度（dp），给 [applyPanelHeight] 计算抽屉高度用。 */
    private var lastContentDp = 0f

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = FragmentTabsBinding.bind(view)
        binding = b
        b.tabsDrawer.onBack = { closeOverlay() }

        b.tabSearchClear.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
        if (query.isNotBlank()) b.tabSearch.setText(query)
        b.tabSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val next = s?.toString().orEmpty()
                if (next == query) return
                query = next
                b.tabSearchClear.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
                // 过滤条件变化后从顶部看结果；关闭/新建仍保留原滚动位置。
                lastScrollY = 0
                render(keepScroll = false)
            }
        })
        b.tabSearchClear.setOnClickListener {
            b.tabSearch.setText("")
            b.tabSearch.requestFocus()
        }
        b.tabSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(b.tabSearch.windowToken, 0)
                b.tabSearch.clearFocus()
                true
            } else {
                false
            }
        }

        b.newTab.setOnClickListener { openTab(BrowserSession.openBlank(reuseBlank = false).id) }

        // 系统返回 = 收起覆盖层，而不是退出应用。
        // 被其它页面（设置/工具箱…）叠在上层时必须把返回交回去，否则上层的返回键被吞掉。
        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (Nav.current() !== this@TabsFragment) {
                        isEnabled = false
                        requireActivity().onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                        return
                    }
                    closeOverlay()
                }
            }
        )

        // 首次布局后知道抽屉真实高度（横屏/分屏/键盘弹出会变），重新按内容算一次比例。
        b.tabsDrawer.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) applyPanelHeight()
        }

        render()
    }

    fun scrollToEdge(bottom: Boolean) {
        val b = binding ?: return
        b.tabsScroll.smoothScrollTo(0, if (bottom) b.tabList.height else 0)
    }

    /** 旧布局底栏的刷新入口。 */
    fun refresh() {
        render()
    }

    /**
     * 抽屉里关掉/清空标签后，底下的浏览器可能还绑在已关闭的标签上：
     * 让它回到当前标签（空白标签会显示内嵌主页），并同步底栏角标。
     */
    private fun syncBrowserUnder() {
        parentFragmentManager.fragments.filterIsInstance<BrowserFragment>()
            .lastOrNull { it.isAdded && it.id == id && it.view != null }
            ?.syncToCurrentTab()
    }

    /** 选中或新建标签：能复用底下的浏览器就复用，否则 push 一层浏览器（保留返回栈）。 */
    private fun openTab(tabId: Long) {
        BrowserSession.select(tabId)
        if (!Nav.switchToTab(tabId)) {
            Nav.push(BrowserFragment.newInstance(tabId))
        }
    }

    /**
     * 完成 / 返回：只收起覆盖层，不额外打开页面。
     *
     * 从浏览器进来时，pop 之后底下的 BrowserFragment 仍是刚才那个标签；
     * 从首页进来时，pop 之后回到首页——与原版「多窗口是覆盖层」的行为一致。
     */
    private fun closeOverlay() {
        if (Nav.current() is TabsFragment) Nav.pop()
    }

    private fun render(keepScroll: Boolean = true) {
        cn.olfact.app.ui.browser.SurfaceCache.retainTabs(BrowserSession.tabs.mapTo(mutableSetOf()) { it.id })
        val b = binding ?: return
        val ctx = requireContext()
        // 重建会清空子 View，滚回顶部；先记下位置，填充完再滚回去。
        if (keepScroll) lastScrollY = b.tabsScroll.scrollY
        b.tabList.removeAllViews()

        val total = BrowserSession.tabs.size
        val filtering = query.isNotBlank()
        val visibleTabs = filterTabs(BrowserSession.tabs, query)
        // 抽屉内容高度按实际加进去的行累加（dp）：每行 48dp、分区标题 32dp。
        var contentDp = 0f
        b.tabsCount.text = when {
            filtering -> "匹配 ${visibleTabs.size} / 共 $total 个标签页"
            total == 1 -> "1 个标签页"
            else -> "$total 个标签页"
        }
        b.tabsCount.visibility = View.VISIBLE

        visibleTabs.forEach { tab ->
            b.tabList.addView(
                buildRow(tab),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            contentDp += TABS_ROW_DP
        }

        // 「最近关闭」也会命中搜索：只有标签和最近关闭都没有结果时才显示空态，
        // 否则会出现「没有匹配的标签页」下面又列着匹配的最近关闭（自相矛盾）。
        val matchedClosed = BrowserSession.recentlyClosed.count {
            labelMatchesQuery(it.title, it.url, query)
        }
        if (filtering && visibleTabs.isEmpty() && matchedClosed == 0) {
            b.tabList.addView(TextView(ctx).apply {
                text = "没有匹配的标签页或最近关闭记录"
                minimumHeight = ctx.dpF(48f)
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(ContextCompat.getColor(ctx, R.color.text_hint))
                includeFontPadding = false
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            contentDp += TABS_ROW_DP
        }

        // 会话至少保留一个空白页；「恢复上次标签」仍然要在只有空白页时可见。
        // 搜索时不显示「恢复上次标签」：它与当前查询无关，混在结果里会让人以为命中了。
        val onlyBlank = !filtering &&
            BrowserSession.tabs.size <= 1 && BrowserSession.current()?.url.isNullOrBlank()
        val saved = if (onlyBlank) BrowserSession.savedCount(ctx) else 0
        if (onlyBlank && saved > 0) {
            b.tabList.addView(TextView(ctx).apply {
                text = "恢复上次的 $saved 个标签页"
                minimumHeight = ctx.dpF(48f)
                isFocusable = true
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(ctx.accentTextColor())
                val history = ContextCompat.getDrawable(ctx, R.drawable.mj_ic_history)?.mutate()?.apply {
                    setTint(ctx.accentTextColor())
                    setBounds(0, 0, ctx.dpF(20f), ctx.dpF(20f))
                }
                setCompoundDrawablesRelative(history, null, null, null)
                compoundDrawablePadding = ctx.dpF(14f)
                setPaddingRelative(ctx.dpF(14f), 0, ctx.dpF(8f), 0)
                setBackgroundResource(cn.olfact.core.R.drawable.uikit_ripple_row)
                setOnClickListener {
                    val restored = BrowserSession.restore(ctx)
                    render()
                    syncBrowserUnder()
                    Nav.toast(if (restored > 0) "已恢复 $restored 个标签" else "没有可恢复的标签")
                }
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
            contentDp += TABS_ROW_DP
        }

        // 最近关闭：可随时恢复；无痕与空白标签不会出现在这里。
        val closed = BrowserSession.recentlyClosed.withIndex()
            .filter { (_, item) -> labelMatchesQuery(item.title, item.url, query) }
        if (closed.isNotEmpty()) {
            b.tabList.addView(sectionLabel("最近关闭"))
            contentDp += TABS_SECTION_DP
            closed.forEach { (index, item) ->
                b.tabList.addView(
                    buildClosedRow(item, index),
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                )
                contentDp += TABS_ROW_DP
            }
        }

        lastContentDp = contentDp
        applyPanelHeight()
        b.tabsScroll.post { b.tabsScroll.scrollTo(0, lastScrollY) }
        // 抽屉自带底栏，标签会话一变角标就要跟上（关闭/清空/恢复/新建都不经过返回栈）。
        (activity as? cn.olfact.app.MainActivity)?.refreshBottomBar()
    }

    /**
     * 按内容高度设置抽屉面板比例（Via 实测：两个标签时抽屉只占屏高约 20%）。
     *
     * 比例夹在 [TABS_PANEL_MIN_RATIO]..[TABS_PANEL_MAX_RATIO]；实际像素高度仍由
     * BottomDrawerLayout 的「最小 260dp、不得超过可用高度」夹取，所以横屏/分屏/矮屏
     * 不会出现面板被内容撑出屏幕或高度为 0 的情况，列表在剩余空间里滚动。
     */
    private fun applyPanelHeight() {
        val b = binding ?: return
        if (lastContentDp <= 0f) return
        val density = resources.displayMetrics.density
        // 首帧还没量到高度时用「屏幕高度 - 底栏」估算，布局完成后会由监听再算一次。
        val heightPx = b.tabsDrawer.height.takeIf { it > 0 }
            ?: (resources.displayMetrics.heightPixels - (TABS_BOTTOM_BAR_DP * density).toInt())
        if (heightPx <= 0) return
        val availableDp = heightPx / density
        val desiredDp = TABS_PANEL_BASE_DP + lastContentDp
        val ratio = (desiredDp / availableDp).coerceIn(TABS_PANEL_MIN_RATIO, TABS_PANEL_MAX_RATIO)
        if (kotlin.math.abs(b.tabsDrawer.panelHeightRatio - ratio) > 0.005f) {
            b.tabsDrawer.panelHeightRatio = ratio
            b.tabsDrawer.requestLayout()
        }
    }

    /** 单行标签：站点标识、标题和独立关闭热区。 */
    private fun buildRow(tab: Tab): View {
        val ctx = requireContext()
        val selected = tab.id == BrowserSession.currentId
        val title = tab.title.ifBlank { tab.url.ifBlank { "主页" } }
        val host = hostOfUrl(tab.url)

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.dpF(48f)
            background = ContextCompat.getDrawable(
                ctx,
                if (selected) R.drawable.bg_tab_row_selected else cn.olfact.core.R.drawable.uikit_ripple_row
            )
            isSelected = selected
            isFocusable = true
            setPadding(ctx.dpF(13f), 0, ctx.dpF(4f), 0)
            setOnClickListener { openTab(tab.id) }
            setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                showRowMenu(this, tab)
                true
            }
        }

        row.addView(buildTabIcon(tab, host, selected), LinearLayout.LayoutParams(
            ctx.dpF(22f), ctx.dpF(22f)
        ).apply { marginEnd = ctx.dpF(13f) })

        row.addView(TextView(ctx).apply {
            // 无痕标签在列表里要有可辨认的标记，否则用户分不清哪个窗口不记历史。
            text = if (tab.incognito) "无痕 · $title" else title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(
                if (selected) ctx.accentTextColor() else ContextCompat.getColor(ctx, R.color.text_primary)
            )
            if (selected) setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        // 收小图形，保留 44dp 热区。
        row.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.mj_ic_close)
            imageTintList = ContextCompat.getColorStateList(ctx, R.color.text_secondary)
            contentDescription = "关闭标签：$title"
            isFocusable = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = ContextCompat.getDrawable(ctx, cn.olfact.core.R.drawable.uikit_ripple_row)
            setPadding(ctx.dpF(12f), ctx.dpF(12f), ctx.dpF(12f), ctx.dpF(12f))
            setOnClickListener { closeTab(tab.id) }
        }, LinearLayout.LayoutParams(ctx.dpF(44f), ctx.dpF(44f)))

        return row
    }

    /** 分区标题（最近关闭）。 */
    private fun sectionLabel(text: String): TextView {
        val ctx = requireContext()
        return TextView(ctx).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_hint))
            includeFontPadding = false
            setPadding(ctx.dpF(6f), ctx.dpF(12f), 0, ctx.dpF(4f))
        }
    }

    /**
     * 最近关闭的一行（与普通标签同样的 48dp 单行）：站点标识 + 标题 + 「恢复」。
     * 点击整行恢复为普通标签并切过去（原 index 对应 [BrowserSession.recentlyClosed] 的下标）。
     */
    private fun buildClosedRow(closed: ClosedTab, index: Int): View {
        val ctx = requireContext()
        val host = hostOfUrl(closed.url)
        val title = closed.title.ifBlank { closed.url.ifBlank { "主页" } }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.dpF(48f)
            background = ContextCompat.getDrawable(ctx, cn.olfact.core.R.drawable.uikit_ripple_row)
            isFocusable = true
            setPadding(ctx.dpF(13f), 0, ctx.dpF(4f), 0)
            setOnClickListener { reopenClosed(index) }
        }
        row.addView(buildTabIcon(Tab(0L, closed.url, closed.title), host, selected = false), LinearLayout.LayoutParams(
            ctx.dpF(22f), ctx.dpF(22f)
        ).apply { marginEnd = ctx.dpF(13f) })

        row.addView(TextView(ctx).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        row.addView(TextView(ctx).apply {
            text = "恢复"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ctx.accentTextColor())
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding(ctx.dpF(10f), ctx.dpF(10f), ctx.dpF(8f), ctx.dpF(10f))
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        return row
    }

    /** 从「最近关闭」恢复：重新开普通标签并切过去。 */
    private fun reopenClosed(index: Int) {
        val tab = BrowserSession.reopenClosed(index) ?: return
        openTab(tab.id)
    }

    /**
     * 站点标识：有域名时是一块柔和圆底 + 首字母（同一站点的标签一眼能对上），
     * 空白页 / 非 http 地址退回地球图标；无痕标签在标题行有「无痕 · 」前缀。
     */
    private fun buildTabIcon(tab: Tab, host: String, selected: Boolean): View {
        val ctx = requireContext()
        val size = ctx.dpF(22f)
        val letter = host.removePrefix("www.").firstOrNull { it.isLetterOrDigit() }?.uppercase()
        if (letter == null) {
            return ImageView(ctx).apply {
                setImageResource(R.drawable.orig_tab_globe)
                imageTintList = ContextCompat.getColorStateList(ctx, R.color.text_secondary)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setPadding(ctx.dpF(3f), ctx.dpF(3f), ctx.dpF(3f), ctx.dpF(3f))
            }
        }
        return TextView(ctx).apply {
            text = letter
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(if (selected) ctx.accentTextColor() else ContextCompat.getColor(ctx, R.color.text_secondary))
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            includeFontPadding = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = ctx.dpF(6f).toFloat()
                setColor(ctx.accentSoftColor())
            }
            layoutParams = LinearLayout.LayoutParams(size, size)
        }
    }

    private fun closeTab(id: Long) {
        val wasCurrent = id == BrowserSession.currentId
        BrowserSession.close(id)
        if (wasCurrent) syncBrowserUnder()
        render()
    }

    /** 长按行：不点小叉也能关标签，且能顺手复制地址。 */
    private fun showRowMenu(anchor: View, tab: Tab) {
        val items = buildList {
            add(AnchoredMenu.MenuEntry("关闭标签", R.drawable.orig_tab_close))
            if (BrowserSession.tabs.size > 1) {
                add(AnchoredMenu.MenuEntry("关闭其它标签", R.drawable.orig_tab_close))
            }
            if (tab.url.isNotBlank()) add(AnchoredMenu.MenuEntry("复制链接", R.drawable.ic_copy))
        }
        AnchoredMenu.showEntries(anchor, items, alignEnd = false) { index ->
            when (items.getOrNull(index)?.label) {
                "关闭标签" -> closeTab(tab.id)
                "关闭其它标签" -> {
                    BrowserSession.closeOthers(tab.id)
                    syncBrowserUnder()
                    render()
                }
                "复制链接" -> copyLink(tab.url)
            }
        }
    }

    private fun copyLink(url: String) {
        if (url.isBlank()) return
        val manager = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return Nav.toast("当前系统不支持复制")
        manager.setPrimaryClip(ClipData.newPlainText("url", url))
        Nav.toast("已复制链接")
    }

    override fun onDestroyView() {
        binding?.tabsScroll?.let { lastScrollY = it.scrollY }
        binding = null
        super.onDestroyView()
    }

    private companion object {
        /** 每行标签/最近关闭的高度（dp），与 buildRow 的 minimumHeight 一致。 */
        const val TABS_ROW_DP = 48f
        /** 「最近关闭」分区标题高度（dp）：上下 padding + 12sp 文字。 */
        const val TABS_SECTION_DP = 32f
        /**
         * 面板顶部 18 + 搜索行 44 + 计数 28 + 列表上下 padding 12 + 底部动作 64 + 余量 8。
         */
        const val TABS_PANEL_BASE_DP = 174f
        /** 底栏高度（dp），仅用于首帧高度为 0 时估算可用高度。 */
        const val TABS_BOTTOM_BAR_DP = 54f
        /** 与 BottomDrawerLayout 的原固定值一致：标签很多时最多占内容区 68%。 */
        const val TABS_PANEL_MAX_RATIO = 0.68f
        /** 下限只是防极端小比例；真正的像素下限由 BottomDrawerLayout 的 260dp 兜底。 */
        const val TABS_PANEL_MIN_RATIO = 0.25f
    }
}
