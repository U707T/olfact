package cn.olfact.app.ui

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BookmarkStore
import cn.olfact.app.data.HistoryStore
import cn.olfact.app.data.HomeLayoutStore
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.app.ui.download.DownloadListFragment
import cn.olfact.app.ui.history.HistoryFragment
import cn.olfact.app.ui.settings.SettingsFragment
import cn.olfact.app.ui.settings.pages.ScriptFragment
import cn.olfact.app.ui.shortcut.HomeShortcutDialog
import cn.olfact.app.ui.shortcut.ShortcutIconLoader
import cn.olfact.app.ui.tools.ScanActivity
import cn.olfact.app.ui.tools.WallpaperFragment
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.home.HomeShortcut
import cn.olfact.core.home.HomeShortcutCodec
import cn.olfact.core.home.HomeShortcutType
import cn.olfact.core.home.HomeWallpaper
import cn.olfact.core.home.IconPalette
import cn.olfact.core.uikit.ListRow
import cn.olfact.core.uikit.dpF
import cn.olfact.player.MediaKind
import cn.olfact.player.PlaybackIntents
import cn.olfact.player.PlaybackSource
import java.io.File

/**
 * 首页：插画 + 搜索框 + 4 个固定的圆形入口 + 诗词卡 + 统计卡/壁纸卡
 * + 统计卡下方的自定义快捷方式 +（有记录时）最近访问。
 *
 * 结构、间距、字号对齐原版 6.82 真机证据（`.audit/olfact-full-20261221/device-ui-inventory.md`
 * §1、§7；截图 `.tools/olfact-adb/original-ui-20261221/01-home-portrait.png`）：
 * 白底、搜索框/卡片左右 27dp、卡片 10dp 圆角、统计卡 110dp 高、右侧 1:1 壁纸卡。
 * 统计卡是原版的三行列表（收藏书签 / 文件下载 / 网页插件），不是 2×2 数字格。
 *
 * 与原版对齐的三处结构性改动（本轮）：
 * 1. 顶部圆网格固定 4 个高频入口：书签 / 下载 / 历史 / 设置；小程序是无效等价入口，已移除；
 * 2. 自定义快捷方式排在**统计卡/壁纸卡下方**、左起第一格，4 列圆网格；
 * 3. 长按任一圆入口 / 诗词卡 / 统计卡 / 壁纸卡 / 自定义项进入编辑态（原版 `04`）：
 *    每项左上角 18dp 黑色圆形 ×，底部居中绿色「＋」与「恢复默认布局」；固定项 × 写入
 *    [HomeLayoutStore] 的隐藏集合，自定义项 × 直接删除。
 *
 * 首页搜索框长按 = 原版 `03` 的 6 项壁纸菜单（本地音视频 / 设置壁纸 / 在线壁纸 /
 * 图标颜色 / 壁纸管理 / 清除壁纸）。
 */
class HomeFragment : Fragment(R.layout.fragment_home), ChromeAware {

    override val showsBottomBar: Boolean = true
    override val barId: String = "home"
    override val barTitle: String = "主页"

    private var binding: FragmentHomeBinding? = null
    // pushOverlay 用 add，面板关闭后首页不会再次收到 onResume。
    private val stackWatcher = FragmentManager.OnBackStackChangedListener {
        if (isResumed && parentFragmentManager.findFragmentById(id) === this) refresh()
    }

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

    /** 编辑态（原版 `04`）：只有为 true 时才渲染 × 角标与底部「＋」。 */
    private var editing = false
    private var editHintShown = false
    private var editBackCallback: OnBackPressedCallback? = null

    /** 搜索框长按菜单（原版 `03`）；同一时间只留一个。 */
    private var searchMenu: PopupWindow? = null

    /** 壁纸位图缓存：key = 路径 + mtime；同一张图反复 onResume 不重复解码。 */
    private var cachedWallpaperKey: String? = null
    private var cachedWallpaper: Bitmap? = null

    private var suggest: UrlSuggestPopup? = null
    private val searchHandler = Handler(Looper.getMainLooper())
    private val searchDebounce = Runnable { openHomeSuggestions() }

