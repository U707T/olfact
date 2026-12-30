package cn.olfact.core.uikit

import cn.olfact.core.R
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.content.ContextCompat

/**
 * 锚定在某个 View 上的白色菜单浮层。
 *
 * 原版大量使用这种形态（XPopup `asAttachList`）：白色圆角约 14dp、无分隔线、
 * 行高 44dp（原版 40dp，抬高 4dp 换取更稳的点击，见 AUD-06）、文字 15sp、
 * 宽度按最长文案自适应；下载列表 ⋮ 的六项菜单、
 * 底栏长按的「回到主页 / 复制链接 …」、标签数长按的「新建窗口 / 清除其它窗口 /
 * 清除全部窗口」都是它。
 *
 * 用 PopupWindow 自己画，避免为了一个浮层引入 XPopup 这类第三方库。
 */
object AnchoredMenu {

    /** 带可选图标的菜单项；[danger] 为 true 时文字/图标用警示色（删除、清空等）。 */
    data class MenuEntry(
        val label: String,
        val iconRes: Int = 0,
        val danger: Boolean = false
    )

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
        showEntries(anchor, items.map { MenuEntry(it) }, onPick = onPick)
    }

    /**
     * @param anchor 锚点视图（浮层出现在它下方，右侧对齐）
     * @param entries 菜单项（可带图标/危险色）
     * @param onPick 选中回调（索引）
     * @param alignEnd false 时浮层左缘与锚点左缘对齐（Via 标签长按菜单就贴在行左侧）
     */
    fun showEntries(
        anchor: View,
        entries: List<MenuEntry>,
        alignEnd: Boolean = true,
        onPick: (Int) -> Unit
    ) {
        val items = entries
        if (items.isEmpty()) return
        val context = anchor.context
        dismiss()

        val paddingH = context.dpF(15f)
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, context.dpF(4f), 0, context.dpF(4f))
        }

        var popup: PopupWindow? = null
        items.forEachIndexed { index, entry ->
            val label = entry.label
            val danger = entry.danger || label.contains("删除") || label.contains("清空") ||
                label.startsWith("清除") || label.contains("移除")
            val color = ContextCompat.getColor(
                context,
                if (danger) R.color.uikit_danger else R.color.uikit_text_primary
            )
            val row: View = if (entry.iconRes != 0) {
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(paddingH, 0, paddingH, 0)
                    isClickable = true
                    isFocusable = true
                    background = ContextCompat.getDrawable(context, R.drawable.uikit_ripple_row)
                    addView(ImageView(context).apply {
                        setImageResource(entry.iconRes)
                        imageTintList = android.content.res.ColorStateList.valueOf(color)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    }, LinearLayout.LayoutParams(context.dpF(22f), context.dpF(22f)).apply {
                        marginEnd = context.dpF(12f)
                    })
                    addView(TextView(context).apply {
                        text = label
                        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
                        setTextColor(color)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        includeFontPadding = false
                    })
                    setOnClickListener {
                        popup?.dismiss()
                        onPick(index)
                    }
                }
            } else {
                TextView(context).apply {
                    text = label
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
                    setTextColor(color)
                    // 原版 XPopup attach list：条目文字居中，宽度按最长文案自适应。
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(paddingH, 0, paddingH, 0)
                    isClickable = true
                    background = ContextCompat.getDrawable(context, R.drawable.uikit_ripple_row)
                    setOnClickListener {
                        popup?.dismiss()
                        onPick(index)
                    }
                }
            }
            column.addView(
                row,
                // 44dp：比原版 40dp 更稳，又比 48dp 贴近原版紧凑观感（AUD-06）。
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dpF(44f))
            )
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
        val maxHeight = (metrics.heightPixels * 0.6f).toInt().coerceAtLeast(context.dpF(44f))
        val height = column.measuredHeight.coerceIn(context.dpF(44f), maxHeight)
        // 条目多到放不下时允许滚动：以前直接按测量高度建 PopupWindow，
        // 屏幕矮/键盘占位时菜单会超出屏幕、底部条目点不到（UI 复核）。
        val scrolled: View = if (column.measuredHeight > height) {
            android.widget.ScrollView(context).apply {
                isFillViewport = false
                addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        } else {
            column
        }
        // 圆角底 + 内边距放在内容容器上：这样入场动画（alpha/scale）能连背景一起演，
        // 不会先看到一块空白卡片、文字再淡入。
        val content = android.widget.FrameLayout(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = context.dpF(18f).toFloat()
                setColor(ContextCompat.getColor(context, R.color.uikit_drawer_bg))
                setStroke(
                    context.resources.displayMetrics.density.coerceAtLeast(1f).toInt(),
                    ContextCompat.getColor(context, R.color.uikit_divider)
                )
            }
            setPadding(0, 0, 0, 0)
            addView(
                scrolled,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
        }

        popup = PopupWindow(content, width, height, true).apply {
            // 背景已经画在 content 上；这里保持透明，避免边框/阴影与内容动画不同步。
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            elevation = context.dpF(12f).toFloat()
            isOutsideTouchable = true
            isFocusable = true
        }
        current = popup
        popup.setOnDismissListener { if (current === popup) current = null }

        val location = IntArray(2)
        anchor.getLocationOnScreen(location)
        val margin = context.dpF(8f)
        val x = if (alignEnd) {
            (location[0] + anchor.width - width)
                .coerceIn(margin, (metrics.widthPixels - width - margin).coerceAtLeast(margin))
        } else {
            location[0]
                .coerceIn(margin, (metrics.widthPixels - width - margin).coerceAtLeast(margin))
        }
        val below = location[1] + anchor.height + context.dpF(4f).toInt()
        // 下方放不下就往上弹，避免菜单跑出屏幕。
        val y = if (below + height > metrics.heightPixels - margin) {
            (location[1] - height - context.dpF(4f).toInt()).coerceAtLeast(margin)
        } else {
            below
        }
        // Via 式：从锚点一侧轻微放大淡入，而不是硬切出现。
        content.alpha = 0f
        content.scaleX = 0.92f
        content.scaleY = 0.92f
        content.pivotX = if (x + width / 2 > metrics.widthPixels / 2) width.toFloat() else 0f
        content.pivotY = if (y + height / 2 > metrics.heightPixels / 2) height.toFloat() else 0f
        popup.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
        content.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(160L).start()
        // 键盘/D-pad 可用：焦点落在第一项。
        column.getChildAt(0)?.requestFocus()
    }
}
