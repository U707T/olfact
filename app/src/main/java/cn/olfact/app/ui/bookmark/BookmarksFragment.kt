package cn.olfact.app.ui.bookmark

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.olfact.app.R
import cn.olfact.app.data.Bookmark
import cn.olfact.app.data.BookmarkStore
import cn.olfact.app.link.BookmarkHtml
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.app.ui.shortcut.HomeShortcutActions
import cn.olfact.core.uikit.AnchoredMenu
import cn.olfact.core.uikit.EmptyView
import cn.olfact.core.uikit.SheetSearchBar
import cn.olfact.core.uikit.SheetPageView
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.Collator
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 书签：复刻原版 6.82 `activity_bookmark` 的 UI 行为，收进 lead 的一级菜单页外壳（面板页）。
 *
 * 结构（反编译取证见 docs/audit/2026-12-19-primary-pages/bookmark-favorite.md §1）：
 * ```
 * 遮罩（点击返回）→ 16dp 圆角白面板
 * ├ 44dp 页头：标题「我的书签」（进入文件夹后 = 文件夹名）+ 右上 32dp「更多」（原版 Toolbar 溢出菜单）
 * ├ 36dp 搜索条：8dp 圆角 / #F5F5F5 / hint「搜索书签标题、链接」/ 上下 10dp、左右 15dp
 * ├ 面包屑（16sp #222222 / padding 5dp / 24dp 箭头；首段「根目录」）
 * ├ 列表：#EEF2F5 容器 + 平铺白行（32dp 圆图标 / 16.5sp 标题 / 12sp 副标题 / 0.8dp 分隔线）
 * ├ 拖拽排序时的「排序完成」浅绿渐变胶囊（44dp / 25dp 圆角 / bottom 15dp）
 * └ 多选底栏 44dp：全选 / 删除 / 完成
 * ```
 *
 * ## 与原版 6.82 的逐项对齐（均以反编译 DEX 为准）
 * - **溢出菜单**（`res/menu/bookmark_options`，8 项按原顺序）：
 *   新建书签 / 新建文件夹 / 排序方式 / 拖拽排序 / 书签导出 / 书签导入 / 秘密空间 / 失效检测。
 *   本轮实现 6 项；「新建文件夹」「秘密空间」因数据层没有文件夹表 / 明确裁剪而**隐藏**（见下）。
 * - **排序**（E1 `SortMode`）：默认排序 / 按名称排序 / 按名称倒序 / 按时间排序 / 按时间倒序；
 *   持久化 key 与原版一致（`sortMode`，存 `bookmark_ui` SharedPreferences，属 UI 偏好）。
 *   名称排序原版走 `PinyinUtil` + 小写 `compareTo`，此处用 `Collator(Locale.CHINA)`
 *   （中文按拼音序）近似；文件夹始终排在书签前（E1 `lambda$sortBookmarks$43..46`）。
 * - **拖拽排序**（E1 `sortRules`/`saveRulesPosOrder`）：仅默认排序下可用；排序中可行长按拖动，
 *   底部「排序完成」保存 orderMap（原版存 DB `bookmark_order`，此处存 SharedPreferences，
 *   key 与原版一致；键为书签 url / 文件夹 `dir:路径`）。
 * - **面包屑**（E1 `BookmarkActivity.updateDirList` + `BookmarkDirAdapter`）：首段「根目录」，
 *   进入文件夹追加一段，点任一段回退；页面标题同步为当前文件夹名。
 * - **多选**（E1 `batchSelect`/`batchDelete`/`onBackPressed`）：「全选」是取反式全选
 *   （`isSelectingAll`）；底栏原版四项「全选 / 移动 / 删除 / 完成」，
 *   移动需要 `setFolder`（数据层没有）→ **隐藏而不是改名**，只留三项。
 * - **条目长按**（E1 `chooseLongClickOption`）：普通书签的菜单顺序为
 *   后台打开 / 新窗口打开 / 编辑书签 / 拖拽排序 / 删除书签 / 加到主页 / 分享文件 / 批量操作；
 *   本轮实现「拖拽排序 / 删除书签 / 分享文件 / 批量操作」，其余因单窗口架构与无编辑 API 隐藏。
 * - **文件夹长按**（E1 `manageGroup`）：重命名文件夹 / 移动文件夹 / 删除文件夹 / 添加到主页 /
 *   批量操作；本轮实现「删除文件夹 / 批量操作」，重命名与移动需要改写 folder 字段，属数据层改动。
 *
 * ## 数据层边界（不改 `BookmarkStore` / JSON key）
 * - `BookmarkStore` 只有扁平 `folder` 字符串：文件夹是 UI 层按 folder 路径聚合出来的虚拟行；
 * - 新建书签写入当前文件夹；导出在内存拼 Chrome 书签 HTML 并通过 FileProvider 分享；
 * - 导入用系统文件选择器读 HTML，解析出文件夹层级后交给现有 `BookmarkStore.importAll`；
 * - 失效检测只读：串行发 GET 探测，仅 404/410 列入可确认删除列表；网络错误等无法确认项不删除。
 */
class BookmarksFragment : Fragment() {

    private var page: SheetPageView? = null
    private var empty: EmptyView? = null
    private var adapter: BookmarkAdapter? = null
    private var breadcrumb: BookmarkBreadcrumb? = null
    private var rv: RecyclerView? = null
    private var sortPill: TextView? = null
    private var searchBar: SheetSearchBar? = null

