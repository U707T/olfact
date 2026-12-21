package cn.olfact.core.uikit

import cn.olfact.core.R
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.AttrRes
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat

/** dp → px */
fun Context.dpF(value: Float): Int = (value * resources.displayMetrics.density).toInt()

fun Context.colorOf(@ColorRes id: Int): Int = ContextCompat.getColor(this, id)

fun Context.drawableOf(@DrawableRes id: Int) = ContextCompat.getDrawable(this, id)

/**
 * 解析应用主题色属性。没有挂主题（Application Context / 单测默认主题）时回退到静态色，
 * 不会因为主题样式没有传入而返回透明色。
 */
fun Context.resolveThemeColor(@AttrRes attr: Int, @ColorRes fallback: Int): Int {
    val value = TypedValue()
    if (theme.resolveAttribute(attr, value, true)) {
        if (value.type >= TypedValue.TYPE_FIRST_COLOR_INT && value.type <= TypedValue.TYPE_LAST_COLOR_INT) {
            return value.data
        }
        if (value.resourceId != 0) return ContextCompat.getColor(this, value.resourceId)
    }
    return ContextCompat.getColor(this, fallback)
}

/** 主要强调色：图标、进度、选中描边、按钮底。 */
fun Context.accentColor(): Int = resolveThemeColor(R.attr.olfactAccent, R.color.uikit_accent)

/** 强调色文字：链接、选中文本；浅色主题下与 accent 相同，深色主题可以直接提亮。 */
fun Context.accentTextColor(): Int = resolveThemeColor(R.attr.olfactAccentText, R.color.uikit_text_accent)

/** 强调色底上的文字/图标。 */
fun Context.onAccentColor(): Int = resolveThemeColor(R.attr.olfactOnAccent, R.color.uikit_text_inverse)

/** 强调色的柔和底：图标圆底、选中项容器。 */
fun Context.accentSoftColor(): Int = resolveThemeColor(R.attr.olfactAccentSoft, R.color.uikit_soft)

/** 圆角纯色背景，避免为每个颜色都建一个 shape.xml。 */
fun roundedBg(color: Int, radiusDp: Float = 16f, strokeColor: Int? = null, strokeDp: Float = 0f): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        cornerRadius = radiusDp * 1f
        if (strokeColor != null && strokeDp > 0f) setStroke(strokeDp.toInt().coerceAtLeast(1), strokeColor)
    }

/** 统一的分隔线：1px，左侧缩进，颜色跟随主题。 */
fun Context.divider(insetStartDp: Int = 16): View = View(this).apply {
    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (resources.displayMetrics.density).toInt().coerceAtLeast(1))
    setBackgroundColor(colorOf(R.color.uikit_divider))
    if (insetStartDp > 0) {
        val pad = dpF(insetStartDp.toFloat())
        setPadding(pad, 0, 0, 0)
    }
}

fun Context.textView(
    text: CharSequence = "",
    sizeSp: Float = 15f,
    color: Int = colorOf(R.color.uikit_text_primary),
    bold: Boolean = false
): TextView = TextView(this).apply {
    this.text = text
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    setTextColor(color)
    if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
}

fun Context.iconView(@DrawableRes res: Int, sizeDp: Int = 24, tint: Int? = null): ImageView =
    ImageView(this).apply {
        setImageResource(res)
        if (tint != null) imageTintList = android.content.res.ColorStateList.valueOf(tint)
        layoutParams = LinearLayout.LayoutParams(dpF(sizeDp.toFloat()), dpF(sizeDp.toFloat()))
        scaleType = ImageView.ScaleType.FIT_CENTER
    }
