package cn.olfact.app.ui

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BookmarkStore
import cn.olfact.app.data.HistoryStore
import cn.olfact.app.data.K
import cn.olfact.app.databinding.FragmentHomeBinding
import cn.olfact.app.link.ClipboardSearch
import cn.olfact.app.link.SearchEngines
import cn.olfact.app.nav.ChromeAware
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.bookmark.BookmarksFragment
import cn.olfact.app.ui.browser.UrlSuggestPopup
import cn.olfact.app.ui.download.DownloadListFragment
import cn.olfact.app.ui.history.HistoryFragment
import cn.olfact.app.ui.settings.SettingsFragment
import cn.olfact.app.ui.settings.pages.ScriptFragment
import cn.olfact.app.ui.tools.ScanActivity
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.uikit.ListRow
import cn.olfact.core.uikit.dpF

/**
 * 首页：插画 + 搜索框 + 4 个快捷入口 + 诗词卡 + 统计卡/壁纸卡 +（有记录时）最近访问。
 *
 * 结构、间距、字号对齐 docs/refs/07-首页.jpg（1280×2772、密度 3x，px÷3=dp）：
 * 白底、搜索框/卡片左右 27dp、卡片 10dp 圆角、统计卡 110dp 高、右侧 1:1 壁纸卡。
 * 统计卡是原版的三行列表（收藏书签 / 文件下载 / 网页插件），不是 2×2 数字格。
 * 原版第 5 个入口「小程序」按需求裁掉，四格按原版圆底尺寸重新等分。
 */
class HomeFragment : Fragment(R.layout.fragment_home), ChromeAware {

    override val showsBottomBar: Boolean = true
    override val barId: String = "home"
    override val barTitle: String = "主页"

    private var binding: FragmentHomeBinding? = null

    private data class Shortcut(val label: String, val icon: Int, val action: () -> Unit)
    private data class Stat(val label: String, val count: () -> Int, val action: () -> Unit)

    private val quotes = listOf(
        "几时能命驾，对酒落花前。" to "贾岛",
        "山中何事？松花酿酒，春水煎茶。" to "张可久",
        "晚来天欲雪，能饮一杯无？" to "白居易",
        "醉后不知天在水，满船清梦压星河。" to "唐珙",
        "人间有味是清欢。" to "苏轼"
    )
    private var quoteIndex = 0
    private var quoteHintShown = false
    private var statsSignature = ""
    private var recentSignature = ""
    private var heroSpaceApplied = false

    private var suggest: UrlSuggestPopup? = null
    private val searchHandler = Handler(Looper.getMainLooper())
    private val searchDebounce = Runnable { openHomeSuggestions() }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = FragmentHomeBinding.bind(view)
        binding = b

        // 首页搜索框现在是真输入框：点一下直接聚焦并弹键盘，提交后才进浏览器。
        // 旧实现「点一下先开一个空白浏览器，再点地址栏」多一步，也容易叠标签。
        b.urlBar.editable = true
        // 原版首页搜索框是空白的：没有左侧 DNS 图标，也没有可见占位文案
        // （「搜索或输入网址」是点开搜索层后的提示，首页空态截图里不显示）。
        // 空态保持空白，聚焦后才显示提示文案，兼顾截图观感与可用性；
        // 整条搜索框补一条无障碍描述，空态也能被读屏识别为搜索入口。
        b.urlBar.setLeadingIconVisible(false)
        b.urlBar.contentDescription = getString(R.string.search_hint)
        b.urlBar.onSubmit = { text ->
            if (text.isNotBlank()) {
                suggest?.dismiss()
                b.urlBar.clearFocusCompat()
                Nav.openBrowser(SearchEngines.urlFor(text), reuseCurrent = true)
            }
        }
        b.urlBar.onActionClick = { openScanner() }
        // 原版首页扫一扫图标比浏览器地址栏那枚小（实测 58px≈19.3dp），离右边框也更远。
        b.urlBar.setActionIcon(R.drawable.home_scan)
        b.urlBar.setActionDescription("扫一扫")
        // UrlBar 内部图标盒尺寸固定（core 组件不改），只在首页这层补 4dp 右内边距，
        // 把扫一扫移到截图里的位置；背景仍铺满整条，描边不受影响。
        b.urlBar.setPadding(0, 0, dp(4), 0)
        b.urlBar.onTextChanged = { text ->
            searchHandler.removeCallbacks(searchDebounce)
            if (text.isNotBlank() && b.urlBar.editor.hasFocus()) {
                searchHandler.postDelayed(searchDebounce, 200)
            } else {
                suggest?.dismiss()
                if (text.isBlank()) showClipboardSuggestion()
            }
        }

