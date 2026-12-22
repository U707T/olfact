package cn.olfact.app.ui.download

import android.content.Context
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
import cn.olfact.core.uikit.dpF

/**
 * 「分类显示」的类别行，对照原版 `item_download_dir`（`res/Dz.xml`）：
 *
 * ```
 * 白卡 8dp 圆角、左右 5dp、上 10dp
 * └ paddingTop/Bottom 5dp
 *   └ 横排 padding 10/10：28dp 图标 + 16.5sp #222222 标题（「类别（数量）」）
 * ```
 *
 * 原版这一行由 `DownloadRecordsAdapter$DirHolder` 绑定：标题 = `sourcePageTitle + "（" +
 * sourcePageUrl + "）"`，点击进入该类别（`updateShowList(film)`）。原版每类有自己的
 * 彩色文件类型图标（apk/zip/音频/文档/图片），本轮约束只允许改 `ui/download` 目录，
 * 不新增 drawable，所以统一用现有的 `ic_folder`。
 */
class DownloadDirRow(context: Context) : LinearLayout(context) {

    private val iconView = ImageView(context).apply {
        setImageResource(R.drawable.ic_folder)
        imageTintList = ContextCompat.getColorStateList(context, R.color.media_text_secondary)
        scaleType = ImageView.ScaleType.FIT_CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private val titleView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.media_row_title))
        setTextColor(ContextCompat.getColor(context, R.color.media_text_primary))
        maxLines = 3
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    init {
        orientation = VERTICAL
        background = ContextCompat.getDrawable(context, R.drawable.media_bg_download_row)
        setPadding(0, context.dpF(5f), 0, context.dpF(5f))
        layoutParams = RecyclerView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = context.dpF(10f)
            marginStart = context.dpF(5f)
            marginEnd = context.dpF(5f)
        }
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dpF(10f), context.dpF(10f), context.dpF(10f), context.dpF(10f))
            addView(
                iconView,
                LayoutParams(context.dpF(28f), context.dpF(28f)).apply {
                    marginEnd = context.dpF(5f)
                }
            )
            addView(titleView, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        isClickable = true
    }

    fun bind(kind: DownloadFormat.Kind, count: Int, onClick: () -> Unit) {
        titleView.text = "${kind.label}（$count）"
        setOnClickListener { onClick() }
    }
}
