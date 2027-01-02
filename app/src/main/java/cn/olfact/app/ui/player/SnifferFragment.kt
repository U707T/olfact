package cn.olfact.app.ui.player

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.K
import cn.olfact.app.data.SnifferControl
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.core.R
import cn.olfact.core.api.MediaItem
import cn.olfact.core.api.MediaType
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.uikit.EmptyView
import cn.olfact.core.uikit.SheetPageView
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.accentColor
import cn.olfact.core.uikit.accentSoftColor
import cn.olfact.core.uikit.accentTextColor
import cn.olfact.core.uikit.onAccentColor
import cn.olfact.player.MediaKind
import cn.olfact.player.PlaybackQueue
import cn.olfact.player.PlaybackQueueItem

/**
 * 「嗅探结果」一级面板页（对齐 cat-catch 的资源列表，套 olfact 原生 [SheetPageView] 外壳）。
 *
 * 数据来自 [SnifferFeed]：
 * - 当前页：`forPage(tab.id, tab.url)`（带请求头，可播放/下载/带整页队列）；
 * - 最近嗅探：`recentEntries(30)`（不含 Cookie 等请求头；当前页已列出的 URL 不重复展示）。
 *
 * 顶部：搜索条（标题/地址/类型）+ 当前页/最近嗅探切换 + 分类页签（带计数）；
 * 页头右侧：嗅探总开关 + 悬浮嗅探开关 + 排序（最新 → 大小 → 类型，点一下循环）；
 * 列表：缩略图（图片/视频抽帧，失败显示类别占位 + 视频播放角标）+ 标题 + 元信息 +
 * 主机/路径 + 「详情」按钮。
 * 点缩略图 → [SnifferPreviewSheet]（视频抽帧大图可点按起播、图片可全屏查看）；
 * 点可播放项 → 播放页（当前页带整页可播放队列）；点其它项/详情 → [SnifferDetailSheet]。
 * 长按 → 多选：底栏 全选 / 取消 / 复制链接 / 下载 / 删除 / 完成。
 *
 * 实时刷新：页面 resumed 期间每 [POLL_MS] 轮询一次 [SnifferFeed]（新增条目、异步探测补齐的
 * 大小/时长），只有状态签名变化才重建列表；不依赖 `SnifferFeed.onChange`（它只服务最近记录落盘）。
 */
class SnifferFragment : Fragment() {

    private enum class Scope(val label: String) {
        PAGE("当前页"),
        RECENT("最近嗅探"),
    }

    private var page: SheetPageView? = null
    private var adapter: SnifferAdapter? = null
    private var list: RecyclerView? = null
    private var summary: TextView? = null
    private var empty: EmptyView? = null
    private var chipScroll: HorizontalScrollView? = null
    private var chipRow: LinearLayout? = null
    private var scopeRow: LinearLayout? = null
    private var sortButton: TextView? = null
    private var masterButton: TextView? = null
    private var floatButton: TextView? = null

    private var scope = Scope.PAGE
    private var category = SnifferUi.CategoryFilter.ALL
    private var query = ""
    private var sort = SnifferUi.Sort.NEWEST
    private var selecting = false

    /** 选中条目的键（[SnifferUi.pageEntryKey] / [SnifferUi.recentEntryKey]）。 */
    private val selected = LinkedHashSet<String>()

    /** 最近一次渲染的可见列表，供多选操作按当前可见集取目标。 */
    private var lastVisible: List<SnifferUi.SnifferEntry> = emptyList()

    private var lastSignature: String? = null
    private var lastChipLabels: List<String> = emptyList()
    /** 上次渲染分类芯片时的选中项；只比计数标签会漏掉「点了分类但计数没变」的高亮切换。 */
    private var lastChipCategory: SnifferUi.CategoryFilter? = null

    /**
     * 「按大小」排序用的快照：条目首次出现时记录当时的大小。
     * 探测补全会改 contentLength，直接拿实时值排序会让列表在用户眼前重排、正要点的行跑掉。
     */
    private val sizeSnapshot = HashMap<String, Long>()

