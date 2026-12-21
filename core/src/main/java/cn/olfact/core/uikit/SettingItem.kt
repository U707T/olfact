package cn.olfact.core.uikit

import cn.olfact.core.R
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.content.res.ColorStateList
import android.graphics.RectF
import android.graphics.drawable.RippleDrawable
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat

/**
 * 设置行：`[icon] 标题(+副标题) .......... 值 [开关/勾选/箭头]`。
 *
 * 尺寸对齐原版设置子页（docs/refs/18-设置-基本设置.jpg）：
 * 行高 56dp、卡片内左右 20/14dp、标题 16sp #222、值 15sp #848484、
 * 勾选框 16dp（选中紫底白勾 / 未选中灰框）、箭头 6.5×13.5dp。
 * 图标只在设置首页出现，30dp 盒子内 24dp 图形。
 */
class SettingItem @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    enum class Mode { NONE, CHEVRON, SWITCH, CHECKBOX }

    private val iconView = ImageView(context).apply {
        visibility = View.GONE
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(context.dp(3), context.dp(3), context.dp(3), context.dp(3))
        layoutParams = LayoutParams(context.dp(30), context.dp(30)).apply {
            marginEnd = context.dp(12)
        }
    }
    private val titleView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTextColor(ContextCompat.getColor(context, R.color.uikit_text_primary))
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val summaryView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(ContextCompat.getColor(context, R.color.uikit_text_secondary))
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
        visibility = View.GONE
    }
    private val valueView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(if (context.isNightMode()) NIGHT_VALUE_COLOR else VALUE_COLOR)
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        maxLines = 1
        // 长值（WebDAV 地址 / 上游 URL / 自定义 UA）以前按内容宽度无限抢占，
        // 能把标题压成竖排单字；封顶屏宽 45% 并中间省略，标题永远有地方（UI 复核）。
        maxWidth = (context.resources.displayMetrics.widthPixels * 0.45f).toInt()
        ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
    }
    private val switchView = UiSwitch(context).apply { visibility = View.GONE }
    private val checkView = CheckMarkView(context).apply { visibility = View.GONE }
    private val chevronView = ChevronView(context).apply { visibility = View.GONE }

    var mode: Mode = Mode.CHEVRON
        set(value) {
            field = value
            applyMode()
        }

    var onCheckedChange: ((Boolean) -> Unit)? = null

    /**
     * 行被点击时执行的动作（跳转 / 弹单选 / 触发命令）。
     *
     * 注意：**不要**再通过 `setOnClickListener` 注册外部监听——行内交互（开关、勾选）
     * 已经占用同一个点击入口，两者统一在这里串起来。
     */
    var onClickAction: (() -> Unit)? = null
        set(value) {
            field = value
            syncClickable()
        }

    /** 行内交互（开关翻转 / 勾选切换），由 [mode] 决定；与 [onClickAction] 叠加执行。 */
    private var internalClick: (() -> Unit)? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(56)
        setPadding(context.dp(20), context.dp(10), context.dp(14), context.dp(10))
        isClickable = true
        background = rippleRow()

        val textColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(titleView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(summaryView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(2)
            })
        }
        addView(iconView)
        addView(textColumn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(valueView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = context.dp(8)
            marginEnd = context.dp(6)
        })
        addView(switchView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = context.dp(8)
        })
        addView(checkView, LayoutParams(context.dp(16), context.dp(16)).apply {
            marginStart = context.dp(8)
        })
        addView(chevronView, LayoutParams(context.dp(24), context.dp(24)).apply {
            marginStart = context.dp(2)
        })

        // 唯一注册点：先跑行内交互，再跑外部动作
        super.setOnClickListener {
            internalClick?.invoke()
            onClickAction?.invoke()
        }
        applyMode()
    }

    var title: String
        get() = titleView.text.toString()
        set(v) {
            titleView.text = v
        }

    var summary: String?
        get() = summaryView.text?.toString()?.ifEmpty { null }
        set(v) {
            summaryView.text = v
            summaryView.visibility = if (v.isNullOrEmpty()) View.GONE else View.VISIBLE
        }

    var value: String?
        get() = valueView.text?.toString()?.ifEmpty { null }
        set(v) {
            valueView.text = v
            valueView.visibility = if (v.isNullOrEmpty()) View.GONE else View.VISIBLE
        }

    var isCheckedItem: Boolean
        get() = if (mode == Mode.SWITCH) switchView.isChecked else checkView.isChecked
        set(v) {
            checkView.setChecked(v)
            switchView.setChecked(v, false)
        }

    fun setIcon(resId: Int) {
        iconView.setImageResource(resId)
        iconView.imageTintList = ColorStateList.valueOf(
            ContextCompat.getColor(context, R.color.uikit_text_primary)
        )
        iconView.visibility = View.VISIBLE
    }

    /** 保留图标自带颜色（原版的彩色图标）。 */
    fun setIconOriginal(resId: Int) {
        iconView.setImageResource(resId)
        iconView.imageTintList = null
        iconView.visibility = View.VISIBLE
    }

    fun setIconTint(colorRes: Int) {
        iconView.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, colorRes))
    }

    fun setValueColor(colorRes: Int) {
        valueView.setTextColor(ContextCompat.getColor(context, colorRes))
    }

    /** 当前项等强调值：使用主题强调色，随主题色切换。 */
    fun setAccentValueColor() {
        valueView.setTextColor(context.accentTextColor())
    }

    fun setTitleColor(colorRes: Int) {
        titleView.setTextColor(ContextCompat.getColor(context, colorRes))
    }

    private fun applyMode() {
        switchView.visibility = if (mode == Mode.SWITCH) View.VISIBLE else View.GONE
        checkView.visibility = if (mode == Mode.CHECKBOX) View.VISIBLE else View.GONE
        chevronView.visibility = if (mode == Mode.CHEVRON) View.VISIBLE else View.GONE
        internalClick = when (mode) {
            Mode.SWITCH -> {
                switchView.onCheckedChange = { checked -> onCheckedChange?.invoke(checked) }
                // 点整行也能切换，增大命中区域
                ({ switchView.toggle() })
            }
            Mode.CHECKBOX -> {
                // 行点击时 toggle，checkView 只负责显示
                ({
                    checkView.setChecked(!checkView.isChecked)
                    onCheckedChange?.invoke(checkView.isChecked)
                })
            }
            else -> null
        }
        syncClickable()
    }

    /** 没有动作也没有行内交互时不要「假可点」：不点亮 ripple，也不吃点击。 */
    private fun syncClickable() {
        isClickable = internalClick != null || onClickAction != null
    }

    /** TalkBack：勾选/开关行按「开关」播报，而不是无名 View。 */
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (mode == Mode.SWITCH || mode == Mode.CHECKBOX) {
            info.className = "android.widget.Switch"
            info.isCheckable = true
            info.isChecked = isCheckedItem
        }
    }

    private fun rippleRow(): RippleDrawable {
        val mask = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            setColor(Color.WHITE)
        }
        // 原版 grey_black #DFDFDF 按压色；夜间换成半透明白，避免白闪
        val ripple = if (context.isNightMode()) Color.parseColor("#33FFFFFF") else Color.parseColor("#FFDFDFDF")
        return RippleDrawable(ColorStateList.valueOf(ripple), null, mask)
    }

    companion object {
        /** 原版 color/gray_text */
        private val VALUE_COLOR = Color.parseColor("#FF7A7267")
        private val NIGHT_VALUE_COLOR = Color.parseColor("#FFA79F92")
    }
}

