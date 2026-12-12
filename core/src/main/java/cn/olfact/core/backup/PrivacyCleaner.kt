package cn.olfact.core.backup

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebViewDatabase
import cn.olfact.core.b4.B4Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 隐私清理：缓存 / Cookie / WebStorage / 表单记录。
 *
 * 所有系统 API 都包在 runCatching 里——不同 ROM 的 WebView 实现差异很大，
 * 清不掉某一项也不能让"退出清数据"整个失败。
 */
class PrivacyCleaner(private val context: Context) {

    /** 可插拔的清理项（搜索记录、历史等由各自模块实现）。 */
    fun interface Cleanable {
        fun clear(): Int
    }

    data class Report(
        val cacheBytes: Long = 0,
        val cookiesCleared: Boolean = false,
        val webStorageCleared: Boolean = false,
        val extraItems: Int = 0
    )

    /**
     * 可清理的缓存目录。
     *
     * 排除进行中的任务目录：
     * - `cache/downloads`：分块 / m3u8 分片的临时文件，删了等于把正在下的任务打断；
     * - `cache/backup-work`：备份流水线的临时目录。
     */
    private fun cacheChildren(): List<File> =
        context.cacheDir.listFiles()?.filterNot { it.name in PROTECTED_DIRS } ?: emptyList()

    fun cacheSize(): Long =
        cacheChildren().sumOf { dirSize(it) } + dirSize(File(context.filesDir, "webview_cache"))

    /**
     * 只删磁盘上的缓存目录（可到数百 MB）：不碰 WebView，可以在后台线程调用。
     * 返回删除前的字节数。
     */
    fun deleteCacheDirs(): Long {
        val targets = cacheChildren()
        val before = targets.sumOf { dirSize(it) }
        targets.forEach { file -> runCatching { file.deleteRecursively() } }
        return before
    }

    fun clearCache(): Long {
        val before = deleteCacheDirs()
        clearWebViewHttpCache()
        return before
    }

    /**
     * WebView 实例只能在带 Looper 的线程（主线程）上创建，后台线程调用会抛
     * 「Can't create handler inside thread that has not called Looper.prepare()」。
     * 退出清理跑在 IO 线程，所以这一步由 [clearAll] 放回主线程执行。
     */
    private fun clearWebViewHttpCache() {
        // WebView 实例用完要 destroy：创建了不销毁会一直占着一份渲染资源。
        runCatching {
            val probe = android.webkit.WebView(context)
            try {
                probe.clearCache(true)
            } finally {
                probe.destroy()
            }
        }.onFailure { B4Log.w(TAG, "WebView.clearCache 失败", it) }
    }

    fun clearCookies(): Boolean = runCatching {
        val manager = CookieManager.getInstance()
        manager.removeAllCookies(null)
        manager.flush()
        true
    }.getOrElse {
        B4Log.w(TAG, "清 Cookie 失败", it)
        false
    }

    fun clearWebStorage(): Boolean = runCatching {
        WebStorage.getInstance().deleteAllData()
        true
    }.getOrElse {
        B4Log.w(TAG, "清 WebStorage 失败", it)
        false
    }

    fun clearFormData(): Boolean = runCatching {
        @Suppress("DEPRECATION")
        WebViewDatabase.getInstance(context).clearFormData()
        @Suppress("DEPRECATION")
        WebViewDatabase.getInstance(context).clearHttpAuthUsernamePassword()
        true
    }.getOrElse { false }

    /**
     * 整链清理：**先**清 WebView 相关状态（Cookie / WebStorage / 表单 / HTTP 缓存探针），
     * 再删磁盘缓存目录。
     *
     * 顺序是安全承诺的一部分：退出任务被系统立刻回收（划掉最近任务、低内存）时，
     * 进程可能撑不到后面的步骤。先做「轻量且决定登录态」的四步，缓存删除慢一点也无所谓；
     * 反过来先删缓存再清 Cookie，会出现「缓存删了、Cookie 没清」的假隐私，比退出卡顿更糟。
     *
     * 四步必须跑在主线程：它们是 WebView 的静态入口，跨线程调用会抛
     * 「must be called on the same thread as the WebView was created」；
     * 只有磁盘递归删除可以放 [Dispatchers.IO]。
     */
    suspend fun clearAll(extras: List<Cleanable> = emptyList()): Report {
        val webViewPart = withContext(Dispatchers.Main.immediate) {
            clearWebViewHttpCache()
            val cookies = clearCookies()
            val storage = clearWebStorage() and clearFormData()
            var extra = 0
            for (cleanable in extras) {
                extra += runCatching { cleanable.clear() }.getOrDefault(0)
            }
            Triple(cookies, storage, extra)
        }
        B4Log.d(TAG, "登录态清理完成：Cookie=${webViewPart.first}，WebStorage=${webViewPart.second}，额外 ${webViewPart.third} 项；开始删缓存目录")
        val bytes = withContext(Dispatchers.IO) { deleteCacheDirs() }
        val report = Report(bytes, webViewPart.first, webViewPart.second, webViewPart.third)
        B4Log.d(TAG, "缓存目录已删：${bytes / 1024} KB")
        return report
    }

    private fun dirSize(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0
        if (dir.isFile) return dir.length()
        return dir.listFiles()?.sumOf { dirSize(it) } ?: 0
    }

    companion object {
        private const val TAG = "Privacy"

        /** 这些目录里是进行中任务的中间文件，清缓存不能碰。 */
        private val PROTECTED_DIRS = setOf("downloads", "backup-work")
    }
}
