package cn.olfact.download

import cn.olfact.download.m3u8.AdFilterConfig

/** 队列行为配置。由设置页（B5）读写，[DownloadSettings] 负责落到 SharedPreferences。 */
data class DownloadConfig(
    val wifiOnly: Boolean = false,
    val chargingOnly: Boolean = false,
    val maxConcurrentTasks: Int = 2,
    val threadsPerTask: Int = 4,
    val chunkSizeBytes: Long = ChunkPlanner.DEFAULT_CHUNK_SIZE,
    val adFilter: AdFilterConfig = AdFilterConfig(),
    val notifyProgress: Boolean = true,
    /** 单文件优先交给系统 DownloadManager（通知/断点/队列全托管）。 */
    val preferSystemDownloader: Boolean = true,
    /** M3U8 分片并发（原版「M3U8下载线程数」）。 */
    val m3u8Threads: Int = 4,
    /** M3U8 下完自动合并成单文件；关掉保留分片目录。 */
    val m3u8Merge: Boolean = true,
    /**
     * 合并后自动重命名：容器判断失败时（.ts 被当成 .mp4、或 remux 降级）
     * 按真实容器改扩展名，避免播放器按错误后缀拒绝文件。
     */
    val autoRename: Boolean = true,
    /** 网页触发的下载是否先弹确认框（设置「下载无需弹窗确认」取反）。 */
    val confirmWebDownload: Boolean = true,
    /** 完成后强提示（高优先级通知 + 前台 Toast）。 */
    val strongTip: Boolean = false,
    /** 完成后自动转存到用户选的公开目录。 */
    val transferPublic: Boolean = false,
    /** 转存目标 SAF tree uri；空 = 未选择目录。 */
    val transferTreeUri: String = "",
    /** 安装包自动清理（系统安装完成后删文件）。 */
    val apkCleanup: Boolean = false,
)
