package cn.olfact.core.uikit

import cn.olfact.core.R
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.View
import android.widget.LinearLayout
import androidx.core.content.ContextCompat

/**
 * 白色圆角卡片容器。设置页的一「组」行放一个 Group，组之间留 16dp。
 *
 * 原版 6.82 的设置分组是 `CardView(cardCornerRadius=10dp, cardElevation=0)`，
 * 组内**没有**分隔线；行与行之间只靠行高留白区分（见 docs/refs/18-设置-基本设置.jpg）。
 * 这里用同参数的 GradientDrawable 复刻，避免依赖 app 模块资源。
 */
class SettingGroup @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    private var rowCount = 0

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 10f * resources.displayMetrics.density
            setColor(ContextCompat.getColor(context, R.color.uikit_card))
        }
        // 让行的按压波纹跟随卡片圆角裁切
        clipToOutline = true
        setPadding(0, context.dp(10), 0, context.dp(10))
    }

    /**
     * 加一行。[dividerInsetDp] 仅为兼容旧调用保留：原版卡片组内没有分隔线。
     */
    @Suppress("UNUSED_PARAMETER")
    fun addRow(row: View, dividerInsetDp: Int = 16): SettingGroup {
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        rowCount++
        return this
    }

    /** 直接加一条整宽的普通视图（如说明文字、空态）。 */
    fun addPlain(view: View): SettingGroup {
        addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        rowCount++
        return this
    }

    fun clearRows() {
        removeAllViews()
        rowCount = 0
    }
}