internal fun Context.dp(value: Int): Int =
    (value * resources.displayMetrics.density).toInt()

/** 夜间模式判定：组件内的原版硬编码色需要单独换一档。 */
internal fun Context.isNightMode(): Boolean =
    (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
        android.content.res.Configuration.UI_MODE_NIGHT_YES

/**
 * 原版勾选框：16dp，圆角 4dp；选中紫底白勾，未选中 1dp 灰框。
 */
internal class CheckMarkView(context: Context) : View(context) {

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()

    var isChecked: Boolean = false
        private set

    init {
        val d = resources.displayMetrics.density
        fill.color = context.accentColor()
        stroke.color = ContextCompat.getColor(context, R.color.uikit_text_hint)
        stroke.strokeWidth = 1f * d
        setChecked(false)
        isClickable = false
        isFocusable = false
    }

    fun setChecked(checked: Boolean) {
        if (isChecked == checked) return
        isChecked = checked
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val side = (16 * resources.displayMetrics.density).toInt()
        setMeasuredDimension(
            resolveSize(side, widthMeasureSpec),
            resolveSize(side, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        val side = 16f * d
        val left = (width - side) / 2f
        val top = (height - side) / 2f
        rect.set(left, top, left + side, top + side)
        val radius = 4f * d

        if (isChecked) {
            fill.style = Paint.Style.FILL
            canvas.drawRoundRect(rect, radius, radius, fill)
            stroke.color = context.onAccentColor()
            stroke.strokeWidth = 2f * d
            val path = android.graphics.Path().apply {
                moveTo(left + side * 0.26f, top + side * 0.52f)
                lineTo(left + side * 0.43f, top + side * 0.69f)
                lineTo(left + side * 0.74f, top + side * 0.34f)
            }
            canvas.drawPath(path, stroke)
        } else {
            stroke.color = ContextCompat.getColor(context, R.color.uikit_text_hint)
            stroke.strokeWidth = 1f * d
            canvas.drawRoundRect(rect, radius, radius, stroke)
        }
    }
}

/**
 * 原版行尾箭头：6.5×13.5dp 细箭头，颜色 #575B66 @80%。
 */
internal class ChevronView(context: Context) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = ContextCompat.getColor(context, R.color.uikit_text_secondary).let {
            Color.argb((Color.alpha(it) * 0.78f).toInt(), Color.red(it), Color.green(it), Color.blue(it))
        }
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val d = resources.displayMetrics.density
        setMeasuredDimension(
            resolveSize((24 * d).toInt(), widthMeasureSpec),
            resolveSize((24 * d).toInt(), heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        paint.strokeWidth = 1.7f * d
        val w = 6.5f * d
        val h = 13.5f * d
        val cx = width / 2f
        val cy = height / 2f
        val left = cx - w / 2f
        val right = cx + w / 2f
        val path = android.graphics.Path().apply {
            moveTo(left, cy - h / 2f)
            lineTo(right, cy)
            lineTo(left, cy + h / 2f)
        }
        canvas.drawPath(path, paint)
    }
}