    private val handler = Handler(Looper.getMainLooper())
    private val poll = Runnable {
        if (!isAdded || view == null) return@Runnable
        refresh()
        schedulePoll()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val sheet = SheetPageView(ctx)
        page = sheet
        sheet.header.title = "嗅探结果"

        // 嗅探总开关与悬浮嗅探开关放在嗅探功能页内：页头右上角的小胶囊，状态随全局设置实时变化。
        val masterBtn = sheet.header.addTextAction("嗅探开") { toggleSniffer() }
        styleHeaderToggle(masterBtn, ctx, 8f)
        masterBtn.tag = "sniffer-master-toggle"
        masterButton = masterBtn
        val floatBtn = sheet.header.addTextAction("悬浮关") { toggleFloatingSniff() }
        styleHeaderToggle(floatBtn, ctx, 8f)
        floatBtn.tag = "sniffer-floating-toggle"
        floatButton = floatBtn
        updateHeaderToggles()

        // 排序按钮：页头右侧，点一下循环 最新 → 大小 → 类型。
        val sortBtn = sheet.header.addTextAction(SnifferUi.sortButtonLabel(sort)) { cycleSort() }
        (sortBtn.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            lp.width = LinearLayout.LayoutParams.WRAP_CONTENT
            sortBtn.layoutParams = lp
        }
        sortBtn.setPadding(ctx.dpF(9f), 0, ctx.dpF(9f), 0)
        // 三个胶囊把标题挤到只剩几个字（UI 复核）：统一压到 12sp，标题拿回约 40dp。
        sortBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
        masterBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
        floatBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
        listOf(masterBtn, floatBtn).forEach { button ->
            (button.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.width = LinearLayout.LayoutParams.WRAP_CONTENT
                lp.marginStart = ctx.dpF(4f)
                button.layoutParams = lp
            }
            button.setPadding(ctx.dpF(8f), 0, ctx.dpF(8f), 0)
        }
        sortButton = sortBtn

        val search = sheet.searchBelow("搜索标题、地址、类型", heightDp = 36, radiusDp = 8)
        (search.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            lp.marginStart = ctx.dpF(5f)
            lp.marginEnd = ctx.dpF(5f)
            lp.topMargin = ctx.dpF(5f)
            lp.bottomMargin = ctx.dpF(5f)
            search.layoutParams = lp
        }
        search.onQueryChanged = { text ->
            if (text != query) {
                query = text
                if (selecting) exitSelection(rebuild = false)
                refresh(force = true)
            }
        }
        if (query.isNotEmpty()) {
            search.input.setText(query)
            search.input.setSelection(search.input.text.length)
        }

        // 面板内容：顶部摘要 + 范围切换 + 分类页签 + 列表/空态。
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }

