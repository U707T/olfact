package cn.olfact.app.ui.common

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import cn.olfact.app.R
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.accentTextColor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 设置页/通用弹窗：复刻嗅觉浏览器 6.82 的居中圆角卡片。
 *
 * 观感参照 docs/refs/14-设置-数据备份弹窗.jpg 与原版 XPopup 布局：
 * 白底 16dp 圆角、85% 屏宽、行高 48dp、行间 0.5dp #EEEEEE 分隔线、
 * 标题 17sp 粗体居中、确认框标题 20sp / 正文 16sp / 底部按钮行 50dp。
 *
 * API 与调用方保持兼容：choose / input / confirm 的签名不变。
 */
object Dialogs {

    /** 单选对话框：顶部可选标题 + 居中选项列表，当前项加粗并高亮。 */
    fun choose(
        context: Context,
        title: String,
        labels: List<String>,
        checkedIndex: Int,
        onPick: (Int) -> Unit
    ) {
        val card = newCard(context)
        val hasTitle = title.isNotBlank()
        if (hasTitle) {
            card.addView(listTitle(context, title))
        }
        var dialogRef: Dialog? = null
        labels.forEachIndexed { index, label ->
            if (index > 0 || hasTitle) card.addView(divider(context))
            val row = listRow(context, label)
            if (index == checkedIndex) {
                row.isSelected = true
                row.setTextColor(context.accentTextColor())
                row.setTypeface(row.typeface, android.graphics.Typeface.BOLD)
            }
            row.setOnClickListener {
                dialogRef?.dismiss()
                onPick(index)
            }
            card.addView(row)
        }
        dialogRef = show(context, card)
    }

    /** 文本输入对话框。 */
    fun input(
        context: Context,
        title: String,
        initial: String = "",
        hint: String = "",
        multiline: Boolean = false,
        password: Boolean = false,
        onConfirm: (String) -> Unit
    ) {
        inputValidated(
            context = context,
            title = title,
            initial = initial,
            hint = hint,
            multiline = multiline,
            password = password,
            validate = { null },
            onConfirm = onConfirm
        )
    }

    /**
     * 带校验的文本输入：校验返回错误文案时弹窗不关闭，直接标在输入框上。
     * 设置子页的自定义 UA / 搜索模板等需要即时反馈的输入用它。
     */
    fun inputValidated(
        context: Context,
        title: String,
        initial: String = "",
        hint: String = "",
        multiline: Boolean = false,
        password: Boolean = false,
        validate: (String) -> String?,
        onConfirm: (String) -> Unit
    ) {
        val card = newCard(context)
        if (title.isNotBlank()) card.addView(confirmTitle(context, title))

        val edit = EditText(context).apply {
            setText(initial)
            this.hint = hint
            inputType = InputType.TYPE_CLASS_TEXT or when {
                password -> InputType.TYPE_TEXT_VARIATION_PASSWORD
                multiline -> InputType.TYPE_TEXT_FLAG_MULTI_LINE
                else -> 0
            }
            minLines = if (multiline) 6 else 1
            // 脚本 / 规则可能很长：给一个上限并在内部滚动，别让对话框撑出屏幕。
            maxLines = if (multiline) 12 else 1
            if (multiline) {
                gravity = Gravity.TOP or Gravity.START
                setHorizontallyScrolling(false)
                isVerticalScrollBarEnabled = true
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            } else {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            }
            setTextColor(ContextCompat.getColor(context, R.color.settings_text_primary))
            setHintTextColor(ContextCompat.getColor(context, R.color.settings_text_hint))
            setPadding(context.dpF(20f), context.dpF(10f), context.dpF(20f), context.dpF(10f))
            setSelection(text.length)
        }
        card.addView(edit, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        card.addView(divider(context))
        var dialogRef: Dialog? = null
        val buttons = buttonRow(
            context = context,
            cancelLabel = "取消",
            confirmLabel = "确定",
            onCancel = { dialogRef?.dismiss() },
            onConfirm = {
                val text = edit.text.toString()
                val error = validate(text)
                if (error != null) {
                    edit.error = error
                    edit.requestFocus()
                } else {
                    dialogRef?.dismiss()
                    onConfirm(text)
                }
            }
        )
        card.addView(buttons)

        val dialog = show(context, card)
        dialogRef = dialog
        // 输入类弹窗：不因误触外部丢弃内容，并主动拉起键盘（沿用 ImeInput 的焦点重试策略）。
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )
        ImeInput.focusAndShow(edit)
    }

