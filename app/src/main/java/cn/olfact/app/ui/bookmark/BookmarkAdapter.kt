package cn.olfact.app.ui.bookmark

import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import cn.olfact.app.data.Bookmark

/**
 * 列表行模型：原版 `Bookmark` 同时承载文件夹（`isDir`）与书签，`BookmarkAdapter`
 * 用同一个 `item_bookmark` 布局渲染两种行。
 *
 * olfact 的 `BookmarkStore` 没有文件夹表，只有每条书签一个扁平 `folder` 字符串，
 * 所以文件夹是**由 folder 字符串聚合出来的虚拟行**，不参与删除/移动等数据操作。
 */
sealed class BookmarkNode {
    /** [sortId] 是虚拟文件夹的时间排序键：取子树内最早的 Bookmark.id。 */
    data class Folder(
        val path: String,
        val name: String,
        val count: Int,
        val sortId: Long = Long.MAX_VALUE
    ) : BookmarkNode()
    data class Entry(val bookmark: Bookmark) : BookmarkNode()
}

/**
 * 书签列表：原版 6.82 `BookmarkAdapter` 的平铺行形态（`item_bookmark`）。
 *
 * 没有行尾删除按钮 —— 原版删除走长按菜单「批量操作」/「删除书签」；
 * 未选中行白底，选中行整行 #DFDFDF（原版 ripple_disabled_grey 的实心内容色）。
 *
 * 长按（E1 `BookmarkActivity.chooseLongClickOption` / `manageGroup`）：
 * 普通态弹操作菜单（由片段实现），排序态交给 `ItemTouchHelper` 拖拽，
 * 多选态点击/长按都是切换勾选。
 */
class BookmarkAdapter(
    private val onOpenEntry: (Bookmark) -> Unit,
    private val onOpenFolder: (BookmarkNode.Folder) -> Unit,
    private val onToggleSelect: (Bookmark) -> Unit,
    private val onLongPressEntry: (Bookmark, View) -> Unit,
    private val onLongPressFolder: (BookmarkNode.Folder, View) -> Unit
) : RecyclerView.Adapter<BookmarkAdapter.VH>() {

    private val items = mutableListOf<BookmarkNode>()

    /** 多选态：点击行是「勾选」而不是「打开」。 */
    var selecting: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            notifyDataSetChanged()
        }

    /** 拖拽排序态：长按行不弹菜单（由 ItemTouchHelper 接管拖动）。 */
    var sorting: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            notifyDataSetChanged()
        }

    /** 当前选中的书签 id；由页面在 [submit] 前设置。 */
    var selectedIds: Set<Long> = emptySet()
        set(value) {
            if (field == value) return
            field = value
            notifyDataSetChanged()
        }

    val currentItems: List<BookmarkNode>
        get() = items

    /**
     * 一次提交列表内容与三种交互状态，只触发一次整表刷新。
     *
     * 旧实现在 `render()` 里依次设置 selecting / sorting / selectedIds 再 submit，
     * 每次赋值都 `notifyDataSetChanged()`，一次普通刷新触发 4 次整表重绑。
     * 参数默认沿用当前值，旧调用点仍可用。
     */
    fun submit(
        newItems: List<BookmarkNode>,
        selecting: Boolean = this.selecting,
        sorting: Boolean = this.sorting,
        selectedIds: Set<Long> = this.selectedIds
    ) {
        this.selecting = selecting
        this.sorting = sorting
        this.selectedIds = selectedIds
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    /** 拖拽排序：整行换位（文件夹行与书签行都可换位）。 */
    fun moveItem(from: Int, to: Int): Boolean {
        if (from !in items.indices || to !in items.indices) return false
        val node = items.removeAt(from)
        items.add(to, node)
        notifyItemMoved(from, to)
        return true
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val row = BookmarkRow(parent.context)
        row.layoutParams = RecyclerView.LayoutParams(
            RecyclerView.LayoutParams.MATCH_PARENT,
            RecyclerView.LayoutParams.WRAP_CONTENT
        )
        return VH(row)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        when (val node = items[position]) {
            is BookmarkNode.Entry -> {
                val bookmark = node.bookmark
                holder.row.bindEntry(bookmark, selectedIds.contains(bookmark.id))
                holder.row.setOnClickListener {
                    if (selecting) onToggleSelect(bookmark) else onOpenEntry(bookmark)
                }
                holder.row.setOnLongClickListener { view ->
                    when {
                        sorting -> true
                        selecting -> {
                            onToggleSelect(bookmark)
                            true
                        }
                        else -> {
                            onLongPressEntry(bookmark, view)
                            true
                        }
                    }
                }
            }

            is BookmarkNode.Folder -> {
                holder.row.bindFolder(node.name, node.count)
                holder.row.setOnClickListener {
                    // 多选态下文件夹以前是「死行」（点/长按都被吞、无任何反馈）。
                    // 现在允许进入目录；fragment 的 goToFolder 会清掉当前选择，语义与「退出批量再进」等价。
                    if (!sorting) onOpenFolder(node)
                }
                holder.row.setOnLongClickListener { view ->
                    when {
                        sorting -> true
                        // 原版多选态可以勾选文件夹，但 olfact 的「移动」已隐藏，
                        // 文件夹勾选没有可执行的批量动作，这里不参与多选。
                        selecting -> true
                        else -> {
                            onLongPressFolder(node, view)
                            true
                        }
                    }
                }
            }
        }
    }

    class VH(val row: BookmarkRow) : RecyclerView.ViewHolder(row)
}
