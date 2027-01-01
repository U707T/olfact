package cn.olfact.core.uikit

import cn.olfact.core.R
import android.content.Context
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat

/**
 * 主菜单九宫格（Via 当前每页 5 列 × 2 行，共 10 格；也兼容旧的 5 列 × 3 行）。
 *
 * 尺寸照原版 `view_browser_menu_popup.xml`：每格图标 24dp、文字 12sp，格子中心对齐；
 * 行距按原版 layout_margin：首行上方 27dp，行间 22dp，末行下方 18dp。
 */
class NineGrid @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : GridLayout(context, attrs) {

    /** [tint] = false 时保留图标原色（例如原版的绿色 AI 图标）。 */
    data class Item(val icon: Int, val label: String, val tint: Boolean = true)

    init {
        columnCount = COLUMNS
    }

    fun setItems(items: List<Item>, onClick: (Int) -> Unit) {
        removeAllViews()
        val rows = (items.size + COLUMNS - 1) / COLUMNS
        items.forEachIndexed { index, item ->
            addView(buildCell(item, index, onClick), cellParams(index / COLUMNS, rows))
        }
    }

    /**
     * 原版每行都是 wrap_content + 固定外边距。这里用「最小高度 52dp + 内容自适应」复现同样的
     * 行高节奏（图标 24 + 6 间距 + 12sp 文字），但**不写死 52dp**：系统字号 1.3×–1.5× 时
     * 12sp 标签会换两行，固定高度会把第二行裁掉（UI 复核）。
     */
    private fun cellParams(row: Int, rows: Int) = LayoutParams(
        GridLayout.spec(GridLayout.UNDEFINED, 1f),
        GridLayout.spec(GridLayout.UNDEFINED, 1f)
    ).apply {
        width = 0
        height = LayoutParams.WRAP_CONTENT
        topMargin = if (row == 0) context.dpF(TOP_MARGIN_DP) else 0
        bottomMargin = context.dpF(if (row == rows - 1) LAST_ROW_MARGIN_DP else ROW_GAP_DP)
    }

    private fun buildCell(item: Item, index: Int, onClick: (Int) -> Unit): View {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            // 固定高度改成「最小高度」：大字号下格子随文字长高，不再裁掉第二行。
            minimumHeight = context.dpF(CELL_HEIGHT_DP)
            isClickable = true
            isFocusable = true
            contentDescription = item.label
            setBackgroundResource(R.drawable.uikit_ripple_row)
            addView(ImageView(context).apply {
                setImageResource(item.icon)
                if (item.tint) {
                    imageTintList = ContextCompat.getColorStateList(context, R.color.uikit_text_primary)
                }
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = LinearLayout.LayoutParams(
                    context.dpF(ICON_DP), context.dpF(ICON_DP)
                ).apply { gravity = Gravity.CENTER_HORIZONTAL }
            })
            addView(TextView(context).apply {
                text = item.label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, LABEL_SP)
                setTextColor(ContextCompat.getColor(context, R.color.uikit_text_primary))
                gravity = Gravity.CENTER
                maxLines = 2
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = context.dpF(ICON_LABEL_GAP_DP)
                }
            })
            setOnClickListener { onClick(index) }
        }
    }

    private companion object {
        const val COLUMNS = 5
        const val CELL_HEIGHT_DP = 56f
        const val ICON_DP = 24f
        const val ICON_LABEL_GAP_DP = 6f
        const val LABEL_SP = 12f
        const val TOP_MARGIN_DP = 18f
        const val ROW_GAP_DP = 12f
        const val LAST_ROW_MARGIN_DP = 12f
    }
}
