package cn.olfact.app.ui.history

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.olfact.app.data.HistoryEntry
import cn.olfact.app.data.HistoryStore
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.bookmark.BookmarkEditDialog
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.core.uikit.SheetPageView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 历史：复刻原版 `HistoryListActivity`（classes2.dex）的 `activit_history` 面板页。
 *
 * 页头（原版 `activit_history` 页头 RelativeLayout，高 44dp）：
 * 标题「历史记录」→ 28dp 内联搜索 → 右侧「删除」按钮。
 * 原版的一键续看图标依赖未实现的续看链路，当前不展示这个无效入口。
 *
 * 行为（均按反编译代码，而非第一轮文档的推断）：
 * - 长按条目 → `CustomCenterRecyclerViewPopup`「请选择操作」，
 *   `HistoryListActivity$2.onLongClick` 中普通记录的选项顺序是
 *   「加入书签 / 复制链接 / 复制标题 / 删除记录 / 批量删除」；
 * - 只有从「批量删除」进入多选：底栏「全选 / 反选 / 删除 / 完成」，
 *   选中行整行 #DFDFDF（无勾选图标）；
 * - 页头「删除」= `asBottomList`「请选择删除时间范围」→
 *   过去一小时 / 过去24小时 / 过去一周 / 所有时间，**无二次确认**；
 * - 原版没有空态视图：历史为空时列表区域就是空白（见 `loadData`/布局树）。
 */
class HistoryFragment : Fragment() {

    private var page: SheetPageView? = null
    private var adapter: HistoryAdapter? = null
    private var query = ""
    private val renderHandler = Handler(Looper.getMainLooper())
    private val searchRender = Runnable { render() }

    private var selecting = false

    /** 选中集合；本地多选语义，按 url 标识一条记录。 */
    private val selected = linkedSetOf<String>()
    private val dayLabels = HistoryDayLabels()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val sheet = SheetPageView(ctx)
        page = sheet
        sheet.header.title = "历史记录"

        // 原版的一键续看图标暂无续看链路承接，先不展示。
        sheet.header.addTextAction("删除") { showDeleteRangeMenu() }

        sheet.searchInline("搜索", heightDp = 28, radiusDp = 14).onQueryChanged = { text ->
            query = text
            // 逐字输入不整表重建：160ms 内连续按键只过滤/提交一次；清空立即恢复。
            renderHandler.removeCallbacks(searchRender)
            if (text.isEmpty()) render() else renderHandler.postDelayed(searchRender, SEARCH_DEBOUNCE_MS)
        }

