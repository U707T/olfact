package cn.olfact.app.ui.download

import android.view.ViewGroup
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import cn.olfact.core.api.DownloadTask

/** 下载列表：ViewHolder 复用，进度更新只重绑可见行。 */
class DownloadAdapter(
    private val onOpen: (DownloadTask) -> Unit,
    /** 长按行：弹出该下载的操作菜单（查看详情 / 重试 / 复制地址 / 删除）。 */
    private val onMore: (DownloadTask, View) -> Unit,
    private val showTime: () -> Boolean,
    /** 失败行点状态文字直接重试，不用先进详情页。 */
    private val onRetry: (DownloadTask) -> Unit
) : RecyclerView.Adapter<DownloadAdapter.VH>() {

    private val items = mutableListOf<DownloadTask>()

    fun submit(newItems: List<DownloadTask>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(DownloadRow(parent.context))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val task = items[position]
        holder.row.bind(task, showTime(), onRetry)
        holder.row.onRowClick = { onOpen(task) }
        holder.row.setOnLongClickListener {
            onMore(task, it)
            true
        }
    }

    class VH(val row: DownloadRow) : RecyclerView.ViewHolder(row)
}
