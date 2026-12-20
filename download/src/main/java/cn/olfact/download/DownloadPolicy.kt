package cn.olfact.download

/**
 * 下载器种类。对应原版 17「自定义下载器」的三档 + 01 添加对话框里的「内置/其它下载器」。
 */
enum class DownloaderKind(val id: String, val label: String) {
    /** 内置下载器（分块并发 / M3U8 合并）。 */
    BUILTIN("builtin", "内置下载器"),

    /** 系统 DownloadManager。 */
    SYSTEM("system", "系统下载器"),

    /** 交给外部应用（ADM / 1DM / 迅雷…）。 */
    EXTERNAL("external", "外部下载器");

    companion object {
        fun fromId(raw: String?): DownloaderKind =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: BUILTIN
    }
}

/** 下载完成后的提示强度。 */
enum class CompletionAlert {
    /** 不提示（用户关了通知，或完成通知已由系统代发）。 */
    SILENT,

    /** 普通完成通知。 */
    NOTIFICATION,

    /** 强提示：高优先级通知 + 前台可见 Toast。 */
    STRONG
}

/**
 * 下载策略的纯函数集合（无 Android 依赖，JVM 单测直接覆盖）。
 *
 * 这些判断以前散在界面层/队列里，各写一份；集中到一处后：
 * - 设置页只负责读写 [DownloadKeys]，行为由这里决定；
 * - 单元测试不需要模拟 Android 就能覆盖「免确认/强提示/外部下载器回退」这些分支。
 */
object DownloadPolicy {

    /** 筛选条件为空 string 时按内置处理；无法识别的值也退回内置，不能变成「没有下载器」。 */
    fun parseKind(raw: String?): DownloaderKind = DownloaderKind.fromId(raw)

    /**
     * 网页触发的下载是否需要确认框（原版 03 弹窗）。
     *
     * 注意：只有「网页里自动发起的下载」受这个开关控制；用户主动点「新增下载」
     * 一定要看到表单（否则连文件名都没机会填）。这个区分由调用方保证。
     */
    fun needsWebConfirm(noConfirm: Boolean): Boolean = !noConfirm

    /**
     * 选择外部下载器。
     *
     * 规则：
     * 1. 用户显式选的包名装了 → 用它；
     * 2. 没装 → 退到系统里任意一个已装的外部下载器（按 [ExternalDownloaderCatalog] 顺序）；
     * 3. 一个都没有 → null，调用方回退内置引擎并提示（不能静默丢下载请求）。
     *
     * @param preferred 用户配置的包名（可为空）
     * @param installed 判断某包是否已安装（测试里传集合，App 里传 PackageManager）
     * @param candidates 候选包名（默认见 [ExternalDownloaderCatalog]）
     */
    fun chooseExternal(
        preferred: String?,
        installed: (String) -> Boolean,
        candidates: List<String> = ExternalDownloaderCatalog.packages
    ): String? {
        val wanted = preferred?.trim().orEmpty()
        if (wanted.isNotEmpty() && installed(wanted)) return wanted
        return candidates.firstOrNull { it != wanted && installed(it) }
    }

    /** 完成提示强度：关掉通知时即使是「强提示」也不该弹（用户明确不想被打扰）。 */
    fun completionAlert(strongTip: Boolean, notifyEnabled: Boolean): CompletionAlert = when {
        !notifyEnabled -> CompletionAlert.SILENT
        strongTip -> CompletionAlert.STRONG
        else -> CompletionAlert.NOTIFICATION
    }

    /** 从 `Content-Length` / `Content-Range` 解析文件大小；解析不出返回 -1（对话框不显示大小）。 */
    fun sizeFromHeaders(contentLength: String?, contentRange: String?): Long {
        contentLength?.trim()?.toLongOrNull()?.let { if (it > 0) return it }
        // `bytes 0-1/12345`（HEAD 被 CDN 拒绝，只能靠 Range 探测）
        val range = contentRange?.trim().orEmpty()
        val total = range.substringAfterLast('/', "").trim()
        if (total.isNotEmpty() && total != "*") total.toLongOrNull()?.let { if (it > 0) return it }
        return -1L
    }

    /** 是否安装包（后缀优先，MIME 兜底）。 */
    fun isApk(fileName: String?, mimeType: String?): Boolean {
        val name = fileName?.trim()?.lowercase().orEmpty()
        if (name.endsWith(".apk")) return true
        return mimeType?.trim()?.lowercase() == "application/vnd.android.package-archive"
    }

    /** 安装包清理只在「开了开关 + 确实是 apk + 文件已就绪」时发生。 */
    fun shouldCleanupApk(enabled: Boolean, fileName: String?, mimeType: String?, fileExists: Boolean): Boolean =
        enabled && fileExists && isApk(fileName, mimeType)

    /** 是否需要自动转存：开关开 + 选了目录 + 文件已就绪。 */
    fun shouldTransfer(transferPublic: Boolean, treeUri: String?, fileExists: Boolean): Boolean =
        // 没选 SAF 目录也允许转存：PublicTransfer 会走 MediaStore.Downloads/olfact 兜底。
        transferPublic && fileExists

    /**
     * 转存到公开目录时的显示名。
     *
     * SAF 的 `createDocument` 遇到同名文件会失败或覆盖，所以先用一个本地去重器：
     * 已经存在就依次加 `(1)`、`(2)`。`exists` 由调用方提供（真机查 SAF/MediaStore，测试传集合）。
     */
    fun uniqueDisplayName(desired: String, exists: (String) -> Boolean): String {
        val name = desired.trim().ifEmpty { "download" }
        if (!exists(name)) return name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var index = 1
        while (index < 1000) {
            val candidate = "$base($index)$ext"
            if (!exists(candidate)) return candidate
            index++
        }
        return "$base(${System.currentTimeMillis()})$ext"
    }

    /**
     * M3U8 合并后需要重命名吗（原版「M3U8自动合并」的配套项 [DownloadKeys.AUTO_RENAME]）。
     *
     * 目标文件名后缀与实际容器不一致时（.mp4 里其实是 TS、或 remux 降级成 .ts）
     * 播放器会按错误后缀拒绝播放，这里给出需要改成的后缀；null = 不用改。
     *
     * @param desiredPath 计划写出的路径
     * @param actualExtension 实际容器扩展名（"mp4" / "ts"）
     */
    fun renamePlan(desiredPath: String?, actualExtension: String?): String? {
        val path = desiredPath?.trim().orEmpty()
        val ext = actualExtension?.trim()?.lowercase()?.removePrefix(".").orEmpty()
        if (path.isEmpty() || ext.isEmpty()) return null
        val dot = path.lastIndexOf('.')
        val current = if (dot > 0) path.substring(dot + 1).lowercase() else ""
        if (current == ext) return null
        val base = if (dot > 0) path.substring(0, dot) else path
        return "$base.$ext"
    }
}

/**
 * 外部下载器包名清单（纯数据，供 [DownloadPolicy.chooseExternal] 与单测使用）。
 * 真正的 Intent 构造在 `cn.olfact.download.external.ExternalDownloaders`（依赖 Android）。
 */
object ExternalDownloaderCatalog {
    val packages: List<String> = listOf(
        "com.dv.adm",
        "com.dv.adm.premium",
        "idm.internet.download.manager",
        "idm.internet.download.manager.plus",
        "com.freedownloadmanager.fdm",
        "com.gianlu.aria2app",
        "com.gianlu.aria2android",
        "com.xunlei.downloadprovider",
        "com.zlobrynya.loader.droid",
        "com.turbo.download.manager",
        "com.m3u8.downloader",
        "com.utorrent.client",
    )
}
