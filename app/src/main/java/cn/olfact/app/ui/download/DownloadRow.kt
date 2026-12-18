package cn.olfact.app.ui.download

import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import cn.olfact.app.R
import cn.olfact.core.api.DownloadState
import cn.olfact.core.api.DownloadTask
import cn.olfact.core.uikit.dpF

/**
 * 下载列表行（对照原版 item_download）：
 * 白底 8dp 圆角卡片、16.5sp 标题、时间行、进度条、底部分三列的「状态 / 已下载 / 速度」。
 *
 * 没有直接复用 [cn.olfact.core.uikit.ListRow]：原版行是卡片 + 三列统计，
 * ListRow 的「标题/副标题/尾部文字」结构塞不下，而且 ListRow 还被书签/历史等页面共用。
 */
class DownloadRow(context: Context) : LinearLayout(context) {

    private val iconView = ImageView(context).apply {
        setImageResource(R.drawable.ic_file)
        imageTintList = ContextCompat.getColorStateList(context, R.color.media_text_secondary)
        layoutParams = LayoutParams(context.dpF(24f), context.dpF(24f)).apply {
            marginEnd = context.dpF(10f)
        }
        scaleType = ImageView.ScaleType.FIT_CENTER
    }

    private val titleView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.media_row_title))
        setTextColor(ContextCompat.getColor(context, R.color.media_text_primary))
        maxLines = 3
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    private val timeView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.media_row_meta))
        setTextColor(ContextCompat.getColor(context, R.color.media_text_secondary))
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        visibility = GONE
    }

    private val progressView = ProgressBar(
        context, null, android.R.attr.progressBarStyleHorizontal
    ).apply {
        max = 100
        minimumHeight = context.dpF(2f)
        progressTintList = ContextCompat.getColorStateList(context, R.color.media_accent)
        progressBackgroundTintList = ContextCompat.getColorStateList(context, R.color.media_divider)
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dpF(2f)).apply {
            topMargin = context.dpF(6f)
        }
        visibility = GONE
    }

    private val statusView = statText(Gravity.START)
    private val downloadedView = statText(Gravity.CENTER)
    private val speedView = statText(Gravity.END)

    private val statsRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, context.dpF(5f), 0, context.dpF(2f))
        addView(statusView, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(downloadedView, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(speedView, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    init {
        orientation = VERTICAL
        background = ContextCompat.getDrawable(context, R.drawable.media_bg_download_row)
        foreground = ContextCompat.getDrawable(context, cn.olfact.core.R.drawable.uikit_ripple_row)
        setPadding(context.dpF(10f), context.dpF(8f), context.dpF(10f), context.dpF(8f))
        layoutParams = RecyclerView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = context.dpF(10f)
            marginStart = context.dpF(5f)
            marginEnd = context.dpF(5f)
        }

        val column = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(titleView)
            addView(timeView)
        }
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.TOP
            addView(iconView)
            addView(column, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(progressView)
        addView(statsRow)
    }

    private fun statText(gravity: Int): TextView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.media_row_meta))
        setTextColor(ContextCompat.getColor(context, R.color.media_text_secondary))
        this.gravity = gravity
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    /**
     * @param showTime 「显示时间」菜单开关
     * @param onRetry 失败行点击状态文字直接重试
     */
    fun bind(task: DownloadTask, showTime: Boolean, onRetry: (DownloadTask) -> Unit) {
        titleView.text = task.name
        timeView.text = DownloadFormat.rowTime(task)
        timeView.visibility = if (showTime) VISIBLE else GONE

        val running = task.state == DownloadState.RUNNING ||
            task.state == DownloadState.PAUSED ||
            task.state == DownloadState.QUEUED ||
            task.state == DownloadState.MERGING
        progressView.visibility = if (running) VISIBLE else GONE
        progressView.progress = task.progress

        statusView.setTextColor(
            ContextCompat.getColor(
                context,
                if (task.state == DownloadState.FAILED) R.color.media_accent else R.color.media_text_secondary
            )
        )
        when (task.state) {
            DownloadState.FAILED -> {
                statusView.text = "失败：${DownloadFormat.shortError(task.error)}"
                statusView.setOnClickListener { onRetry(task) }
            }
            DownloadState.RUNNING -> {
                statusView.text = "下载中 ${task.progress}%"
                statusView.setOnClickListener(null)
            }
            else -> {
                statusView.text = DownloadFormat.stateLabel(task.state)
                statusView.setOnClickListener(null)
            }
        }
        statusView.isClickable = task.state == DownloadState.FAILED

        downloadedView.text = if (task.totalBytes > 0) {
            "${DownloadFormat.size(task.doneBytes)} / ${DownloadFormat.size(task.totalBytes)}"
        } else if (task.doneBytes > 0) {
            DownloadFormat.size(task.doneBytes)
        } else {
            ""
        }

        speedView.text = when (task.state) {
            DownloadState.RUNNING -> "${DownloadFormat.size(task.speedBytesPerSec)}/s"
            DownloadState.PAUSED -> "已暂停"
            DownloadState.QUEUED -> "等待中"
            DownloadState.MERGING -> "合并中"
            else -> ""
        }
    }

    var onRowClick: (() -> Unit)? = null
        set(value) {
            field = value
            setOnClickListener { value?.invoke() }
        }
}