        summary = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(ctx, R.color.uikit_text_secondary))
            includeFontPadding = false
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setPadding(ctx.dpF(14f), ctx.dpF(7f), ctx.dpF(14f), ctx.dpF(2f))
            tag = "sniffer-summary"
        }
        root.addView(summary, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        scopeRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpF(10f), ctx.dpF(3f), ctx.dpF(10f), ctx.dpF(1f))
        }
        root.addView(scopeRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        chipScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            setPadding(ctx.dpF(10f), 0, ctx.dpF(10f), 0)
            clipToPadding = false
        }
        chipRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, ctx.dpF(4f), 0, ctx.dpF(5f))
        }
        val scroll = chipScroll!!
        scroll.addView(chipRow, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(chipScroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        // 列表 + 空态叠放。
        val listBox = FrameLayout(ctx)
        val rv = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            itemAnimator = null
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.uikit_sheet_list_bg))
            setPadding(ctx.dpF(3f), ctx.dpF(3f), ctx.dpF(3f), ctx.dpF(24f))
        }
        listBox.addView(rv, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        val emptyView = EmptyView(ctx).apply {
            visibility = View.GONE
            showIcon(false)
            setTextSizeSp(13f)
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.uikit_sheet_list_bg))
        }
        listBox.addView(emptyView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        root.addView(listBox, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f
        ))
        list = rv
        empty = emptyView

        val a = SnifferAdapter(
            onClick = { entry -> onRowClick(entry) },
            onLongPress = { entry -> onRowLongPress(entry) },
            onMore = { entry, _ -> showDetail(entry) },
            onPreview = { entry -> showPreview(entry) },
        )
        adapter = a
        rv.adapter = a

        sheet.body.addView(root, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        // 多选底栏：6 项等分；13.5sp 保证「复制链接」在窄屏也不被裁切。
        sheet.actionBar.setActions(ACTION_LABELS) { index -> onAction(index) }
        for (i in 0 until sheet.actionBar.childCount) {
            val child = sheet.actionBar.getChildAt(i) as? TextView ?: continue
            child.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            child.setPadding(0, 0, 0, 0)
            child.maxLines = 1
        }
        sheet.actionBar.visibility = View.GONE
        sheet.onBack = { handleBack() }
        return sheet
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (selecting) {
                        exitSelection()
                    } else {
                        isEnabled = false
                        Nav.pop()
                    }
                }
            }
        )
        refresh(force = true)
    }

    override fun onResume() {
        super.onResume()
        SnifferTip.markSeen()
        // 从播放页/详情返回、或首次进入：立即刷新并开始轮询。
        if (view != null) {
            updateHeaderToggles()
            refresh(force = true)
            schedulePoll()
        }
    }

    override fun onPause() {
        handler.removeCallbacks(poll)
        super.onPause()
    }

    override fun onDestroyView() {
        handler.removeCallbacks(poll)
        // 多选态是 Fragment 字段、View 是新建的：不复位会出现「行上有勾选、底栏动作条却隐藏」，
        // 用户既退不出多选也没法操作（Nav.push 用 replace，实例还在）。
        selecting = false
        selected.clear()
        SnifferDetailSheet.dismiss()
        SnifferPreviewSheet.dismiss()
        list?.adapter = null
        list = null
        adapter = null
        page = null
        summary = null
        empty = null
        chipScroll = null
        chipRow = null
        scopeRow = null
        sortButton = null
        masterButton = null
        floatButton = null
        lastVisible = emptyList()
        lastSignature = null
        lastChipLabels = emptyList()
        lastChipCategory = null
        super.onDestroyView()
    }

    // ------------------------------------------------------------------ 数据 / 渲染

    private fun schedulePoll() {
        handler.removeCallbacks(poll)
        handler.postDelayed(poll, POLL_MS)
    }

    private fun toggleFloatingSniff() {
        val next = !AppSettings.get(K.SNIFF_FLOATING)
        AppSettings.set(K.SNIFF_FLOATING, next)
        SnifferTip.onFloatingSettingChanged(showIfUnseen = next)
        updateHeaderToggles()
        Nav.toast(if (next) "已开启悬浮嗅探" else "已关闭悬浮嗅探")
    }

    /**
     * 嗅探总开关：关闭后网络层/页面钩子/浮球提示一起停，重新开启时立即给活动页面补上钩子。
     * 当前没有活动渲染器（例如从播放页打开嗅探）时标记回浏览器后重载。
     */
    private fun toggleSniffer() {
        setSnifferEnabled(!AppSettings.get(K.SNIFF_ENABLED))
    }

    private fun setSnifferEnabled(enabled: Boolean) {
        if (AppSettings.get(K.SNIFF_ENABLED) == enabled) {
            updateHeaderToggles()
            return
        }
        if (!enabled && selecting) exitSelection(rebuild = false)
        SnifferControl.applyEnabled(enabled)
        updateHeaderToggles()
        refresh(force = true)
        Nav.toast(if (enabled) "已开启嗅探" else "已关闭嗅探")
    }

    private fun styleHeaderToggle(button: TextView, ctx: Context, horizontalPaddingDp: Float) {
        (button.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            lp.width = LinearLayout.LayoutParams.WRAP_CONTENT
            button.layoutParams = lp
        }
        button.setPadding(ctx.dpF(horizontalPaddingDp), 0, ctx.dpF(horizontalPaddingDp), 0)
    }

    private fun updateHeaderToggles() {
        val ctx = context ?: return
        masterButton?.let { button ->
            val enabled = AppSettings.get(K.SNIFF_ENABLED)
            styleToggle(
                button = button,
                ctx = ctx,
                enabled = enabled,
                onText = "嗅探开",
                offText = "嗅探关",
                onDescription = "关闭嗅探总开关",
                offDescription = "开启嗅探总开关"
            )
        }
        floatButton?.let { button ->
            val enabled = AppSettings.get(K.SNIFF_FLOATING)
            styleToggle(
                button = button,
                ctx = ctx,
                enabled = enabled,
                onText = "悬浮开",
                offText = "悬浮关",
                onDescription = "关闭悬浮嗅探",
                offDescription = "开启悬浮嗅探"
            )
        }
    }

    private fun styleToggle(
        button: TextView,
        ctx: Context,
        enabled: Boolean,
        onText: String,
        offText: String,
        onDescription: String,
        offDescription: String,
    ) {
        button.text = if (enabled) onText else offText
        button.setTextColor(
            if (enabled) ctx.accentTextColor()
            else ContextCompat.getColor(ctx, R.color.uikit_sheet_title)
        )
        button.background = GradientDrawable().apply {
            cornerRadius = ctx.dpF(8f).toFloat()
            setColor(
                if (enabled) ctx.accentSoftColor()
                else ContextCompat.getColor(ctx, R.color.uikit_sheet_search)
            )
        }
        button.contentDescription = if (enabled) onDescription else offDescription
        button.isSelected = enabled
    }

    private fun handleBack() {
        if (selecting) exitSelection() else Nav.pop()
    }

    /**
     * 重新读取 [SnifferFeed] 并渲染。
     *
     * 轮询路径（force=false）先比签名：状态、条目字段、顺序、选中集都没变时直接返回，
     * 不触发任何视图更新；签名变化才重建列表（如异步探测补到了大小/时长、新资源到达）。
     */
    private fun refresh(force: Boolean = false) {
        val a = adapter ?: return
        val ctx = context ?: return
        val enabled = AppSettings.get(K.SNIFF_ENABLED)
        val available = OlfactServices.snifferFactory != null
        val tab = BrowserSession.current()

        val pageItems: List<MediaItem> = if (enabled && available && tab != null && tab.url.isNotBlank()) {
            SnifferFeed.forPage(tab.id, tab.url)
        } else {
            emptyList()
        }
        val allRecent = if (enabled && available) SnifferFeed.recentEntries(SnifferFeed.RECENT_LIMIT) else emptyList()
        val pageUrls = pageItems.mapTo(HashSet()) { it.url }
        // 最近嗅探不含当前页已列出的 URL；没有当前标签页（tab == null）时展示全部最近记录。
        val recentItems = if (tab == null) allRecent else allRecent.filterNot { it.url in pageUrls }

        val pageEntries = if (tab == null) emptyList() else pageItems.map { item ->
            SnifferUi.SnifferEntry(
                key = SnifferUi.pageEntryKey(tab.id, item),
                item = item,
                recent = false,
                tabId = tab.id,
                incognito = tab.incognito,
            )
        }
        val recentEntries = recentItems.map { entry ->
            SnifferUi.SnifferEntry(
                key = SnifferUi.recentEntryKey(entry.toMediaItem()),
                item = entry.toMediaItem(),
                recent = true,
                tabId = tab?.id ?: -1L,
                incognito = tab?.incognito == true,
            )
        }
        val scopeEntries = if (scope == Scope.PAGE) pageEntries else recentEntries

        // 丢弃已不存在的选中键（被删除 / 换页 / 清空），避免「已选 N 条」与实际不符。
        val aliveKeys = scopeEntries.mapTo(HashSet()) { it.key }
        selected.retainAll(aliveKeys)
        sizeSnapshot.keys.retainAll(aliveKeys)

        val counts = SnifferUi.counts(scopeEntries.map { it.item })
        for (entry in scopeEntries) {
            sizeSnapshot.getOrPut(entry.key) { entry.item.contentLength?.takeIf { it > 0L } ?: -1L }
        }
        val visible = SnifferUi.filterAndSortBy(scopeEntries, { it.item }, category, query, sort) { entry ->
            sizeSnapshot[entry.key]?.takeIf { it > 0L }
        }
        lastVisible = visible

        val signature = buildString {
            append(enabled).append('|').append(available).append('|')
            append(tab?.id).append('|').append(tab?.url).append('|').append(tab?.incognito).append('|')
            append(scope.name).append('|').append(category.name).append('|')
            append(query).append('|').append(sort.name).append('|')
            append(selecting).append('|').append(selected.sorted().joinToString(",")).append('|')
            append(pageEntries.size).append('|').append(recentEntries.size).append('|')
            for (entry in visible) {
                append(entry.key).append('#').append(entry.recent).append('#').append(entry.item.pageUrl.orEmpty()).append('\n')
            }
            append(SnifferUi.signature(visible.map { it.item }))
        }
        if (!force && signature == lastSignature) return
        lastSignature = signature

        // 1) 摘要
        val playableCount = scopeEntries.count { SnifferUi.isPlayable(it.item) }
        summary?.text = buildSummary(enabled, available, pageEntries.size, recentEntries.size, playableCount, visible.size)

        // 2) 范围切换 + 分类页签
        renderScopeChips(ctx, pageEntries.size, recentEntries.size)
        renderCategoryChips(ctx, counts)

        // 3) 排序按钮文案
        sortButton?.text = SnifferUi.sortButtonLabel(sort)

        // 4) 列表 / 空态
        a.submit(visible, selecting, selected)
        renderEmpty(ctx, enabled, available, scopeEntries, visible, pageEntries.size, recentEntries.size)
    }

    private fun buildSummary(
        enabled: Boolean,
        available: Boolean,
        pageCount: Int,
        recentCount: Int,
        playableCount: Int,
        visibleCount: Int,
    ): String {
        if (!enabled) return "嗅探已关闭，点右上角「嗅探开」或到设置中开启"
        if (!available) return "当前浏览引擎不支持资源嗅探"
        val parts = ArrayList<String>(4)
        when (scope) {
            Scope.PAGE -> {
                parts += "当前页"
                parts += "共 $pageCount 条"
                if (pageCount > 0) parts += "可播放 $playableCount 条"
            }
            Scope.RECENT -> {
                parts += "最近嗅探"
                parts += "共 $recentCount 条"
                parts += "不含 Cookie / 请求头"
            }
        }
        val total = if (scope == Scope.PAGE) pageCount else recentCount
        if ((category != SnifferUi.CategoryFilter.ALL || query.isNotBlank()) && visibleCount != total) {
            parts += "筛选出 $visibleCount 条"
        }
        if (selecting) parts += "已选 ${selected.size} 条"
        return parts.joinToString(" · ")
    }

    private fun renderEmpty(
        ctx: Context,
        enabled: Boolean,
        available: Boolean,
        scopeEntries: List<SnifferUi.SnifferEntry>,
        visible: List<SnifferUi.SnifferEntry>,
        pageCount: Int,
        recentCount: Int,
    ) {
        val e = empty ?: return
        val show = visible.isEmpty()
        e.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) {
            e.hideAction()
            return
        }
        when {
            !enabled -> {
                e.text = "嗅探已关闭\n点右上角「嗅探开」或到「嗅探和播放器」设置中开启"
                e.setAction("开启嗅探") { setSnifferEnabled(true) }
            }
            !available -> {
                e.text = "当前浏览引擎不支持资源嗅探"
                e.hideAction()
            }
            scopeEntries.isEmpty() -> {
                when (scope) {
                    Scope.PAGE -> {
                        if (recentCount > 0) {
                            e.text = "当前页暂无结果。\n其它页面发现的资源可在「最近嗅探」查看。"
                            e.setAction("查看最近嗅探") {
                                scope = Scope.RECENT
                                if (selecting) exitSelection(rebuild = false)
                                refresh(force = true)
                            }
                        } else {
                            e.text = "当前页暂无结果。\n播放媒体或重新加载此页后再查看。"
                            e.hideAction()
                        }
                    }
                    Scope.RECENT -> {
                        e.text = "最近还没有嗅探记录。\n打开网页并播放媒体后会自动出现在这里。"
                        e.hideAction()
                    }
                }
            }
            else -> {
                e.text = "没有符合条件的资源"
                e.setAction("清除筛选") {
                    category = SnifferUi.CategoryFilter.ALL
                    query = ""
                    page?.search?.input?.setText("")
                    refresh(force = true)
                }
            }
        }
    }

    // ------------------------------------------------------------------ 页签 / 范围切换

    private fun renderScopeChips(ctx: Context, pageCount: Int, recentCount: Int) {
        val row = scopeRow ?: return
        row.removeAllViews()
        row.addView(scopeChip(ctx, "当前页 $pageCount", scope == Scope.PAGE) {
            if (scope == Scope.PAGE) return@scopeChip
            scope = Scope.PAGE
            if (selecting) exitSelection(rebuild = false)
            refresh(force = true)
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = ctx.dpF(6f) })
        row.addView(scopeChip(ctx, "最近嗅探 $recentCount", scope == Scope.RECENT) {
            if (scope == Scope.RECENT) return@scopeChip
            scope = Scope.RECENT
            if (selecting) exitSelection(rebuild = false)
            refresh(force = true)
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
    }

    private fun scopeChip(ctx: Context, label: String, active: Boolean, onClick: () -> Unit): TextView =
        TextView(ctx).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            includeFontPadding = false
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(ctx.dpF(11f), ctx.dpF(8f), ctx.dpF(11f), ctx.dpF(8f))
            // 34dp 最小高度：28dp 的胶囊在拇指下太容易点空（UI 复核）。
            minimumHeight = ctx.dpF(34f)
            background = GradientDrawable().apply {
                cornerRadius = ctx.dpF(14f).toFloat()
                if (active) {
                    setColor(ContextCompat.getColor(ctx, R.color.uikit_soft))
                    setStroke(ctx.dpF(1f).coerceAtLeast(1), ctx.accentColor())
                } else {
                    setColor(android.graphics.Color.TRANSPARENT)
                    setStroke(1, ContextCompat.getColor(ctx, R.color.uikit_divider))
                }
            }
            setTextColor(
                if (active) ctx.accentTextColor()
                else ContextCompat.getColor(ctx, R.color.uikit_text_secondary)
            )
            isClickable = true
            isFocusable = true
            isSelected = active
            contentDescription = if (active) "$label，已选中" else label
            setOnClickListener { onClick() }
        }

    private fun renderCategoryChips(ctx: Context, counts: Map<SnifferUi.CategoryFilter, Int>) {
        val row = chipRow ?: return
        val labels = SnifferUi.CategoryFilter.entries.map { "${it.label} ${counts[it] ?: 0}" }
        if (labels == lastChipLabels && category == lastChipCategory) return
        lastChipLabels = labels
        lastChipCategory = category
        val savedScroll = chipScroll?.scrollX ?: 0
        row.removeAllViews()
        SnifferUi.CategoryFilter.entries.forEachIndexed { index, filter ->
            val active = category == filter
            val count = counts[filter] ?: 0
            val chip = TextView(ctx).apply {
                text = labels[index]
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                includeFontPadding = false
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(ctx.dpF(12f), ctx.dpF(8f), ctx.dpF(12f), ctx.dpF(8f))
            minimumHeight = ctx.dpF(34f)
                background = GradientDrawable().apply {
                    cornerRadius = ctx.dpF(16f).toFloat()
                    setColor(
                        if (active) ctx.accentColor()
                        else ContextCompat.getColor(ctx, R.color.uikit_pill)
                    )
                }
                setTextColor(
                    when {
                        active -> ctx.onAccentColor()
                        count == 0 -> ContextCompat.getColor(ctx, R.color.uikit_text_hint)
                        else -> ContextCompat.getColor(ctx, R.color.uikit_sheet_title)
                    }
                )
                alpha = if (!active && count == 0) 0.72f else 1f
                isClickable = true
                isFocusable = true
                isSelected = active
                tag = "sniffer-chip-${filter.name}"
                contentDescription = "${filter.label}，$count 条" + if (active) "，已选中" else ""
                setOnClickListener {
                    if (category == filter) return@setOnClickListener
                    category = filter
                    if (selecting) exitSelection(rebuild = false)
                    refresh(force = true)
                    list?.scrollToPosition(0)
                }
            }
            row.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = ctx.dpF(6f) })
        }
        if (savedScroll > 0) {
            chipScroll?.post { chipScroll?.scrollTo(savedScroll, 0) }
        }
    }

    // ------------------------------------------------------------------ 行交互

    private fun onRowClick(entry: SnifferUi.SnifferEntry) {
        if (selecting) {
            toggleSelected(entry)
            return
        }
        if (SnifferUi.isPlayable(entry.item)) {
            play(entry)
        } else {
            showDetail(entry)
        }
    }

    private fun onRowLongPress(entry: SnifferUi.SnifferEntry) {
        if (selecting) return
        selecting = true
        selected.clear()
        selected.add(entry.key)
        page?.actionBar?.visibility = View.VISIBLE
        refresh(force = true)
    }

    private fun showDetail(entry: SnifferUi.SnifferEntry) {
        val activity = activity ?: return
        SnifferPreviewSheet.dismiss()
        SnifferDetailSheet.show(
            activity = activity,
            item = entry.item,
            playable = SnifferUi.isPlayable(entry.item),
            onPlay = { play(entry) },
            onDownload = { downloadOne(entry.item) },
            onPreview = if (SnifferUi.isPreviewable(entry.item)) {
                { showPreview(entry) }
            } else null,
        )
    }

    /**
     * 打开缩略图预览：视频/图片/音频走 [SnifferPreviewSheet]；其它资源回落到详情。
     * 多选态下点缩略图与点行一致（切换选中），不打开预览打断多选。
     */
    private fun showPreview(entry: SnifferUi.SnifferEntry) {
        if (selecting) {
            toggleSelected(entry)
            return
        }
        val activity = activity ?: return
        val item = entry.item
        if (!SnifferUi.isPreviewable(item)) {
            showDetail(entry)
            return
        }
        SnifferDetailSheet.dismiss()
        SnifferPreviewSheet.show(
            activity = activity,
            item = item,
            playable = SnifferUi.isPlayable(item),
            onPlay = { play(entry) },
            onDetail = { showDetail(entry) },
        )
    }

    /** 起播：当前页带「整页可播放条目」队列（最早在前，播放器按当前 URL 定位）；最近条目单条队列。 */
    private fun play(entry: SnifferUi.SnifferEntry) {
        val item = entry.item
        if (!SnifferUi.isPlayable(item)) {
            showDetail(entry)
            return
        }
        val tab = BrowserSession.current()
        val tabId = if (entry.recent) (tab?.id ?: -1L) else entry.tabId
        val incognito = if (entry.recent) (tab?.incognito == true) else entry.incognito
        val queue: PlaybackQueue = if (entry.recent) {
            PlaybackQueue.of(
                listOf(item.toSnifferQueueItem(isPrivate = incognito)),
                currentUrl = null,
                maxItems = PlaybackQueue.MAX_ITEMS,
            )
        } else {
            val pagePlayable = SnifferFeed.forPage(entry.tabId, item.pageUrl.orEmpty())
                .filter { SnifferUi.isPlayable(it) }
            PlaybackQueue.of(
                pagePlayable.asReversed().map { it.toSnifferQueueItem(isPrivate = incognito) },
                currentUrl = null,
                maxItems = PlaybackQueue.MAX_ITEMS,
            )
        }
        SnifferDetailSheet.dismiss()
        SnifferPreviewSheet.dismiss()
        Nav.push(
            PlayerFragment.newInstance(
                url = item.url,
                title = item.title?.takeIf { it.isNotBlank() } ?: SnifferUi.displayTitle(item),
                tabId = tabId,
                pageUrl = item.pageUrl,
                isPrivate = incognito,
                mediaType = item.type.takeIf { it != MediaType.OTHER }?.name,
                mimeType = item.mimeType,
                queue = queue,
                // 从嗅探点点进来就是「要看」：直接起播，别让用户对着黑底再点一次（UI 复核）。
                autoPlay = true,
            )
        )
    }

    private fun downloadOne(item: MediaItem) {
        if (SnifferUi.isBlobStream(item)) {
            Nav.toast("blob 流无法直接下载，请使用播放器/录屏")
            return
        }
        val center = OlfactServices.downloads
        if (center == null) {
            Nav.toast("下载模块尚未就绪")
            return
        }
        val tracked = center is cn.olfact.app.data.DownloadAdapter
        val accepted = if (tracked) {
            enqueueSniffedDownload(item) { success, error ->
                Nav.toast(sniffedDownloadResultMessage(success, error))
            }
        } else {
            enqueueSniffedDownload(item)
        }
        if (!accepted) Nav.toast("下载请求提交失败")
        else if (!tracked) Nav.toast("已提交下载请求")
    }

    // ------------------------------------------------------------------ 多选

    private fun onAction(index: Int) {
        when (index) {
            0 -> selectAllVisible()
            // 「取消」= 放弃本次多选并退出多选态；以前只清勾选、底栏还在，看起来像没反应。
            1 -> exitSelection()
            2 -> copySelected()
            3 -> downloadSelected()
            4 -> deleteSelected()
            else -> exitSelection()
        }
    }

    private fun selectAllVisible() {
        val visible = lastVisible
        if (visible.isEmpty()) {
            Nav.toast("没有可选条目")
            return
        }
        if (visible.all { it.key in selected }) {
            Nav.toast("已全选")
            return
        }
        visible.forEach { selected.add(it.key) }
        refresh(force = true)
    }

    private fun toggleSelected(entry: SnifferUi.SnifferEntry) {
        if (!selected.remove(entry.key)) selected.add(entry.key)
        refresh(force = true)
    }

    private fun exitSelection(rebuild: Boolean = true) {
        selecting = false
        selected.clear()
        page?.actionBar?.visibility = View.GONE
        if (rebuild) refresh(force = true)
    }

    private fun selectedTargets(): List<SnifferUi.SnifferEntry> {
        if (selected.isEmpty()) return emptyList()
        return lastVisible.filter { it.key in selected }
    }

    private fun copySelected() {
        val targets = selectedTargets()
        if (targets.isEmpty()) {
            Nav.toast("请先选择条目")
            return
        }
        val text = targets.joinToString("\n") { it.item.url }
        val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (cm == null) {
            Nav.toast("无法访问剪贴板")
            return
        }
        cm.setPrimaryClip(ClipData.newPlainText("sniffer-urls", text))
        Nav.toast("已复制 ${targets.size} 条链接")
    }

    private fun downloadSelected() {
        val targets = selectedTargets()
        if (targets.isEmpty()) {
            Nav.toast("请先选择条目")
            return
        }
        if (OlfactServices.downloads == null) {
            Nav.toast("下载模块尚未就绪")
            return
        }
        val candidates = targets.filterNot { SnifferUi.isBlobStream(it.item) }
        val blobSkipped = targets.size - candidates.size
        val tracked = OlfactServices.downloads is cn.olfact.app.data.DownloadAdapter
        val batch = SniffedDownloadBatch(candidates.size, blobSkipped, actual = tracked)
        var untrackedSummary: String? = null
        for (entry in candidates) {
            if (tracked) {
                val accepted = enqueueSniffedDownload(entry.item) { success, _ ->
                    batch.onResult(success)?.let { Nav.toast(it) }
                }
                if (!accepted) batch.onRejected()?.let { Nav.toast(it) }
            } else {
                // 非 DownloadAdapter 只能确认 submission 未抛异常，不能宣称已入队。
                val accepted = enqueueSniffedDownload(entry.item)
                val message = if (accepted) batch.onResult(true) else batch.onRejected()
                if (message != null) untrackedSummary = message
            }
        }
        exitSelection()
        (untrackedSummary ?: batch.summaryIfComplete())?.let { Nav.toast(it) }
    }

    private fun deleteSelected() {
        val targets = selectedTargets()
        if (targets.isEmpty()) {
            Nav.toast("请先选择条目")
            return
        }
        val activity = activity ?: return
        Dialogs.confirm(
            activity,
            "温馨提示",
            "确认删除所选 ${targets.size} 条嗅探记录？删除后无法恢复。",
            danger = true,
            positiveLabel = "删除",
        ) {
            var removed = 0
            for (entry in targets) {
                val item = entry.item
                val ok = if (entry.recent) {
                    SnifferFeed.removeRecent(item.url, item.pageUrl)
                } else {
                    SnifferFeed.remove(entry.tabId, item.pageUrl.orEmpty(), item.url)
                }
                if (ok) removed++
            }
            selected.clear()
            selecting = false
            page?.actionBar?.visibility = View.GONE
            refresh(force = true)
            Nav.toast("已删除 $removed 条")
        }
    }

    private fun cycleSort() {
        sort = sort.next()
        refresh(force = true)
        list?.scrollToPosition(0)
    }

    private companion object {
        /** 轮询间隔：嗅探是 WebView 线程异步写入，且时长/大小探测会稍后补全。 */
        const val POLL_MS = 900L

        val ACTION_LABELS = listOf("全选", "取消", "复制链接", "下载", "删除", "完成")
    }
}

