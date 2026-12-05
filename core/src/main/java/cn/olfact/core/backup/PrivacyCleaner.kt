package cn.olfact.core.backup

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebViewDatabase
import cn.olfact.core.b4.B4Log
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

    /** 缓存占用统计：会递归遍历目录，**必须在 IO 线程调用**。 */
    fun cacheSize(): Long =
        cacheChildren().sumOf { dirSize(it) } + dirSize(File(context.filesDir, "webview_cache"))

    /**
     * 删除缓存目录里的文件并返回清理掉的字节数（清理前统计）。
     *
     * **IO 线程调用**：这里只有文件遍历/删除。WebView 内核缓存的清理见 [clearWebViewCache]，
     * 后者必须在主线程（WebView 实例只能在有 Looper 的线程创建）。
     */
    fun clearCacheFiles(): Long {
        val targets = cacheChildren()
        val before = targets.sumOf { dirSize(it) }
        targets.forEach { file -> runCatching { file.deleteRecursively() } }
        return before
    }

    /**
     * 通知 WebView 内核清缓存。**必须在主线程调用**（创建 WebView 需要 Looper）；
     * 成本很低，但不要从后台线程调，否则只会被 runCatching 吞掉、缓存实际没清。
     */
    fun clearWebViewCache(): Boolean {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            B4Log.w(TAG, "WebView.clearCache 必须在主线程调用，已跳过")
            return false
        }
        return runCatching {
            // WebView 实例用完要 destroy：创建了不销毁会一直占着一份渲染资源。
            val probe = android.webkit.WebView(context)
            try {
                probe.clearCache(true)
            } finally {
                probe.destroy()
            }
            true
        }.getOrElse {
            B4Log.w(TAG, "WebView.clearCache 失败", it)
            false
        }
    }

    /** 兼容旧入口：文件清理 + 主线程的 WebView 清理。**必须在主线程调用**（否则 WebView 部分跳过）。 */
    fun clearCache(): Long {
        val bytes = clearCacheFiles()
        clearWebViewCache()
        return bytes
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
     * 只做轻量、关键的隐私项（Cookie / WebStorage / 表单 / 可插拔项），不碰缓存目录。
     *
     * 退出清数据要在主线程同步完成这些项（历史/会话要用 commit 回执），几千个缓存文件的
     * 统计与删除必须另派 IO（见 app 的 `AppPrivacy.clearCacheAsync`），否则缓存一多就
     * 可能卡到 ANR、进程被杀后 Cookie/历史都没来得及清（审计 🟡-4）。
     */
    fun clearPrivateData(extras: List<Cleanable> = emptyList()): Report {
        val cookies = clearCookies()
        val storage = clearWebStorage() and clearFormData()
        var extra = 0
        for (cleanable in extras) {
            extra += runCatching { cleanable.clear() }.getOrDefault(0)
        }
        val report = Report(0L, cookies, storage, extra)
        B4Log.d(TAG, "隐私项清理完成：Cookie=$cookies，WebStorage=$storage，额外 $extra 项")
        return report
    }

    /**
     * 全量清理。顺序改成「先隐私项、后缓存」：缓存目录可能有上千文件，删除耗时不可控，
     * 不能把 Cookie/历史等关键项排在它后面（旧顺序一旦卡住，隐私开关只兑现一半）。
     * **必须在主线程调用**（含 WebView 清缓存）；退出路径请改用
     * [clearPrivateData] + app 的 `AppPrivacy.clearCacheAsync`（文件删除在 IO、WebView 部分回主线程）。
     */
    fun clearAll(extras: List<Cleanable> = emptyList()): Report {
        val privateReport = clearPrivateData(extras)
        val bytes = clearCacheFiles()
        clearWebViewCache()
        val report = privateReport.copy(cacheBytes = bytes)
        B4Log.d(TAG, "清理完成：${bytes / 1024} KB，Cookie=${report.cookiesCleared}，WebStorage=${report.webStorageCleared}，额外 ${report.extraItems} 项")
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
