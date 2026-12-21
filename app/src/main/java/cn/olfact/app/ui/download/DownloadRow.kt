package cn.olfact.app.ui.download

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import cn.olfact.app.R
import cn.olfact.core.api.DownloadState
import cn.olfact.core.api.DownloadTask
import cn.olfact.core.uikit.NightPalette
import cn.olfact.core.uikit.dpF

/**
 * 下载列表行，逐项对照原版 `item_download`（`res/qT.xml`）与
 * `DownloadRecordsAdapter.onBindViewHolder` 的反编译结果：
 *
 * ```
 * 白卡 8dp 圆角、左右 5dp、上 10dp
 * └ paddingTop 5dp
 *   ├ 标题 16.5sp #222222（3 行，padding 3/10）+ 可选时间行（#757575，`download_time` 开时显示）
 *   │   右侧 60dp 缩略位（原版 imageView，默认 GONE）
 *   └ 三列统计（#757575、主题默认 ≈14sp）：
 *       左列 status：成功 → fileExtension / 「下载完成」；未完成 → 总大小
 *       中列 downloaded：已下载大小（始终显示，0 也是「0B」）
 *       右列 speed：下载中 → 「速度/s」；成功 → 平均速度/s（0 → 「光速」）；
 *                   失败 → 失败原因原文；其它 → 状态描述
 * ```
 *
 * 选中态（原版 `DownloadRecordsAdapter` 只换 `bg` 背景）：
 * 普通 = `ripple_white`（白底 + #DFDFDF 波纹）；选中 = `ripple_disabled_grey`（纯 #DFDFDF 底），
 * **文字颜色不变**——`item_download_highlight` 的绿色文字是「上次播放」行用的，
 * 不是多选选中态。
 */
class DownloadRow(context: Context) : LinearLayout(context) {