    /** 「本地音视频」：系统文件选择器（video 与 audio 两类），选中后交给内置播放器。 */
    private val pickLocalMedia = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) openLocalMedia(uri)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = FragmentHomeBinding.bind(view)
        binding = b
        editing = false
        parentFragmentManager.addOnBackStackChangedListener(stackWatcher)

        // 首页搜索框现在是真输入框：点一下直接聚焦并弹键盘，提交后才进浏览器。
        // 旧实现「点一下先开一个空白浏览器，再点地址栏」多一步，也容易叠标签。
        b.urlBar.editable = true
        // 首页搜索框不显示左侧 DNS 图标；保留轻量占位提示，避免一块空白输入框让人不知道怎么用。
        b.urlBar.setLeadingIconVisible(false)
        b.urlBar.setHint(getString(R.string.search_hint))
        b.urlBar.contentDescription = getString(R.string.search_hint)
        b.urlBar.onSubmit = { text ->
            if (text.isNotBlank()) {
                suggest?.dismiss()
                b.urlBar.clearFocusCompat()
                Nav.openBrowser(SearchEngines.urlFor(text), reuseCurrent = true)
            }
        }
        b.urlBar.onActionClick = { openScanner() }
        b.urlBar.setActionIcon(R.drawable.home_scan)
        b.urlBar.setActionDescription("扫一扫")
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
                showClipboardSuggestion()
            } else {
                searchHandler.removeCallbacks(searchDebounce)
                suggest?.dismiss()
            }
        }

        // 原版 `03`：长按搜索框弹 6 项壁纸菜单。首页搜索框是真 EditText，长按默认会走
        // 文本选择/粘贴菜单；这里把 EditText 与整条搜索框的长按都接管掉（返回 true 即消费）。
        val longPress: View.OnLongClickListener = View.OnLongClickListener {
            showSearchLongPressMenu()
            true
        }
        b.urlBar.setOnLongClickListener(longPress)
        b.urlBar.editor.isLongClickable = true
        b.urlBar.editor.setOnLongClickListener(longPress)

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

        applyWallpaper()
        // 关键：签名必须跟着 View 生命周期重置，并且**首次一定强制重建**。
        // HomeFragment 实例会被返回栈保留，但 View 会重建；如果签名还留着、
        // 或容器里刚好是空的，就会留下「统计卡空白、最近访问消失」的首页。
        statsSignature = ""
        recentSignature = ""
        rebuildHome()

        b.quoteText.text = quotes[quoteIndex].first
        b.quoteAuthor.text = quotes[quoteIndex].second
        b.quoteCard.setOnClickListener {
            // 编辑态点卡片不执行原动作（换一句）；× 角标负责移除。
            if (editing) return@setOnClickListener
            quoteIndex = (quoteIndex + 1) % quotes.size
            b.quoteText.text = quotes[quoteIndex].first
            b.quoteAuthor.text = quotes[quoteIndex].second
            if (!quoteHintShown) {
                quoteHintShown = true
                Nav.toast("点按语录卡可换一句")
            }
        }
        b.quoteCard.setOnLongClickListener {
            enterEditMode()
            true
        }
        b.statsCard.setOnLongClickListener {
            enterEditMode()
            true
        }
        b.scenery.setOnLongClickListener {
            enterEditMode()
            true
        }

        b.recentMore.setOnClickListener { Nav.pushOverlay(HistoryFragment()) }

        // 编辑态底栏：底部居中绿色「＋」新增快捷方式；「恢复默认布局」只清隐藏集合。
        b.editAdd.setOnClickListener {
            HomeShortcutDialog.show(requireContext(), existing = null) { rebuildHome() }
        }
        b.editReset.setOnClickListener { restoreDefaultLayout() }
        b.editDone.setOnClickListener { exitEditMode() }

        // 点空白退出编辑态：卡片之间的空白由这一层接点击。
        b.homeContent.setOnClickListener { if (editing) exitEditMode() }
        // 内容不满一屏时 homeContent 之下还有大片空白：把退出编辑态的点击挂到滚动容器上，
        // 否则用户点底部空白没反应，只能按返回键（审计 2026-12-22 P3）。
        b.scroll.setOnClickListener { if (editing) exitEditMode() }
        val editFromBlank = View.OnLongClickListener { enterEditMode(); true }
        b.homeContent.setOnLongClickListener(editFromBlank)
        b.scroll.setOnLongClickListener(editFromBlank)

        // 返回键先退编辑态，而不是直接离开首页。
        val callback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                exitEditMode()
            }
        }
        editBackCallback = callback
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, callback)

        if (arguments?.getBoolean(ARG_FOCUS_SEARCH) == true) {
            b.urlBar.post { focusSearch() }
        }
    }

    override fun onResume() {
        super.onResume()
        // 设置页改完壁纸/图标颜色返回首页立即生效（P1-13 验收点）；快捷方式/隐藏集合也可能
        // 被别的页面改过，一并重建（rebuildHome 内部会强制刷新统计与最近访问）。
        refresh()
    }

    override fun onPause() {
        super.onPause()
        searchHandler.removeCallbacks(searchDebounce)
        suggest?.dismiss()
    }

    // ------------------------------------------------------------------ 数据刷新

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
            buildStats(b.statsCard, interactive = !editing)
        }
        val recent = HistoryStore.recent(3)
        val recentKey = recent.joinToString("|") { it.url + "\u0000" + it.title }
        if (force || recentKey != recentSignature || b.recentList.childCount == 0) {
            recentSignature = recentKey
            renderRecent(b.recentList)
        }
        // 原版首页没有「最近访问」这一段：默认关闭；用户在「外观/手势」开启且确有历史时才显示。
        val showRecent = AppSettings.get(K.HOME_RECENT)
        b.recentSection.visibility = if (showRecent && recent.isNotEmpty()) View.VISIBLE else View.GONE
    }

    /** 面板返回和手动刷新都要同步壁纸、快捷方式、统计和最近访问。 */
    fun refresh() {
        applyWallpaper()
        rebuildHome()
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

    // ------------------------------------------------------------------ 首页构建

    /**
     * 重建首页可变部分：固定 5 圆、统计卡下方的自定义项、统计/诗词卡、卡片显隐、编辑态。
     *
     * 统计卡/最近访问一律强制重建：编辑态切换会改变统计行的可点性，签名判断在这里会
     * 把「看起来没变」误判成无需重画。
     */
    private fun rebuildHome() {
        val b = binding ?: return
        buildFixedShortcuts(b.shortcuts)
        buildCustomShortcuts(b.customShortcuts)
        buildExtraShortcuts(b.extraShortcuts)
        renderCards()
        statsSignature = ""
        refreshHomeData(force = true)
    }

    /** 首页固定的 4 个圆形入口：书签 / 下载 / 历史 / 设置。 */
    private fun fixedCells(): List<ShortcutCell> = listOf(
        ShortcutCell(
            label = "书签",
            glyphRes = R.drawable.mj_ic_bookmark,
            circleColor = HomeWallpaperStore.circleColor(0),
            badgeKey = HomeLayoutStore.BOOKMARK,
            onRemove = { hideHomeItem(HomeLayoutStore.BOOKMARK) },
            onClick = { Nav.pushOverlay(BookmarksFragment()) }
        ),
        ShortcutCell(
            label = "下载",
            glyphRes = R.drawable.mj_ic_download,
            circleColor = HomeWallpaperStore.circleColor(1),
            badgeKey = HomeLayoutStore.DOWNLOAD,
            onRemove = { hideHomeItem(HomeLayoutStore.DOWNLOAD) },
            onClick = { Nav.pushOverlay(DownloadListFragment()) }
        ),
        ShortcutCell(
            label = "历史",
            glyphRes = R.drawable.mj_ic_history,
            circleColor = HomeWallpaperStore.circleColor(2),
            badgeKey = HomeLayoutStore.HISTORY,
            onRemove = { hideHomeItem(HomeLayoutStore.HISTORY) },
            onClick = { Nav.pushOverlay(HistoryFragment()) }
        ),
        ShortcutCell(
            label = "设置",
            glyphRes = R.drawable.mj_ic_settings,
            circleColor = HomeWallpaperStore.circleColor(3),
            badgeKey = HomeLayoutStore.SETTINGS,
            onRemove = { hideHomeItem(HomeLayoutStore.SETTINGS) },
            onClick = { Nav.pushOverlay(SettingsFragment()) }
        )
    )

    /**
     * 顶部圆网格：只放 4 个固定入口（隐藏集合里的不渲染）。
     *
     * 自定义入口统一排到统计卡下方（[buildCustomShortcuts]）；顶部只保留四个高频入口。
     */
    private fun buildFixedShortcuts(container: LinearLayout) {
        val ctx = requireContext()
        val hidden = HomeLayoutStore.hidden(ctx)
        val cells = fixedCells().filter { it.badgeKey == null || it.badgeKey !in hidden }
        renderCircleGrid(container, cells)
    }

    /**
     * 自定义快捷方式（DEFAULT 样式）：原版 `02`/`04` 排在统计卡/壁纸卡**下方**、左起第一格，
     * 同样是 4 列圆网格。长按进编辑态；编辑态点 × 删除，点条目进编辑弹窗（不是打开网址）。
     */
    private fun buildCustomShortcuts(container: LinearLayout) {
        val ctx = requireContext()
        val palette = HomeWallpaperStore.iconPalette(ctx)
        val customs = HomeShortcutStore.all(ctx)
            .filter { HomeShortcutType.normalize(it.type) == HomeShortcutType.DEFAULT }
        val cells = customs.mapIndexed { index, shortcut ->
            val iconUrl = if (shortcut.icon.startsWith("http", true)) shortcut.icon else ""
            val colorIcon = HomeShortcutCodec.colorArgb(shortcut.icon)
            ShortcutCell(
                label = shortcut.name,
                glyphRes = when {
                    colorIcon != null || iconUrl.isNotEmpty() -> R.drawable.mj_ic_globe
                    else -> HomeWallpaperStore.builtinIconRes(shortcut.icon)
                },
                // 自定义项从固定入口之后的色板轮换，避免与顶部四个入口同色。
                circleColor = palette?.circleArgb
                    ?: colorIcon ?: HomeWallpaperStore.circleColor(4 + index),
                iconUrl = iconUrl,
                badgeKey = "shortcut:" + shortcut.id,
                onRemove = { deleteCustomShortcut(shortcut) },
                editAction = { editCustomShortcut(shortcut) },
                onClick = { openCustomShortcut(shortcut) }
            )
        }
        renderCircleGrid(container, cells)
    }

    private fun openCustomShortcut(shortcut: HomeShortcut) {
        val folder = HomeShortcutCodec.folderPath(shortcut.url)
        if (folder != null) {
            requireContext().getSharedPreferences("bookmark_ui", Context.MODE_PRIVATE)
                .edit().putString("bookmarkSelectedGroup", folder).apply()
            Nav.pushOverlay(BookmarksFragment())
        } else {
            Nav.openBrowser(shortcut.url, reuseCurrent = true)
        }
    }

    private fun editCustomShortcut(shortcut: HomeShortcut) {
        HomeShortcutDialog.show(requireContext(), existing = shortcut) { rebuildHome() }
    }

    private fun deleteCustomShortcut(shortcut: HomeShortcut) {
        Dialogs.confirm(
            requireContext(),
            "删除快捷方式",
            "删除「${shortcut.name}」？",
            danger = true,
            positiveLabel = "删除"
        ) {
            if (HomeShortcutStore.remove(requireContext(), shortcut.id)) {
                rebuildHome()
            } else {
                Nav.toast("删除失败")
            }
        }
    }

    /**
     * 一个圆形入口的渲染描述。
     *
     * [badgeKey] 非空表示编辑态要挂 × 角标；[onRemove] 是角标行为（固定项写隐藏集合 /
     * 自定义项删除）；[editAction] 是编辑态点条目本身的行为（固定项没有）。
     */
    private data class ShortcutCell(
        val label: String,
        val glyphRes: Int,
        val circleColor: Int,
        val badgeKey: String? = null,
        val onRemove: (() -> Unit)? = null,
        val editAction: (() -> Unit)? = null,
        val iconUrl: String = "",
        val onClick: () -> Unit
    )

    /** 4 列圆形网格；最后一行不满时用等宽空白占位，保持列距。 */
    private fun renderCircleGrid(container: LinearLayout, cells: List<ShortcutCell>) {
        container.removeAllViews()
        if (cells.isEmpty()) {
            container.visibility = View.GONE
            return
        }
        container.visibility = View.VISIBLE
        val ctx = requireContext()
        val palette = HomeWallpaperStore.iconPalette(ctx)
        val iconPx = resources.getDimensionPixelSize(R.dimen.home_shortcut_icon_size)
        val labelPx = resources.getDimension(R.dimen.home_shortcut_text)
        val labelGapPx = resources.getDimensionPixelSize(R.dimen.home_shortcut_label_gap)
        var rowStart = 0
        var rowIndex = 0
        while (rowStart < cells.size) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                isBaselineAligned = false
            }
            for (column in 0 until HOME_SHORTCUT_COLUMNS) {
                val spec = cells.getOrNull(rowStart + column)
                if (spec == null) {
                    row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
                    continue
                }
                row.addView(
                    circleCellView(ctx, spec, palette, iconPx, labelPx, labelGapPx),
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                )
            }
            container.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = if (rowIndex == 0) 0 else dp(8) })
            rowStart += HOME_SHORTCUT_COLUMNS
            rowIndex++
        }
    }

    /** 单个圆入口：47dp 图标 + 12sp 文字；编辑态在图标左上角叠 18dp ×，不改变任何尺寸。 */
    private fun circleCellView(
        ctx: Context,
        spec: ShortcutCell,
        palette: IconPalette?,
        iconPx: Int,
        labelPx: Float,
        labelGapPx: Int
    ): View {
        val cell = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            minimumHeight = dp(48)
            isFocusable = true
            contentDescription = spec.label
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_home_ripple)
            setOnClickListener {
                // 原版编辑态点条目本身不执行原动作；自定义项进入编辑弹窗（不是打开网址）。
                if (editing) spec.editAction?.invoke() else spec.onClick()
            }
            setOnLongClickListener {
                if (!editing) enterEditMode()
                true
            }
        }
        val icon = shortcutIconView(ctx, spec, palette, iconPx)
        val badgeKey = spec.badgeKey
        if (editing && badgeKey != null) {
            // 角标叠在 47dp 图标盒的左下角内，盒子尺寸不变 → 圆网格布局尺寸完全不变。
            val holder = FrameLayout(ctx)
            holder.addView(icon, FrameLayout.LayoutParams(iconPx, iconPx))
            holder.addView(
                removeBadge(ctx, badgeKey) { spec.onRemove?.invoke() },
                // 32dp 热区包着 18dp 圆点（AUD-06）。
                FrameLayout.LayoutParams(dp(32), dp(32)).apply {
                    // 原版 04：圆入口的 × 在图标右上角，不压住图形中心。
                    gravity = Gravity.TOP or Gravity.END
                }
            )
            cell.addView(holder, LinearLayout.LayoutParams(iconPx, iconPx))
        } else {
            cell.addView(icon, LinearLayout.LayoutParams(iconPx, iconPx))
        }
        cell.addView(TextView(ctx).apply {
            text = spec.label
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setTextSize(TypedValue.COMPLEX_UNIT_PX, labelPx)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = labelGapPx })
        return cell
    }

    /**
     * 原版「统计 / 诗词」样式（`ShortcutTypeEnum.DATA/POETRY`）：整行卡片，而不是圆形入口。
     * 首页固定的诗词/统计区保留；这里追加的是用户自己建的该类快捷方式，同样排在统计卡之后。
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
            val content = if (editing) {
                wrapWithBadge(ctx, card, "shortcut:" + shortcut.id) { deleteCustomShortcut(shortcut) }
            } else {
                card
            }
            host.addView(content, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = margin
                marginStart = resources.getDimensionPixelSize(R.dimen.home_content_margin)
                marginEnd = resources.getDimensionPixelSize(R.dimen.home_content_margin)
            })
        }
    }

    private fun wrapWithBadge(ctx: Context, content: View, badgeKey: String, onRemove: () -> Unit): View =
        FrameLayout(ctx).apply {
            addView(content, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            addView(
                removeBadge(ctx, badgeKey, onRemove),
                FrameLayout.LayoutParams(dp(32), dp(32)).apply {
                    // 原版 04：卡片类（诗词/统计/壁纸）的 × 在右上角。
                    gravity = Gravity.TOP or Gravity.END
                }
            )
        }

    private fun buildPoetryShortcut(ctx: Context, shortcut: HomeShortcut): View {
        val card = FrameLayout(ctx).apply {
            minimumHeight = resources.getDimensionPixelSize(R.dimen.home_quote_height)
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_home_card)
            foreground = ContextCompat.getDrawable(ctx, R.drawable.bg_home_ripple)
            isClickable = true
            isFocusable = true
            val pad = resources.getDimensionPixelSize(R.dimen.home_card_padding)
            setPadding(pad, pad, pad, pad)
            // 编辑态点卡片不执行原动作。
            setOnClickListener { if (!editing) showPoetryActions(shortcut) }
            attachLongClick(this) { if (!editing) enterEditMode() }
        }
        card.addView(TextView(ctx).apply {
            text = shortcut.name.ifBlank { quotes[quoteIndex].first }
            setTextSize(
                TypedValue.COMPLEX_UNIT_PX,
                resources.getDimension(R.dimen.home_quote_text)
            )
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        card.addView(TextView(ctx).apply {
            text = shortcut.url.ifBlank { quotes[quoteIndex].second }
            setTextSize(
                TypedValue.COMPLEX_UNIT_PX,
                resources.getDimension(R.dimen.home_quote_author_text)
            )
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            maxLines = 1
        }, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.BOTTOM or Gravity.END })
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
        ctx: Context,
        shortcut: HomeShortcut
    ): View {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = resources.getDimensionPixelSize(R.dimen.home_stats_height)
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_home_card)
            attachLongClick(this) { if (!editing) enterEditMode() }
        }
        buildStats(card, interactive = !editing)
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

    // ------------------------------------------------------------------ 编辑态

    private fun enterEditMode() {
        if (editing) return
        editing = true
        editBackCallback?.isEnabled = true
        binding?.let {
            it.urlBar.clearFocusCompat()
            suggest?.dismiss()
            searchMenu?.takeIf { menu -> menu.isShowing }?.dismiss()
        }
        rebuildHome()
        if (!editHintShown) {
            editHintShown = true
            Nav.toast("编辑模式：点 × 移除，点空白或返回键退出")
        }
    }

    private fun exitEditMode() {
        if (!editing) return
        editing = false
        editBackCallback?.isEnabled = false
        rebuildHome()
    }

    /** 编辑态点固定项/卡片上的 ×：只写隐藏集合，不删数据。 */
    private fun hideHomeItem(key: String) {
        if (HomeLayoutStore.hide(requireContext(), key)) {
            rebuildHome()
        } else {
            Nav.toast("这一项已移除")
        }
    }

    /** 编辑态「恢复默认布局」：只清隐藏集合，用户创建的自定义快捷方式保留。 */
    private fun restoreDefaultLayout() {
        if (!HomeLayoutStore.clearHidden(requireContext())) {
            Nav.toast("当前已是默认布局")
            return
        }
        rebuildHome()
        Nav.toast("已恢复默认布局")
    }

    /**
     * 编辑态的 × 角标：[onRemove] 是点按行为，tag 便于测试与调试定位。
     *
     * 视觉仍是 18dp 黑色圆底白色 ×（位置不变，圆点右上角仍贴图标盒右上角），
     * 但外面套了 32dp 透明热区：它叠在整格可点的父容器上，18dp 太小、点偏会执行父级
     * 原动作（AUD-06）。热区只向内扩，不会盖住相邻格子。
     */
    private fun removeBadge(ctx: Context, badgeKey: String, onRemove: () -> Unit): View {
        val size = dp(18)
        return FrameLayout(ctx).apply {
            tag = BADGE_TAG_PREFIX + badgeKey
            contentDescription = "移除"
            isClickable = true
            isFocusable = true
            addView(
                FrameLayout(ctx).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(0xFF000000.toInt())
                    }
                    addView(ImageView(ctx).apply {
                        setImageResource(R.drawable.ic_close)
                        imageTintList = ColorStateList.valueOf(Color.WHITE)
                        val pad = size * 3 / 18
                        setPadding(pad, pad, pad, pad)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                    ))
                },
                FrameLayout.LayoutParams(size, size).apply {
                    // 圆点贴热区右上角：与旧版位置完全一致，热区只向左下扩。
                    gravity = Gravity.TOP or Gravity.END
                }
            )
            setOnClickListener { onRemove() }
        }
    }

    /** 卡片类（诗词/统计/壁纸）的 × 角标：叠在卡片左上角，不参与卡片尺寸计算。 */
    private fun setCardBadge(host: ViewGroup, badgeKey: String) {
        val tag = BADGE_TAG_PREFIX + badgeKey
        val existing = host.findViewWithTag<View>(tag)
        if (!editing) {
            existing?.let { host.removeView(it) }
            return
        }
        if (existing != null) return
        host.addView(
            removeBadge(requireContext(), badgeKey) { hideHomeItem(badgeKey) },
            FrameLayout.LayoutParams(dp(32), dp(32)).apply {
                // 原版 04：卡片/自定义项的 × 在右上角。
                gravity = Gravity.TOP or Gravity.END
            }
        )
    }

    /** 卡片显隐 + 编辑态角标 + 底部编辑条；隐藏集合为空时与改动前完全一致。 */
    private fun renderCards() {
        val b = binding ?: return
        val hidden = HomeLayoutStore.hidden(requireContext())
        b.quoteCard.visibility = if (HomeLayoutStore.QUOTE in hidden) View.GONE else View.VISIBLE
        b.statsCardHolder.visibility = if (HomeLayoutStore.STATS in hidden) View.GONE else View.VISIBLE
        b.sceneryHolder.visibility = if (HomeLayoutStore.WALLPAPER in hidden) View.GONE else View.VISIBLE
        // 两张都隐藏时整行收掉，不留下一条空白；只剩一张时该卡仍保持原版尺寸。
        b.statsRow.visibility = if (
            HomeLayoutStore.STATS in hidden && HomeLayoutStore.WALLPAPER in hidden
        ) {
            View.GONE
        } else {
            View.VISIBLE
        }
        setCardBadge(b.quoteCard, HomeLayoutStore.QUOTE)
        setCardBadge(b.statsCardHolder, HomeLayoutStore.STATS)
        setCardBadge(b.sceneryHolder, HomeLayoutStore.WALLPAPER)
        // 全部入口都被移除后，仍保留可见的恢复按钮，不要求用户猜测长按手势。
        val emptyLayout = b.shortcuts.visibility == View.GONE && b.quoteCard.visibility == View.GONE &&
            b.statsRow.visibility == View.GONE && b.customShortcuts.visibility == View.GONE &&
            b.extraShortcuts.visibility == View.GONE
        b.editBar.visibility = if (editing || emptyLayout) View.VISIBLE else View.GONE
        b.editAdd.visibility = if (editing) View.VISIBLE else View.GONE
        b.editDone.visibility = if (editing) View.VISIBLE else View.GONE
        // 编辑条是叠在 ScrollView 上的一层：不给底部留出等高的空白，最后一张卡片/角标会被它压住
        // 且点不到（UI 复核）。等编辑条量出真实高度后再补 padding，退出编辑态时归零。
        b.editBar.post {
            val target = binding ?: return@post
            // 非编辑态回到 0：内容本身已经带 home_bottom_space 的底部留白，
            // 再叠一份会让首页底部凭空多出 24dp 空白。
            val extra = if (target.editBar.visibility == View.VISIBLE) target.editBar.height + dp(8) else 0
            if (target.scroll.paddingBottom != extra) {
                target.scroll.setPadding(
                    target.scroll.paddingLeft,
                    target.scroll.paddingTop,
                    target.scroll.paddingRight,
                    extra
                )
            }
        }
    }

    // ------------------------------------------------------------------ 搜索框长按菜单

    /**
     * 原版 `03-home-longpress-search`：长按搜索框弹 6 项竖排白底圆角菜单
     * （项高约 43dp、项间分隔线，无标题），浮层压在搜索框位置上。
     */
    private fun showSearchLongPressMenu() {
        val b = binding ?: return
        searchMenu?.takeIf { it.isShowing }?.dismiss()
        b.urlBar.clearFocusCompat()
        suggest?.dismiss()
        val ctx = requireContext()
        val items = SEARCH_MENU_ITEMS
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(3), 0, dp(3))
        }
        var popup: PopupWindow? = null
        items.forEachIndexed { index, label ->
            if (index > 0) {
                column.addView(View(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
                    setBackgroundColor(ContextCompat.getColor(ctx, R.color.divider))
                })
            }
            column.addView(TextView(ctx).apply {
                text = label
                tag = SEARCH_MENU_ITEM_TAG_PREFIX + index
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(dp(18), 0, dp(18), 0)
                isClickable = true
                isFocusable = true
                background = ContextCompat.getDrawable(ctx, R.drawable.bg_home_ripple)
                setOnClickListener {
                    popup?.dismiss()
                    onSearchMenuItemPicked(index)
                }
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(43)
            ))
        }
        column.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val width = (column.measuredWidth + dp(24)).coerceAtLeast(dp(120))
        val height = column.measuredHeight
        popup = PopupWindow(column, width, height, true).apply {
            setBackgroundDrawable(GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(ContextCompat.getColor(ctx, R.color.card))
            })
            elevation = dp(8).toFloat()
            isOutsideTouchable = true
            isFocusable = true
        }
        searchMenu = popup
        popup.setOnDismissListener { if (searchMenu === popup) searchMenu = null }

        val location = IntArray(2)
        b.urlBar.getLocationOnScreen(location)
        val metrics = resources.displayMetrics
        val margin = dp(8)
        val x = ((metrics.widthPixels - width) / 2)
            .coerceIn(margin, (metrics.widthPixels - width - margin).coerceAtLeast(margin))
        // 原版浮层从搜索框上沿往下铺开（压住搜索框与圆入口）；下方放不下就上移。
        val y = (location[1] + dp(4))
            .coerceAtMost((metrics.heightPixels - height - margin).coerceAtLeast(margin))
        popup.showAtLocation(b.urlBar, Gravity.NO_GRAVITY, x, y)
    }

    private fun onSearchMenuItemPicked(index: Int) {
        when (index) {
            SEARCH_MENU_LOCAL_MEDIA -> pickLocalMedia.launch(arrayOf("video/*", "audio/*"))
            SEARCH_MENU_ONLINE_WALLPAPER -> {
                // olfact 没有内置在线壁纸库：用浏览器打开原版常用的在线壁纸站，并说明入口。
                Nav.toast("在线壁纸")
                Nav.openBrowser(ONLINE_WALLPAPER_URL, reuseCurrent = true)
            }
            SEARCH_MENU_CLEAR_WALLPAPER -> clearHomeWallpaper()
            // 设置壁纸 / 图标颜色 / 壁纸管理 都在 WallpaperFragment 一页里。
            else -> Nav.push(WallpaperFragment())
        }
    }

    /** 测试用：搜索框长按菜单的内容视图（没有弹出时为 null）。 */
    internal fun searchMenuContentViewForTest(): View? = searchMenu?.contentView

    /** 「清除壁纸」：退回默认静态首页并清掉自定义壁纸路径（数据文件保留，可再选）。 */
    private fun clearHomeWallpaper() {
        val ctx = requireContext()
        HomeWallpaperStore.setMode(ctx, HomeWallpaper.MODE_DEFAULT)
        AppSettings.set(K.HOME_WALLPAPER_PATH, "")
        applyWallpaper()
        refreshHomeData(force = true)
        Nav.toast("已清除主页壁纸")
    }

    /**
     * 「本地音视频」：把系统选择器给的 content URI 交给内置播放器。
     *
     * 播放器（Media3）通过 ContentResolver 读 content:// 没有问题；万一启动失败
     * （播放器 Activity 缺失 / URI 不可读），只提示「请从文件管理打开」，绝不把异常抛给页面。
     */
    private fun openLocalMedia(uri: android.net.Uri) {
        val ctx = requireContext()
        val mime = runCatching { ctx.contentResolver.getType(uri) }.getOrNull()
        val title = runCatching { uri.lastPathSegment?.substringAfterLast('/') }.getOrNull()
        val source = PlaybackSource(
            url = uri.toString(),
            kind = MediaKind.detect(uri.toString(), mime),
            title = title,
            mimeType = mime
        )
        val started = runCatching {
            startActivity(
                PlaybackIntents.intent(ctx, source)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
            true
        }.getOrElse {
            cn.olfact.app.data.AppLog.w("home", "本地音视频起播失败：${it.message}")
            false
        }
        if (!started) Nav.toast("请从文件管理打开")
    }

    // ------------------------------------------------------------------ 搜索建议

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
    /** 上一次读过的剪贴板标识：API 26+ 用 description 时间戳，旧版本用文本内容（同一份不再反复读）。 */
    private var lastClipboardKey: String? = null
    /** 上一次提示的时间：同一份内容在窗口内不重复弹，过了窗口重新聚焦还可以再提示一次。 */
    private var lastClipboardAt = 0L

    /**
     * 剪贴板候选（原版首页搜索框聚焦时提示）。
     *
     * 读剪贴板不再在主线程：`coerceToText` 对 `content://` 会跨进程取内容，会卡 UI；
     * 而且 Android 12+ 每读一次都会弹系统「已读取剪贴板」提示，所以同一份内容只读一次、
     * 只处理 MIME 以 text 开头的条目（图片/文件类剪贴板直接跳过）。
     */
    private fun showClipboardSuggestion() {
        val b = binding ?: return
        if (b.urlBar.text().isNotBlank() || !b.urlBar.editor.hasFocus()) return
        if (!AppSettings.get(K.SEARCH_CLIPBOARD)) return
        val manager = requireContext().getSystemService(android.content.ClipboardManager::class.java) ?: return
        val clip = runCatching { manager.primaryClip }.getOrNull() ?: return
        if (clip.itemCount <= 0) return
        val mime = clip.description?.getMimeType(0)
        if (mime != null && !mime.startsWith("text/", ignoreCase = true)) return
        // ClipDescription.getTimestamp 是 API 26：minSdk 24 上不能直接调（Lint NewApi）。
        // 26+ 用它做去重键；24/25 读完内容后按文本比较（见下面 value == lastClipboardKey）。
        val stamp = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            clip.description?.timestamp
        } else {
            null
        }
        if (stamp != null) {
            val key = "$stamp|$mime"
            if (key == lastClipboardKey && System.currentTimeMillis() - lastClipboardAt < CLIPBOARD_REPEAT_MS) return
            lastClipboardKey = key
            lastClipboardAt = System.currentTimeMillis()
        }
        val appContext = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    ClipboardSearch.normalize(clip.getItemAt(0).coerceToText(appContext)?.toString())
                }.getOrNull()
            }
            val value = text ?: return@launch
            if (stamp == null) {
                if (value == lastClipboardKey &&
                    System.currentTimeMillis() - lastClipboardAt < CLIPBOARD_REPEAT_MS
                ) {
                    return@launch
                }
                lastClipboardKey = value
                lastClipboardAt = System.currentTimeMillis()
            }
            if (!isAdded || view == null) return@launch
            val current = binding ?: return@launch
            if (current.urlBar.text().isNotBlank() || !current.urlBar.editor.hasFocus()) return@launch
            suggestFor(current).show("", clipboard = value)
        }
    }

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

    // ------------------------------------------------------------------ 图标

    /**
     * 渲染一个圆形图标。
     *
     * 所有快捷方式使用同一个尺寸（`home_shortcut_icon_size`）和圆形裁切：
     * 单色字形居中内缩；网络图标异步下载并裁成圆形，失败时保留默认地球字形。
     */
    private fun shortcutIconView(
        ctx: Context,
        spec: ShortcutCell,
        palette: IconPalette?,
        iconPx: Int
    ): ImageView {
        val view = ImageView(ctx).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            scaleType = ImageView.ScaleType.FIT_CENTER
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
            view.setImageResource(R.drawable.mj_ic_globe)
            view.setPadding(iconPx * 26 / 100, iconPx * 26 / 100, iconPx * 26 / 100, iconPx * 26 / 100)
            view.imageTintList = ColorStateList.valueOf(glyph)
            ShortcutIconLoader.loadInto(
                context = ctx,
                url = spec.iconUrl,
                view = view,
                targetPx = iconPx.coerceAtMost(192),
                onLoaded = {
                    view.setPadding(0, 0, 0, 0)
                    view.imageTintList = null
                    view.scaleType = ImageView.ScaleType.CENTER_CROP
                }
            )
            return view
        }
        view.setPadding(iconPx * 26 / 100, iconPx * 26 / 100, iconPx * 26 / 100, iconPx * 26 / 100)
        view.imageTintList = ColorStateList.valueOf(glyph)
        view.setImageResource(spec.glyphRes)
        return view
    }

    // ------------------------------------------------------------------ 壁纸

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
    private fun buildStats(container: LinearLayout, interactive: Boolean) {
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
                // 编辑态不执行原动作，但仍可长按（已处于编辑态，无副作用）。
                isFocusable = interactive
                isClickable = interactive
                setPadding(padStart, 0, padEnd, 0)
                background = ContextCompat.getDrawable(ctx, R.drawable.bg_home_ripple)
                addView(TextView(ctx).apply {
                    text = "${stat.label}：${stat.count()}"
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, textPx)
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
                setOnClickListener { if (interactive) stat.action() }
            }
            attachLongClick(row) { if (!editing) enterEditMode() }
            container.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            ))
        }
    }

    private fun renderRecent(container: LinearLayout) {
        container.removeAllViews()
        val recent = HistoryStore.recent(3)
        val ctx = requireContext()
        // 空列表时 refreshHomeData 会把整个 recentSection 设成 GONE，
        // 所以这里不再画「还没有浏览记录」的空态（旧分支永远看不到，属死代码）。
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

    private fun divider(ctx: Context) = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
            marginStart = dp(52)
        }
        setBackgroundColor(ContextCompat.getColor(ctx, R.color.divider))
    }

    private fun dp(v: Int) = requireContext().dpF(v.toFloat())

    override fun onDestroyView() {
        parentFragmentManager.removeOnBackStackChangedListener(stackWatcher)
        searchHandler.removeCallbacks(searchDebounce)
        suggest?.dismiss()
        suggest = null
        searchMenu?.takeIf { it.isShowing }?.dismiss()
        searchMenu = null
        editBackCallback = null
        binding = null
        super.onDestroyView()
    }

    companion object {
        private const val ARG_FOCUS_SEARCH = "focus_search"
        /** 首页插画上方留白占内容区高度的比例：截图 793px 留白 / 约 2437px 内容区 ≈ 0.28。 */
        private const val HOME_HERO_TOP_RATIO = 0.28f
        /** 首页固定入口与自定义项统一 4 列圆网格（旧版 5 列，小程序入口移除后改为 4 列）。 */
        private const val HOME_SHORTCUT_COLUMNS = 4

        /** 编辑态 × 角标的 View tag 前缀（测试与调试用：`home_edit_badge:<id>`）。 */
        const val BADGE_TAG_PREFIX = "home_edit_badge:"

        /** 搜索框长按菜单的项 tag 前缀（测试用：`home_search_menu_item:0`…）。 */
        const val SEARCH_MENU_ITEM_TAG_PREFIX = "home_search_menu_item:"

        // 「本地音视频 / 设置壁纸 / 在线壁纸 / 图标颜色 / 壁纸管理 / 清除壁纸」
        // —— 原版 `03-home-longpress-search` 的 6 项，顺序不能改。
        const val SEARCH_MENU_LOCAL_MEDIA = 0
        const val SEARCH_MENU_SET_WALLPAPER = 1
        const val SEARCH_MENU_ONLINE_WALLPAPER = 2
        const val SEARCH_MENU_ICON_COLOR = 3
        const val SEARCH_MENU_WALLPAPER_MANAGE = 4
        const val SEARCH_MENU_CLEAR_WALLPAPER = 5

        /** 在线壁纸站（原版「在线壁纸」入口；olfact 用浏览器打开并标注「在线壁纸」）。 */
        const val ONLINE_WALLPAPER_URL = "https://bing.ioliu.cn/"

        val SEARCH_MENU_ITEMS: List<String> = listOf(
            "本地音视频",
            "设置壁纸",
            "在线壁纸",
            "图标颜色",
            "壁纸管理",
            "清除壁纸"
        )

        /** 首页固定 4 个入口的文案顺序（测试与实现共用一份，避免两处漂移）。 */
        val FIXED_ENTRY_LABELS: List<String> = listOf("书签", "下载", "历史", "设置")

        /** 自定义入口的网络图标位图缓存（线程安全：后台线程写入、主线程读取）。 */

        /** 同一份剪贴板内容在这段时间内不重复提示（过后重新聚焦还能再看到一次）。 */
        private const val CLIPBOARD_REPEAT_MS = 60_000L

        fun newInstance(focusSearch: Boolean = false) = HomeFragment().apply {
            arguments = Bundle().apply { putBoolean(ARG_FOCUS_SEARCH, focusSearch) }
        }
    }
}
