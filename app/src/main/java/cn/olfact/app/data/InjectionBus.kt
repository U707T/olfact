package cn.olfact.app.data

import android.os.Handler
import android.os.Looper

/**
 * 通用页面 JS 注入出口：由当前可见的渲染器注册。
 * GM_* 原生桥的异步回包不走这里，由 WebBrowserSurface 按发起请求的 WebView 单独路由。
 */
object InjectionBus {
    @Volatile
    private var sink: ((String) -> Unit)? = null

    /** WebView 只能在 UI 线程操作：所有注入统一从主线程发出。 */
    private val main = Handler(Looper.getMainLooper())

    fun attach(evaluate: (String) -> Unit) {
        sink = evaluate
    }

    fun detach(evaluate: (String) -> Unit) {
        if (sink === evaluate) sink = null
    }

    fun evaluate(js: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            sink?.invoke(js)
        } else {
            // 后台线程不能直接 evaluate 当前 WebView；统一投到主线程。
            main.post { sink?.invoke(js) }
        }
    }
}

// --------------------------------------------------------------------- 适配器
