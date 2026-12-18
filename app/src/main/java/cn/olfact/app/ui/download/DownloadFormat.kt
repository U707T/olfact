package cn.olfact.app.ui.download

import cn.olfact.core.api.DownloadState
import cn.olfact.core.api.DownloadTask
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 下载列表 / 详情页共用的文案格式化。
 *
 * 单独抽出来是为了让列表行（[DownloadRow]）与详情页用同一套「大小 / 时间 / 状态」口径，
 * 不再各自拼字符串。
 */
object DownloadFormat {

    private val timeFormat = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

    fun size(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var v = bytes.toDouble()
        var i = 0
        while (v >= 1024 && i < units.lastIndex) {
            v /= 1024
            i++
        }
        return String.format(Locale.getDefault(), "%.1f %s", v, units[i])
    }

    fun time(at: Long): String = timeFormat.format(Date(at))

    /** 失败原因压成一行短文本：换行变空格、最多 40 字（完整错误在详情页看/复制）。 */
    fun shortError(error: String?): String {
        val raw = error.orEmpty().replace('\n', ' ').replace('\r', ' ').trim().ifBlank { "未知错误" }
        return if (raw.length <= 40) raw else raw.take(39) + "…"
    }

    fun stateLabel(state: DownloadState): String = when (state) {
        DownloadState.DONE -> "已完成"
        DownloadState.RUNNING -> "下载中"
        DownloadState.PAUSED -> "已暂停"
        DownloadState.QUEUED -> "排队中"
        DownloadState.MERGING -> "合并分片中"
        DownloadState.FAILED -> "失败"
    }

    /** 列表行时间：已完成的用完成时间，其余用创建时间。 */
    fun rowTime(task: DownloadTask): String =
        time(if (task.finishedAt > 0) task.finishedAt else task.createdAt)
}
