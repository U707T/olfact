package cn.olfact.download

import cn.olfact.core.api.SettingsKey

/**
 * 下载设置的唯一 key 定义。
 *
 * 之前设置页写 DataStore（`K.DL_*`），队列读 `olfact_download` 私有 SharedPreferences，
 * 用户在界面上关掉「仅 Wi-Fi」实际仍被限制。现在 app 的 `K.DL_*` 直接引用这里，
 * [DownloadSettings] 也优先读写同一个 [cn.olfact.core.api.SettingsRepository]。
 */
object DownloadKeys {
    val THREADS = SettingsKey("dl.threads", 4)
    val CONCURRENT = SettingsKey("dl.concurrent", 2)
    val WIFI_ONLY = SettingsKey("dl.wifi_only", false)
    val NOTIFY = SettingsKey("dl.notify", true)
    val AUTO_RENAME = SettingsKey("dl.auto_rename", true)
    val M3U8_MERGE = SettingsKey("dl.m3u8_merge", true)
    val CHARGING_ONLY = SettingsKey("dl.charging_only", false)
    /** 0 = 用 [ChunkPlanner.DEFAULT_CHUNK_SIZE]。 */
    val CHUNK_SIZE = SettingsKey("dl.chunk_size", 0L)
    val AD_FILTER = SettingsKey("dl.ad_filter", true)

    /**
     * 单文件优先交给系统 DownloadManager。
     *
     * 之前这个开关只存在于 [DownloadConfig] 里、永远是默认值 true，
     * 结果「单任务线程数 / 分块大小」对普通文件完全不起作用（只有 M3U8 用得上）。
     */
    val PREFER_SYSTEM = SettingsKey("dl.prefer_system", true)

    // ---- rc28 新增（原版 01/17 截图）----

    /**
     * 下载器：`builtin` 内置 / `system` 系统 DownloadManager / `external` 外部下载器。
     *
     * 与 [PREFER_SYSTEM] 的区别：`prefer_system` 只是「内置引擎里优先用系统 DownloadManager」
     * 的引擎偏好；本键是用户在「自定义下载器」里显式选的那一项（原版 17 第一行）。
     */
    val DOWNLOADER = SettingsKey("dl.downloader", "builtin")

    /** `dl.downloader = external` 时委派的包名；空 = 让用户每次选。 */
    val EXTERNAL_PKG = SettingsKey("dl.external_pkg", "")

    /**
     * M3U8 下载线程数（原版 17「M3U8下载线程数」）。
     * 与普通文件的 [THREADS] 分开：HLS 分片小、数量多，并发可以更高，但太高会拖垮弱源站。
     */
    val M3U8_THREADS = SettingsKey("dl.m3u8_threads", 4)

    /** 网页触发的下载不再弹「温馨提示」确认框（原版 17「下载无需弹窗确认」）。 */
    val NO_CONFIRM = SettingsKey("dl.no_confirm", false)

    /** 下载完成后强提示：高优先级通知 + 前台 Toast（原版 17「下载完成强提示」）。 */
    val STRONG_TIP = SettingsKey("dl.strong_tip", false)

    /** 下载完成后自动复制到用户选的公开目录（原版 17「自动转存公开目录」）。 */
    val TRANSFER_PUBLIC = SettingsKey("dl.transfer_public", false)

    /** 转存目标目录的 SAF tree uri（`content://…/tree/…`）。 */
    val TRANSFER_TREE_URI = SettingsKey("dl.transfer_tree_uri", "")

    /** 安装包在系统安装完成后自动删除（原版 17「安装包自动清理」）。 */
    val APK_CLEANUP = SettingsKey("dl.apk_cleanup", false)
}