    /**
     * 二次确认。
     *
     * [danger] 只决定按钮是否是危险色；[positiveLabel] 用来把按钮文案说对
     * （「清空」「关闭」「取消收藏」不要再一律显示成「删除」）。
     */
    fun confirm(
        context: Context,
        title: String,
        message: String,
        danger: Boolean = false,
        positiveLabel: String? = null,
        /** 对话框关闭（含「取消」/点外部/返回键）后的回调：用于解除调用方的「正在确认」标记。 */
        onDismiss: (() -> Unit)? = null,
        onConfirm: () -> Unit
    ) {
        val card = newCard(context)
        if (title.isNotBlank()) card.addView(confirmTitle(context, title))
        if (message.isNotBlank()) {
            card.addView(TextView(context).apply {
                text = message
                setTextSize(
                    TypedValue.COMPLEX_UNIT_PX,
                    resources.getDimension(R.dimen.settings_dialog_message_size)
                )
                setTextColor(ContextCompat.getColor(context, R.color.settings_text_primary))
                gravity = Gravity.CENTER
                setPadding(context.dpF(20f), context.dpF(2f), context.dpF(20f), context.dpF(10f))
                setLineSpacing(0f, 1.25f)
            })
        }
        card.addView(divider(context))
        var dialogRef: Dialog? = null
        card.addView(buttonRow(
            context = context,
            cancelLabel = "取消",
            confirmLabel = positiveLabel ?: if (danger) "删除" else "确定",
            confirmColor = if (danger) ContextCompat.getColor(context, R.color.danger) else context.accentTextColor(),
            onCancel = { dialogRef?.dismiss() },
            onConfirm = {
                dialogRef?.dismiss()
                onConfirm()
            }
        ))
        dialogRef = show(context, card)
        dialogRef?.setOnDismissListener { onDismiss?.invoke() }
    }

    // ---------- 内部构件 ----------

    private fun newCard(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = ContextCompat.getDrawable(context, R.drawable.settings_bg_dialog)
        // 圆角裁切，行的按压波纹不会溢出卡片。
        clipToOutline = true
    }

    private fun listTitle(context: Context, text: String): TextView = TextView(context).apply {
        this.text = text
        setTextSize(
            TypedValue.COMPLEX_UNIT_PX,
            resources.getDimension(R.dimen.settings_dialog_title_size)
        )
        setTextColor(ContextCompat.getColor(context, R.color.settings_text_primary))
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(context.dpF(18f), context.dpF(12f), context.dpF(18f), context.dpF(10f))
    }

    private fun confirmTitle(context: Context, text: String): TextView = TextView(context).apply {
        this.text = text
        setTextSize(
            TypedValue.COMPLEX_UNIT_PX,
            resources.getDimension(R.dimen.settings_dialog_title_size_large)
        )
        setTextColor(ContextCompat.getColor(context, R.color.settings_text_primary))
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(context.dpF(20f), context.dpF(14f), context.dpF(20f), context.dpF(2f))
    }

    private fun listRow(context: Context, text: String): TextView = TextView(context).apply {
        this.text = text
        setTextSize(
            TypedValue.COMPLEX_UNIT_PX,
            resources.getDimension(R.dimen.settings_dialog_text_size)
        )
        setTextColor(ContextCompat.getColor(context, R.color.settings_text_primary))
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(context.dpF(20f), 0, context.dpF(20f), 0)
        minHeight = resources.getDimensionPixelSize(R.dimen.settings_dialog_row_height)
        isClickable = true
        background = ContextCompat.getDrawable(context, R.drawable.settings_ripple_dialog_row)
    }

    private fun divider(context: Context): View {
        val thickness = max(1, (context.resources.displayMetrics.density * 0.5f).roundToInt())
        return View(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, thickness)
            setBackgroundColor(ContextCompat.getColor(context, R.color.settings_divider))
        }
    }

    /**
     * 底部按钮行：50dp 高，两个等宽按钮，中间一条竖分隔线。
     * 取消按钮固定灰字，确认按钮用主题色（危险操作红字）。
     */
    private fun buttonRow(
        context: Context,
        cancelLabel: String,
        confirmLabel: String,
        confirmColor: Int? = null,
        onCancel: () -> Unit,
        onConfirm: () -> Unit
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                resources.getDimensionPixelSize(R.dimen.settings_dialog_button_height)
            )
        }
        row.addView(button(context, cancelLabel, ContextCompat.getColor(context, R.color.settings_text_secondary), onCancel))
        row.addView(android.view.View(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                max(1, (context.resources.displayMetrics.density * 0.5f).roundToInt()),
                LinearLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(ContextCompat.getColor(context, R.color.settings_divider))
        })
        row.addView(button(context, confirmLabel, confirmColor ?: context.accentTextColor(), onConfirm))
        return row
    }

    private fun button(context: Context, label: String, color: Int, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            setTextSize(
                TypedValue.COMPLEX_UNIT_PX,
                resources.getDimension(R.dimen.settings_dialog_message_size)
            )
            setTextColor(color)
            gravity = Gravity.CENTER
            isClickable = true
            background = ContextCompat.getDrawable(context, R.drawable.settings_ripple_dialog_row)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            setOnClickListener { onClick() }
        }

    /**
     * 弹窗容器：`Dialog` + 透明窗口 + 85% 屏宽、垂直居中。
     * 不用 AlertDialog 是为了避开它给自定义 view 加的 24dp 内边距，
     * 让白卡片直接等于弹窗本体（原版 XPopup 就是这样）。
     */
    private fun show(context: Context, card: LinearLayout): Dialog {
        val dialog = Dialog(context)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val metrics = context.resources.displayMetrics
        val width = min((metrics.widthPixels * 0.86f).toInt(), context.dpF(400f))
        // 选项多/文案长时卡片会超出屏幕：先量一次，超过就装进可滚动容器，
        // 否则底部按钮或后面的选项直接看不见（备份恢复列表、多选确认框都会遇到）。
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
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
        dialog.window?.let { window ->
            window.setDimAmount(0.42f)
            window.setLayout(width, if (needsScroll) maxHeight else ViewGroup.LayoutParams.WRAP_CONTENT)
            window.setGravity(Gravity.CENTER)
        }
        return dialog
    }

}
