package cn.olfact.app.ui.download

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import cn.olfact.app.R
import cn.olfact.app.databinding.FragmentDownloadListBinding
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.app.ui.settings.SettingsPageFragment
import cn.olfact.core.api.DownloadState
import cn.olfact.core.api.DownloadTask
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.uikit.NightPalette
import cn.olfact.core.uikit.SheetPageView
import cn.olfact.core.uikit.dpF
import cn.olfact.download.DownloadPaths
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

/**
 * 我的下载：复刻原版 6.82 的 `activit_download_list` + `DownloadRecordsActivity` /
 * `DownloadRecordsFragment`（截图 05/06）。
 *
 * 第二轮按反编译结果对齐（详见 docs 的「第二轮深度落地」）：
 * - 面板顶 = 状态栏 + 86dp（原版 `initView2` 用 `statusBarHeight + dpToPx(86)` 覆盖布局里的 90dp）；
 * - 两个 tab「已下载 / 下载中」，**默认进「下载中」**（原版 `getBooleanExtra("downloaded", false)`
 *   为 false 时 `setCurrentItem(1)`），文案不带计数，指示条 12×2dp；
 * - 6 项菜单「排序方式 / 批量删除 / 文件管理 / 显示时间|隐藏时间 / 分类显示 / 更多设置」，
 *   时间项文案随 `download_time` 开关切换（原版默认关）；
 * - 「批量删除」= 进入多选：底部 44dp 四等分「全选 / 反选 / 取消 / 删除选中」，
 *   右上角「清空」变成「删除选中」；选中行换成 #DFDFDF 灰底（原版 `ripple_disabled_grey`）；
 * - 「分类显示」= 按文件类型插入分类行（安装包 / 压缩包 / 音乐、音频 / 文档、电子书 / 图片 / 其它格式），
 *   点分类行只看该类，返回键回到分类总览；
 * - 空态 = 纯留白（原版 `item_empty` 是 0×0 空 FrameLayout，截图 06 同色）。
 */
class DownloadListFragment : Fragment() {

    private var page: SheetPageView? = null
    private var binding: FragmentDownloadListBinding? = null
    private var adapter: DownloadAdapter? = null
    private var menuAnchor: View? = null
    private var clearAction: TextView? = null
    /** 系统返回回调：子页返回 / 多选 / 分类切换时会用到，需要能重新启用。 */
    private var backCallback: OnBackPressedCallback? = null

    /** 当前 tab：false = 已下载、true = 下载中；原版默认进「下载中」。 */
    private var showRunning = true
    private var sortMode = SortMode.TIME_REVERSE
    private var showTime = false
    private var groupByKind = false

    /** 原版 `selectFilm`：点分类行后只看该类别，返回键清空。 */
    private var categoryFilter: DownloadFormat.Kind? = null

    /** 多选态；选中集合按 task.id 记，取消 / 删除后清空。 */
    private var selecting = false
    private val selected = linkedSetOf<String>()

    /** 当前 tab + 分类过滤 + 排序后的任务列表，供「全选 / 反选」使用。 */
    private var visibleTasks: List<DownloadTask> = emptyList()

    /** 原版 `SortType`：DEFAULT=按时间排序、NAME=按名称排序、TIME_REVERSE=按时间倒序。 */
    private enum class SortMode(val label: String) {
        DEFAULT("按时间排序"),
        NAME("按名称排序"),
        TIME_REVERSE("按时间倒序")
    }