        b.urlBar.onEditorFocusChanged = { focused ->
            if (focused) {
                b.urlBar.setHint(getString(R.string.search_hint))
                showClipboardSuggestion()
            } else {
                b.urlBar.setHint("")
                searchHandler.removeCallbacks(searchDebounce)
                suggest?.dismiss()
            }
        }

        // 原版首页插画上方留白约占内容区高度 28%（截图实测），首帧按真实高度算，
        // 不同屏幕高度下保持同一观感，而不是写死一个只在参考机型上对的间距。
        heroSpaceApplied = false
        b.scroll.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View,
                left: Int,
                top: Int,
                right: Int,
                bottom: Int,
                oldLeft: Int,
                oldTop: Int,
                oldRight: Int,
                oldBottom: Int
            ) {
                if (heroSpaceApplied) return
                val height = bottom - top
                if (height <= 0) return
                heroSpaceApplied = true
                applyHeroSpace(height)
            }
        })

        buildShortcuts(b.shortcuts)
        // 关键：签名必须跟着 View 生命周期重置，并且**首次一定强制重建**。
        // HomeFragment 实例会被返回栈保留，但 View 会重建；如果签名还留着、
        // 或容器里刚好是空的，就会留下「统计卡空白、最近访问消失」的首页。
        statsSignature = ""
        recentSignature = ""
        refreshHomeData(force = true)

        b.quoteText.text = quotes[quoteIndex].first
        b.quoteAuthor.text = quotes[quoteIndex].second
        b.quoteCard.setOnClickListener {
            quoteIndex = (quoteIndex + 1) % quotes.size
            b.quoteText.text = quotes[quoteIndex].first
            b.quoteAuthor.text = quotes[quoteIndex].second
            if (!quoteHintShown) {
                quoteHintShown = true
                Nav.toast("点按语录卡可换一句")
            }
        }

        b.recentMore.setOnClickListener { Nav.push(HistoryFragment()) }

        if (arguments?.getBoolean(ARG_FOCUS_SEARCH) == true) {
            b.urlBar.post { focusSearch() }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshHomeData()
    }

    override fun onPause() {
        super.onPause()
        searchHandler.removeCallbacks(searchDebounce)
        suggest?.dismiss()
    }

    /**
     * 统计卡与最近访问：数据签名没变就不重建。
     *
     * [force] = true 时无视签名重建一次（onViewCreated 首次构建用），
     * 另外「容器空了」也视为需要重建，避免任何路径下留下空白卡片。
     */
    private fun refreshHomeData(force: Boolean = false) {
        val b = binding ?: return
        val stats = listOf(
            BookmarkStore.all().size,
            // 「文件下载」统计的是已完成的文件数；把失败/排队中的也算进去会虚高。
            OlfactServices.downloads?.tasks()?.count { it.state == cn.olfact.core.api.DownloadState.DONE } ?: 0,
            OlfactServices.scriptStore?.count() ?: 0
        ).joinToString(",")
        if (force || stats != statsSignature || b.statsCard.childCount == 0) {
            statsSignature = stats
            buildStats(b.statsCard)
        }
        val recent = HistoryStore.recent(3)
        val recentKey = recent.joinToString("|") { it.url + "\u0000" + it.title }
        if (force || recentKey != recentSignature || b.recentList.childCount == 0) {
            recentSignature = recentKey
            renderRecent(b.recentList)
        }
        // 原版空态首页没有「最近访问」这一段：有真实历史时才出现，空态与参考截图一致。
        b.recentSection.visibility = if (recent.isEmpty()) View.GONE else View.VISIBLE
    }

    /** 底栏「刷新」：强制重建统计与最近访问，不用退出页面。 */
    fun refresh() {
        refreshHomeData(force = true)
    }

    /** 原版首页插画上方的留白按内容区高度比例设置（见 [HOME_HERO_TOP_RATIO]）。 */
    private fun applyHeroSpace(contentHeight: Int) {
        val b = binding ?: return
        val spacer = b.heroSpacer
        val lp = spacer.layoutParams ?: return
        lp.height = (contentHeight * HOME_HERO_TOP_RATIO).toInt()
        spacer.layoutParams = lp
    }

    /** 底栏标题胶囊 / 首页搜索入口：把焦点交给搜索框。 */
    fun focusSearch() {
        binding?.urlBar?.focusEditor()
    }

    /** 底栏已经在首页时再点「首页」：回到顶部，而不是重建整页。 */
    fun scrollToTop() {
        binding?.scroll?.smoothScrollTo(0, 0)
    }

    /**
     * 首页搜索建议：复用浏览器地址栏的候选弹层（文本提链 / 搜索 / 历史），
     * 与原版 GlobalSearchPopup 的「输入即给候选」一致。
     */
    private fun openHomeSuggestions() {
        val b = binding ?: return
        val text = b.urlBar.text().trim()
        if (!b.urlBar.editor.hasFocus() || text.isEmpty()) {
            suggest?.dismiss()
            return
        }
        suggestFor(b).show(text)
    }

    /** 原版「搜索自动提取剪贴板」：只在首页搜索框为空且拿到焦点时展示一条候选。 */
    private fun showClipboardSuggestion() {
        val b = binding ?: return
        if (b.urlBar.text().isNotBlank() || !b.urlBar.editor.hasFocus()) return
        if (!AppSettings.get(K.SEARCH_CLIPBOARD)) return
        val clip = readClipboardText() ?: return
        suggestFor(b).show("", clipboard = clip)
    }

    private fun readClipboardText(): String? = runCatching {
        val manager = requireContext().getSystemService(android.content.ClipboardManager::class.java)
            ?: return@runCatching null
        val clip = manager.primaryClip ?: return@runCatching null
        if (clip.itemCount <= 0) return@runCatching null
        ClipboardSearch.normalize(clip.getItemAt(0).coerceToText(requireContext())?.toString())
    }.getOrNull()

    private fun suggestFor(b: FragmentHomeBinding): UrlSuggestPopup {
        suggest?.let { return it }
        return UrlSuggestPopup(requireActivity(), b.urlBar).apply {
            onOpen = { url ->
                b.urlBar.clearFocusCompat()
                dismiss()
                Nav.openBrowser(url, reuseCurrent = true)
            }
            onOpenAll = { list ->
                b.urlBar.clearFocusCompat()
                dismiss()
                list.drop(1).forEach {
                    // 从无痕标签发起时必须继承无痕，不能把其余链接变成会写历史和会话的普通标签。
                    cn.olfact.app.data.BrowserSession.openDerived(
                        cn.olfact.app.data.BrowserSession.currentId, it.url, selectNew = false
                    )
                }
                list.firstOrNull()?.let { Nav.openBrowser(it.url, reuseCurrent = true) }
                (activity as? cn.olfact.app.MainActivity)?.refreshBottomBar()
            }
            onSearch = {
                b.urlBar.clearFocusCompat()
                dismiss()
                Nav.openBrowser(SearchEngines.searchUrlFor(it), reuseCurrent = true)
            }
        }.also { suggest = it }
    }

    private fun openScanner() {
        suggest?.dismiss()
        runCatching { startActivity(Intent(requireContext(), ScanActivity::class.java)) }
            .onFailure { Nav.toast("相机不可用：${it.message}") }
    }

    /**
     * 原版首页快捷入口：47dp 圆图标（矢量内圆占 172/192，实测圆约 42dp）+ 12sp 文字，
     * 四格等分、整行左右 10dp。原版第 5 格「小程序」已裁掉，四格仍按原版圆底尺寸居中排布。
     */
    private fun buildShortcuts(container: LinearLayout) {
        val items = listOf(
            // 截图里「书签」是白色描边星，不是安装包 home_bookmark2 的灯泡；
            // 星形沿用原版 ic_action_collect 几何，见 drawable/home_shortcut_bookmark.xml。
            Shortcut("书签", R.drawable.home_shortcut_bookmark) { Nav.push(BookmarksFragment()) },
            Shortcut("下载", R.drawable.home_download) { Nav.push(DownloadListFragment()) },
            Shortcut("历史", R.drawable.home_history2) { Nav.push(HistoryFragment()) },
            Shortcut("设置", R.drawable.home_setting) { Nav.push(SettingsFragment()) }
        )
        container.removeAllViews()
        val ctx = requireContext()
        val iconPx = resources.getDimensionPixelSize(R.dimen.home_shortcut_icon_size)
        val labelPx = resources.getDimension(R.dimen.home_shortcut_text)
        val labelGapPx = resources.getDimensionPixelSize(R.dimen.home_shortcut_label_gap)
        items.forEach { item ->
            val cell = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                minimumHeight = dp(48)
                isFocusable = true
                contentDescription = item.label
                background = ContextCompat.getDrawable(ctx, R.drawable.bg_home_ripple)
                setOnClickListener { item.action() }
                addView(ImageView(ctx).apply {
                    setImageResource(item.icon)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(iconPx, iconPx))
                addView(TextView(ctx).apply {
                    text = item.label
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, labelPx)
                    setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = labelGapPx })
            }
            container.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    /** 原版统计卡：三行「标签：数字 + 箭头」，和右侧 1:1 壁纸卡等高（110dp）。 */
    private fun buildStats(container: LinearLayout) {
        container.removeAllViews()
        val ctx = requireContext()
        val stats = listOf(
            Stat("收藏书签", { BookmarkStore.all().size }) { Nav.push(BookmarksFragment()) },
            Stat("文件下载", {
                OlfactServices.downloads?.tasks()
                    ?.count { it.state == cn.olfact.core.api.DownloadState.DONE } ?: 0
            }) { Nav.push(DownloadListFragment()) },
            Stat("网页插件", { OlfactServices.scriptStore?.count() ?: 0 }) { Nav.push(ScriptFragment()) }
        )
        val textPx = resources.getDimension(R.dimen.home_stats_text)
        val chevronPx = resources.getDimensionPixelSize(R.dimen.home_stats_chevron)
        val padStart = resources.getDimensionPixelSize(R.dimen.home_stats_padding_start)
        val padEnd = resources.getDimensionPixelSize(R.dimen.home_stats_padding_end)
        stats.forEach { stat ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                isFocusable = true
                isClickable = true
                setPadding(padStart, 0, padEnd, 0)
                background = ContextCompat.getDrawable(ctx, R.drawable.bg_home_ripple)
                addView(TextView(ctx).apply {
                    text = "${stat.label}：${stat.count()}"
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, textPx)
                    setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(ImageView(ctx).apply {
                    // 原版 item_shortcut_data 的行尾箭头是 ic_arrow_right（#575B66 @80%），
                    // 比 core 的 chevron 更细、颜色更浅。
                    setImageResource(R.drawable.home_chevron)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(chevronPx, chevronPx))
                setOnClickListener { stat.action() }
            }
            container.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            ))
        }
    }

    private fun renderRecent(container: LinearLayout) {
        container.removeAllViews()
        val recent = HistoryStore.recent(3)
        val ctx = requireContext()
        if (recent.isEmpty()) {
            container.addView(TextView(ctx).apply {
                text = "还没有浏览记录，去地址栏输入点什么吧"
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                setPadding(dp(16), dp(14), dp(16), dp(14))
            })
            return
        }
        recent.forEachIndexed { index, entry ->
            if (index > 0) container.addView(divider(ctx))
            container.addView(ListRow(ctx).apply {
                title = entry.title
                subtitle = entry.url
                setIcon(R.drawable.ic_globe)
                onRowClick = { Nav.openBrowser(entry.url, reuseCurrent = true) }
            })
        }
    }

    private fun divider(ctx: android.content.Context) = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
            marginStart = dp(52)
        }
        setBackgroundColor(ContextCompat.getColor(ctx, R.color.divider))
    }

    private fun dp(v: Int) = requireContext().dpF(v.toFloat())

    override fun onDestroyView() {
        searchHandler.removeCallbacks(searchDebounce)
        suggest?.dismiss()
        suggest = null
        binding = null
        super.onDestroyView()
    }

    companion object {
        private const val ARG_FOCUS_SEARCH = "focus_search"
        /** 首页插画上方留白占内容区高度的比例：截图 793px 留白 / 约 2437px 内容区 ≈ 0.28。 */
        private const val HOME_HERO_TOP_RATIO = 0.28f

        fun newInstance(focusSearch: Boolean = false) = HomeFragment().apply {
            arguments = Bundle().apply { putBoolean(ARG_FOCUS_SEARCH, focusSearch) }
        }
    }
}
