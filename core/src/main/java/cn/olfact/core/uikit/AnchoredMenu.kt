package cn.olfact.core.uikit

import cn.olfact.core.R
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.content.ContextCompat

/**
 * 锚定在某个 View 上的白色菜单浮层。
 *
 * 原版大量使用这种形态（XPopup `asAttachList`）：白色圆角约 14dp、无分隔线、
 * 行高 40dp、文字 15sp、宽度按最长文案自适应；下载列表 ⋮ 的六项菜单、
 * 底栏长按的「回到主页 / 复制链接 …」、标签数长按的「新建窗口 / 清除其它窗口 /
 * 清除全部窗口」都是它。
 *
 * 用 PopupWindow 自己画，避免为了一个浮层引入 XPopup 这类第三方库。
 */
object AnchoredMenu {

    private var current: PopupWindow? = null

    fun dismiss() {
        current?.takeIf { it.isShowing }?.dismiss()
        current = null
    }

    /**
     * @param anchor 锚点视图（浮层出现在它下方，右侧对齐）
     * @param items 文案列表
     * @param onPick 选中回调（索引）
     */
    fun show(anchor: View, items: List<String>, onPick: (Int) -> Unit) {
        if (items.isEmpty()) return
        val context = anchor.context
        dismiss()

        val paddingH = context.dpF(15f)
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, context.dpF(4f), 0, context.dpF(4f))
        }

        var popup: PopupWindow? = null
        items.forEachIndexed { index, label ->
            column.addView(TextView(context).apply {
                text = label
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(ContextCompat.getColor(context, R.color.uikit_text_primary))
                // 原版 XPopup attach list：条目文字居中，宽度按最长文案自适应。
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(paddingH, 0, paddingH, 0)
                isClickable = true
                background = ContextCompat.getDrawable(context, R.drawable.uikit_ripple_row)
                setOnClickListener {
                    popup?.dismiss()
                    onPick(index)
                }
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, context.dpF(40f)
            ))
        }

        val metrics = context.resources.displayMetrics
        // 宽度随最长文案自适应（避免「本站启用加密 DNS」这种长条目换行）。
        column.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val width = column.measuredWidth
            .coerceIn(context.dpF(120f), (metrics.widthPixels - context.dpF(32f)).coerceAtLeast(context.dpF(120f)))
        column.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val height = column.measuredHeight.coerceAtLeast(context.dpF(40f).toInt())

        popup = PopupWindow(column, width, height, true).apply {
            // PopupWindow 只有 getBackground()，Kotlin 里 `background` 是只读属性；
            // 必须调用 setBackgroundDrawable 才能设置。
            setBackgroundDrawable(GradientDrawable().apply {
                cornerRadius = context.dpF(14f).toFloat()
                setColor(ContextCompat.getColor(context, R.color.uikit_card))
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
        val x = (location[0] + anchor.width - width)
            .coerceIn(margin, (metrics.widthPixels - width - margin).coerceAtLeast(margin))
        val below = location[1] + anchor.height + context.dpF(4f).toInt()
        // 下方放不下就往上弹，避免菜单跑出屏幕。
        val y = if (below + height > metrics.heightPixels - margin) {
            (location[1] - height - context.dpF(4f).toInt()).coerceAtLeast(margin)
        } else {
            below
        }
        popup.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
    }
}