    private val uiPrefs by lazy {
        requireContext().getSharedPreferences("olfact_ui", Context.MODE_PRIVATE)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val sheet = SheetPageView(ctx).apply {
            // 白底 + 1.2dp 灰边的面板，正是原版 shape_top_border_radius。
            panelBackgroundRes = cn.olfact.core.R.drawable.uikit_bg_sheet_edge
            // 原版 initView2：panel.topMargin = statusBarHeight + dp(86)。
            panelTopDp = 86
        }
        page = sheet

        sheet.header.title = "我的下载"
        sheet.header.addTextAction("新增") {
            AddDownloadSheet.show(requireContext()) { url, name -> enqueue(url, name) }
        }
        clearAction = sheet.header.addTextAction("清空") { onHeaderAction() }

        // 原版页头顺序：标题 → 32dp 图标 → 空档 → 「新增」「清空」。
        val icon = sheet.header.addIconAction(R.drawable.orig_all_home, "菜单") { showMenu() }
        (icon.parent as? ViewGroup)?.removeView(icon)
        // 页头「菜单」热区 40dp（图形仍 24dp）：32dp 在单手操作时太靠边、常点偏（UI 复核）。
        icon.setPadding(ctx.dpF(8f), ctx.dpF(8f), ctx.dpF(8f), ctx.dpF(8f))
        sheet.header.inlineSlot.addView(
            icon,
            LinearLayout.LayoutParams(ctx.dpF(40f), ctx.dpF(40f)).apply {
                marginStart = ctx.dpF(5f)
            }
        )
        menuAnchor = icon

        val b = FragmentDownloadListBinding.inflate(inflater)
        sheet.body.addView(
            b.root,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        binding = b

        // 原版 select_bg：底部 44dp「全选 / 反选 / 取消 / 删除选中」。
        // 左侧补「已选 N 条」，删除用危险色：四项同款时用户点「取消」容易点到「删除」（UI 复核）。
        sheet.actionBar.setActions(
            labels = listOf("全选", "反选", "取消", "删除"),
            dangerIndexes = setOf(3),
            statusText = "已选 0 条",
        ) { index ->
            when (index) {
                0 -> selectAll()
                1 -> invertSelection()
                2 -> exitSelection()
                else -> deleteSelected()
            }
        }
        sheet.onBack = { handleBack() }
        return sheet
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val b = binding ?: return
        // 排序 / 显示时间 / 分类显示沿用原版的 preference key 名，下次进页面不重置。
        sortMode = SortMode.entries.getOrElse(uiPrefs.getInt(KEY_SORT, SortMode.TIME_REVERSE.ordinal)) {
            SortMode.TIME_REVERSE
        }
        showTime = uiPrefs.getBoolean(KEY_TIME, false)
        groupByKind = uiPrefs.getBoolean(KEY_GROUP, false)

        b.tabDoneBox.setOnClickListener { switchTab(false) }
        b.tabRunningBox.setOnClickListener { switchTab(true) }

        // 原版空态是纯留白（截图 06）；这里保留底色与不显图标，但会补一句说明 +
        // 「新增下载」动作（纯白板会被误认为页面没加载出来，见 render()）。
        b.empty.showIcon(false)
        b.empty.setTextSizeSp(13f)

        val a = DownloadAdapter(
            onOpen = { Nav.push(DownloadDetailFragment.newInstance(it.id)) },
            onMore = { task, anchor -> showRowMenu(task, anchor) },
            showTime = { showTime },
            onToggleSelect = { task -> toggleSelected(task) },
            onDirClick = { kind ->
                if (!selecting) {
                    categoryFilter = kind
                    // 分类过滤是本页内部状态：返回键要先退出分类，不能整页 pop。
                    backCallback?.isEnabled = true
                    render()
                }
            }
        )
        adapter = a
        b.list.layoutManager = LinearLayoutManager(requireContext())
        b.list.clipToPadding = false
        b.list.itemAnimator = null
        b.list.setPadding(
            requireContext().dpF(5f),
            requireContext().dpF(5f),
            requireContext().dpF(5f),
            requireContext().dpF(24f)
        )
        b.list.adapter = a
        styleSelectBar()

        OlfactServices.downloads?.changes?.let { flow ->
            viewLifecycleOwner.lifecycleScope.launch {
                // 原版 setRules 在多选/排序中直接 return，列表在多选态不刷新（避免选中项被重排）。
                flow.collect { if (!selecting) render() }
            }
        }

        val back = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                onSystemBack()
            }
        }
        backCallback = back
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, back)

        render()
    }

    // ------------------------------------------------------------------ 外壳

    /** 原版 select_bg = #EEEEEE 底 + 顶部 0.8dp 白线（shape_top_border）。 */
    private fun styleSelectBar() {
        val bar = page?.actionBar ?: return
        val ctx = requireContext()
        val height = ctx.dpF(44f)
        val line = ctx.dpF(0.8f).coerceAtLeast(1)
        val night = NightPalette.isNight(ctx)
        val barColor = NightPalette.pick(
            ctx,
            Color.parseColor("#EEEEEE"),
            ContextCompat.getColor(ctx, cn.olfact.core.R.color.uikit_card_pressed)
        )
        val lineColor = NightPalette.pick(
            ctx,
            Color.WHITE,
            ContextCompat.getColor(ctx, cn.olfact.core.R.color.uikit_divider)
        )
        val background = LayerDrawable(
            arrayOf(
                GradientDrawable().apply { setColor(barColor) },
                GradientDrawable().apply { setColor(lineColor) }
            )
        ).apply {
            setLayerInset(1, 0, 0, 0, height - line)
        }
        bar.background = background
        val textColor = NightPalette.pick(
            ctx,
            Color.parseColor("#222222"),
            ContextCompat.getColor(ctx, cn.olfact.core.R.color.uikit_text_primary)
        )
        for (i in 0 until bar.childCount) {
            (bar.getChildAt(i) as? TextView)?.setTextColor(textColor)
        }
    }

    // ------------------------------------------------------------------ 页头动作

    private fun onHeaderAction() {
        if (selecting) deleteSelected() else confirmClear()
    }

    private fun enqueue(url: String, name: String?) {
        if (url.isBlank()) return
        val center = OlfactServices.downloads
        if (center == null) {
            Nav.toast("下载模块未就绪，请稍后重试")
            return
        }
        center.enqueue(url, name?.ifBlank { null })
        // 新增会强制切到「下载中」：同 tab 也要清掉旧分类过滤/多选，避免留下不可见的选中项。
        showRunning = true
        categoryFilter = null
        resetSelectionState()
        render()
    }

    /**
     * 页头「清空」：原文案来自 `DownloadRecordsActivity`——
     * 已下载 tab「确认要清空已下载的所有内容吗？」、下载中 tab「确认要清空正在下载的所有任务吗？」。
     * 原版已下载 tab 的确认框有「仅删除记录 / 确定」两个出口，这里保留单一「确定」并只删记录、
     * 不删文件（U1 未证实项，见文档）。
     */
    private fun confirmClear() {
        val message = if (showRunning) {
            "确认要清空正在下载的所有任务吗？只删除下载记录，已下载的文件不受影响。"
        } else {
            "确认要清空已下载的所有记录吗？只删除列表记录，不删除已下载文件（文件仍在文件管理里）。"
        }
        Dialogs.confirm(
            requireContext(),
            "温馨提示",
            message,
            danger = true,
            positiveLabel = "确定"
        ) {
            if (selecting) exitSelection()
            clearCurrent()
        }
    }

    private fun clearCurrent() {
        val center = OlfactServices.downloads
        if (center == null) {
            Nav.toast("下载模块未就绪，请稍后重试")
            return
        }
        if (showRunning) {
            center.tasks().filter { it.state != DownloadState.DONE }.forEach { center.remove(it.id, false) }
        } else {
            center.clearFinished()
        }
        render()
    }

    /**
     * 页头 32dp 图标菜单：对齐原版 `clickMenu` 的六项
     * （排序方式 / 批量删除 / 文件管理 / 显示时间|隐藏时间 / 分类显示 / 更多设置）。
     */
    private fun showMenu() {
        val anchor = menuAnchor ?: return
        val items = listOf(
            "排序方式",
            "批量删除",
            "文件管理",
            if (showTime) "隐藏时间" else "显示时间",
            "分类显示",
            "更多设置"
        )
        DownloadMenu.show(anchor, items) { index ->
            when (index) {
                0 -> chooseSortMode()
                1 -> enterSelection()
                2 -> fileManager()
                3 -> {
                    // 原版：put("download_time", !当前值) + Toast「设置成功」。
                    showTime = !showTime
                    uiPrefs.edit().putBoolean(KEY_TIME, showTime).apply()
                    Nav.toast("设置成功")
                    render()
                }
                4 -> chooseGrouping()
                else -> Nav.push(SettingsPageFragment.newInstance("download"))
            }
        }
    }

    private fun chooseSortMode() {
        Dialogs.choose(
            requireContext(),
            "",
            SortMode.entries.map { it.label },
            sortMode.ordinal
        ) { picked ->
            sortMode = SortMode.entries[picked]
            uiPrefs.edit().putInt(KEY_SORT, sortMode.ordinal).apply()
            Nav.toast("排序方式已设置为${sortMode.label}")
            render()
        }
    }

    /** 原版「分类显示」= 居中列表「开启分类显示 / 关闭分类显示」，当前状态打勾。 */
    private fun chooseGrouping() {
        Dialogs.choose(
            requireContext(),
            "",
            listOf("开启分类显示", "关闭分类显示"),
            if (groupByKind) 0 else 1
        ) { picked ->
            groupByKind = picked == 0
            uiPrefs.edit().putBoolean(KEY_GROUP, groupByKind).apply()
            categoryFilter = null
            render()
        }
    }

    /**
     * 「文件管理」：原版 `startActivity(FileBrowserActivity, path = DownloadConfig.rootPath)`，
     * 即下载根目录。olfact 用应用内 [FileManagerFragment]，并同样打开下载根目录
     * （下载目录在 Android/data 下，Android 11+ 的第三方文件管理器看不到）。
     */
    private fun fileManager() {
        val root = runCatching { DownloadPaths.downloadsRoot(requireContext()).absolutePath }.getOrNull()
        Nav.push(FileManagerFragment.newInstance(root))
    }

    // ------------------------------------------------------------------ tab

    private fun switchTab(running: Boolean) {
        if (showRunning == running) return
        showRunning = running
        categoryFilter = null
        // 原版多选态属于各自的 fragment；olfact 是单列表，切 tab 时退出多选并复位按钮文案。
        resetSelectionState()
        render()
    }

    // ------------------------------------------------------------------ 多选

    private fun enterSelection() {
        if (selecting) return
        selecting = true
        // 从详情页返回时回调可能被失能过：进入多选前先确保系统返回还能收到。
        backCallback?.isEnabled = true
        selected.clear()
        adapter?.selecting = true
        page?.actionBar?.visibility = View.VISIBLE
        clearAction?.text = "删除选中"
        updateSelectionStatus()
        render()
    }

    private fun resetSelectionState() {
        selecting = false
        selected.clear()
        adapter?.selecting = false
        page?.actionBar?.visibility = View.GONE
        clearAction?.text = "清空"
        // 退出多选后返回键仍要落到本页（再按一次才是离开本页）。
        backCallback?.isEnabled = true
    }

    private fun exitSelection() {
        resetSelectionState()
        render()
    }

    private fun toggleSelected(task: DownloadTask) {
        if (!selected.add(task.id)) selected.remove(task.id)
        updateSelectionStatus()
        render()
    }

    private fun selectAll() {
        visibleTasks.forEach { selected.add(it.id) }
        updateSelectionStatus()
        render()
    }

    private fun invertSelection() {
        visibleTasks.forEach { task ->
            if (!selected.remove(task.id)) selected.add(task.id)
        }
        updateSelectionStatus()
        render()
    }

    /** 底栏左侧「已选 N 条」：多选态不显示数量时，用户全选后还得自己数（UI 复核）。 */
    private fun updateSelectionStatus() {
        val bar = page?.actionBar ?: return
        val status = bar.getChildAt(0) as? android.widget.TextView ?: return
        if (bar.childCount <= 0) return
        status.text = "已选 ${selected.size} 条"
    }

    /** 原版 `batchDeleteNow`：无选中 → Toast + 退出多选；有选中 → 确认后只删记录。 */
    private fun deleteSelected() {
        // 多选期间队列可能变化；只允许删除当前仍展示在当前 tab/分类里的已选项。
        selected.retainAll(visibleTasks.mapTo(HashSet<String>()) { it.id })
        if (selected.isEmpty()) {
            Nav.toast("没有选中要删除的内容")
            exitSelection()
            return
        }
        val ids = selected.toList()
        Dialogs.confirm(
            requireContext(),
            "温馨提示",
            // 这里走 remove(id, deleteFile = false)：必须说清「只删记录」，否则用户以为空间被释放了。
            "确认删除选中的 ${ids.size} 项记录？只删除下载记录，不删除已下载文件。",
            danger = true,
            positiveLabel = "确定"
        ) {
            val center = OlfactServices.downloads
            if (center == null) {
                Nav.toast("下载模块未就绪，请稍后重试")
                return@confirm
            }
            ids.forEach { center.remove(it, false) }
            Nav.toast("已删除 ${ids.size} 条下载记录（文件保留）")
            exitSelection()
        }
    }

    // ------------------------------------------------------------------ 行操作

    /** 长按列表行 / 点击未完成行的操作菜单：每一项都对应真实动作。 */
    private fun showRowMenu(task: DownloadTask, anchor: View) {
        val items = mutableListOf<String>()
        items += "下载详情"
        when (task.state) {
            DownloadState.FAILED, DownloadState.PAUSED -> items += "继续下载"
            DownloadState.RUNNING -> items += "暂停下载"
            DownloadState.DONE -> items += "复制文件路径"
            else -> Unit
        }
        if (task.state == DownloadState.DONE && task.savePath.isNotBlank()) {
            items += "分享文件"
            items += "打开所在目录"
        }
        items += "复制下载地址"
        items += "删除任务"
        cn.olfact.core.uikit.AnchoredMenu.show(anchor, items) { index ->
            when (items[index]) {
                "下载详情" -> Nav.push(DownloadDetailFragment.newInstance(task.id))
                "继续下载" -> OlfactServices.downloads?.resume(task.id)
                "暂停下载" -> OlfactServices.downloads?.pause(task.id)
                "复制文件路径" -> copyToClipboard("文件路径", task.savePath.ifBlank { "尚未保存到本地" })
                "分享文件" -> shareFile(task)
                "打开所在目录" -> openContainingDir(task)
                "复制下载地址" -> copyToClipboard("下载地址", task.url)
                "删除任务" -> Dialogs.confirm(
                    requireContext(),
                    "删除任务",
                    "只删除任务记录，不删除已下载文件。",
                    danger = true
                ) {
                    OlfactServices.downloads?.remove(task.id, false)
                    render()
                }
            }
        }
    }

    /** 分享已下载文件：本地文件走 FileProvider，系统下载的 content:// 直接透传 Uri。 */
    private fun shareFile(task: DownloadTask) {
        val ctx = requireContext()
        val raw = task.savePath
        val uri: Uri
        val mime: String
        if (raw.startsWith("content://")) {
            val contentUri = runCatching { Uri.parse(raw) }.getOrNull()
            if (contentUri == null) {
                Nav.toast("文件地址无效，无法分享")
                return
            }
            val readable = runCatching {
                ctx.contentResolver.openFileDescriptor(contentUri, "r")?.use { true } ?: false
            }.getOrDefault(false)
            if (!readable) {
                Nav.toast("文件不存在或无法访问，无法分享")
                return
            }
            uri = contentUri
            mime = mimeForName(task.name) ?: task.mimeType?.takeIf { it.isNotBlank() }
                ?: ctx.contentResolver.getType(contentUri) ?: "*/*"
        } else {
            val file = resolveLocalFile(ctx, raw)
            if (file == null || !file.isFile) {
                Nav.toast("文件不在应用下载目录里，无法分享")
                return
            }
            uri = runCatching {
                androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
            }.getOrElse {
                Nav.toast("无法分享：${it.message ?: "路径不在可共享范围"}")
                return
            }
            mime = mimeForName(file.name) ?: task.mimeType?.takeIf { it.isNotBlank() } ?: "*/*"
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(ctx.contentResolver, "下载文件", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(Intent.createChooser(intent, "分享文件")) }
            .onFailure { Nav.toast("没有可分享的应用") }
    }

    /** 把本地路径还原成 File；系统 content:// 不猜测本地路径。 */
    private fun resolveLocalFile(ctx: Context, raw: String): File? {
        if (raw.isBlank()) return null
        if (raw.startsWith("content://")) return null
        if (raw.startsWith("file://")) {
            return runCatching { Uri.parse(raw).path?.let { File(it) } }.getOrNull()
        }
        if (raw.contains("://")) return null
        return runCatching { DownloadPaths.resolveExisting(ctx, raw) }.getOrNull()
    }

    private fun mimeForName(name: String): String? =
        android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase(Locale.getDefault()))

    /** 进应用内文件管理：能定位就打开所在目录，不能定位则如实提示并退回下载根目录。 */
    private fun openContainingDir(task: DownloadTask) {
        val ctx = requireContext()
        val dir = resolveLocalFile(ctx, task.savePath)?.parentFile?.let {
            runCatching { it.canonicalFile }.getOrNull()
        }
        val root = runCatching { DownloadPaths.downloadsRoot(ctx).canonicalFile }.getOrNull()
        val insideRoot = dir != null && root != null &&
            (dir == root || dir.path.startsWith(root.path + File.separator))
        if (dir == null || !dir.isDirectory || !insideRoot) {
            val reason = if (task.savePath.startsWith("content://")) {
                "该文件由系统下载器保存，无法定位所在目录"
            } else {
                "文件不在应用下载目录，无法定位所在目录"
            }
            Nav.toast("$reason，已打开下载根目录")
            Nav.push(FileManagerFragment.newInstance())
            return
        }
        Nav.push(FileManagerFragment.newInstance(dir.absolutePath))
    }

    private fun copyToClipboard(label: String, text: String) {
        if (text.isBlank()) {
            Nav.toast("没有可复制的$label")
            return
        }
        val cm = requireContext().getSystemService(android.content.ClipboardManager::class.java)
        cm?.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
        Nav.toast("已复制$label")
    }

    // ------------------------------------------------------------------ 返回

    /**
     * 系统返回。
     *
     * 本页之上还有子页（下载详情 / 文件管理）时，子页没有自己的 OnBackPressedCallback，
     * 返回键会落到这里：此时只 pop 子页，**不能**把本页回调失能。
     * 以前「无多选且无分类」就直接失能，从详情回来后回调永久失效，
     * 再进多选或分类按返回会被 Nav 兜底整页 pop 掉（多选/分类状态一起丢）。
     */
    private fun onSystemBack() {
        val top = Nav.current()
        if (top != null && top !== this) {
            Nav.pop()
            return
        }
        if (selecting || categoryFilter != null) {
            handleBack()
        } else {
            // 只有真正要离开本页时才失能，交给 Nav 兜底 pop 自己。
            backCallback?.isEnabled = false
            Nav.pop()
        }
    }

    private fun handleBack() {
        when {
            selecting -> exitSelection()
            categoryFilter != null -> {
                categoryFilter = null
                render()
            }
            else -> Nav.pop()
        }
    }

    // ------------------------------------------------------------------ 渲染

    private fun render() {
        val b = binding ?: return
        val a = adapter ?: return
        val ctx = requireContext()
        val downloads = OlfactServices.downloads
        if (downloads == null) {
            visibleTasks = emptyList()
            b.failureBanner.visibility = View.GONE
            b.empty.visibility = View.VISIBLE
            b.empty.text = "下载模块未就绪，请返回稍后重试"
            b.empty.setAction("返回") { Nav.pop() }
            a.submit(emptyList(), emptySet())
            return
        }
        b.empty.hideAction()

        // 选中 tab：原版 tabSelectTextColor=greenAction / tabTextColor=#999999，指示条 12×2dp。
        val accent = ContextCompat.getColor(ctx, R.color.media_accent)
        val normal = ContextCompat.getColor(ctx, R.color.media_tab_normal)
        b.tabDone.setTextColor(if (showRunning) normal else accent)
        b.tabRunning.setTextColor(if (showRunning) accent else normal)
        b.tabDoneInd.visibility = if (showRunning) View.INVISIBLE else View.VISIBLE
        b.tabRunningInd.visibility = if (showRunning) View.VISIBLE else View.INVISIBLE

        val all = downloads.tasks()
        val failed = all.count { it.state == DownloadState.FAILED }
        val banner = b.failureBanner
        if (showRunning && failed > 0) {
            banner.visibility = View.VISIBLE
            banner.text = "$failed 个失败 · 全部重试"
            banner.setOnClickListener {
                all.filter { it.state == DownloadState.FAILED }.forEach { downloads.resume(it.id) }
                Nav.toast("已把 $failed 个失败任务重新加入队列")
                render()
            }
        } else {
            banner.visibility = View.GONE
            banner.setOnClickListener(null)
        }

        val byTab = if (showRunning) {
            all.filter { it.state != DownloadState.DONE }
        } else {
            all.filter { it.state == DownloadState.DONE }
        }
        val filtered = categoryFilter?.let { kind -> byTab.filter { DownloadFormat.kindOf(it) == kind } }
            ?: byTab
        val sorted = sortTasks(filtered)
        visibleTasks = sorted
        selected.retainAll(sorted.mapTo(HashSet<String>()) { it.id })

        val rows = mutableListOf<DownloadAdapter.Row>()
        if (groupByKind && categoryFilter == null) {
            DownloadFormat.Kind.entries.forEach { kind ->
                val group = sorted.filter { DownloadFormat.kindOf(it) == kind }
                if (group.isNotEmpty()) {
                    rows += DownloadAdapter.Row.Dir(kind, group.size)
                    group.forEach { rows += DownloadAdapter.Row.Task(it) }
                }
            }
        } else {
            sorted.forEach { rows += DownloadAdapter.Row.Task(it) }
        }

        // 空态不能是纯白板：首次进「我的下载」看到一片底色会以为页面没加载出来。
        // 保留原版底色，但给一句说明 + 一个直达「新增」的动作（UI 复核）。
        val empty = rows.isEmpty()
        b.empty.visibility = if (empty) View.VISIBLE else View.GONE
        if (empty) {
            b.empty.text = if (showRunning) {
                "还没有正在下载的任务\n在网页里长按资源或在「已下载」页点「新增」粘贴链接"
            } else {
                "还没有下载完成的文件\n点右上角「新增」粘贴链接，或在网页里长按资源下载"
            }
            b.empty.setAction("新增下载") {
                AddDownloadSheet.show(requireContext()) { url, name -> enqueue(url, name) }
            }
        } else {
            b.empty.hideAction()
        }

        a.submit(rows, selected)
    }

    /** 原版 sort()：NAME 走名称比较，TIME_REVERSE 按时间倒序，DEFAULT 按时间正序。 */
    private fun sortTasks(tasks: List<DownloadTask>): List<DownloadTask> {
        return when (sortMode) {
            // 原版 saveTime 是任务创建/开始时间；finishedAt 只用于计算平均速度。
            SortMode.DEFAULT -> tasks.sortedBy { it.createdAt }
            SortMode.TIME_REVERSE -> tasks.sortedByDescending { it.createdAt }
            SortMode.NAME -> tasks.sortedBy { it.name.lowercase(Locale.getDefault()) }
        }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onPause() {
        super.onPause()
        // 覆盖层模式下本页留在返回栈里，离开时收起可能还开着的浮层。
        DownloadMenu.dismiss()
    }

    override fun onDestroyView() {
        binding?.list?.adapter = null
        adapter = null
        binding = null
        page = null
        menuAnchor = null
        clearAction = null
        backCallback = null
        selecting = false
        selected.clear()
        DownloadMenu.dismiss()
        super.onDestroyView()
    }

    companion object {
        /** 沿用原版 preference key 名（原版存在 "setting_config" 段里）。 */
        private const val KEY_SORT = "download_sort"
        private const val KEY_TIME = "download_time"
        private const val KEY_GROUP = "smartFilm"
    }
}
