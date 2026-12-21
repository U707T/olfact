package cn.olfact.app.ui.download

import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import cn.olfact.core.api.DownloadState
import cn.olfact.core.api.DownloadTask

/**
 * 下载列表：ViewHolder 复用，进度更新只重绑可见行。
 *
 * 行类型对照原版 `DownloadRecordsAdapter`：
 * - `RuleHolder`（`item_download`）→ [Row.Task]
 * - `DirHolder`（`item_download_dir`）→ [Row.Dir]，只在「分类显示」开启时出现。
 *
 * 点击/长按沿用原版 `OnItemClickListener`：多选态点行 = 切换选中；非多选时完成行打开详情，
 * 未完成行与长按都弹该行的操作菜单。
 */
class DownloadAdapter(
    private val onOpen: (DownloadTask) -> Unit,
    /** 行菜单（原版：未完成的行点击 / 任意行长按都会打开操作菜单）。 */
    private val onMore: (DownloadTask, View) -> Unit,
    private val showTime: () -> Boolean,
    /** 多选态点行：切换选中。 */
    private val onToggleSelect: (DownloadTask) -> Unit,
    /** 点分类行：进入该分类。 */
    private val onDirClick: (DownloadFormat.Kind) -> Unit
) : RecyclerView.Adapter<DownloadAdapter.VH>() {

    /** 列表行：任务行或分类行。 */
    sealed class Row {
        class Task(val task: DownloadTask) : Row()
        class Dir(val kind: DownloadFormat.Kind, val count: Int) : Row()
    }

    sealed class VH(view: View) : RecyclerView.ViewHolder(view) {
        class TaskRow(val row: DownloadRow) : VH(row)
        class DirRow(val row: DownloadDirRow) : VH(row)
    }

    private val items = mutableListOf<Row>()
    private var selectedIds: Set<String> = emptySet()

    /** 多选态：点击行是「勾选」而不是「打开」。 */
    var selecting: Boolean = false

    fun submit(newItems: List<Row>, selected: Set<String> = emptySet()) {
        items.clear()
        items.addAll(newItems)
        selectedIds = selected
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int =
        if (items[position] is Row.Dir) TYPE_DIR else TYPE_TASK

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        if (viewType == TYPE_DIR) VH.DirRow(DownloadDirRow(parent.context))
        else VH.TaskRow(DownloadRow(parent.context))

    override fun onBindViewHolder(holder: VH, position: Int) {
        when (val row = items[position]) {
            is Row.Task -> {
                val task = row.task
                val vh = holder as VH.TaskRow
                vh.row.bind(task, showTime(), selectedIds.contains(task.id))
                vh.row.onRowClick = {
                    when {
                        selecting -> onToggleSelect(task)
                        // 点行统一进详情页：以前未完成行点一下直接在行上弹菜单，
                        // 用户「想看看下到哪了」却被菜单挡住（UI 复核）。
                        // 快捷操作走长按行（仍保留），详情页里也有暂停/继续/删除。
                        else -> onOpen(task)
                    }
                }
                // 行尾「⋯」：不点行也能打开操作菜单；多选态隐藏，避免与勾选冲突。
                vh.row.setMoreAction(if (selecting) null else ({ onMore(task, vh.row) }))
                vh.row.setOnLongClickListener {
                    if (selecting) onToggleSelect(task) else onMore(task, vh.row)
                    true
                }
            }
            is Row.Dir -> {
                val vh = holder as VH.DirRow
                vh.row.bind(row.kind, row.count) { onDirClick(row.kind) }
            }
        }
    }

    private companion object {
        const val TYPE_TASK = 0
        const val TYPE_DIR = 1
    }
}
