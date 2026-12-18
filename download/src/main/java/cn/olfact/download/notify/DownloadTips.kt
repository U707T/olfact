package cn.olfact.download.notify

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast

/**
 * 下载模块内的轻量提示。
 *
 * 队列在 IO 线程结束，Toast 必须在主线程；这里统一 post 到主线程，
 * 并且**吞掉异常**——提示失败绝不能把下载流程搞崩。
 *
 * 为什么要模块内自带：`dl.strong_tip`（完成强提示）与「转存失败」都发生在
 * 队列内部，而 app 层的 Toast 依赖 Activity 上下文，后台下载时拿不到。
 */
object DownloadTips {

    private val main = Handler(Looper.getMainLooper())

    fun toast(context: Context, message: String) {
        if (message.isBlank()) return
        val app = context.applicationContext
        main.post {
            runCatching { Toast.makeText(app, message, Toast.LENGTH_LONG).show() }
        }
    }
}