    private val titleView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.media_row_title))
        setTextColor(ContextCompat.getColor(context, R.color.media_text_primary))
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
        setPadding(context.dpF(10f), context.dpF(3f), context.dpF(10f), context.dpF(3f))
    }

    private val timeView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.media_row_meta))
        setTextColor(ContextCompat.getColor(context, R.color.media_text_secondary))
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(context.dpF(10f), context.dpF(5f), context.dpF(10f), 0)
        visibility = GONE
    }

    /** 原版 `item_download` 右侧的 60dp 图片预览位；当前没有缩略图数据，保持 GONE。 */
    private val thumbView = ImageView(context).apply {
        setBackgroundColor(ContextCompat.getColor(context, R.color.media_thumb_bg))
        scaleType = ImageView.ScaleType.CENTER_CROP
        visibility = GONE
    }

    private val statusView = statText(Gravity.START)
    private val downloadedView = statText(Gravity.CENTER)
    private val speedView = statText(Gravity.END)

    /** 行尾「⋯」：把「长按才有菜单」变成看得见的入口（UI 复核）。选中/无动作时隐藏。 */
    private val moreButton = ImageView(context).apply {
        setImageResource(cn.olfact.core.R.drawable.uikit_ic_more)
        imageTintList = ContextCompat.getColorStateList(context, R.color.media_text_secondary)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(context.dpF(9f), context.dpF(9f), context.dpF(9f), context.dpF(9f))
        contentDescription = "更多操作"
        isClickable = true
        isFocusable = true
        background = ContextCompat.getDrawable(context, cn.olfact.core.R.drawable.uikit_ripple_row)
        visibility = GONE
    }
    private var moreAction: (() -> Unit)? = null

    private val statsRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dpF(10f), context.dpF(5f), context.dpF(10f), context.dpF(8f))
        addView(statusView, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(downloadedView, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(speedView, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    /**
     * 进行中的细进度条（3dp）：只有三个数字时用户要自己拿「已下载 ÷ 总量」心算，
     * 看不出「还剩多少」（UI 复核）。完成/失败时隐藏，不影响原版行高观感。
     */
    private val progressBar = android.widget.ProgressBar(
        context, null, android.R.attr.progressBarStyleHorizontal
    ).apply {
        max = 100
        progressTintList = ColorStateList.valueOf(
            ContextCompat.getColor(context, R.color.media_accent)
        )
        progressBackgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(context, R.color.media_thumb_bg)
        )
        visibility = GONE
    }

    private val rippleColor = NightPalette.pick(context, SELECTED_BG, Color.parseColor("#33FFFFFF"))
    private val selectedColor = NightPalette.pick(context, SELECTED_BG, Color.parseColor("#FF2A2A2C"))

    private val normalBg = RippleDrawable(
        ColorStateList.valueOf(rippleColor),
        ContextCompat.getDrawable(context, R.drawable.media_bg_download_row),
        ContextCompat.getDrawable(context, R.drawable.media_bg_download_row)
    )
    private val selectedBg = ColorDrawable(selectedColor)

    init {
        orientation = VERTICAL
        background = normalBg
        // 原版行外层是 CardView（圆角 + 外边距），内层 LinearLayout paddingTop=5dp。
        setPadding(0, context.dpF(5f), 0, 0)
        layoutParams = RecyclerView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = context.dpF(10f)
            marginStart = context.dpF(5f)
            marginEnd = context.dpF(5f)
        }

        val textColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(
                titleView,
                LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
            addView(
                timeView,
                LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        }
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.TOP
            addView(textColumn, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(moreButton, LayoutParams(context.dpF(40f), context.dpF(40f)).apply {
                topMargin = context.dpF(3f)
            })
            addView(
                thumbView,
                LayoutParams(context.dpF(60f), context.dpF(60f)).apply {
                    topMargin = context.dpF(5f)
                    marginEnd = context.dpF(10f)
                }
            )
        }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(statsRow, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(progressBar, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dpF(3f)).apply {
            marginStart = context.dpF(10f)
            marginEnd = context.dpF(10f)
            bottomMargin = context.dpF(6f)
        })
        isClickable = true
    }

    private fun statText(gravity: Int): TextView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.media_row_meta))
        setTextColor(ContextCompat.getColor(context, R.color.media_text_secondary))
        this.gravity = gravity
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    /** 行菜单入口：null = 当前状态没有额外操作（例如多选态），按钮隐藏。 */
    fun setMoreAction(action: (() -> Unit)?) {
        moreAction = action
        moreButton.visibility = if (action == null) GONE else VISIBLE
        moreButton.setOnClickListener { moreAction?.invoke() }
    }

    /**
     * @param showTime 「显示时间」菜单开关（原版 `download_time`，默认关）。
     * @param selected 多选态下是否被选中（原版换成灰色底，文字颜色不变）。
     */
    fun bind(task: DownloadTask, showTime: Boolean, selected: Boolean) {
        val secondary = ContextCompat.getColor(context, R.color.media_text_secondary)

        titleView.text = task.name
        timeView.text = DownloadFormat.rowTime(task)
        timeView.visibility = if (showTime) VISIBLE else GONE

        val done = task.state == DownloadState.DONE
        statusView.text = when {
            done -> DownloadFormat.fileExtension(task).ifBlank { DownloadFormat.stateLabel(DownloadState.DONE) }
            // HLS 没有总字节数：显示分片进度，而不是一个恒定的「0B」（审计 2026-12-22）。
            task.totalBytes <= 0 && task.segmentsTotal > 0 -> "${task.segmentsDone}/${task.segmentsTotal} 片"
            else -> DownloadFormat.size(task.totalBytes)
        }

        val active = task.state == DownloadState.RUNNING || task.state == DownloadState.QUEUED ||
            task.state == DownloadState.MERGING
        // 进行中的行直接给百分比，不用再心算（进度的分母可能是字节，也可能是分片）。
        downloadedView.text = if (active && task.progress > 0) {
            "${DownloadFormat.size(task.doneBytes)} · ${task.progress}%"
        } else {
            DownloadFormat.size(task.doneBytes)
        }
        progressBar.visibility = if (active && task.progress > 0) VISIBLE else GONE
        progressBar.progress = task.progress

        speedView.text = when (task.state) {
            DownloadState.RUNNING -> DownloadFormat.size(task.speedBytesPerSec) + "/s"
            DownloadState.DONE -> {
                val average = DownloadFormat.averageSpeed(task)
                if (average <= 0) "光速" else DownloadFormat.size(average) + "/s"
            }
            DownloadState.FAILED -> DownloadFormat.shortError(task.error)
            else -> DownloadFormat.stateLabel(task.state)
        }

        statusView.setTextColor(secondary)
        background = if (selected) selectedBg else normalBg
        isSelected = selected
    }

    var onRowClick: (() -> Unit)? = null
        set(value) {
            field = value
            setOnClickListener { value?.invoke() }
        }

    private companion object {
        /** 原版 `color/grey_black` = #DFDFDF（ripple_disabled_grey 的底色）。 */
        val SELECTED_BG: Int = Color.parseColor("#DFDFDF")
    }
}
