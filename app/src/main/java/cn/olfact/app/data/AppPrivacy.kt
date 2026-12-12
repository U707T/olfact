package cn.olfact.app.data

import android.content.Context
import cn.olfact.core.backup.PrivacyCleaner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 隐私清理的应用级调度。
 *
 * `PrivacyCleaner.clearCache()` 会递归统计并删除缓存目录（WebView 缓存稍大就是成百上千
 * 文件），还可能临时创建 WebView：这些都不能放主线程。退出路径（`MainActivity.onDestroy`）
 * 与设置页「清除缓存」统一走这里，Activity 销毁不影响已派发的清理任务；进度/结果写
 * [AppLog]，进程被杀时最多留下未清完的缓存，不会拖住退出。
 */
object AppPrivacy {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 后台清缓存；[onDone] 回到主线程，参数是清理前统计到的缓存字节数。 */
    fun clearCacheAsync(context: Context, onDone: ((Long) -> Unit)? = null) {
        val app = context.applicationContext
        scope.launch {
            // 目录遍历/删除在 IO。
            val bytes = runCatching { PrivacyCleaner(app).clearCacheFiles() }
                .onFailure { AppLog.w("privacy", "清除缓存文件失败：${it.message ?: it.javaClass.simpleName}") }
                .getOrDefault(0L)
            AppLog.i("privacy", "缓存文件清理完成：${bytes / 1024} KB")
            // WebView 内核缓存必须在主线程清（创建 WebView 需要 Looper）。
            withContext(Dispatchers.Main) {
                runCatching { PrivacyCleaner(app).clearWebViewCache() }
                onDone?.invoke(bytes)
            }
        }
    }
}
