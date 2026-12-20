package cn.olfact.app.ui.bookmark

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import cn.olfact.app.R
import cn.olfact.core.uikit.NightPalette

/**
 * 面包屑：复刻原版 6.82 `activity_bookmark` 的 `dirSepRecyclerView` +
 * `BookmarkDirAdapter`（`item_bookmark_bread` / `item_bookmark_bread_icon`）。
 *
 * 规格（E1，见 docs/audit/2026-12-19-primary-pages/bookmark-favorite.md §1.4）：
 * - 横向滚动，左右各 10dp（由宿主设置外边距）；
 * - 段落文字 16sp `#FF222222`、padding 5dp、单行省略、`ripple_trans` 按压反馈；
 * - 非末段右侧 24dp 箭头 `ic_arrow_right_gray`（#FF666666，strokeAlpha≈0.346）。
 *
 * 原版首段固定「根目录」，其后每进入一级文件夹追加一段；点任一段回退到该层
 * （E1 `BookmarkActivity.updateDirList` / `onBackPressed`）。
 */
class BookmarkBreadcrumb @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : HorizontalScrollView(context, attrs) {

    /** 一段面包屑：`path` 是 `folder` 路径（`""` = 根目录），`label` 是显示文案。 */
    data class Crumb(val path: String, val label: String)

    private val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    init {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        // dirSepRecyclerView：wrap 高、marginStart/End 10dp（宿主给外边距）。
        addView(
            row,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        )
    }

    fun submit(crumbs: List<Crumb>, onPick: (Crumb) -> Unit) {
        row.removeAllViews()
        crumbs.forEachIndexed { index, crumb ->
            row.addView(crumbView(crumb, onPick))
            if (index != crumbs.lastIndex) row.addView(arrowView())
        }
        visibility = if (crumbs.isEmpty()) GONE else VISIBLE
        // 原版 updateDirList 末尾 scrollToPosition(dirList.size - 1)：滚到最右。
        post { fullScroll(FOCUS_RIGHT) }
    }

    private fun crumbView(crumb: Crumb, onPick: (Crumb) -> Unit): TextView =
        TextView(context).apply {
            text = crumb.label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(
                NightPalette.pick(
                    context,
                    Color.parseColor("#FF222222"),
                    androidx.core.content.ContextCompat.getColor(context, cn.olfact.core.R.color.uikit_sheet_title)
                )
            )
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            setPadding(dp(5), dp(5), dp(5), dp(5))
            // 原版 bg=ripple_trans：无底色、按压有极淡灰色。
            background = RippleDrawable(
                ColorStateList.valueOf(Color.parseColor("#1F000000")),
                ColorDrawable(Color.TRANSPARENT),
                GradientDrawable().apply { setColor(Color.WHITE) }
            )
            isClickable = true
            setOnClickListener { onPick(crumb) }
        }

    private fun arrowView(): ImageView = ImageView(context).apply {
        setImageResource(R.drawable.ic_arrow_right)
        scaleType = ImageView.ScaleType.FIT_CENTER
        // 原版 vector fill #FF666666、strokeAlpha 0.346（≈ 88/255）。
        setColorFilter(Color.parseColor("#FF666666"))
        imageAlpha = 88
        layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
        contentDescription = null
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
