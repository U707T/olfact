package cn.olfact.app.ui.common

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import cn.olfact.app.R
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.accentColor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 原版 XPopup 表单弹窗的共用骨架（书签编辑、快捷方式编辑）。
 *
 * 尺寸直接对照 6.82 的 `pop_input_bookmark_add.xml` 与 `pop_shortcut_popup.xml`：
 * 居中 85% 宽、16dp 圆角白卡；标题 18sp 粗体 / padding 15dp；底部按钮 50dp，
 * 等宽「取消 / 确认」中间一条 0.5dp 竖线；输入段与按钮之间一条 0.5dp `#EEEEEE` 分隔线。
 */
internal object InputDialogKit {

    fun card(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = ContextCompat.getDrawable(context, R.drawable.settings_bg_dialog)
        clipToOutline = true
    }

    fun title(context: Context, text: String): TextView = TextView(context).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setTextColor(ContextCompat.getColor(context, R.color.settings_text_primary))
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(context.dpF(16f), context.dpF(14f), context.dpF(16f), context.dpF(8f))
    }

    fun field(
        context: Context,
        hint: String,
        textSizeSp: Float = 16f,
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        minHeightDp: Int = 42,
        startPaddingDp: Int = 10
    ): EditText = EditText(context).apply {
        this.hint = hint
        setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
        setTextColor(ContextCompat.getColor(context, R.color.settings_text_primary))
        setHintTextColor(ContextCompat.getColor(context, R.color.settings_text_hint))
        typeface = android.graphics.Typeface.DEFAULT
        setInputType(inputType)
        setSingleLine(true)
        isSingleLine = true
        this.minHeight = context.dpF(minHeightDp.toFloat())
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        setPadding(context.dpF(startPaddingDp.toFloat()), 0, context.dpF(10f), 0)
        setBackgroundTintList(ColorStateList.valueOf(context.accentColor()))
        // 原版 EditText 没有自定义 background：保留主题自带的透明底 + 主题色细下划线。
    }

    fun divider(context: Context): View {
        val thickness = max(1, (context.resources.displayMetrics.density * 0.5f).roundToInt())
        return View(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, thickness)
            setBackgroundColor(ContextCompat.getColor(context, R.color.settings_divider))
        }
    }

    /** 50dp 底部按钮行；确认/取消同为 16sp `#222222`（对齐原版两个弹窗的 `tv_cancel`/`tv_confirm`）。 */
    fun buttonRow(
        context: Context,
        onCancel: () -> Unit,
        onConfirm: () -> Unit,
        confirmLabel: String = "确认",
        cancelTag: String? = null,
        confirmTag: String? = null
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                context.dpF(46f)
            )
        }
        row.addView(button(context, "取消", onCancel, cancelTag))
        row.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                max(1, (context.resources.displayMetrics.density * 0.5f).roundToInt()),
                LinearLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(ContextCompat.getColor(context, R.color.settings_divider))
        })
        row.addView(button(context, confirmLabel, onConfirm, confirmTag))
        return row
    }

    private fun button(context: Context, label: String, onClick: () -> Unit, tag: String?): TextView =
        TextView(context).apply {
            text = label
            this.tag = tag
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(ContextCompat.getColor(context, R.color.settings_text_primary))
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            background = ContextCompat.getDrawable(context, R.drawable.settings_ripple_dialog_row)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            setOnClickListener { onClick() }
        }

    /** 右下角的空心向下箭头（原版 `ic_action_menu_drop_bar` 的等价矢量）。 */
    fun dropArrow(context: Context): ImageView = ImageView(context).apply {
        setImageResource(R.drawable.ic_chevron_right)
        imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.settings_text_hint))
        rotation = 90f
        scaleType = ImageView.ScaleType.CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun show(context: Context, card: LinearLayout): Dialog {
        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val metrics = context.resources.displayMetrics
        val width = min((metrics.widthPixels * 0.86f).toInt(), context.dpF(400f))
        // 横屏/小屏/大字号时卡片可能比可用高度还高：先量一次，超过就装进 ScrollView，
        // 否则底部「取消/确认」会被挤出屏幕且无法滚动。
        val maxHeight = (metrics.heightPixels * 0.88f).toInt()
        card.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val needsScroll = card.measuredHeight > maxHeight
        val content: View = if (needsScroll) {
            android.widget.ScrollView(context).apply {
                isFillViewport = false
                addView(
                    card,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            }
        } else {
            card
        }
        dialog.setContentView(
            content,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            )
        }
        dialog.setCanceledOnTouchOutside(false)
        dialog.show()
        dialog.window?.let { window ->
            window.setDimAmount(0.42f)
            window.setLayout(
                width,
                if (needsScroll) maxHeight else ViewGroup.LayoutParams.WRAP_CONTENT
            )
            window.setGravity(Gravity.CENTER)
        }
        return dialog
    }

}