// ---------------------------------------------------------------------- 共享转换 / 下载

/** 把嗅探条目转成播放列表条目（带请求头，换片后仍能播防盗链地址）。 */
internal fun MediaItem.toSnifferQueueItem(isPrivate: Boolean = false): PlaybackQueueItem = PlaybackQueueItem(
    url = url,
    title = title?.takeIf { it.isNotBlank() },
    kindWire = when (type) {
        MediaType.HLS -> MediaKind.HLS.wireName
        MediaType.DASH -> MediaKind.DASH.wireName
        MediaType.MP4, MediaType.AUDIO -> MediaKind.PROGRESSIVE.wireName
        MediaType.OTHER -> MediaKind.UNKNOWN.wireName
    },
    mimeType = mimeType,
    pageUrl = pageUrl,
    pageTitle = pageTitle,
    referer = headers.entries.firstOrNull { it.key.equals("Referer", ignoreCase = true) }
        ?.value?.takeIf { it.isNotBlank() } ?: pageUrl,
    headers = LinkedHashMap(headers),
    isPrivate = isPrivate,
)

/**
 * 把一条嗅探结果加入下载队列（沿用旧 SnifferSheet 的入队方式）：
 * 透传 Referer / UA / Cookie 等请求头与 MIME，返回 false 表示下载模块未就绪。
 *
 * 调用方需先处理 blob: 流（[SnifferUi.isBlobStream]），blob 无法直接下载。
 */
internal fun enqueueSniffedDownload(item: MediaItem, onResult: ((Boolean, String?) -> Unit)? = null): Boolean {
    val center = OlfactServices.downloads ?: return false
    // HLS / DASH(MPD) / 普通文件都由下载队列按类型分派到对应引擎（DASH 走 DashDownloader）。
    val replayHeaders = mergeReplayHeaders(SnifferFeed.headersFor(item.url), item.headers)
    val request = mediaDownloadContext(item.pageUrl, "", replayHeaders, item.mimeType)
    return runCatching {
        if (center is cn.olfact.app.data.DownloadAdapter && onResult != null) {
            center.enqueue(
                item.url, item.title?.ifBlank { null }, request.pageUrl, request.referer,
                request.userAgent, request.mimeType, request.headers, onResult,
            )
        } else {
            center.enqueue(
                item.url, item.title?.ifBlank { null }, request.pageUrl, request.referer,
                request.userAgent, request.mimeType, request.headers,
            )
        }
    }.isSuccess
}
