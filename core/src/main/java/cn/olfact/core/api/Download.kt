package cn.olfact.core.api

import kotlinx.coroutines.flow.Flow

enum class DownloadState { QUEUED, RUNNING, PAUSED, MERGING, DONE, FAILED }

/** 下载面板用的任务快照。 */
data class DownloadTask(
    val id: String,
    val name: String,
    val url: String,
    val state: DownloadState = DownloadState.QUEUED,
    val totalBytes: Long = 0L,
    val doneBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
    val finishedAt: Long = 0L,
    val pageUrl: String = "",
    val savePath: String = "",
    /** 嗅探/请求已知的 MIME；下载列表按它分「视频/音频/其他」。 */
    val mimeType: String? = null,
    val error: String? = null,
    /**
     * HLS/分片任务的分段进度。
     *
     * HLS 没有稳定的总字节数（分片大小不一、还可能边下边合并），只靠 [totalBytes] 会让
     * 进度恒为 0、通知里却是 43%（审计 2026-12-22：进度与通知不同步）。
     * 字节优先、分段兜底，两者都没有才显示 0。
     */
    val segmentsDone: Int = 0,
    val segmentsTotal: Int = 0
) {
    val progress: Int
        get() = when {
            totalBytes > 0 -> ((doneBytes * 100) / totalBytes).toInt().coerceIn(0, 100)
            segmentsTotal > 0 -> ((segmentsDone * 100) / segmentsTotal).coerceIn(0, 100)
            else -> 0
        }
}

/** B3 实现，B5 只读 + 触发操作。 */
interface DownloadCenter {
    fun tasks(): List<DownloadTask>

    /**
     * 入队一次下载。
     *
     * 网页里点下载时，光有 URL 往往不够：
     * - [referer] / [pageUrl]：防盗链站点没有 Referer 会直接 403；
     * - [userAgent]：部分站点按 UA 返回不同内容；
     * - [mimeType]：URL 没有扩展名时（`/download?id=1`）靠它决定文件后缀；
     * - [headers]：嗅探到的 Cookie / Authorization 等需要原样透传。
     *
     * 默认参数保证旧的「只给 URL」调用方式继续可用。
     */
    fun enqueue(
        url: String,
        name: String? = null,
        pageUrl: String = "",
        referer: String = "",
        userAgent: String? = null,
        mimeType: String? = null,
        headers: Map<String, String> = emptyMap()
    )

    fun pause(id: String)
    fun resume(id: String)
    fun remove(id: String, deleteFile: Boolean)
    fun clearFinished()
    val changes: Flow<Unit>
}
