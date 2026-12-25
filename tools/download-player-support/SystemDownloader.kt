package cn.olfact.download

import android.content.Context

/** DownloadManager is intentionally outside the standalone JVM coverage. */
open class SystemDownloader(private val context: Context) {
    open fun enqueue(spec: DownloadSpec, config: DownloadConfig, path: String): Long = error("Requires Android DownloadManager")
    open fun cancel(id: Long): Unit = error("Requires Android DownloadManager")
    open fun progressOf(id: Long): SystemProgress? = error("Requires Android DownloadManager")
    open fun localUri(id: Long): String? = error("Requires Android DownloadManager")
}
data class SystemProgress(
    val status: Int,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val reason: String? = null,
) {
    val isComplete: Boolean get() = status == STATUS_SUCCESSFUL
    val isFailed: Boolean get() = status == STATUS_FAILED
    val isRunning: Boolean get() = status == STATUS_RUNNING || status == STATUS_PENDING || status == STATUS_PAUSED

    companion object {
        // 与 android.app.DownloadManager 的状态常量一致，避免轻量回归引入 Android 依赖。
        const val STATUS_PENDING = 1
        const val STATUS_PAUSED = 2
        const val STATUS_RUNNING = 4
        const val STATUS_SUCCESSFUL = 8
        const val STATUS_FAILED = 16
    }
}
