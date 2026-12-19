package cn.olfact.app.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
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
import cn.olfact.app.data.HomeShortcutStore
import cn.olfact.app.data.HomeWallpaperStore
import cn.olfact.app.data.K
import cn.olfact.app.databinding.FragmentHomeBinding
import cn.olfact.app.link.ClipboardSearch
import cn.olfact.app.link.SearchEngines
import cn.olfact.app.nav.ChromeAware
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.bookmark.BookmarksFragment
import cn.olfact.app.ui.browser.UrlSuggestPopup
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.app.ui.download.DownloadListFragment
import cn.olfact.app.ui.history.HistoryFragment
import cn.olfact.app.ui.settings.SettingsFragment
import cn.olfact.app.ui.settings.pages.ScriptFragment
import cn.olfact.app.ui.shortcut.HomeShortcutDialog
import cn.olfact.app.ui.tools.ScanActivity
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.home.HomeShortcut
import cn.olfact.core.home.HomeShortcutCodec
import cn.olfact.core.home.HomeShortcutType
import cn.olfact.core.home.IconPalette
import cn.olfact.core.uikit.ListRow
import cn.olfact.core.uikit.dpF
import java.io.File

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

    /** 壁纸位图缓存：key = 路径 + mtime；同一张图反复 onResume 不重复解码。 */
    private var cachedWallpaperKey: String? = null
    private var cachedWallpaper: Bitmap? = null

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
        buildExtraShortcuts(b.extraShortcuts)
        applyWallpaper()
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

        b.recentMore.setOnClickListener { Nav.pushOverlay(HistoryFragment()) }

        if (arguments?.getBoolean(ARG_FOCUS_SEARCH) == true) {
            b.urlBar.post { focusSearch() }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshHomeData()
        // 设置页改完壁纸/图标颜色返回首页立即生效（P1-13 验收点）；快捷方式也可能被清理，一并重建。
        applyWallpaper()
        rebuildShortcuts()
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
     * 一个快捷入口的渲染描述。
     *
     * [fullColorRes] 是原版彩色矢量（自带圆底 + 白色字形），只在「图标颜色=默认」时使用，
     * 保证默认首页与 docs/refs/07 完全一致；一旦用户设了图标颜色，就改用
     * 「GradientDrawable 圆底 + [glyphRes] 单色字形」重绘，颜色才真的能生效。
     */
    private data class ShortcutCell(
        val label: String,
        val glyphRes: Int,
        val fullColorRes: Int?,
        val circleColor: Int,
        val onLongClick: (() -> Unit)? = null,
        val iconUrl: String = "",
        /** 必须放最后：内置入口用尾随 lambda 构造（`ShortcutCell(...) { 打开页面 }`）。 */
        val action: () -> Unit
    )

    /**
     * 原版首页快捷入口：47dp 圆图标 + 12sp 文字，一行 5 格等分（参考截图 07 的 5 个圆），
     * 行左右 10dp。旧实现只给自定义入口留了 1 个位置（用塞进同一行的第 5 格“添加”占位），
     * 第 2 个就被 `MAX_CUSTOM = 1` 拒绝；现在按原版 5 列流式网格排，新增多个会换到下一行。
     *
     * 「默认」样式进圆形网格；「统计 / 诗词」样式在下方按原版整行卡片渲染（见 [buildExtraShortcuts]）。
     * 「添加」格子始终保留，点开原版同款单页「编辑快捷方式」弹窗。
     */
    private fun buildShortcuts(container: LinearLayout) {
        container.removeAllViews()
        val ctx = requireContext()
        val palette = HomeWallpaperStore.iconPalette(ctx)
        val customs = HomeShortcutStore.all(ctx)
        val cells = ArrayList<ShortcutCell>()
        // 截图里「书签」是白色描边星，不是安装包 home_bookmark2 的灯泡；
        // 星形沿用原版 ic_action_collect 几何，见 drawable/home_shortcut_bookmark.xml。
        cells.add(
            ShortcutCell("书签", R.drawable.ic_star, R.drawable.home_shortcut_bookmark, HomeWallpaperStore.circleColor(0)) {
                Nav.pushOverlay(BookmarksFragment())
            }
        )
        cells.add(
            ShortcutCell("下载", R.drawable.ic_download, R.drawable.home_download, HomeWallpaperStore.circleColor(1)) {
                Nav.pushOverlay(DownloadListFragment())
            }
        )
        cells.add(
            ShortcutCell("历史", R.drawable.ic_history, R.drawable.home_history2, HomeWallpaperStore.circleColor(2)) {
                Nav.pushOverlay(HistoryFragment())
            }
        )
        cells.add(
            ShortcutCell("设置", R.drawable.ic_settings, R.drawable.home_setting, HomeWallpaperStore.circleColor(3)) {
                Nav.pushOverlay(SettingsFragment())
            }
        )
        var customOrdinal = 0
        customs.forEach { shortcut ->
            if (HomeShortcutType.normalize(shortcut.type) != HomeShortcutType.DEFAULT) return@forEach
            val index = customOrdinal++
            val iconUrl = if (shortcut.icon.startsWith("http", true)) shortcut.icon else ""
            val colorIcon = HomeShortcutCodec.colorArgb(shortcut.icon)
            cells.add(
                ShortcutCell(
                    label = shortcut.name,
                    glyphRes = when {
                        colorIcon != null || iconUrl.isNotEmpty() -> R.drawable.ic_globe
                        else -> HomeWallpaperStore.builtinIconRes(shortcut.icon)
                    },
                    fullColorRes = null,
                    circleColor = colorIcon ?: HomeWallpaperStore.circleColor(4 + index),
                    action = {
                        val folder = HomeShortcutCodec.folderPath(shortcut.url)
                        if (folder != null) {
                            requireContext().getSharedPreferences("bookmark_ui", android.content.Context.MODE_PRIVATE)
                                .edit().putString("bookmarkSelectedGroup", folder).apply()
                            Nav.pushOverlay(BookmarksFragment())
                        } else {
                            Nav.openBrowser(shortcut.url, reuseCurrent = true)
                        }
                    },
                    onLongClick = { showShortcutActions(shortcut) },
                    iconUrl = iconUrl
                )
            )
        }
        // 还没到上限时补一个「添加」格子：这是原版「新增快捷方式」在首页上的入口。
        if (customs.size < HomeShortcutCodec.MAX_CUSTOM) {
            cells.add(
                ShortcutCell(
                    label = "添加",
                    glyphRes = R.drawable.ic_plus,
                    fullColorRes = null,
                    circleColor = HomeWallpaperStore.circleColor(6),
                    action = { HomeShortcutDialog.show(requireContext(), existing = null) { rebuildShortcuts() } }
                )
            )
        }

        val iconPx = resources.getDimensionPixelSize(R.dimen.home_shortcut_icon_size)
        val labelPx = resources.getDimension(R.dimen.home_shortcut_text)
        val labelGapPx = resources.getDimensionPixelSize(R.dimen.home_shortcut_label_gap)
        val columns = HOME_SHORTCUT_COLUMNS
        var rowStart = 0
        var rowIndex = 0
        while (rowStart < cells.size) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                isBaselineAligned = false
            }
            for (column in 0 until columns) {
                val spec = cells.getOrNull(rowStart + column)
                if (spec == null) {
                    // 最后一行不满时用等宽空白占位，避免剩余入口被拉宽偏离原版列距。
                    row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
                    continue
                }
                val cell = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    minimumHeight = dp(48)
                    isFocusable = true
                    contentDescription = spec.label
                    background = ContextCompat.getDrawable(ctx, R.drawable.bg_home_ripple)
                    setOnClickListener { spec.action() }
                    spec.onLongClick?.let { longPress ->
                        setOnLongClickListener {
                            longPress()
                            true
                        }
                    }
                    addView(shortcutIconView(ctx, spec, palette, iconPx), LinearLayout.LayoutParams(iconPx, iconPx))
                    addView(TextView(ctx).apply {
                        text = spec.label
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, labelPx)
                        setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                        gravity = Gravity.CENTER
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    }, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = labelGapPx })
                }
                row.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            container.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = if (rowIndex == 0) 0 else dp(8) })
            rowStart += columns
            rowIndex++
        }
    }

    /**
     * 原版「统计 / 诗词」样式（`ShortcutTypeEnum.DATA/POETRY`）：整行卡片，而不是圆形入口。
     * 首页固定的诗词/统计区保留；这里追加的是用户自己建的该类快捷方式，和原版一样可长按改/删。
     */
    private fun buildExtraShortcuts(host: LinearLayout) {
        host.removeAllViews()
        val ctx = requireContext()
        val extras = HomeShortcutStore.all(ctx).filter {
            HomeShortcutType.normalize(it.type) != HomeShortcutType.DEFAULT
        }
        host.visibility = if (extras.isEmpty()) View.GONE else View.VISIBLE
        extras.forEachIndexed { index, shortcut ->
            val margin = dp(if (index == 0) 14 else 8)
            val card = when (HomeShortcutType.normalize(shortcut.type)) {
                HomeShortcutType.POETRY -> buildPoetryShortcut(ctx, shortcut)
                else -> buildDataShortcut(ctx, shortcut)
            }
            host.addView(card, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = margin
                marginStart = resources.getDimensionPixelSize(R.dimen.home_content_margin)
                marginEnd = resources.getDimensionPixelSize(R.dimen.home_content_margin)
            })
        }
    }

    private fun buildPoetryShortcut(ctx: android.content.Context, shortcut: HomeShortcut): View {
        val card = android.widget.FrameLayout(ctx).apply {
            minimumHeight = resources.getDimensionPixelSize(R.dimen.home_quote_height)
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_home_card)
            foreground = ContextCompat.getDrawable(ctx, R.drawable.bg_home_ripple)
            isClickable = true
            isFocusable = true
            val pad = resources.getDimensionPixelSize(R.dimen.home_card_padding)
            setPadding(pad, pad, pad, pad)
        }
        card.addView(TextView(ctx).apply {
            text = shortcut.name.ifBlank { quotes[quoteIndex].first }
            setTextSize(
                android.util.TypedValue.COMPLEX_UNIT_PX,
                resources.getDimension(R.dimen.home_quote_text)
            )
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        card.addView(TextView(ctx).apply {
            text = shortcut.url.ifBlank { quotes[quoteIndex].second }
            setTextSize(
                android.util.TypedValue.COMPLEX_UNIT_PX,
                resources.getDimension(R.dimen.home_quote_author_text)
            )
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            maxLines = 1
        }, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.BOTTOM or Gravity.END })
        card.setOnClickListener { showPoetryActions(shortcut) }
        attachLongClick(card) { showShortcutActions(shortcut) }
        return card
    }

    private fun showPoetryActions(shortcut: HomeShortcut) {
        val ctx = requireContext()
        val text = shortcut.name.ifBlank { quotes[quoteIndex].first } + "\n" + shortcut.url
        Dialogs.confirm(ctx, "诗词", text, positiveLabel = "复制") {
            val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("poetry", text))
            Nav.toast("已复制")
        }
    }

    private fun buildDataShortcut(
        ctx: android.content.Context,
        shortcut: HomeShortcut
    ): View {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = resources.getDimensionPixelSize(R.dimen.home_stats_height)
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_home_card)
        }
        buildStats(card)
        attachLongClick(card) { showShortcutActions(shortcut) }
        return card
    }

    /** 给一个容器及其所有子 View 挂同一个长按（统计卡的各行自己消费点击，不消费长按）。 */
    private fun attachLongClick(view: View, action: () -> Unit) {
        view.setOnLongClickListener {
            action()
            true
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) attachLongClick(view.getChildAt(i), action)
        }
    }

    /**
     * 渲染一个圆形图标。
     *
     * 三条分支：
     * - 默认配色 + 内置入口：直接用原版彩色矢量（与截图一致，零改动）；
     * - 设了图标颜色 / 自定义入口：圆底 + 单色字形，圆底色与字形色由 [palette] 决定；
     * - 自定义入口配置了网络图标：异步下载后圆角裁切显示，失败保留默认地球字形。
     */
    private fun shortcutIconView(
        ctx: android.content.Context,
        spec: ShortcutCell,
        palette: IconPalette?,
        iconPx: Int
    ): ImageView {
        val view = ImageView(ctx).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        if (palette == null && spec.fullColorRes != null && spec.iconUrl.isEmpty()) {
            view.setImageResource(spec.fullColorRes)
            return view
        }
        val circle = palette?.circleArgb ?: spec.circleColor
        val glyph = palette?.glyphArgb ?: Color.WHITE
        view.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(circle)
        }
        // 圆底 outline 让网络图标按圆形裁切；字形图标的内边距保证不贴边。
        view.clipToOutline = true
        if (spec.iconUrl.isNotEmpty()) {
            view.scaleType = ImageView.ScaleType.CENTER_CROP
            view.tag = spec.iconUrl
            view.setImageResource(R.drawable.ic_globe)
            loadIconAsync(spec.iconUrl, view)
            return view
        }
        view.setPadding(iconPx * 26 / 100, iconPx * 26 / 100, iconPx * 26 / 100, iconPx * 26 / 100)
        view.imageTintList = ColorStateList.valueOf(glyph)
        view.setImageResource(spec.glyphRes)
        return view
    }

    /** 网络图标：只缓存内存位图（几十 KB 级），下载失败静默保留默认字形。 */
    private fun loadIconAsync(url: String, view: ImageView) {
        iconCache[url]?.let {
            view.setImageBitmap(it)
            return
        }
        Thread {
            val bitmap = runCatching {
                val connection = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 5_000
                    readTimeout = 5_000
                    setRequestProperty("User-Agent", "olfact-android")
                }
                try {
                    connection.inputStream.use { BitmapFactory.decodeStream(it) }
                } finally {
                    runCatching { connection.disconnect() }
                }
            }.getOrNull()
            if (bitmap == null) return@Thread
            iconCache[url] = bitmap
            Handler(Looper.getMainLooper()).post {
                if (view.tag == url) view.setImageBitmap(bitmap)
            }
        }.apply { isDaemon = true }.start()
    }

    /** 长按自定义快捷方式：编辑 / 删除。 */
    private fun showShortcutActions(shortcut: HomeShortcut) {
        val ctx = requireContext()
        Dialogs.choose(ctx, shortcut.name, listOf("编辑", "删除"), 0) { index ->
            if (index == 0) {
                HomeShortcutDialog.show(ctx, existing = shortcut) { rebuildShortcuts() }
            } else {
                Dialogs.confirm(
                    ctx,
                    "删除快捷方式",
                    "删除「${shortcut.name}」？",
                    danger = true,
                    positiveLabel = "删除"
                ) {
                    if (HomeShortcutStore.remove(ctx, shortcut.id)) rebuildShortcuts() else Nav.toast("删除失败")
                }
            }
        }
    }

    /** 快捷方式变更后只重建这一行，不重绘整页（保住滚动位置与输入框状态）。 */
    private fun rebuildShortcuts() {
        binding?.let {
            buildShortcuts(it.shortcuts)
            buildExtraShortcuts(it.extraShortcuts)
        }
    }

    /**
     * 应用主页壁纸（P1-13）：默认模式完全不动原版观感；
     * 自定义/随机模式把图片铺在根 FrameLayout 上，并更新右侧 1:1 壁纸卡。
     *
     * 首页在 onResume 调用一次，所以设置页改完返回立即生效（验收标准）。
     */
    private fun applyWallpaper() {
        val b = binding ?: return
        val ctx = requireContext()
        val file = HomeWallpaperStore.activeWallpaper(ctx)
        if (file == null) {
            cachedWallpaperKey = null
            cachedWallpaper = null
            b.wallpaper.setImageDrawable(null)
            b.wallpaper.visibility = View.GONE
            b.wallpaperScrim.visibility = View.GONE
            b.scenery.setImageResource(R.drawable.home_scenery)
            return
        }
        val key = "${file.absolutePath}:${file.lastModified()}"
        val bitmap = if (key == cachedWallpaperKey) {
            cachedWallpaper
        } else {
            decodeWallpaper(file)
        }
        if (bitmap == null) {
            // 图片损坏/被删：退回默认首页，绝不显示一块黑。
            b.wallpaper.setImageDrawable(null)
            b.wallpaper.visibility = View.GONE
            b.wallpaperScrim.visibility = View.GONE
            b.scenery.setImageResource(R.drawable.home_scenery)
            return
        }
        cachedWallpaperKey = key
        cachedWallpaper = bitmap
        b.wallpaper.setImageBitmap(bitmap)
        b.wallpaper.visibility = View.VISIBLE
        b.wallpaperScrim.visibility = View.VISIBLE
        b.scenery.setImageBitmap(bitmap)
    }

    /** 按屏幕高度降采样解码：壁纸动辄 4000px 宽，原图直接解码在低端机上会 OOM。 */
    private fun decodeWallpaper(file: File): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val targetHeight = resources.displayMetrics.heightPixels.coerceAtLeast(1)
        var sample = 1
        while (bounds.outHeight / (sample * 2) >= targetHeight) sample *= 2
        BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()

    /** 原版统计卡：三行「标签：数字 + 箭头」，和右侧 1:1 壁纸卡等高（110dp）。 */
    private fun buildStats(container: LinearLayout) {
        container.removeAllViews()
        val ctx = requireContext()
        val stats = listOf(
            Stat("收藏书签", { BookmarkStore.all().size }) { Nav.pushOverlay(BookmarksFragment()) },
            Stat("文件下载", {
                OlfactServices.downloads?.tasks()
                    ?.count { it.state == cn.olfact.core.api.DownloadState.DONE } ?: 0
            }) { Nav.pushOverlay(DownloadListFragment()) },
            Stat("网页插件", { OlfactServices.scriptStore?.count() ?: 0 }) { Nav.pushOverlay(ScriptFragment()) }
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
        /** 原版 6.82 首页一行 5 个圆形入口（参考截图 07）；自定义项超过时换行继续排。 */
        private const val HOME_SHORTCUT_COLUMNS = 5

        /** 自定义入口的网络图标位图缓存（线程安全：后台线程写入、主线程读取）。 */
        private val iconCache = java.util.concurrent.ConcurrentHashMap<String, Bitmap>()

        fun newInstance(focusSearch: Boolean = false) = HomeFragment().apply {
            arguments = Bundle().apply { putBoolean(ARG_FOCUS_SEARCH, focusSearch) }
        }
    }
}
