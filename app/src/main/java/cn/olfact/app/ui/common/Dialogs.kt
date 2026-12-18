package cn.olfact.app.ui.common

import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import cn.olfact.core.uikit.dpF

object Dialogs {

    /** 单选对话框。 */
    fun choose(
        context: Context,
        title: String,
        labels: List<String>,
        checkedIndex: Int,
        onPick: (Int) -> Unit
    ) {
        AlertDialog.Builder(context)
            .setTitle(title)
            .setSingleChoiceItems(labels.toTypedArray(), checkedIndex) { dialog, which ->
                dialog.dismiss()
                onPick(which)
            }
            .setNegativeButton("取消", null)
            .show()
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
            maxLines = if (multiline) 14 else 1
            if (multiline) {
                gravity = android.view.Gravity.TOP or android.view.Gravity.START
                setHorizontallyScrolling(false)
                isVerticalScrollBarEnabled = true
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
                setSelection(text.length)
            }
            setPadding(context.dpF(20f), context.dpF(8f), context.dpF(20f), context.dpF(8f))
        }
        val wrapper = LinearLayout(context).apply {
            addView(edit, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val dialog = AlertDialog.Builder(context)
            .setTitle(title)
            .setView(wrapper)
            .setPositiveButton("确定") { _, _ -> onConfirm(edit.text.toString()) }
            .setNegativeButton("取消", null)
            .create()
        dialog.show()
        ImeInput.open(dialog, edit)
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
        onConfirm: () -> Unit
    ) {
        AlertDialog.Builder(context)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(positiveLabel ?: if (danger) "删除" else "确定") { _, _ -> onConfirm() }
            .setNegativeButton("取消", null)
            .show()
    }
}
