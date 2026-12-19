package cn.olfact.app.ui.download

import cn.olfact.core.api.DownloadState
import cn.olfact.core.api.DownloadTask
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 下载列表 / 详情页共用的文案格式化。
 *
 * 第二轮的取值口径直接对齐原版 6.82：
 * - 大小：`FileUtil.getFormatedFileSize(long)`（`B` / `KB` 用 `#`，`MB` / `GB` 用 `#.00`，
 *   数字和单位之间**没有空格**，如 `12.34MB`）。
 * - 时间：`com.example.hikerview.utils.TimeUtil.formatTime(long)` = `yyyy/MM/dd HH:mm:ss`。
 * - 状态：`DownloadStatusEnum.getDesc()` 的原文
 *   （队列中 / 下载中 / 下载已暂停 / 合并中 / 下载完成 / 下载失败 …）。
 */
object DownloadFormat {

    private val timeFormat = SimpleDateFormat("yyyy/MM/dd HH:mm:ss", Locale.getDefault())
    private val intFormat = DecimalFormat("#")
    private val twoDecFormat = DecimalFormat("#.00")

    private const val KB = 1024L
    private const val MB = KB * 1024
    private const val GB = MB * 1024

    /** 原版 `FileUtil.getFormatedFileSize`：B/KB 取整，MB/GB 两位小数，无空格。 */
    fun size(bytes: Long): String {
        val value = bytes.coerceAtLeast(0L)
        return when {
            value < KB -> intFormat.format(value) + "B"
            value < MB -> intFormat.format(value.toDouble() / KB) + "KB"
            value < GB -> twoDecFormat.format(value.toDouble() / MB) + "MB"
            else -> twoDecFormat.format(value.toDouble() / GB) + "GB"
        }
    }

    fun time(at: Long): String = timeFormat.format(Date(at))

    /** 失败原因压成一行短文本：换行变空格、最多 40 字（完整错误在详情页看/复制）。 */
    fun shortError(error: String?): String {
        val raw = error.orEmpty().replace('\n', ' ').replace('\r', ' ').trim().ifBlank { "未知错误" }
        return if (raw.length <= 40) raw else raw.take(39) + "…"
    }

    /** 原版 `DownloadStatusEnum.desc`。 */
    fun stateLabel(state: DownloadState): String = when (state) {
        DownloadState.QUEUED -> "队列中"
        DownloadState.RUNNING -> "下载中"
        DownloadState.PAUSED -> "下载已暂停"
        DownloadState.MERGING -> "合并中"
        DownloadState.DONE -> "下载完成"
        DownloadState.FAILED -> "下载失败"
    }

    /** 列表行时间：统一显示任务创建时间（对应原版 `saveTime`）。 */
    fun rowTime(task: DownloadTask): String = time(task.createdAt)

    /** 原版成功行左列优先显示后缀（`item_download_status` = fileExtension）。 */
    fun fileExtension(task: DownloadTask): String {
        // 系统下载器的保存位置是不透明 content URI（末段常是数字 ID，甚至带查询串），
        // 不能把它当文件后缀；此时使用任务展示名里的真实后缀。
        val fromPath = if (task.savePath.startsWith("content://", ignoreCase = true)) {
            ""
        } else {
            task.savePath.substringAfterLast('/', "").substringAfterLast('.', "")
        }
        val fromName = task.name.substringAfterLast('.', "")
        return fromPath.ifBlank { fromName }
            .lowercase(Locale.getDefault())
            .takeIf { it.isNotBlank() && it.length <= 8 }
            .orEmpty()
    }

    /**
     * 原版成功行的右列是「平均速度」= 已下载字节 × 1000 ÷（完成时间 − 创建时间），
     * 除数为 0 或结果为 0 时显示「光速」。
     */
    fun averageSpeed(task: DownloadTask): Long {
        if (task.doneBytes <= 0) return 0
        val elapsed = task.finishedAt - task.createdAt
        if (elapsed <= 0) return 0
        return task.doneBytes * 1000 / elapsed
    }

    /**
     * 「分类显示」的类别，值来自原版 `DownloadChooser` 的 film 分类字符串
     * （安装包 / 压缩包 / 音乐、音频 / 文档、电子书 / 图片 / 其它格式）。
     */
    enum class Kind(val label: String) {
        APK("安装包"),
        ARCHIVE("压缩包"),
        AUDIO("音乐、音频"),
        DOC("文档、电子书"),
        IMAGE("图片"),
        OTHER("其它格式")
    }

    fun kindOf(task: DownloadTask): Kind {
        val ext = fileExtension(task)
        val mime = task.mimeType.orEmpty().lowercase(Locale.getDefault())
        return when {
            ext == "apk" || ext == "apks" || ext == "xapk" -> Kind.APK
            ext in ARCHIVE_EXT -> Kind.ARCHIVE
            mime.startsWith("audio/") || ext in AUDIO_EXT -> Kind.AUDIO
            mime.startsWith("image/") || ext in IMAGE_EXT -> Kind.IMAGE
            mime.startsWith("text/") || ext in DOC_EXT -> Kind.DOC
            else -> Kind.OTHER
        }
    }

    private val ARCHIVE_EXT = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz")
    private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "ogg", "flac", "wav", "opus", "mka", "amr")
    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif")
    private val DOC_EXT = setOf(
        "txt", "epub", "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx",
        "azw", "azw3", "mobi", "md", "csv"
    )
}
