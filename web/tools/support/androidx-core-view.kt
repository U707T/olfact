package androidx.core.view

import android.view.View

/** 纯 JVM 测试用的 ViewCompat 最小桩：只覆盖 BrowserView 初始化里用到的自动填充声明。 */
object ViewCompat {
    fun setImportantForAutofill(view: View, mode: Int) {}
}