    private var query = ""
    private var currentPath = ""
    private var sortMode = SORT_DEFAULT
    private val orderMap = linkedMapOf<String, Int>()

    private var selecting = false
    private val selected = linkedSetOf<Long>()

    private var isSorting = false

    private val collator: Collator = Collator.getInstance(Locale.CHINA)

    /** 原版「书签导入」：`ACTION_GET_CONTENT` text/html + OPENABLE。 */
    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) importFrom(uri)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        query = savedInstanceState?.getString(KEY_QUERY) ?: query
        sortMode = prefs().getInt(KEY_SORT_MODE, SORT_DEFAULT).coerceIn(0, SORT_NAMES.lastIndex)
        loadOrderMap()
        currentPath = prefs().getString(KEY_GROUP, "").orEmpty().trim('/')

        val sheet = SheetPageView(ctx)
        page = sheet
        sheet.panelTopDp = 86

        // 原版右侧是 Toolbar 溢出菜单（三点，showAsAction=never）：32dp 图标动作 + 锚定菜单浮层。
        val more = sheet.header.addIconAction(R.drawable.ic_more, "更多") {}
        more.setOnClickListener { showOverflowMenu(more) }

        val search = sheet.searchBelow("搜索书签标题、链接", heightDp = 36, radiusDp = 8)
        searchBar = search
        // 原版书签页搜索条：上下 10dp、左右 15dp（外壳默认 5dp/10dp），底色 gray_rice #F5F5F5
        //（外壳默认 #F2F2F2）。只覆盖本页 view 的背景，不改共享外壳/颜色表。
        val searchLp = search.layoutParams as LinearLayout.LayoutParams
        searchLp.marginStart = ctx.dp(15)
        searchLp.marginEnd = ctx.dp(15)
        searchLp.topMargin = ctx.dp(10)
        searchLp.bottomMargin = ctx.dp(10)
        search.layoutParams = searchLp
        search.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = ctx.dp(8).toFloat()
            // 原版 gray_rice #F5F5F5（外壳默认 #F2F2F2 取自历史页的 gray_rice_deep）
            // 夜间改用主题的搜索框底色，避免深色面板上出现亮白条。
            setColor(
                ContextCompat.getColor(
                    ctx,
                    if (isNightMode(ctx)) cn.olfact.core.R.color.uikit_sheet_search else cn.olfact.core.R.color.uikit_white
                )
            )
        }
        search.onQueryChanged = { text ->
            if (!isSorting) {
                query = text
                render()
            }
        }
        // View 被重建（旋转 / 进程恢复）时 query 字段仍在，输入框却是空的：
        // 不把文字补回去会出现「搜索框空白但列表被过滤」的假空态。
        if (query.isNotEmpty()) {
            search.input.setText(query)
            search.input.setSelection(search.input.text.length)
        }

        val column = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        val bc = BookmarkBreadcrumb(ctx)
        breadcrumb = bc
        column.addView(
            bc,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                // 原版 dirSepRecyclerView：marginStart/End 10dp。
                marginStart = ctx.dp(10)
                marginEnd = ctx.dp(10)
            }
        )

        val content = FrameLayout(ctx)
        column.addView(
            content,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )
        sheet.body.addView(
            column,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val list = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            itemAnimator = null
            // 书签页原版是白底平铺行 + 0.8dp 分隔线（activity_bookmark 根 background=white，
            // item_bookmark 自带 ripple_white），不是历史/插件的 #EEF2F5 卡片列表。
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setPadding(0, 0, 0, ctx.dp(12))
        }
        rv = list
        content.addView(
            list,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val ev = EmptyView(ctx)
        content.addView(
            ev,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        empty = ev

        // 原版「排序完成」提示：CardView 44dp / cornerRadius 25dp / bottom 15dp / 居中；
        // 文字 16sp greenAction #109D58，背景 gradient_black_ripple（浅绿渐变）。
        val pill = TextView(ctx).apply {
            text = "排序完成"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(Color.parseColor("#FF109D58"))
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding(ctx.dp(10), 0, ctx.dp(10), 0)
            background = RippleDrawable(
                ColorStateList.valueOf(Color.parseColor("#33DFDFDF")),
                GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(0xF0E6F3E6.toInt(), 0x09000000)
                ).apply {
                    cornerRadius = ctx.dp(25).toFloat()
                },
                GradientDrawable().apply {
                    cornerRadius = ctx.dp(25).toFloat()
                    setColor(Color.WHITE)
                }
            )
            isClickable = true
            visibility = View.GONE
            setOnClickListener { saveSortOrder() }
        }
        sortPill = pill
        content.addView(
            pill,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                ctx.dp(44),
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply { bottomMargin = ctx.dp(15) }
        )

        val a = BookmarkAdapter(
            onOpenEntry = { bookmark ->
                if (!isSorting && !selecting) {
                    // 与历史页一致：先收起面板，再在下面打开网址。
                    Nav.pop()
                    Nav.openBrowser(bookmark.url)
                }
            },
            onOpenFolder = { folder -> goToFolder(folder.path) },
            onToggleSelect = { bookmark -> toggleSelected(bookmark) },
            onLongPressEntry = { bookmark, view -> showEntryMenu(bookmark, view) },
            onLongPressFolder = { folder, view -> showFolderMenu(folder, view) }
        )
        adapter = a
        list.adapter = a

        // 原版 touchHelper：排序态长按拖动换位；顺序在点「排序完成」时写入 orderMap。
        val callback = object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            0
        ) {
            override fun isLongPressDragEnabled(): Boolean = isSorting

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean = a.moveItem(viewHolder.adapterPosition, target.adapterPosition)

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
        }
        ItemTouchHelper(callback).attachToRecyclerView(list)

        // 原版 select_bg 四项「全选 / 移动 / 删除 / 完成」；「移动」需要 setFolder（数据层没有）
        // → 隐藏而不是改名，见类注释。
        sheet.actionBar.setActions(listOf("全选", "删除", "完成")) { index ->
            when (index) {
                0 -> selectAllVisible()
                1 -> deleteSelected()
                else -> exitSelection()
            }
        }

        sheet.onBack = { handleBack() }
        return sheet
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (!selecting && !isSorting && currentPath.isBlank()) {
                        isEnabled = false
                        Nav.pop()
                    } else {
                        handleBack()
                    }
                }
            }
        )
        render()
    }

    // ------------------------------------------------------------------ UI 偏好

    private fun prefs() = requireContext().getSharedPreferences("bookmark_ui", Context.MODE_PRIVATE)

    /** 原版 `orderMap`（key = url 或 `dir:标题`，value = 顺序号）。 */
    private fun loadOrderMap() {
        orderMap.clear()
        val raw = prefs().getString(KEY_ORDER, null) ?: return
        runCatching {
            val obj = JSONObject(raw)
            obj.keys().forEach { key -> orderMap[key] = obj.optInt(key, Int.MAX_VALUE) }
        }
    }

    private fun saveOrderMap() {
        val obj = JSONObject()
        orderMap.forEach { (key, value) -> runCatching { obj.put(key, value) } }
        runCatching { prefs().edit().putString(KEY_ORDER, obj.toString()).apply() }
    }

    private fun persistGroup() {
        prefs().edit().putString(KEY_GROUP, currentPath).apply()
    }

    // ------------------------------------------------------------------ 返回

    /**
     * 原版 `onBackPressed`：多选 → 点「完成」；文件夹内 → 退上一级（正在排序时只提示
     * 「正在排序中，请先保存哦」）；其它 → 关闭页面。
     */
    private fun handleBack() {
        when {
            selecting -> exitSelection()
            isSorting -> Nav.toast("正在排序中，请先保存哦")
            currentPath.isNotBlank() -> goToFolder(currentPath.substringBeforeLast('/', ""))
            else -> Nav.pop()
        }
    }

    // ------------------------------------------------------------------ 面包屑 / 目录

    private fun goToFolder(path: String) {
        if (isSorting) {
            Nav.toast("正在排序中，请先保存哦")
            return
        }
        currentPath = path.trim('/')
        persistGroup()
        selected.clear()
        // 点面包屑/文件夹是明确的目录导航：清掉搜索词，否则仍显示全量搜索结果而不是该目录。
        if (query.isNotEmpty()) {
            query = ""
            searchBar?.input?.setText("")
        }
        render()
        rv?.scrollToPosition(0)
    }

    private fun crumbs(): List<BookmarkBreadcrumb.Crumb> {
        val list = mutableListOf(BookmarkBreadcrumb.Crumb("", "根目录"))
        if (currentPath.isNotBlank()) {
            var acc = ""
            currentPath.split('/').filter { it.isNotBlank() }.forEach { part ->
                acc = if (acc.isBlank()) part else "$acc/$part"
                list.add(BookmarkBreadcrumb.Crumb(acc, part))
            }
        }
        return list
    }

    /** `folder` 只有一层普通字符串，根目录与老的「默认」都归一化为 `""`。 */
    private fun normalizeFolder(folder: String): String {
        val trimmed = folder.trim().trim('/')
        return if (trimmed.isEmpty() || trimmed == "默认") "" else trimmed
    }

    private fun bookmarkInSubtree(folderPath: String, path: String): Boolean =
        path.isBlank() || folderPath == path || folderPath.startsWith("$path/")

    /** 某个路径下的直接子文件夹（由书签的 folder 字符串前缀聚合）。 */
    private fun childFolders(prefix: String): List<String> {
        val base = if (prefix.isBlank()) "" else "$prefix/"
        val result = linkedSetOf<String>()
        BookmarkStore.items.forEach { bookmark ->
            val folder = normalizeFolder(bookmark.folder)
            if (folder.isBlank() || !folder.startsWith(base)) return@forEach
            val rest = folder.substring(base.length)
            if (rest.isBlank()) return@forEach
            val child = rest.substringBefore('/')
            if (child.isNotBlank()) result.add(base + child)
        }
        return result.toList()
    }

    // ------------------------------------------------------------------ 渲染

    private fun render() {
        val a = adapter ?: return
        val ev = empty ?: return
        val p = page ?: return
        // 拖动中的顺序只存在于适配器内，恢复前台等刷新不能覆盖未保存的排列。
        if (isSorting && a.sorting) return
        searchBar?.input?.isEnabled = !isSorting

        val nodes = buildNodes()
        // 选中项可能已被删除/被搜索过滤掉：只保留仍在当前列表里的书签。
        val visibleIds = nodes.filterIsInstance<BookmarkNode.Entry>().mapTo(HashSet()) { it.bookmark.id }
        selected.retainAll(visibleIds)

        a.submit(nodes, selecting, isSorting, selected.toSet())

        p.header.title = if (currentPath.isBlank()) "我的书签" else currentPath.substringAfterLast('/')
        p.actionBar.visibility = if (selecting) View.VISIBLE else View.GONE
        sortPill?.visibility = if (isSorting) View.VISIBLE else View.GONE
        breadcrumb?.submit(crumbs()) { crumb -> goToFolder(crumb.path) }

        if (nodes.isEmpty()) {
            // 原版空态只有一句灰字：没有大图标、没有按钮（E1 DEX 字面量「还没有书签哦」）。
            ev.visibility = View.VISIBLE
            ev.showIcon(false)
            ev.hideAction()
            ev.text = when {
                query.isNotBlank() -> "没有匹配「$query」的书签"
                else -> getString(R.string.empty_bookmarks)
            }
        } else {
            ev.visibility = View.GONE
        }
    }

    private fun buildNodes(): List<BookmarkNode> {
        val all = BookmarkStore.items
        val nodes = ArrayList<BookmarkNode>()
        if (query.isNotBlank()) {
            // 原版 generateShowList(query)：搜索作用于全量书签，不再显示文件夹行。
            val q = query
            all.filter { it.title.contains(q, true) || it.url.contains(q, true) }
                .forEach { nodes.add(BookmarkNode.Entry(it)) }
        } else {
            childFolders(currentPath).forEach { path ->
                var count = 0
                var sortId = Long.MAX_VALUE
                all.forEach { bookmark ->
                    if (bookmarkInSubtree(normalizeFolder(bookmark.folder), path)) {
                        count++
                        if (bookmark.id < sortId) sortId = bookmark.id
                    }
                }
                nodes.add(BookmarkNode.Folder(path, path.substringAfterLast('/'), count, sortId))
            }
            all.filter { normalizeFolder(it.folder) == currentPath }
                .forEach { nodes.add(BookmarkNode.Entry(it)) }
        }
        return nodes.sortedWith { left, right -> compareNodes(left, right) }
    }

    /**
     * 排序（E1 `SortMode` + `lambda$sortBookmarks$43..46`）：
     * 名称/时间模式都把文件夹排在书签前；名称用 Collator 近似原版拼音排序；
     * 字数相同/无法区分时用 id 兜底（原版用 `getId()`）。
     */
    private fun compareNodes(left: BookmarkNode, right: BookmarkNode): Int {
        val leftDir = left is BookmarkNode.Folder
        val rightDir = right is BookmarkNode.Folder
        if (leftDir != rightDir) return if (leftDir) -1 else 1
        return when (sortMode) {
            SORT_NAME -> compareTitle(left, right, reverse = false)
            SORT_NAME_REVERSE -> compareTitle(left, right, reverse = true)
            SORT_TIME -> compareId(left, right)
            SORT_TIME_REVERSE -> -compareId(left, right)
            else -> {
                val leftOrder = orderMap[nodeKey(left)] ?: Int.MAX_VALUE
                val rightOrder = orderMap[nodeKey(right)] ?: Int.MAX_VALUE
                if (leftOrder != rightOrder) leftOrder.compareTo(rightOrder) else 0
            }
        }
    }

    private fun compareTitle(left: BookmarkNode, right: BookmarkNode, reverse: Boolean): Int {
        val result = collator.compare(
            nodeTitle(left).lowercase(Locale.ROOT),
            nodeTitle(right).lowercase(Locale.ROOT)
        ).let { if (it != 0) it else compareId(left, right) }
        return if (reverse) -result else result
    }

    private fun compareId(left: BookmarkNode, right: BookmarkNode): Int {
        val leftId = when (left) {
            is BookmarkNode.Entry -> left.bookmark.id
            is BookmarkNode.Folder -> left.sortId
        }
        val rightId = when (right) {
            is BookmarkNode.Entry -> right.bookmark.id
            is BookmarkNode.Folder -> right.sortId
        }
        return leftId.compareTo(rightId)
    }

    private fun nodeTitle(node: BookmarkNode): String = when (node) {
        is BookmarkNode.Folder -> node.name
        is BookmarkNode.Entry -> node.bookmark.title.ifBlank { node.bookmark.url }
    }

    private fun nodeKey(node: BookmarkNode): String = when (node) {
        is BookmarkNode.Folder -> "dir:${node.path}"
        is BookmarkNode.Entry -> node.bookmark.url
    }

    private fun visibleEntries(): List<Bookmark> =
        adapter?.currentItems?.filterIsInstance<BookmarkNode.Entry>()?.map { it.bookmark }
            ?: emptyList()

    // ------------------------------------------------------------------ 多选

    /** 原版 `batchSelect`：进入多选态，全部行 selecting=true，**不自动选中**任何一行。 */
    private fun enterSelectionMode() {
        selecting = true
        selected.clear()
        adapter?.selecting = true
        page?.actionBar?.visibility = View.VISIBLE
        render()
    }

    /** 原版「完成」：所有行 `setSelected(false)+setSelecting(false)`、隐藏底栏。 */
    private fun exitSelection() {
        selecting = false
        selected.clear()
        adapter?.selecting = false
        page?.actionBar?.visibility = View.GONE
        render()
    }

    private fun toggleSelected(bookmark: Bookmark) {
        if (!selected.add(bookmark.id)) selected.remove(bookmark.id)
        render()
    }

    /**
     * 原版「全选」：还有未选项就全选当前可见项，否则取消当前可见项。
     *
     * 旧实现用翻转的 `isSelectingAll` 标志：全选后手动取消一项、或进入文件夹后，
     * 标志仍是 true，再点「全选」会把所有项取消。改为按当前可见集现算，和实际选择状态一致。
     */
    private fun selectAllVisible() {
        val visible = visibleEntries()
        val next = visible.any { it.id !in selected }
        visible.forEach { bookmark ->
            if (next) selected.add(bookmark.id) else selected.remove(bookmark.id)
        }
        render()
    }

    /** 原版 `batchDelete`：空集合提示「待删除列表不能为空」，确认文案照抄。 */
    private fun deleteSelected() {
        val targets = visibleEntries().filter { selected.contains(it.id) }
        if (targets.isEmpty()) {
            Nav.toast("待删除列表不能为空")
            return
        }
        val appContext = requireContext().applicationContext
        Dialogs.confirm(
            requireContext(),
            "温馨提示",
            "确认删除所选内容？注意删除后无法恢复！",
            danger = true,
            positiveLabel = "删除"
        ) {
            val removed = captureRemovedBookmarks(targets)
            if (removed.isEmpty()) {
                exitSelection()
                return@confirm
            }
            removed.forEach { (_, bookmark) -> BookmarkStore.remove(appContext, bookmark.id) }
            exitSelection()
            Snackbar.make(requireView(), "删除成功", Snackbar.LENGTH_LONG).setAction("撤销") {
                restoreRemovedBookmarks(appContext, removed)
            }.show()
        }
    }

    /** 删除前记录数据索引；撤销时按原索引升序放回，列表顺序也随之还原。 */
    private fun captureRemovedBookmarks(targets: List<Bookmark>): List<Pair<Int, Bookmark>> {
        val ids = targets.mapTo(HashSet()) { it.id }
        return BookmarkStore.items.mapIndexedNotNull { index, bookmark ->
            if (bookmark.id in ids) index to bookmark else null
        }
    }

    private fun restoreRemovedBookmarks(
        appContext: Context,
        removed: List<Pair<Int, Bookmark>>
    ) {
        removed.sortedBy { it.first }.forEach { (index, bookmark) ->
            BookmarkStore.restoreAt(appContext, bookmark, index)
        }
        render()
    }

    // ------------------------------------------------------------------ 溢出菜单

    /** 原版 `res/menu/bookmark_options` 8 项的真实顺序；隐藏项见类注释。 */
    private fun showOverflowMenu(anchor: View) {
        if (selecting) {
            Nav.toast("批量操作中，不支持此操作")
            return
        }
        if (isSorting) {
            Nav.toast("正在排序中，请先保存哦")
            return
        }
        val labels = listOf("新建书签", "排序方式", "拖拽排序", "书签导出", "书签导入", "失效检测")
        AnchoredMenu.show(anchor, labels) { index ->
            when (index) {
                0 -> addBookmark()
                1 -> showSortModeSelect()
                2 -> enterSortMode()
                3 -> exportBookmarks()
                4 -> importLauncher.launch(arrayOf("text/html", "text/plain"))
                else -> checkBookmarks()
            }
        }
    }

    /** 原版新建书签：标题/网址/图标/文件夹 + 「添加到主页」，保存成功后刷新当前列表。 */
    private fun addBookmark() {
        val folder = if (currentPath.isBlank()) "默认" else currentPath
        BookmarkEditDialog.add(
            context = requireContext(),
            initialFolder = folder,
            onSaved = { render() }
        )
    }

    private fun showSortModeSelect() {
        Dialogs.choose(requireContext(), "", SORT_NAMES, sortMode) { index ->
            sortMode = index.coerceIn(0, SORT_NAMES.lastIndex)
            prefs().edit().putInt(KEY_SORT_MODE, sortMode).apply()
            // 原版 lambda$showSortModeSelect$42：Toast「已设置为」+ 名称，然后重排并刷新。
            Nav.toast("已设置为${SORT_NAMES[sortMode]}")
            render()
        }
    }

    /** 原版 `sortRules()`：非默认排序不支持拖拽；批量操作中不支持；否则提示「长按拖拽排序哦」。 */
    private fun enterSortMode() {
        if (query.isNotBlank()) {
            Nav.toast("请先清空搜索，再在当前目录拖拽排序")
            return
        }
        if (sortMode != SORT_DEFAULT) {
            Nav.toast("当前排序方式为${SORT_NAMES[sortMode]}，不支持拖拽排序")
            return
        }
        if (selecting) {
            Nav.toast("批量操作中，不支持此操作")
            return
        }
        searchBar?.input?.apply {
            clearFocus()
            if (text.isNotEmpty()) setText("")
        }
        isSorting = true
        render()
        Nav.toast("长按拖拽排序哦")
    }

    /** 原版 `saveRulesPosOrder()`：为当前列表逐行写 orderMap，提示「已保存排序结果」。 */
    private fun saveSortOrder() {
        if (!isSorting) return
        adapter?.currentItems?.forEachIndexed { index, node ->
            orderMap[nodeKey(node)] = index + 1
        }
        saveOrderMap()
        searchBar?.input?.apply { if (text.isNotEmpty()) setText("") }
        isSorting = false
        Nav.toast("已保存排序结果")
        render()
    }

    // ------------------------------------------------------------------ 导入 / 导出

    /**
     * 原版「书签导出」生成 `share-bookmarks.html`；这里在内存拼 Chrome 书签 HTML，
     * 写 cache 后经 FileProvider 分享（不改数据层、不需要额外权限）。
     */
    private fun exportBookmarks() {
        val all = BookmarkStore.items
        if (all.isEmpty()) {
            Nav.toast("还没有书签哦")
            return
        }
        runCatching {
            val file = File(requireContext().cacheDir, "share-bookmarks.html")
            file.writeText(buildBookmarkHtml(all), Charsets.UTF_8)
            val uri = FileProvider.getUriForFile(
                requireContext(),
                "${requireContext().packageName}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/html"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "书签导出")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "导出成功，请选择操作"))
        }.onFailure {
            Nav.toast("导出失败：${it.message ?: "文件写入错误"}")
        }
    }

    private fun buildBookmarkHtml(all: List<Bookmark>): String {
        val sb = StringBuilder()
        sb.append("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n")
        sb.append("<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n")
        sb.append("<TITLE>Bookmarks</TITLE>\n<H1>Bookmarks</H1>\n<DL><p>\n")
        fun writeLevel(prefix: String, depth: Int) {
            val pad = "    ".repeat(depth)
            all.filter { normalizeFolder(it.folder) == prefix }.forEach { bookmark ->
                sb.append(pad).append("<DT><A HREF=\"").append(escapeHtml(bookmark.url))
                    .append("\" ADD_DATE=\"").append(bookmark.createdAt / 1000).append("\">")
                    .append(escapeHtml(bookmark.title.ifBlank { bookmark.url })).append("</A>\n")
            }
            childFolders(prefix).forEach { path ->
                sb.append(pad).append("<DT><H3>")
                    .append(escapeHtml(path.substringAfterLast('/'))).append("</H3>\n")
                sb.append(pad).append("<DL><p>\n")
                writeLevel(path, depth + 1)
                sb.append(pad).append("</DL><p>\n")
            }
        }
        writeLevel("", 1)
        sb.append("</DL><p>\n")
        return sb.toString()
    }

    private fun importFrom(uri: Uri) {
        val ctx = requireContext()
        val appContext = ctx.applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    // 之前 readBytes() 整份读、没有上限：误选几十 MB 的下载页/视频会直接 OOM，
                    // 而 OutOfMemoryError 不是 Exception，下面的 catch 接不住（审计 2026-12-22 P2）。
                    val html = ctx.contentResolver.openInputStream(uri)?.use { stream ->
                        readTextLimited(stream, MAX_IMPORT_BYTES)
                    }
                    when {
                        html == null -> ImportResult(parsed = 0, added = 0, tooLarge = true)
                        else -> {
                            currentCoroutineContext().ensureActive()
                            val entries = BookmarkHtml.parse(html, MAX_IMPORT_ITEMS)
                            currentCoroutineContext().ensureActive()
                            val bookmarks = toBookmarks(entries, System.currentTimeMillis())
                            ImportResult(
                                parsed = entries.size,
                                added = if (bookmarks.isEmpty()) 0 else BookmarkStore.importAll(appContext, bookmarks)
                            )
                        }
                    }
                }
                if (!isAdded || view == null) return@launch
                when {
                    result.tooLarge ->
                        Nav.toast("文件过大（超过 ${MAX_IMPORT_BYTES / 1024 / 1024}MB），请选择浏览器导出的书签 HTML")

                    result.parsed <= 0 ->
                        Nav.toast("没有解析到书签：请用浏览器「导出书签」生成的 HTML 文件")

                    result.added <= 0 ->
                        Nav.toast("这 ${result.parsed} 条书签已经存在，没有新增")

                    else -> {
                        val skipped = (result.parsed - result.added).coerceAtLeast(0)
                        Nav.toast(
                            if (skipped > 0) "成功导入 ${result.added} 条书签，跳过 $skipped 条已存在"
                            else "成功导入 ${result.added} 条书签"
                        )
                        render()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (tooLarge: OutOfMemoryError) {
                // 兜底：即使前面的上限判断没拦住，也不要让进程崩在书签页。
                if (isAdded && view != null) Nav.toast("文件过大，无法导入")
            } catch (error: Exception) {
                if (!isAdded || view == null) return@launch
                Nav.toast("导入失败：${error.message ?: "文件读取错误"}")
            }
        }
    }

    /** 导入结果：解析条数 / 实际新增 / 是否因为超过上限被拒绝。 */
    private data class ImportResult(val parsed: Int, val added: Int, val tooLarge: Boolean = false)

    /** 按 UTF-8 读取，超过 [limit] 字节返回 null（不把整份文件读进内存）。 */
    private fun readTextLimited(stream: java.io.InputStream, limit: Int): String? {
        val out = java.io.ByteArrayOutputStream(minOf(limit, 64 * 1024))
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read <= 0) break
            total += read
            if (total > limit) return null
            out.write(buffer, 0, read)
        }
        return out.toString("UTF-8")
    }

    /**
     * 导入解析交给 [BookmarkHtml]（纯 Kotlin，离线单测覆盖 Chrome / Firefox / 无引号 HREF）。
     * 这里只负责分配 id 与创建时间：同一份 HTML 每次导入得到稳定顺序。
     */
    private fun toBookmarks(entries: List<BookmarkHtml.Entry>, now: Long): List<Bookmark> =
        entries.mapIndexed { index, entry ->
            Bookmark(
                id = now * 1000 + index,
                title = entry.title,
                url = entry.url,
                folder = entry.folder,
                createdAt = now
            )
        }

    private fun escapeHtml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    // ------------------------------------------------------------------ 失效检测

    /**
     * 原版「失效检测」：确认框「点击确定按钮后软件会开始校验所有书签链接，列出已失效的书签地址」，
     * 校验中提示「校验中，请稍候」，最后无失效则「无失效书签」，否则列出失效项。
     *
     * olfact 没有原版的检测服务；这里做只读 HTTP 探测（GET + 5s 超时，跟随重定向）。
     * 只有明确的 404/410 才确认失效；网络异常、超时和其他状态码都无法确认，不参与删除。
     */
    private fun checkBookmarks() {
        Dialogs.confirm(
            requireContext(),
            "温馨提示",
            "点击确定按钮后软件会开始校验所有书签链接，列出已失效的书签地址",
            positiveLabel = "确定"
        ) {
            val targets = BookmarkStore.items.filter {
                it.url.startsWith("http://") || it.url.startsWith("https://")
            }
            if (targets.isEmpty()) {
                Nav.toast("无失效书签")
                return@confirm
            }
            Nav.toast("校验中，请稍候")
            viewLifecycleOwner.lifecycleScope.launch {
                val (broken, inconclusive) = withContext(Dispatchers.IO) {
                    val broken = ArrayList<Bookmark>()
                    var inconclusive = 0
                    for (bookmark in targets) {
                        currentCoroutineContext().ensureActive()
                        when (probeBookmark(bookmark.url)) {
                            ProbeResult.BROKEN -> broken.add(bookmark)
                            ProbeResult.INCONCLUSIVE -> inconclusive++
                            ProbeResult.REACHABLE -> Unit
                        }
                    }
                    broken to inconclusive
                }
                if (!isAdded || view == null) return@launch
                when {
                    broken.isNotEmpty() -> showBrokenBookmarks(broken, inconclusive)
                    inconclusive > 0 -> Nav.toast("$inconclusive 条无法确认失效，未删除任何书签")
                    else -> Nav.toast("无失效书签")
                }
            }
        }
    }

    private enum class ProbeResult { REACHABLE, BROKEN, INCONCLUSIVE }

    private fun probeBookmark(url: String): ProbeResult {
        val connection = try {
            URL(url).openConnection() as? HttpURLConnection
        } catch (error: Exception) {
            null
        } ?: return ProbeResult.INCONCLUSIVE
        return try {
            connection.requestMethod = "GET"
            connection.instanceFollowRedirects = true
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) olfact")
            when (connection.responseCode) {
                in 200..399 -> ProbeResult.REACHABLE
                404, 410 -> ProbeResult.BROKEN
                else -> ProbeResult.INCONCLUSIVE
            }
        } catch (error: Exception) {
            ProbeResult.INCONCLUSIVE
        } finally {
            connection.disconnect()
        }
    }

    /** 只列出并删除已确认失效（404/410）的条目；无法确认的条数只做提示。 */
    private fun showBrokenBookmarks(broken: List<Bookmark>, inconclusive: Int) {
        val preview = broken.take(10).joinToString("\n") { it.title.ifBlank { it.url } }
        val suffix = if (broken.size > 10) "\n…共 ${broken.size} 条确认失效" else ""
        val uncertain = if (inconclusive > 0) {
            "\n另有 $inconclusive 条无法确认，未列入删除"
        } else {
            ""
        }
        Dialogs.confirm(
            requireContext(),
            "已确认失效的书签",
            preview + suffix + uncertain,
            danger = true,
            positiveLabel = "删除失效"
        ) {
            val appContext = requireContext().applicationContext
            broken.forEach { BookmarkStore.remove(appContext, it.id) }
            Nav.toast("删除成功")
            render()
        }
    }

    // ------------------------------------------------------------------ 长按菜单

    /**
     * 原版条目长按（E1 `chooseLongClickOption`）普通书签的 8 项：
     * 后台打开 / 新窗口打开 / 编辑书签 / 拖拽排序 / 删除书签 / 加到主页 / 分享文件 / 批量操作。
     * 后台打开/新窗口打开在本应用单窗口模型下无对应入口；其余 6 项全部按原版相对顺序落地。
     */
    private fun showEntryMenu(bookmark: Bookmark, anchor: View) {
        if (selecting || isSorting) return
        AnchoredMenu.showEntries(
            anchor,
            listOf(
                AnchoredMenu.MenuEntry("编辑书签", R.drawable.ic_edit),
                AnchoredMenu.MenuEntry("拖拽排序", R.drawable.ic_sort),
                AnchoredMenu.MenuEntry("删除书签", R.drawable.ic_close, danger = true),
                AnchoredMenu.MenuEntry("加到主页", R.drawable.ic_home),
                AnchoredMenu.MenuEntry("分享文件", R.drawable.ic_share),
                AnchoredMenu.MenuEntry("批量操作", R.drawable.ic_grid)
            )
        ) { index ->
            when (index) {
                0 -> BookmarkEditDialog.edit(requireContext(), bookmark) { render() }
                1 -> enterSortMode()
                2 -> deleteOne(bookmark)
                4 -> shareText(bookmark.title.ifBlank { bookmark.url }, bookmark.url)
                5 -> enterSelectionMode()
                else -> addToHome(bookmark)
            }
        }
    }

    /** 原版条目长按「加到主页」：与加书签弹窗的「添加到主页」共用落库与判重/提示。 */
    private fun addToHome(bookmark: Bookmark) {
        val result = HomeShortcutActions.addFromBookmark(
            requireContext(),
            bookmark.title,
            bookmark.url,
            bookmark.icon
        )
        HomeShortcutActions.message(result)?.let { Nav.toast(it) }
    }

    /** 原版 `manageGroup`：重命名 / 移动 / 删除文件夹 / 添加到主页 / 批量操作；无数据层的重命名/移动隐藏。 */
    private fun showFolderMenu(folder: BookmarkNode.Folder, anchor: View) {
        if (selecting || isSorting) return
        AnchoredMenu.showEntries(
            anchor,
            listOf(
                AnchoredMenu.MenuEntry("删除文件夹", R.drawable.ic_close, danger = true),
                AnchoredMenu.MenuEntry("添加到主页", R.drawable.ic_home),
                AnchoredMenu.MenuEntry("批量操作", R.drawable.ic_grid)
            )
        ) { index ->
            when (index) {
                0 -> deleteFolder(folder)
                1 -> addFolderToHome(folder)
                else -> enterSelectionMode()
            }
        }
    }

    /** 原版文件夹长按「添加到主页」：生成打开该文件夹的首页快捷方式；重复添加给原版同款提示。 */
    private fun addFolderToHome(folder: BookmarkNode.Folder) {
        val result = HomeShortcutActions.addFromFolder(requireContext(), folder.name, folder.path)
        HomeShortcutActions.message(result)?.let { Nav.toast(it) }
    }

    private fun deleteOne(bookmark: Bookmark) {
        val appContext = requireContext().applicationContext
        Dialogs.confirm(
            requireContext(),
            "删除书签",
            "确认删除该书签？注意删除后无法恢复！",
            danger = true,
            positiveLabel = "删除"
        ) {
            val index = BookmarkStore.items.indexOfFirst { it.id == bookmark.id }
            if (index < 0) return@confirm
            BookmarkStore.remove(appContext, bookmark.id)
            render()
            Snackbar.make(requireView(), "删除成功", Snackbar.LENGTH_LONG).setAction("撤销") {
                BookmarkStore.restoreAt(appContext, bookmark, index)
                render()
            }.show()
        }
    }

    private fun deleteFolder(folder: BookmarkNode.Folder) {
        val appContext = requireContext().applicationContext
        val removed = BookmarkStore.items.mapIndexedNotNull { index, bookmark ->
            if (bookmarkInSubtree(normalizeFolder(bookmark.folder), folder.path)) {
                index to bookmark
            } else {
                null
            }
        }
        if (removed.isEmpty()) {
            Nav.toast("文件夹已经是空的")
            return
        }
        Dialogs.confirm(
            requireContext(),
            "温馨提示",
            "确定删除该文件夹以及下面的所有书签吗？注意删除后无法恢复",
            danger = true,
            positiveLabel = "删除"
        ) {
            removed.forEach { (_, bookmark) -> BookmarkStore.remove(appContext, bookmark.id) }
            selected.clear()
            render()
            Snackbar.make(requireView(), "删除成功", Snackbar.LENGTH_LONG).setAction("撤销") {
                restoreRemovedBookmarks(appContext, removed)
            }.show()
        }
    }

    private fun shareText(subject: String, url: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, subject)
                putExtra(Intent.EXTRA_TEXT, url)
            }
            startActivity(Intent.createChooser(intent, "分享"))
        }.onFailure { Nav.toast("分享失败") }
    }

    // ------------------------------------------------------------------ 生命周期

    override fun onResume() {
        super.onResume()
        // 从浏览器返回、或别处增删书签后刷新（覆盖层模式下本页不会被重建）。
        render()
    }

    override fun onPause() {
        super.onPause()
        runCatching { BookmarkStore.flush(requireContext().applicationContext) }
    }

    override fun onDestroyView() {
        page = null
        empty = null
        adapter = null
        breadcrumb = null
        rv = null
        sortPill = null
        searchBar = null
        super.onDestroyView()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_QUERY, query)
    }

    private fun Context.dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()

    private companion object {
        /** 导入上限：4MB / 5000 条。浏览器导出的书签 HTML 通常几十 KB。 */
        const val MAX_IMPORT_BYTES = 4 * 1024 * 1024
        const val MAX_IMPORT_ITEMS = 5_000

        const val KEY_SORT_MODE = "sortMode"
        const val KEY_GROUP = "bookmarkSelectedGroup"
        const val KEY_ORDER = "bookmark_order"
        const val KEY_QUERY = "bookmark_query"

        const val SORT_DEFAULT = 0
        const val SORT_NAME = 1
        const val SORT_NAME_REVERSE = 2
        const val SORT_TIME = 3
        const val SORT_TIME_REVERSE = 4

        /** 原版 `SortMode` 的 5 档名称（E1 `<clinit>` 字面量）。 */
        val SORT_NAMES = listOf("默认排序", "按名称排序", "按名称倒序", "按时间排序", "按时间倒序")
    }
}

private fun isNightMode(context: Context): Boolean = (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
