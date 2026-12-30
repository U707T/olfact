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
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.core.uikit.AnchoredMenu
import cn.olfact.core.uikit.accentSoftColor
import cn.olfact.core.uikit.accentTextColor
import cn.olfact.core.uikit.dpF

/**
 * 多窗口列表：对齐原版 `pop_multi_window_text.xml` 的覆盖层。
 *
 * - Via 式半透明底部抽屉：压在内容区上，底栏保留在抽屉外（可继续切标签/回主页）；
 *   抽屉自带底部三个动作（清空 / 新建 / 完成），中间是醒目的圆形「＋」。
 * - 选中标签只 pop 回浏览器并换绑标签（[Nav.switchToTab]），不再 `Nav.root`，
 *   避免每次切标签都把首页与返回栈重建一遍。
 *
 * rc38 多窗口可用性修正（审计 AUD-06 与用户反馈「多窗口不好用」）：
 * 1. 行内分成「站点标识 / 标题 + 域名 / 关闭」三段，标题不再是唯一信息源；
 * 2. 关闭按钮热区 40dp（紧凑样式 36dp），仍与整行点击分离——点偏到行上只会切换标签，
 *    点进按钮区才关闭，不再出现「想关标签却打开了它」；
 * 3. 长按行给「关闭 / 关闭其它 / 复制链接 / 重新加载」快捷菜单，不必为了关一个标签去点小叉；
 * 4. 关闭/新建后保留列表滚动位置（此前 `render()` 重建会把列表弹回顶部）；
 * 5. 顶部显示「N 个标签页」，底部动作条改成「图标 + 文案」的 48dp 热区。
 *
 * 多窗口增强：
 * 6. 顶部搜索框按标题 / 域名实时过滤标签（不重建输入框，焦点与光标不丢）；
 *    过滤结果为空时给出提示，并显示「匹配 X / 共 N 个标签页」；
 * 7. 「最近关闭」区域列出 [BrowserSession.recentlyClosed]，点击即恢复为普通标签；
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

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = FragmentTabsBinding.bind(view)
        binding = b
        b.tabsDrawer.onBack = { closeOverlay() }

        b.tabSearchClear.visibility = if (query.isBlank()) View.GONE else View.VISIBLE
        if (query.isNotBlank()) b.tabSearch.setText(query)
        b.tabSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val next = s?.toString().orEmpty()
                if (next == query) return
                query = next
                b.tabSearchClear.visibility = if (query.isBlank()) View.GONE else View.VISIBLE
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

        b.clearAll.setOnClickListener {
            val count = BrowserSession.tabs.size
            Dialogs.confirm(
                requireContext(), "关闭全部标签", "将关闭 $count 个标签页。",
                danger = true, positiveLabel = "关闭"
            ) {
                BrowserSession.closeAll()
                lastScrollY = 0
                render(keepScroll = false)
                syncBrowserUnder()
            }
        }
        b.newTab.setOnClickListener { openTab(BrowserSession.openBlank(reuseBlank = false).id) }
        b.done.setOnClickListener { closeOverlay() }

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

        render()
    }

    /** 底栏/菜单调用的刷新入口（覆盖层现在不挂底栏，保留给外部调用）。 */
    fun refresh() {
        render()
    }

    /**
     * 抽屉里关掉/清空标签后，底下的浏览器可能还绑在已关闭的标签上：
     * 让它回到当前标签（空白标签会显示内嵌主页），并同步底栏角标。
     */
    private fun syncBrowserUnder() {
        parentFragmentManager.fragments.forEach { fragment ->
            if (fragment is BrowserFragment && fragment.isAdded) fragment.syncToCurrentTab()
        }
        (activity as? cn.olfact.app.MainActivity)?.refreshBottomBar()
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
        // 标签栏样式（原版外观手势「标签栏样式设置」）：图文卡片 / 紧凑列表。
        val compact = cn.olfact.app.data.AppSettings.get(cn.olfact.app.data.K.TAB_STYLE) == "compact"

        val total = BrowserSession.tabs.size
        val filtering = query.isNotBlank()
        val visibleTabs = filterTabs(BrowserSession.tabs, query)
        b.tabsCount.text = when {
            filtering -> "匹配 ${visibleTabs.size} / 共 $total 个标签页"
            total == 1 -> "1 个标签页"
            else -> "$total 个标签页"
        }
        b.tabsCount.visibility = View.VISIBLE

        visibleTabs.forEach { tab ->
            b.tabList.addView(
                buildRow(tab, compact),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = if (compact) ctx.dpF(1f) else ctx.dpF(8f) }
            )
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
        }

        // 会话至少保留一个空白页；「恢复上次标签」仍然要在只有空白页时可见。
        // 搜索时不显示「恢复上次标签」：它与当前查询无关，混在结果里会让人以为命中了。
        val onlyBlank = !filtering &&
            BrowserSession.tabs.size <= 1 && BrowserSession.current()?.url.isNullOrBlank()
        val saved = if (onlyBlank) BrowserSession.savedCount(ctx) else 0
        if (onlyBlank && saved > 0) {
            b.tabList.addView(TextView(ctx).apply {
                text = "恢复上次的 $saved 个标签"
                minimumHeight = ctx.dpF(48f)
                isFocusable = true
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(ctx.accentTextColor())
                setPadding(0, ctx.dpF(10f), 0, ctx.dpF(10f))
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
        }

        // 最近关闭：可随时恢复；无痕与空白标签不会出现在这里。
        val closed = BrowserSession.recentlyClosed.withIndex()
            .filter { (_, item) -> labelMatchesQuery(item.title, item.url, query) }
        if (closed.isNotEmpty()) {
            b.tabList.addView(sectionLabel("最近关闭"))
            closed.forEach { (index, item) ->
                b.tabList.addView(
                    buildClosedRow(item, index, compact),
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = if (compact) ctx.dpF(1f) else ctx.dpF(8f) }
                )
            }
        }

        b.tabsScroll.post { b.tabsScroll.scrollTo(0, lastScrollY) }
        // 抽屉自带底栏，标签会话一变角标就要跟上（关闭/清空/恢复/新建都不经过返回栈）。
        (activity as? cn.olfact.app.MainActivity)?.refreshBottomBar()
    }

    private fun buildRow(tab: Tab, compact: Boolean = false): View {
        val ctx = requireContext()
        val selected = tab.id == BrowserSession.currentId
        val title = tab.title.ifBlank { tab.url.ifBlank { "主页" } }
        val host = hostOfUrl(tab.url)

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // 卡片样式两行文字（标题 + 域名），最小高度 56dp；紧凑样式单行 44dp。
            minimumHeight = if (compact) ctx.dpF(44f) else ctx.dpF(56f)
            background = ContextCompat.getDrawable(
                ctx,
                when {
                    // 紧凑样式去掉卡片底色/圆角，只留 ripple（选中态用标题色区分）。
                    compact -> cn.olfact.core.R.drawable.uikit_ripple_row
                    selected -> R.drawable.bg_tab_card_selected
                    else -> R.drawable.bg_tab_card
                }
            )
            isSelected = selected
            isFocusable = true
            setPadding(if (compact) ctx.dpF(4f) else ctx.dpF(6f), 0, ctx.dpF(2f), 0)
            setOnClickListener { openTab(tab.id) }
            setOnLongClickListener {
                showRowMenu(this, tab)
                true
            }
        }

        row.addView(buildTabIcon(tab, host, compact, selected), LinearLayout.LayoutParams(
            if (compact) ctx.dpF(24f) else ctx.dpF(32f),
            if (compact) ctx.dpF(24f) else ctx.dpF(32f)
        ).apply { marginEnd = ctx.dpF(9f) })

        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        texts.addView(TextView(ctx).apply {
            // 无痕标签在列表里要有可辨认的标记，否则用户分不清哪个窗口不记历史。
            text = if (tab.incognito) "无痕 · $title" else title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (compact) 14f else 15f)
            setTextColor(
                if (selected) ctx.accentTextColor() else ContextCompat.getColor(ctx, R.color.text_primary)
            )
            if (selected) setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        })
        if (!compact) {
            texts.addView(TextView(ctx).apply {
                text = host.ifBlank { if (tab.incognito) "不记录历史与 Cookie" else "主页" }
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(
                    if (selected) ctx.accentTextColor() else ContextCompat.getColor(ctx, R.color.text_hint)
                )
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
                includeFontPadding = false
                setPadding(0, ctx.dpF(2f), 0, 0)
            })
        }
        row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        // 关闭：视觉图标保持 18dp，热区 40dp（紧凑 36dp），与整行点击分开。
        row.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.orig_tab_close)
            imageTintList = ContextCompat.getColorStateList(ctx, R.color.text_secondary)
            contentDescription = "关闭标签：$title"
            isFocusable = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = ContextCompat.getDrawable(ctx, cn.olfact.core.R.drawable.uikit_ripple_row)
            setPadding(ctx.dpF(11f), ctx.dpF(11f), ctx.dpF(11f), ctx.dpF(11f))
            setOnClickListener { closeTab(tab.id) }
        }, LinearLayout.LayoutParams(
            if (compact) ctx.dpF(36f) else ctx.dpF(40f),
            if (compact) ctx.dpF(36f) else ctx.dpF(40f)
        ))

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
     * 最近关闭的一行：站点标识 + 标题/域名 + 「恢复」。
     * 点击整行恢复为普通标签并切过去（原 index 对应 [BrowserSession.recentlyClosed] 的下标）。
     */
    private fun buildClosedRow(closed: ClosedTab, index: Int, compact: Boolean): View {
        val ctx = requireContext()
        val host = hostOfUrl(closed.url)
        val title = closed.title.ifBlank { closed.url.ifBlank { "主页" } }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = if (compact) ctx.dpF(44f) else ctx.dpF(52f)
            background = ContextCompat.getDrawable(ctx, cn.olfact.core.R.drawable.uikit_ripple_row)
            isFocusable = true
            setPadding(ctx.dpF(6f), 0, ctx.dpF(2f), 0)
            setOnClickListener { reopenClosed(index) }
        }
        row.addView(buildTabIcon(Tab(0L, closed.url, closed.title), host, compact, selected = false), LinearLayout.LayoutParams(
            if (compact) ctx.dpF(24f) else ctx.dpF(32f),
            if (compact) ctx.dpF(24f) else ctx.dpF(32f)
        ).apply { marginEnd = ctx.dpF(9f) })

        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        texts.addView(TextView(ctx).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (compact) 14f else 15f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        })
        if (!compact) {
            texts.addView(TextView(ctx).apply {
                text = host
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(ContextCompat.getColor(ctx, R.color.text_hint))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
                includeFontPadding = false
                setPadding(0, ctx.dpF(2f), 0, 0)
            })
        }
        row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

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
    private fun buildTabIcon(tab: Tab, host: String, compact: Boolean, selected: Boolean): View {
        val ctx = requireContext()
        val size = if (compact) ctx.dpF(24f) else ctx.dpF(32f)
        val letter = host.removePrefix("www.").firstOrNull { it.isLetterOrDigit() }?.uppercase()
        if (letter == null) {
            return ImageView(ctx).apply {
                setImageResource(R.drawable.orig_tab_globe)
                imageTintList = ContextCompat.getColorStateList(ctx, R.color.text_secondary)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setPadding(ctx.dpF(4f), ctx.dpF(4f), ctx.dpF(4f), ctx.dpF(4f))
            }
        }
        return TextView(ctx).apply {
            text = letter
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (compact) 12f else 14f)
            setTextColor(if (selected) ctx.accentTextColor() else ContextCompat.getColor(ctx, R.color.text_secondary))
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            includeFontPadding = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = if (compact) ctx.dpF(7f).toFloat() else ctx.dpF(9f).toFloat()
                setColor(ctx.accentSoftColor())
            }
            layoutParams = LinearLayout.LayoutParams(size, size)
        }
    }

    private fun closeTab(id: Long) {
        BrowserSession.close(id)
        render()
        // 关掉最后一个标签时会自动补一个空白页，这里不提示「关完了」。
        val left = BrowserSession.tabs.size
        if (left <= 1 && BrowserSession.current()?.url.isNullOrBlank()) {
            Nav.toast("已关闭全部标签")
        }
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
        AnchoredMenu.showEntries(anchor, items) { index ->
            when (items.getOrNull(index)?.label) {
                "关闭标签" -> closeTab(tab.id)
                "关闭其它标签" -> {
                    BrowserSession.closeOthers(tab.id)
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
}
