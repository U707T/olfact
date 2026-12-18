package cn.olfact.app.ui.common

import android.content.Context
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog

/**
 * 对话框里的 EditText 没有自动弹键盘的保证：AlertDialog 展示瞬间 window 可能还没拿到焦点，
 * 只调用一次 showSoftInput 会被系统静默拒绝。这里在 view 附着的实际 window 上请求焦点，
 * 并在短时间窗口内重试几次（只对仍持有焦点的输入框，避免用户收起键盘后又弹回来）。
 */
object ImeInput {
    fun configure(dialog: AlertDialog) {
        dialog.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )
    }

    /** 弹窗显示完成后调用：修正输入法显示时机，避免丢失第一次按键前必须手动点输入框。 */
    fun open(dialog: AlertDialog, edit: EditText) {
        configure(dialog)
        // 输入框中的内容通常是费心填写的，误触外部不应直接丢弃。
        dialog.setCanceledOnTouchOutside(false)
        focusAndShow(edit)
    }

    /** 长表单放进可滚动容器；键盘弹出后仍能滚到最后一行和按钮。 */
    fun scrollWrap(context: Context, content: View): ScrollView =
        ScrollView(context).apply {
            isFillViewport = true
            addView(content)
        }

    fun focusAndShow(edit: EditText) {
        edit.isFocusable = true
        edit.isFocusableInTouchMode = true
        // 网页 WebView 会抢走触摸模式下的焦点；requestFocus() 在这种情况下可能静默失败。
        edit.requestFocusFromTouch()
        edit.setSelection(edit.text.length)
        scheduleShow(edit, 8)
    }

    private fun scheduleShow(edit: EditText, attempts: Int) {
        edit.postDelayed({
            if (attempts <= 0 || !edit.hasFocus() || !edit.isShown || !edit.isAttachedToWindow) return@postDelayed
            val imm = edit.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
            if (attempts > 1) scheduleShow(edit, attempts - 1)
            // 刚关闭 PopupWindow / 刚获得 window focus 时第一次请求会被系统拒绝，重试窗口约 1 秒。
        }, if (attempts == 8) 80L else 140L)
    }
}
