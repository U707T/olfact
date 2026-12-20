package cn.olfact.app.ui.download

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.content.ContextCompat
import cn.olfact.core.uikit.NightPalette
import cn.olfact.core.uikit.dpF

/**
 * 下载页页头 32dp 图标菜单，按原版 6.82 的 XPopup `asAttachList` 复刻（截图 05）：
 *
 * 取证（`DownloadRecordsActivity.clickMenu` + XPopup 资源）：
 * - `XPopup.Builder.borderRadius(dpToPx(16))`、`atView(menu_icon)` → 白色 16dp 圆角浮层，
 *   出现在图标正下方、左边缘与图标对齐（像素测量：比图标左边缘再左移约 2.5dp）；
 * - 单项 = `_xpopup_adapter_text`：文字 15sp、`_xpopup_title_color` #FF444444、水平居中、
 *   上下 padding 13dp、左右 25dp（项高 ≈ 47.5dp）；
 * - 项间分隔 = `_xpopup_divider`：0.5dp、`_xpopup_list_divider` #FFEEEEEE；
 * - 六项：排序方式 / 批量删除 / 文件管理 / 显示时间|隐藏时间 / 分类显示 / 更多设置。
 *
 * 没有复用 [cn.olfact.core.uikit.AnchoredMenu]：那个浮层是 40dp 行高、无分隔线、右对齐，
 * 被底栏 / 标签页共用，本轮不允许改 `core/uikit`，所以下载页单独一份。
 */
object DownloadMenu {

    private var current: PopupWindow? = null

    fun dismiss() {
        current?.takeIf { it.isShowing }?.dismiss()
        current = null
    }

    fun show(anchor: View, items: List<String>, onPick: (Int) -> Unit) {
        if (items.isEmpty()) return
        val context = anchor.context
        dismiss()

        val metrics = context.resources.displayMetrics
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val dividerColor = ContextCompat.getColor(context, cn.olfact.core.R.color.uikit_divider)
        val dividerHeight = context.dpF(0.5f).coerceAtLeast(1)

        var popup: PopupWindow? = null
        items.forEachIndexed { index, label ->
            column.addView(TextView(context).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(
                    NightPalette.pick(
                        context,
                        Color.parseColor("#FF444444"),
                        ContextCompat.getColor(context, cn.olfact.core.R.color.uikit_text_primary)
                    )
                )
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(context.dpF(25f), context.dpF(13f), context.dpF(25f), context.dpF(13f))
                isClickable = true
                background = ContextCompat.getDrawable(context, cn.olfact.core.R.drawable.uikit_ripple_row)
                setOnClickListener {
                    popup?.takeIf { it.isShowing }?.dismiss()
                    onPick(index)
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            if (index < items.lastIndex) {
                column.addView(View(context).apply { setBackgroundColor(dividerColor) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dividerHeight))
            }
        }

        column.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        // 原版浮层宽 ≈111dp（wrap 自适应，不低于 111dp）。
        val width = column.measuredWidth.coerceAtLeast(context.dpF(111f))
            .coerceAtMost((metrics.widthPixels - context.dpF(16f)).coerceAtLeast(context.dpF(111f)))
        column.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val height = column.measuredHeight

        popup = PopupWindow(column, width, height, true).apply {
            setBackgroundDrawable(GradientDrawable().apply {
                cornerRadius = context.dpF(16f).toFloat()
                setColor(
                    NightPalette.pick(
                        context,
                        Color.WHITE,
                        ContextCompat.getColor(context, cn.olfact.core.R.color.uikit_card)
                    )
                )
            })
            elevation = context.dpF(8f).toFloat()
            isOutsideTouchable = true
            isFocusable = true
        }
        current = popup
        popup.setOnDismissListener { if (current === popup) current = null }

        val location = IntArray(2)
        anchor.getLocationOnScreen(location)
        val margin = context.dpF(8f)
        // 左边缘对齐图标（原版比图标左边缘再左移约 2.5dp）。
        val x = (location[0] - context.dpF(2.5f))
            .coerceIn(margin, (metrics.widthPixels - width - margin).coerceAtLeast(margin))
        val below = location[1] + anchor.height + context.dpF(4f)
        val y = if (below + height > metrics.heightPixels - margin) {
            (location[1] - height - context.dpF(4f)).coerceAtLeast(margin)
        } else {
            below
        }
        popup.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
    }
}
