package cn.olfact.download

import android.content.Context
import cn.olfact.core.api.SettingsRepository
import cn.olfact.download.m3u8.AdFilterConfig

/**
 * 下载参数。绑定 [SettingsRepository] 后只认 DataStore 这一份真相；
 * 未绑定（例如 download 模块单独调试）时才回退到模块私有 prefs。
 */
class DownloadSettings(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val repo: SettingsRepository? get() = repository

    var wifiOnly: Boolean
        get() = repo?.get(DownloadKeys.WIFI_ONLY) ?: prefs.getBoolean(KEY_WIFI, false)
        set(value) = putBoolean(DownloadKeys.WIFI_ONLY, KEY_WIFI, value)

    var chargingOnly: Boolean
        get() = repo?.get(DownloadKeys.CHARGING_ONLY) ?: prefs.getBoolean(KEY_CHARGING, false)
        set(value) = putBoolean(DownloadKeys.CHARGING_ONLY, KEY_CHARGING, value)

    var maxConcurrentTasks: Int
        get() = (repo?.get(DownloadKeys.CONCURRENT) ?: prefs.getInt(KEY_CONCURRENT, 2)).coerceIn(1, 5)
        set(value) {
            val v = value.coerceIn(1, 5)
            repo?.set(DownloadKeys.CONCURRENT, v) ?: prefs.edit().putInt(KEY_CONCURRENT, v).apply()
        }

    var threadsPerTask: Int
        get() = (repo?.get(DownloadKeys.THREADS) ?: prefs.getInt(KEY_THREADS, 4)).coerceIn(1, 8)
        set(value) {
            val v = value.coerceIn(1, 8)
            repo?.set(DownloadKeys.THREADS, v) ?: prefs.edit().putInt(KEY_THREADS, v).apply()
        }

    var chunkSizeBytes: Long
        get() {
            val stored = repo?.get(DownloadKeys.CHUNK_SIZE) ?: prefs.getLong(KEY_CHUNK, 0L)
            return if (stored >= MIN_CHUNK) stored else ChunkPlanner.DEFAULT_CHUNK_SIZE
        }
        set(value) {
            val v = value.coerceAtLeast(MIN_CHUNK)
            repo?.set(DownloadKeys.CHUNK_SIZE, v) ?: prefs.edit().putLong(KEY_CHUNK, v).apply()
        }

    var adFilterEnabled: Boolean
        get() = repo?.get(DownloadKeys.AD_FILTER) ?: prefs.getBoolean(KEY_AD_FILTER, true)
        set(value) = putBoolean(DownloadKeys.AD_FILTER, KEY_AD_FILTER, value)

    var notifyProgress: Boolean
        get() = repo?.get(DownloadKeys.NOTIFY) ?: prefs.getBoolean(KEY_NOTIFY, true)
        set(value) = putBoolean(DownloadKeys.NOTIFY, KEY_NOTIFY, value)

    /** true = 普通文件交给系统 DownloadManager；false = 走内置多线程分块引擎。 */
    var preferSystemDownloader: Boolean
        get() = repo?.get(DownloadKeys.PREFER_SYSTEM) ?: prefs.getBoolean(KEY_PREFER_SYSTEM, true)
        set(value) = putBoolean(DownloadKeys.PREFER_SYSTEM, KEY_PREFER_SYSTEM, value)

    // ---- rc28：原版 17 的下载设置项 ----

    /** `builtin` / `system` / `external`（见 [DownloadPolicy.parseKind]）。 */
    var downloader: String
        get() = repo?.get(DownloadKeys.DOWNLOADER) ?: prefs.getString(KEY_DOWNLOADER, "builtin") ?: "builtin"
        set(value) {
            val v = DownloadPolicy.parseKind(value).id
            val r = repo
            if (r != null) r.set(DownloadKeys.DOWNLOADER, v) else prefs.edit().putString(KEY_DOWNLOADER, v).apply()
        }

    /** 外部下载器包名（空 = 每次弹选择器）。 */
    var externalPackage: String
        get() = repo?.get(DownloadKeys.EXTERNAL_PKG) ?: prefs.getString(KEY_EXTERNAL_PKG, "").orEmpty()
        set(value) {
            val r = repo
            if (r != null) r.set(DownloadKeys.EXTERNAL_PKG, value) else prefs.edit().putString(KEY_EXTERNAL_PKG, value).apply()
        }

    /** M3U8 分片并发数。 */
    var m3u8Threads: Int
        get() = (repo?.get(DownloadKeys.M3U8_THREADS) ?: prefs.getInt(KEY_M3U8_THREADS, 4)).coerceIn(1, 8)
        set(value) {
            val v = value.coerceIn(1, 8)
            val r = repo
            if (r != null) r.set(DownloadKeys.M3U8_THREADS, v) else prefs.edit().putInt(KEY_M3U8_THREADS, v).apply()
        }

    /** 网页下载免确认（原版「下载无需弹窗确认」）。 */
    var noConfirm: Boolean
        get() = repo?.get(DownloadKeys.NO_CONFIRM) ?: prefs.getBoolean(KEY_NO_CONFIRM, false)
        set(value) = putBoolean(DownloadKeys.NO_CONFIRM, KEY_NO_CONFIRM, value)

    /** 完成强提示。 */
    var strongTip: Boolean
        get() = repo?.get(DownloadKeys.STRONG_TIP) ?: prefs.getBoolean(KEY_STRONG_TIP, false)
        set(value) = putBoolean(DownloadKeys.STRONG_TIP, KEY_STRONG_TIP, value)

    /** 自动转存公开目录。 */
    var transferPublic: Boolean
        get() = repo?.get(DownloadKeys.TRANSFER_PUBLIC) ?: prefs.getBoolean(KEY_TRANSFER_PUBLIC, false)
        set(value) = putBoolean(DownloadKeys.TRANSFER_PUBLIC, KEY_TRANSFER_PUBLIC, value)

    /** 转存目标目录（SAF tree uri）。 */
    var transferTreeUri: String
        get() = repo?.get(DownloadKeys.TRANSFER_TREE_URI) ?: prefs.getString(KEY_TRANSFER_TREE, "").orEmpty()
        set(value) {
            val r = repo
            if (r != null) r.set(DownloadKeys.TRANSFER_TREE_URI, value) else prefs.edit().putString(KEY_TRANSFER_TREE, value).apply()
        }

    /** 安装包自动清理。 */
    var apkCleanup: Boolean
        get() = repo?.get(DownloadKeys.APK_CLEANUP) ?: prefs.getBoolean(KEY_APK_CLEANUP, false)
        set(value) = putBoolean(DownloadKeys.APK_CLEANUP, KEY_APK_CLEANUP, value)

    fun snapshot(): DownloadConfig = DownloadConfig(
        wifiOnly = wifiOnly,
        chargingOnly = chargingOnly,
        maxConcurrentTasks = maxConcurrentTasks,
        threadsPerTask = threadsPerTask,
        chunkSizeBytes = chunkSizeBytes,
        adFilter = AdFilterConfig(enabled = adFilterEnabled),
        notifyProgress = notifyProgress,
        preferSystemDownloader = preferSystemDownloader,
        m3u8Threads = m3u8Threads,
        m3u8Merge = repo?.get(DownloadKeys.M3U8_MERGE) ?: prefs.getBoolean(KEY_M3U8_MERGE, true),
        autoRename = repo?.get(DownloadKeys.AUTO_RENAME) ?: prefs.getBoolean(KEY_AUTO_RENAME, true),
        confirmWebDownload = !noConfirm,
        strongTip = strongTip,
        transferPublic = transferPublic,
        transferTreeUri = transferTreeUri,
        apkCleanup = apkCleanup,
    )

    private fun putBoolean(key: cn.olfact.core.api.SettingsKey<Boolean>, prefKey: String, value: Boolean) {
        val r = repo
        if (r != null) r.set(key, value) else prefs.edit().putBoolean(prefKey, value).apply()
    }

    companion object {
        private const val PREFS = "olfact_download"
        private const val KEY_WIFI = "wifi_only"
        private const val KEY_CHARGING = "charging_only"
        private const val KEY_CONCURRENT = "max_concurrent"
        private const val KEY_THREADS = "threads"
        private const val KEY_CHUNK = "chunk_size"
        private const val KEY_AD_FILTER = "ad_filter"
        private const val KEY_NOTIFY = "notify_progress"
        private const val KEY_PREFER_SYSTEM = "prefer_system"
        private const val KEY_DOWNLOADER = "downloader"
        private const val KEY_EXTERNAL_PKG = "external_pkg"
        private const val KEY_M3U8_THREADS = "m3u8_threads"
        private const val KEY_NO_CONFIRM = "no_confirm"
        private const val KEY_STRONG_TIP = "strong_tip"
        private const val KEY_TRANSFER_PUBLIC = "transfer_public"
        private const val KEY_TRANSFER_TREE = "transfer_tree_uri"
        private const val KEY_APK_CLEANUP = "apk_cleanup"
        private const val KEY_M3U8_MERGE = "m3u8_merge"
        private const val KEY_AUTO_RENAME = "auto_rename"
        private const val MIN_CHUNK = 256L * 1024

        @Volatile
        private var repository: SettingsRepository? = null

        /** 由 app 在 Application.onCreate 里调用一次。 */
        fun bind(settings: SettingsRepository) {
            repository = settings
        }
    }
}