        val rv = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            clipToPadding = false
            // 原版 srlEnableOverScrollBounce/Drag=true（只有回弹，无下拉刷新）。
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            setBackgroundColor(
                ContextCompat.getColor(ctx, cn.olfact.core.R.color.uikit_sheet_list_bg)
            )
            setPadding(ctx.dp(3), ctx.dp(3), ctx.dp(3), ctx.dp(24))
        }
        sheet.body.addView(
            rv,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val a = HistoryAdapter(
            onOpen = {
                // 原版：点历史条目即 finish() 回到浏览页，再由浏览页打开 URL。
                Nav.pop()
                Nav.openBrowser(it.url)
            },
            onToggleSelect = { entry -> toggleSelected(entry) },
            onLongPress = { entry -> showItemMenu(entry) }
        )
        adapter = a
        rv.adapter = a

        sheet.actionBar.setActions(listOf("全选", "反选", "删除", "完成")) { index ->
            when (index) {
                0 -> selectAllVisible()
                1 -> invertSelection()
                2 -> deleteSelected()
                else -> exitSelection()
            }
        }
        sheet.onBack = { if (selecting) exitSelection() else Nav.pop() }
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
        render()
    }

    // ------------------------------------------------------------------ 长按菜单

    /**
     * 原版 `HistoryListActivity$2.onLongClick` → `CustomCenterRecyclerViewPopup`「请选择操作」。
     *
     * 选项随 `ViewHistory.group` 变化；olfact 没有 `group` 字段，这里实现的是普通记录
     * 那组（5 项，顺序即反编译数组顺序）。未实现运行时对应的分组不展示
     * 「置顶记录/取消置顶、复制标题、删除记录、批量删除」，依赖 `group` + `params` 字段，
     * 本轮隐藏（见 docs 第二轮缺失字段）。
     */
    private fun showItemMenu(entry: HistoryEntry) {
        if (selecting) return
        val actions = listOf("加入书签", "复制链接", "复制标题", "删除记录", "批量删除")
        Dialogs.choose(requireContext(), "请选择操作", actions, -1) { index ->
            when (index) {
                0 -> addBookmark(entry)
                1 -> copyText(entry.url, "已复制链接")
                2 -> copyText(entry.title, "已复制标题")
                3 -> deleteOne(entry)
                else -> enterSelection()
            }
        }
    }

    private fun addBookmark(entry: HistoryEntry) {
        // 原版历史长按「加入书签」→ BookmarkActivity.addBookmark → BookmarkEditPopup：
        // 打开预填标题/网址的新增书签弹窗（可改文件夹、勾选取「添加到主页」），而不是静默直存。
        BookmarkEditDialog.add(
            context = requireContext(),
            initialTitle = entry.title,
            initialUrl = entry.url,
            initialFolder = BookmarkEditDialog.currentFolder(requireContext())
        )
    }

    private fun copyText(text: String, hint: String) {
        val manager =
            requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        manager?.setPrimaryClip(ClipData.newPlainText("history", text))
        Nav.toast(hint)
    }

    // ------------------------------------------------------------------ 单条删除

    /** 原版「删除记录」：无二次确认，直接删本地记录，Toast「已删除该记录」。 */
    private fun deleteOne(entry: HistoryEntry) {
        deleteEntries(listOf(entry)) { deleted ->
            selected.remove(entry.url)
            render()
            if (deleted <= 0) {
                Nav.toast("删除失败：记录已不存在")
                return@deleteEntries
            }
            // 书签页早就支持「撤销」，历史页一直是一删就没（UI 复核）。这里对齐成 Snackbar 撤销。
            com.google.android.material.snackbar.Snackbar
                .make(requireView(), "已删除该记录", com.google.android.material.snackbar.Snackbar.LENGTH_LONG)
                .setAction("撤销") { restoreEntries(listOf(entry)) }
                .show()
        }
    }

    // ------------------------------------------------------------------ 多选

    /**
     * 原版 `HistoryListActivity$2$1.click` 的「批量删除」分支：
     * 所有行 `setSelecting(true)`、底栏 `select_bg` 设为 VISIBLE；
     * **不自动选中长按的那一行**。
     */
    private fun enterSelection() {
        selecting = true
        selected.clear()
        page?.actionBar?.visibility = View.VISIBLE
        render()
    }

    /** 原版「完成」：所有行 `setSelected(false)+setSelecting(false)`、隐藏底栏。 */
    private fun exitSelection() {
        selecting = false
        selected.clear()
        page?.actionBar?.visibility = View.GONE
        render()
    }

    private fun toggleSelected(entry: HistoryEntry) {
        if (!selected.add(entry.url)) selected.remove(entry.url)
        render()
    }

    /** 「全选」按当前可见集现算：还有未选项就全选，否则取消当前可见项。 */
    private fun selectAllVisible() {
        val visible = visibleEntries()
        val next = visible.any { it.url !in selected }
        visible.forEach { entry ->
            if (next) selected.add(entry.url) else selected.remove(entry.url)
        }
        render()
    }

    /** 原版「反选」：遍历 `rules` 逐行取反。 */
    private fun invertSelection() {
        visibleEntries().forEach { entry ->
            if (!selected.remove(entry.url)) selected.add(entry.url)
        }
        render()
    }

    /**
     * 原版 `batchDelete()`：选中集合为空 → Toast「待删除列表不能为空」；
     * 否则确认框标题「温馨提示」、正文「确认删除所选 N 条内容？注意删除后无法恢复！」，
     * 删除完成 Toast「已删除」，**没有撤销**（也没有退出多选）。
     */
    private fun deleteSelected() {
        val targets = visibleEntries().filter { selected.contains(it.url) }
        if (targets.isEmpty()) {
            Nav.toast("待删除列表不能为空")
            return
        }
        Dialogs.confirm(
            requireContext(),
            "温馨提示",
            "确认删除所选 ${targets.size} 条内容？删除后可在提示条里撤销。",
            danger = true,
            positiveLabel = "删除"
        ) {
            deleteEntries(targets) {
                targets.forEach { entry -> selected.remove(entry.url) }
                render()
                com.google.android.material.snackbar.Snackbar
                    .make(
                        requireView(),
                        "已删除 ${targets.size} 条",
                        com.google.android.material.snackbar.Snackbar.LENGTH_LONG
                    )
                    .setAction("撤销") { restoreEntries(targets) }
                    .show()
            }
        }
    }

    // ------------------------------------------------------------------ 按时间范围清空

    /**
     * 原版页头「删除」按钮（`lambda$new$28`）：XPopup `asBottomList`，
     * 标题「请选择删除时间范围」，选项顺序 过去一小时 / 过去24小时 / 过去一周 / 所有时间；
     * 选中后直接 `deleteByTime(hours)`，**没有二次确认**。
     */
    private fun showDeleteRangeMenu() {
        val labels = listOf("过去一小时", "过去24小时", "过去一周", "所有时间")
        Dialogs.choose(requireContext(), "请选择删除时间范围", labels, -1) { index ->
            deleteByTime(
                when (index) {
                    0 -> 1
                    1 -> 24
                    2 -> 168
                    else -> -1
                }
            )
        }
    }

    /**
     * 原版 `deleteByTime(hours)`：`hours<0` 视为「所有时间」（阈值 -1），
     * 否则阈值 = `now - hours*3600*1000`，删除 `rules` 里 `time > 阈值` 的记录，
     * 完成后 Toast「已删除 N 条数据」。
     */
    private fun deleteByTime(hours: Int) {
        // 原版 deleteByTime 遍历全部历史，而不是搜索过滤后的可见子集；
        // 搜索框里留着关键字时点「删除 → 过去一小时」不应只删掉匹配项。
        val targets = HistoryListModel.deleteTargets(HistoryStore.items, hours, System.currentTimeMillis())
        deleteEntries(targets) { deleted ->
            selected.clear()
            if (selecting) exitSelection() else render()
            if (deleted <= 0) {
                Nav.toast("没有可删除的记录")
                return@deleteEntries
            }
            com.google.android.material.snackbar.Snackbar
                .make(
                    requireView(),
                    "已删除 $deleted 条数据",
                    com.google.android.material.snackbar.Snackbar.LENGTH_LONG
                )
                .setAction("撤销") { restoreEntries(targets) }
                .show()
        }
    }

    /** 撤销删除：按原 visitedAt 写回（`HistoryStore.importAll` 会去重、排序并再套上限）。 */
    private fun restoreEntries(entries: List<HistoryEntry>) {
        if (entries.isEmpty()) return
        val appContext = requireContext().applicationContext
        val requested = entries.size
        viewLifecycleOwner.lifecycleScope.launch {
            runCatching { withContext(Dispatchers.IO) { HistoryStore.importAll(appContext, entries) } }
                .onSuccess { restored ->
                    render()
                    Nav.toast(
                        if (restored < requested) {
                            // 超过历史上限时最旧的刚恢复项会被裁掉，如实说明而不是报总数。
                            "已恢复 $restored/$requested 条（超出历史记录上限的部分未保留）"
                        } else {
                            "已恢复 $restored 条记录"
                        }
                    )
                }
                .onFailure { Nav.toast("恢复失败：${it.message ?: "存储错误"}") }
        }
    }

    /** 批量原子删除并等待一次落盘回执（HistoryStore 要求后台线程）。 */
    private fun deleteEntries(entries: List<HistoryEntry>, onDone: (deleted: Int) -> Unit) {
        if (entries.isEmpty()) {
            onDone(0)
            return
        }
        val appContext = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val deleted = withContext(Dispatchers.IO) {
                    HistoryStore.removeConfirmed(appContext, entries.map { it.url })
                }
                onDone(deleted)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                render()
                Nav.toast("删除失败：${error.message ?: "存储错误"}")
            }
        }
    }

    // ------------------------------------------------------------------ 渲染

    private fun visibleEntries(): List<HistoryEntry> {
        return HistoryListModel.filter(HistoryStore.items, query)
    }

    /**
     * 日期分组头按原版 `lambda$loadData$19`：
     * `SimpleDateFormat("yyyy年M月d日 EEEE", Locale.CHINA)`，与今天同一格式化结果时写「今天」；
     * 原版没有「昨天」这一档。原版无空态视图，列表为空时什么都不显示。
     */
    private fun render() {
        val a = adapter ?: return
        val items = visibleEntries()
        dayLabels.syncToday()
        val groups = dayLabels.group(items)

        val rows = ArrayList<HistoryAdapter.Item>(items.size + groups.size)
        groups.forEach { (label, entries) ->
            rows.add(HistoryAdapter.Item.Header(label))
            entries.forEach { rows.add(HistoryAdapter.Item.Entry(it, selected.contains(it.url))) }
        }
        a.submit(rows, selecting)
    }

    private fun Context.dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    override fun onResume() {
        super.onResume()
        // 从其他页面返回 / 跨过午夜后重新分组，并显示刚在浏览器里新增的记录。
        renderHandler.removeCallbacks(searchRender)
        render()
    }

    override fun onPause() {
        super.onPause()
        // 覆盖层模式下本页不会被销毁，暂停时补一次落盘，和旧实现一致。
        runCatching { HistoryStore.flush(requireContext().applicationContext) }
    }

    override fun onDestroyView() {
        renderHandler.removeCallbacks(searchRender)
        page = null
        adapter = null
        super.onDestroyView()
    }

    private companion object {
        const val SEARCH_DEBOUNCE_MS = 160L
    }
}
