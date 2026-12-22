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

/**
 * 设置首页的一行，逐项复刻原版 6.82 `view_more_setting_menu` 的行：
 *
 * - 行高 46dp（上下 8dp + 30dp 图标）
 * - 左右内边距 15 / 8dp；图标 30dp 盒子（内 padding 3dp，视觉 24dp）
 * - 标题 16sp #222222，距图标 12dp；右侧 30dp 细箭头
 * - 按压反馈是白底波纹（原版 `ripple_white`）
 *
 * 为什么不直接用 [cn.olfact.core.uikit.SettingItem]：子页规格是 56dp 行 + 24dp 图标 + 自绘
 * 6.5×13.5dp 箭头，首页规格是 46dp 行 + 30dp 图标 + 30dp `ic_arrow_right`。两处不同，
 * 改共享组件会连带改变设置子页（18/19 截图）的观感，所以首页单独用这一个轻量行。
 */
class SettingsRowView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    private val iconView = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(context.dp(8), context.dp(8), context.dp(8), context.dp(8))
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(context.accentSoftColor())
        }
        visibility = View.GONE
        // 装饰图标：行本身有文字，读屏不该把它当独立元素念出来（UI 复核）。
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private val titleView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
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

        addView(iconView, LayoutParams(context.dp(36), context.dp(36)).apply {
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
        // 30dp 盒子内是细 chevron 图形（视觉约 6.5×11dp），与原版 08 截图一致；
        // 之前盒子里的 ic_arrow_right 是粗箭头，视觉大了近一倍。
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
