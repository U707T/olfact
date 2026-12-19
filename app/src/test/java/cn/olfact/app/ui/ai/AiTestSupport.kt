package cn.olfact.app.ui.ai

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import org.robolectric.Shadows.shadowOf

/** Robolectric 主线程消息泵：对话框按钮、click 回调都依赖它。 */
internal fun idleMain() = shadowOf(Looper.getMainLooper()).idle()

internal fun allTexts(root: View): List<String> {
    val out = ArrayList<String>()
    fun walk(v: View) {
        if (v is TextView) out += v.text.toString()
        if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
    }
    walk(root)
    return out
}

internal fun <T : View> findViews(root: View, type: Class<T>): List<T> {
    val out = ArrayList<T>()
    fun walk(v: View) {
        if (type.isInstance(v)) out += type.cast(v)!!
        if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
    }
    walk(root)
    return out
}

/** 按 hint 前缀找对话框里的输入框（表单字段由 hint 区分，不依赖顺序）。 */
internal fun findEdit(root: View, hintPrefix: String): EditText =
    findViews(root, EditText::class.java).firstOrNull { it.hint?.toString().orEmpty().startsWith(hintPrefix) }
        ?: error("找不到 hint 以「$hintPrefix」开头的输入框")

internal fun findText(root: View, text: String): TextView? =
    findViews(root, TextView::class.java).firstOrNull { it.text.toString() == text }
