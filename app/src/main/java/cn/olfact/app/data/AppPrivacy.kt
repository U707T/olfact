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

    /** 后台清缓存；[onDone] 回到主线程，参数是清理前的缓存字节数。 */
    fun clearCacheAsync(context: Context, onDone: ((Long) -> Unit)? = null) {
        val app = context.applicationContext
        scope.launch {
            val bytes = runCatching { PrivacyCleaner(app).clearCache() }
                .onFailure { AppLog.w("privacy", "清除缓存失败：${it.message ?: it.javaClass.simpleName}") }
                .getOrDefault(0L)
            AppLog.i("privacy", "缓存清理完成：${bytes / 1024} KB")
            if (onDone != null) withContext(Dispatchers.Main) { onDone(bytes) }
        }
    }
}
