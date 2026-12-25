package cn.olfact.download

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import cn.olfact.download.util.SensitiveHeaders

data class SystemProgress(
    val status: Int,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val reason: String? = null,
) {
    val isComplete: Boolean get() = status == DownloadManager.STATUS_SUCCESSFUL
    val isFailed: Boolean get() = status == DownloadManager.STATUS_FAILED
    val isRunning: Boolean
        get() = status == DownloadManager.STATUS_RUNNING || status == DownloadManager.STATUS_PENDING || status == DownloadManager.STATUS_PAUSED
}

/**
 * 单文件走系统 DownloadManager：断点、通知、省电策略全由系统托管。
 * 缺点是无法自定义分块/请求头玩法，所以 m3u8 与需要特殊头的场景仍走自研引擎。
 */
open class SystemDownloader(private val context: Context) {

    private val manager: DownloadManager
        get() = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    fun enqueue(spec: DownloadSpec, config: DownloadConfig, subPath: String): Long {
        val request = DownloadManager.Request(Uri.parse(spec.url))
            .setTitle(spec.fileName.ifBlank { "video" })
            .setDescription(spec.pageTitle ?: spec.pageUrl ?: "")
            .setAllowedOverMetered(!config.wifiOnly)
            .setAllowedOverRoaming(false)
            // 有些系统或已有系统任务会忽略 VISIBILITY_HIDDEN 的权限限制；新任务在队列层已
            // 改为内置引擎。这里仍按设置请求隐藏，能隐藏的系统上不再冒完成通知。
            .setNotificationVisibility(
                if (config.notifyProgress) DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                else DownloadManager.Request.VISIBILITY_HIDDEN
            )
            .setDestinationInExternalFilesDir(
                context,
                Environment.DIRECTORY_DOWNLOADS,
                if (subPath.startsWith("olfact")) subPath else "olfact/$subPath",
            )

        spec.mimeType?.let { request.setMimeType(it) }
        val ua = spec.userAgent ?: spec.headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
        if (!ua.isNullOrBlank()) request.addRequestHeader("User-Agent", ua)
        (spec.referer ?: spec.headers.entries.firstOrNull { it.key.equals("Referer", true) }?.value)
            ?.takeIf { it.isNotBlank() }?.let { request.addRequestHeader("Referer", it) }
        // DownloadManager 会沿用这组自定义头跟随重定向，没有逐跳钩子：敏感头一律不带。
        // 正常路径在 DownloadQueue.chooseEngine 就拒绝让含敏感头的任务走系统下载器，
        // 这里再兜一层，防止调用方绕过队列直接 enqueue。
        val safeHeaders = SensitiveHeaders.strip(spec.headers)
        if (safeHeaders.size != spec.headers.size) {
            android.util.Log.w("olfact", "系统下载器丢弃了敏感请求头，该任务应改用分块引擎")
        }
        safeHeaders.forEach { (key, value) ->
            if (key.isNotBlank() && value.isNotBlank() &&
                !key.equals("User-Agent", true) && !key.equals("Referer", true)
            ) {
                request.addRequestHeader(key, value)
            }
        }
        return manager.enqueue(request)
    }

    open fun progressOf(systemId: Long): SystemProgress? {
        val query = DownloadManager.Query().setFilterById(systemId)
        return runCatching {
            manager.query(query).use { cursor ->
                if (!cursor.moveToFirst()) return null
                fun column(name: String): Long {
                    val index = cursor.getColumnIndex(name)
                    return if (index >= 0) cursor.getLong(index) else -1L
                }
                SystemProgress(
                    status = column(DownloadManager.COLUMN_STATUS).toInt(),
                    downloadedBytes = column(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR).coerceAtLeast(0),
                    totalBytes = column(DownloadManager.COLUMN_TOTAL_SIZE_BYTES),
                    reason = cursor.getColumnIndex(DownloadManager.COLUMN_REASON).takeIf { it >= 0 }
                        ?.let { cursor.getInt(it) }?.toString(),
                )
            }
        }.getOrNull()
    }

    open fun localUri(systemId: Long): String? = runCatching { manager.getUriForDownloadedFile(systemId)?.toString() }.getOrNull()

    fun cancel(systemId: Long) {
        runCatching { manager.remove(systemId) }
    }
}
