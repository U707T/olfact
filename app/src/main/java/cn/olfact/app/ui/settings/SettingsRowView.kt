package cn.olfact.app.ui.settings

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import cn.olfact.app.R
import cn.olfact.core.uikit.accentSoftColor
import cn.olfact.core.uikit.accentTextColor

/** 设置首页专用行，搜索命中时可向下扩展显示摘要。 */
class SettingsRowView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    private val iconView = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(context.dp(6), context.dp(6), context.dp(6), context.dp(6))
        background = GradientDrawable().apply {
            cornerRadius = context.dp(10).toFloat()
            setColor(context.accentSoftColor())
        }
        visibility = View.GONE
        // 装饰图标：行本身有文字，读屏不该把它当独立元素念出来（UI 复核）。
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private val titleView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(ContextCompat.getColor(context, R.color.settings_text_primary))
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }

    /** 搜索命中子页时显示的「包含：xxx」；原版没有这行，是既有搜索功能的载体。 */
    private val summaryView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(ContextCompat.getColor(context, R.color.settings_text_secondary))
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        visibility = View.GONE
    }

    private val chevronView = ImageView(context).apply {
        // 原版设置首页行尾是 24dp 的细 chevron（ic_action_arrow_right），
        // 不是 30dp 的粗箭头——后者视觉上大了一倍。
        setImageResource(cn.olfact.core.R.drawable.uikit_ic_chevron_right)
        imageTintList = ColorStateList.valueOf(
            ContextCompat.getColor(context, R.color.settings_text_secondary)
        )
        scaleType = ImageView.ScaleType.FIT_CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(52)
        setPadding(context.dp(12), context.dp(8), context.dp(8), context.dp(8))
        background = rowRipple(context)
        isClickable = true
        isFocusable = true

        addView(iconView, LayoutParams(context.dp(32), context.dp(32)).apply {
            marginEnd = context.dp(14)
        })
        addView(
            LinearLayout(context).apply {
                orientation = VERTICAL
                addView(titleView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                addView(summaryView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            },
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        )
        chevronView.alpha = 0.6f
        addView(chevronView, LayoutParams(context.dp(28), context.dp(28)))
    }

    var title: String
        get() = titleView.text.toString()
        set(value) {
            titleView.text = value
        }

    var summary: String?
        get() = summaryView.text?.toString()?.ifEmpty { null }
        set(value) {
            summaryView.text = value
            summaryView.visibility = if (value.isNullOrEmpty()) View.GONE else View.VISIBLE
        }

    var onClickAction: (() -> Unit)? = null

    /** 墨笺线性图标：统一放进主题柔色圆底，和工具箱、首页的图标语言一致。 */
    fun setIcon(resId: Int) {
        iconView.setImageResource(resId)
        iconView.imageTintList = ColorStateList.valueOf(context.accentTextColor())
        iconView.visibility = View.VISIBLE
    }

    init {
        setOnClickListener { onClickAction?.invoke() }
    }

    private fun rowRipple(context: Context): RippleDrawable {
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(Color.WHITE)
        }
        return RippleDrawable(
            ColorStateList.valueOf(ContextCompat.getColor(context, R.color.settings_ripple)),
            null,
            mask
        )
    }
}

internal fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
