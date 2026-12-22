package cn.olfact.app.ui.player

import cn.olfact.core.api.MediaItem
import cn.olfact.core.api.MediaType
import java.net.URLDecoder
import java.util.Locale

/**
 * 「嗅探结果」面板的纯逻辑：分类、搜索、排序、展示文案、cURL 与请求头脱敏。
 *
 * 这里**只依赖 Kotlin/JDK 与 [MediaItem] 数据契约**（不碰 Android / player 模块），
 * 所以可以在普通 JVM 单测里直接覆盖（`SnifferUiTest`），界面层（[SnifferFragment] /
 * [SnifferAdapter] / [SnifferDetailSheet]）只负责把结果画出来。
 *
 * 分类口径与 `web` 的 `ResourceClassifier` 对齐：优先取 `extras["category"]` 的 wire 值
 * （video / audio / image / document / script / style / xhr / font / other）。
 * 面板只有 8 个页签：`style`（CSS）与 `font` 归入「其他」；`ALL` 仅作为「全部」页签。
 */
object SnifferUi {

    /** 分类页签。顺序即界面上的页签顺序。 */
    enum class CategoryFilter(val label: String) {
        ALL("全部"),
        VIDEO("视频"),
        AUDIO("音频"),
        IMAGE("图片"),
        DOCUMENT("文档"),
        SCRIPT("脚本"),
        XHR("接口"),
        OTHER("其他");

        /** 没有扩展名可显示时，角标用的类别短标签。 */
        val badge: String get() = if (this == ALL) "资源" else label
    }

    /** 排序方式；页头按钮点一下循环到下一个。 */
    enum class Sort(val label: String) {
        NEWEST("最新"),
        SIZE("大小"),
        TYPE("类型");

        fun next(): Sort = when (this) {
            NEWEST -> SIZE
            SIZE -> TYPE
            TYPE -> NEWEST
        }
    }

    /** 列表缩略图 / 预览的类型；[NONE] 表示只显示类别占位图标，不打开预览。 */
    enum class PreviewKind { IMAGE, VIDEO, AUDIO, NONE }

    /**
     * 列表里的一行：当前页条目带标签页与无痕标记（用于播放/删除），最近嗅探条目按
     * `pageUrl + url` 定位（最近记录不含请求头，也不参与当前页播放队列）。
     */
    data class SnifferEntry(
        val key: String,
        val item: MediaItem,
        val recent: Boolean,
        val tabId: Long,
        val incognito: Boolean,
    )

    // ------------------------------------------------------------------ 分类

    private val WIRE_CATEGORIES: Map<String, CategoryFilter> = mapOf(
        "video" to CategoryFilter.VIDEO,
        "audio" to CategoryFilter.AUDIO,
        "image" to CategoryFilter.IMAGE,
        "document" to CategoryFilter.DOCUMENT,
        "script" to CategoryFilter.SCRIPT,
        "style" to CategoryFilter.OTHER,
        "xhr" to CategoryFilter.XHR,
        "font" to CategoryFilter.OTHER,
        "other" to CategoryFilter.OTHER,
    )

    private val EXT_CATEGORIES: Map<String, CategoryFilter> = buildMap {
        listOf(
            "mp4", "m4v", "webm", "mkv", "flv", "mov", "avi", "wmv", "mpeg", "mpg", "ts", "m4s",
            "m3u8", "mpd", "3gp", "ogv", "rmvb", "m2ts", "mts",
        ).forEach { put(it, CategoryFilter.VIDEO) }
        listOf("mp3", "m4a", "aac", "ogg", "oga", "opus", "wav", "flac", "amr", "wma", "mka")
            .forEach { put(it, CategoryFilter.AUDIO) }
        listOf("jpg", "jpeg", "png", "gif", "webp", "svg", "bmp", "ico", "avif", "apng", "tif", "tiff")
            .forEach { put(it, CategoryFilter.IMAGE) }
        listOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "epub", "rtf", "csv", "md", "zip", "rar", "7z")
            .forEach { put(it, CategoryFilter.DOCUMENT) }
        listOf("js", "mjs", "cjs", "jsx", "tsx").forEach { put(it, CategoryFilter.SCRIPT) }
        listOf("json", "xml", "wasm").forEach { put(it, CategoryFilter.XHR) }
        listOf("css", "less", "scss", "sass", "woff", "woff2", "ttf", "otf", "eot", "map")
            .forEach { put(it, CategoryFilter.OTHER) }
    }

    /** MIME → 扩展名（仅在 URL / extras 都没有扩展名时用于角标与分类兜底）。 */
    private val MIME_EXTS: Map<String, String> = mapOf(
        "video/mp4" to "mp4", "video/webm" to "webm", "video/x-matroska" to "mkv",
        "video/x-flv" to "flv", "video/quicktime" to "mov", "video/mpeg" to "mpeg",
        "video/mp2t" to "ts", "video/iso.segment" to "m4s",
        "application/vnd.apple.mpegurl" to "m3u8", "application/x-mpegurl" to "m3u8",
        "application/dash+xml" to "mpd",
        "audio/mpeg" to "mp3", "audio/mp4" to "m4a", "audio/aac" to "aac", "audio/ogg" to "ogg",
        "audio/wav" to "wav", "audio/flac" to "flac", "audio/opus" to "opus",
        "image/jpeg" to "jpg", "image/jpg" to "jpg", "image/png" to "png", "image/gif" to "gif",
        "image/webp" to "webp", "image/svg+xml" to "svg", "image/bmp" to "bmp", "image/avif" to "avif",
        "application/pdf" to "pdf", "application/json" to "json", "text/json" to "json",
        "application/javascript" to "js", "text/javascript" to "js", "application/x-javascript" to "js",
        "text/css" to "css", "text/html" to "html", "text/plain" to "txt", "text/xml" to "xml",
        "application/xml" to "xml", "application/wasm" to "wasm", "font/woff" to "woff",
        "font/woff2" to "woff2", "font/ttf" to "ttf", "font/otf" to "otf",
    )

    /**
     * 资源分类：优先 `extras["category"]` 的 wire 值；否则按 [MediaType] 兜底，
     * 再按扩展名 / MIME / 上报来源（xhr、fetch）推断，最后归入「其他」。
     */
    fun categoryOf(item: MediaItem): CategoryFilter {
        WIRE_CATEGORIES[item.extras["category"]?.trim()?.lowercase(Locale.ROOT)]?.let { return it }
        when (item.type) {
            MediaType.HLS, MediaType.DASH, MediaType.MP4 -> return CategoryFilter.VIDEO
            MediaType.AUDIO -> return CategoryFilter.AUDIO
            MediaType.OTHER -> Unit
        }
        EXT_CATEGORIES[extOf(item)]?.let { return it }
        val mime = mimeOf(item)
        MIME_CATEGORIES[mime]?.let { return it }
        if (mime.startsWith("video/")) return CategoryFilter.VIDEO
        if (mime.startsWith("audio/")) return CategoryFilter.AUDIO
        if (mime.startsWith("image/")) return CategoryFilter.IMAGE
        if (mime.startsWith("font/")) return CategoryFilter.OTHER
        when (item.extras["detectedBy"]?.trim()?.lowercase(Locale.ROOT)) {
            "xhr", "fetch" -> return CategoryFilter.XHR
        }
        return CategoryFilter.OTHER
    }

    private val MIME_CATEGORIES: Map<String, CategoryFilter> = mapOf(
        "application/json" to CategoryFilter.XHR,
        "text/json" to CategoryFilter.XHR,
        "application/x-ndjson" to CategoryFilter.XHR,
        "application/ld+json" to CategoryFilter.XHR,
        "application/problem+json" to CategoryFilter.XHR,
        "text/event-stream" to CategoryFilter.XHR,
        "text/xml" to CategoryFilter.XHR,
        "application/xml" to CategoryFilter.XHR,
        "application/javascript" to CategoryFilter.SCRIPT,
        "text/javascript" to CategoryFilter.SCRIPT,
        "application/x-javascript" to CategoryFilter.SCRIPT,
        "application/ecmascript" to CategoryFilter.SCRIPT,
        "text/ecmascript" to CategoryFilter.SCRIPT,
        "text/css" to CategoryFilter.OTHER,
        "application/pdf" to CategoryFilter.DOCUMENT,
        "application/msword" to CategoryFilter.DOCUMENT,
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to CategoryFilter.DOCUMENT,
        "application/vnd.ms-excel" to CategoryFilter.DOCUMENT,
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to CategoryFilter.DOCUMENT,
        "application/vnd.ms-powerpoint" to CategoryFilter.DOCUMENT,
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" to CategoryFilter.DOCUMENT,
        "application/epub+zip" to CategoryFilter.DOCUMENT,
        "application/rtf" to CategoryFilter.DOCUMENT,
        "text/plain" to CategoryFilter.DOCUMENT,
        "text/csv" to CategoryFilter.DOCUMENT,
        "application/zip" to CategoryFilter.DOCUMENT,
        "application/x-rar-compressed" to CategoryFilter.DOCUMENT,
        "application/x-7z-compressed" to CategoryFilter.DOCUMENT,
        "application/wasm" to CategoryFilter.XHR,
        "application/vnd.apple.mpegurl" to CategoryFilter.VIDEO,
        "application/x-mpegurl" to CategoryFilter.VIDEO,
        "application/dash+xml" to CategoryFilter.VIDEO,
    )

    /**
     * 是否可直接起播：契约上只看 [MediaType]（HLS / DASH / MP4 / AUDIO）。
     * `OTHER` 即使分类是视频（.ts / .m4s 分片、blob MediaSource）也不算可播放。
     */
    fun isPlayable(item: MediaItem): Boolean = when (item.type) {
        MediaType.HLS, MediaType.DASH, MediaType.MP4, MediaType.AUDIO -> true
        MediaType.OTHER -> false
    }

    /**
     * 嗅探条目的缩略图 / 预览类型：
     * - 可播放的视频（HLS / DASH / MP4）→ [PreviewKind.VIDEO]（抽帧缩略图 + 播放图标）；
     * - 音频 → [PreviewKind.AUDIO]（内嵌封面，无封面时占位）；
     * - 图片分类且为 http(s) 地址 → [PreviewKind.IMAGE]（真实缩略图，点开全屏查看）；
     * - 其余（脚本、文档、接口、blob:/data: 流）→ [PreviewKind.NONE]，只画类别占位图标。
     */
    fun previewKind(item: MediaItem): PreviewKind {
        val url = item.url.trim()
        if (url.isEmpty()) return PreviewKind.NONE
        val http = url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)
        return when (item.type) {
            MediaType.HLS, MediaType.DASH, MediaType.MP4 -> PreviewKind.VIDEO
            MediaType.AUDIO -> PreviewKind.AUDIO
            MediaType.OTHER -> if (http && categoryOf(item) == CategoryFilter.IMAGE) PreviewKind.IMAGE else PreviewKind.NONE
        }
    }

    /** 该条目是否有缩略图 / 可打开的预览（图片、可播放视频、音频）。 */
    fun isPreviewable(item: MediaItem): Boolean = previewKind(item) != PreviewKind.NONE

    /** 列表缩略图是否值得异步加载真实图片（视频抽帧 / 图片下载 / 音频封面）；否则直接画占位。 */
    fun hasThumbnail(item: MediaItem): Boolean = previewKind(item) != PreviewKind.NONE

    /** 缩略图左下角的小角标文字：优先扩展名，否则按类别给短标签（与 [badgeText] 同口径）。 */
    fun thumbBadgeText(item: MediaItem): String = badgeText(item)

    /** blob: 流或页面钩子标记的 MediaSource（`extras["mse"] == "1"`）：不能直接下载。 */
    fun isBlobStream(item: MediaItem): Boolean =
        item.url.startsWith("blob:", ignoreCase = true) || item.extras["mse"] == "1"

    // ------------------------------------------------------------------ 展示文案

    /** URL 的路径部分（去掉 scheme、host、query、fragment）；blob:/data: 没有可读路径时返回空串。 */
    private fun urlPath(url: String): String {
        val clean = url.trim()
        if (clean.startsWith("blob:", ignoreCase = true) || clean.startsWith("data:", ignoreCase = true)) return ""
        val noQuery = clean.substringBefore('?').substringBefore('#')
        val marker = noQuery.indexOf("://")
        val afterScheme = if (marker >= 0) noQuery.substring(marker + 3) else noQuery
        val slash = afterScheme.indexOf('/')
        return if (slash >= 0) afterScheme.substring(slash).trimEnd('/') else ""
    }

    /** 取扩展名（不含点、小写）：优先 `extras["ext"]`，其次 URL 路径末段，最后按 MIME 反查。 */
    fun extOf(item: MediaItem): String {
        val fromExtras = item.extras["ext"]?.trim()?.trimStart('.')?.lowercase(Locale.ROOT).orEmpty()
        if (fromExtras.isNotEmpty() && fromExtras.length <= 8) return fromExtras
        val last = urlPath(item.url).substringAfterLast('/')
        val dot = last.lastIndexOf('.')
        if (dot > 0 && dot < last.length - 1) {
            val ext = last.substring(dot + 1).lowercase(Locale.ROOT)
            if (ext.length in 1..8 && ext.all { it.isLetterOrDigit() }) return ext
        }
        val mime = mimeOf(item)
        return if (mime.isEmpty()) "" else MIME_EXTS[mime].orEmpty()
    }

    /** 归一化后的 MIME（去参数、小写）；没有就返回空串。 */
    fun mimeOf(item: MediaItem): String =
        (item.mimeType?.takeIf { it.isNotBlank() } ?: item.extras["mime"].orEmpty())
            .substringBefore(';').trim().lowercase(Locale.ROOT)

    /** 行首角标：优先大写扩展名（M3U8 / MP4 / JPG / JSON / JS），否则按类型/类别给文字。 */
    fun badgeText(item: MediaItem): String {
        val ext = extOf(item).uppercase(Locale.ROOT)
        if (ext.length in 1..5) return ext
        return when (item.type) {
            MediaType.HLS -> "M3U8"
            MediaType.DASH -> "MPD"
            MediaType.MP4 -> "MP4"
            MediaType.AUDIO -> "音频"
            MediaType.OTHER -> categoryOf(item).badge
        }
    }

    /** 人类可读大小：B / KB / MB / GB；未知（null 或 <= 0）返回空串（界面不显示占位）。 */
    fun formatSize(bytes: Long?): String {
        if (bytes == null || bytes <= 0L) return ""
        if (bytes < 1024L) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble() / 1024.0
        var unit = 0
        while (value >= 1024.0 && unit < units.lastIndex) {
            value /= 1024.0
            unit++
        }
        return String.format(Locale.US, if (value >= 100.0) "%.0f %s" else "%.1f %s", value, units[unit])
    }

    /** 时长：mm:ss 或 h:mm:ss；未知（null 或 <= 0）返回空串。 */
    fun formatDuration(durationMs: Long?): String {
        if (durationMs == null || durationMs <= 0L) return ""
        val totalSeconds = durationMs / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    /** 从 URL 末段解码出文件名（中文 / %20 等）；目录地址 / 取不到返回空串。 */
    private fun fileNameOf(url: String): String {
        val path = urlPath(url)
        // 目录地址（以 / 结尾）没有文件名，回落到 host + path 展示。
        val noQuery = url.trim().substringBefore('?').substringBefore('#')
        if (noQuery.endsWith("/")) return ""
        val raw = path.substringAfterLast('/')
        if (raw.isEmpty()) return ""
        val decoded = runCatching { URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrDefault(raw)
        return decoded.trim().take(120)
    }

    /** 标题：优先嗅探到的 title，其次解码后的 URL 文件名，最后 host + path。 */
    fun displayTitle(item: MediaItem): String {
        item.title?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val file = fileNameOf(item.url)
        if (file.isNotEmpty()) return file
        return hostPath(item.url).ifBlank { "未命名资源" }
    }

    /** 主机 + 路径（去掉 scheme 与 query/fragment），过长截断，供行副标题展示。 */
    fun hostPath(url: String): String {
        val clean = url.trim()
        if (clean.startsWith("blob:", ignoreCase = true) || clean.startsWith("data:", ignoreCase = true)) {
            return if (clean.length > 240) clean.take(239) + "…" else clean
        }
        val noScheme = clean.substringAfter("://", clean)
        val withoutQuery = noScheme.substringBefore('?').substringBefore('#')
        val slash = withoutQuery.indexOf('/')
        val host = if (slash >= 0) withoutQuery.substring(0, slash) else withoutQuery
        val path = if (slash >= 0) withoutQuery.substring(slash) else ""
        val text = (host + path).ifBlank { clean }
        return if (text.length > 240) text.take(239) + "…" else text
    }

    /** 行的元信息分段：类别 · MIME（或扩展名）· 大小 · 时长 · 加密 / 探测 / blob。 */
    fun metaParts(item: MediaItem): List<String> {
        val parts = ArrayList<String>(6)
        parts += categoryOf(item).label
        val mime = mimeOf(item)
        if (mime.isNotEmpty()) {
            parts += mime
        } else {
            val ext = extOf(item).uppercase(Locale.ROOT)
            if (ext.isNotEmpty()) parts += ext
        }
        formatSize(item.contentLength).takeIf { it.isNotEmpty() }?.let { parts += it }
        formatDuration(item.durationMs).takeIf { it.isNotEmpty() }?.let { parts += it }
        if (item.isEncrypted) parts += "加密"
        if (item.extras["probed"] == "1") parts += "探测"
        if (isBlobStream(item)) parts += "blob"
        return parts
    }

    /** 详情页的「发现方式」：把 wire 值翻成中文，未知值原样显示。 */
    fun detectedByLabel(item: MediaItem): String {
        val raw = item.extras["detectedBy"]?.trim().orEmpty()
        return when (raw.lowercase(Locale.ROOT)) {
            "network" -> "网络请求"
            "dom" -> "页面元素"
            "perf" -> "性能条目"
            "xhr" -> "XHR"
            "fetch" -> "Fetch"
            "mse" -> "MediaSource"
            "" -> "未知"
            else -> raw
        }
    }

    fun sortButtonLabel(sort: Sort): String = "排序：${sort.label}"

    // ------------------------------------------------------------------ 搜索 / 过滤 / 排序

    /** 搜索：按空白拆词，所有词都要在标题 / 地址 / 类型 / 类别 / 主机 / 来源页里命中（忽略大小写）。 */
    fun matchesQuery(item: MediaItem, query: String): Boolean {
        val tokens = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return true
        val haystack = buildString {
            item.title?.let { append(it).append('\n') }
            append(item.url).append('\n')
            append(hostPath(item.url)).append('\n')
            append(item.pageUrl.orEmpty()).append('\n')
            append(item.pageTitle.orEmpty()).append('\n')
            append(item.mimeType.orEmpty()).append('\n')
            append(item.extras["mime"].orEmpty()).append('\n')
            append(item.extras["ext"].orEmpty()).append('\n')
            append(item.extras["category"].orEmpty()).append('\n')
            append(item.extras["domKind"].orEmpty()).append('\n')
            append(item.extras["detectedBy"].orEmpty()).append('\n')
            append(categoryOf(item).label).append('\n')
            append(item.type.name).append('\n')
            append(badgeText(item)).append('\n')
        }.lowercase(Locale.ROOT)
        return tokens.all { haystack.contains(it) }
    }

    /**
     * 过滤 + 排序。`NEWEST` 保留传入顺序（[SnifferFeed.forPage] / `recentEntries` 都是最新在前）；
     * `SIZE` 按已知大小降序、未知排最后（稳定排序）；`TYPE` 先按类别顺序，再按标题、URL。
     */
    fun filterAndSort(
        items: List<MediaItem>,
        category: CategoryFilter = CategoryFilter.ALL,
        query: String = "",
        sort: Sort = Sort.NEWEST,
    ): List<MediaItem> = filterAndSortBy(items, { it }, category, query, sort)

    /**
     * 同 [filterAndSort]，但作用在包装类型上（界面层用它保留「当前页 / 最近」等来源信息）。
     * 过滤与排序口径只有这一份实现。
     */
    fun <T> filterAndSortBy(
        items: List<T>,
        itemOf: (T) -> MediaItem,
        category: CategoryFilter = CategoryFilter.ALL,
        query: String = "",
        sort: Sort = Sort.NEWEST,
        /** 可选的大小键（界面传「首次看到时的大小」），避免探测补全后列表在眼前重排。 */
        sizeOf: ((T) -> Long?)? = null,
    ): List<T> {
        val filtered = items.filter { entry ->
            val item = itemOf(entry)
            (category == CategoryFilter.ALL || categoryOf(item) == category) && matchesQuery(item, query)
        }
    return when (sort) {
        Sort.NEWEST -> filtered
        // 传了 sizeOf 就完全以它为准（null = 大小未知、排最后）；只有没传时才看实时的 contentLength。
        // 否则「首见时未知、后来探测到」的条目会继续按实时值重排，前面的稳定性就白做了。
        Sort.SIZE -> {
            val sizeOfEntry: (T) -> Long? = { entry ->
                if (sizeOf != null) sizeOf.invoke(entry) else sizeKey(itemOf(entry))
            }
            filtered.sortedWith(
                compareBy<T> { sizeOfEntry(it) == null }
                    .thenByDescending { sizeOfEntry(it) ?: 0L }
            )
        }
            Sort.TYPE -> filtered.sortedWith(
                compareBy<T> { categoryOf(itemOf(it)).ordinal }
                    .thenBy { displayTitle(itemOf(it)).lowercase(Locale.ROOT) }
                    .thenBy { itemOf(it).url }
            )
        }
    }

    private fun sizeKey(item: MediaItem): Long? = item.contentLength?.takeIf { it > 0L }

    /** 每个页签的条数（含 `ALL` = 总数，所有页签都有键，没有的为 0）。 */
    fun counts(items: List<MediaItem>): Map<CategoryFilter, Int> {
        val result = LinkedHashMap<CategoryFilter, Int>()
        for (filter in CategoryFilter.entries) result[filter] = 0
        result[CategoryFilter.ALL] = items.size
        for (item in items) {
            val filter = categoryOf(item)
            result[filter] = (result[filter] ?: 0) + 1
        }
        return result
    }

    // ------------------------------------------------------------------ 请求头 / cURL

    private val SENSITIVE_HEADERS = setOf(
        "cookie", "set-cookie", "authorization", "proxy-authorization",
        "x-api-key", "x-auth-token", "x-access-token", "x-csrf-token", "x-xsrf-token",
        "x-session-token", "token",
    )

    /**
     * 详情页展示用的请求头：敏感头（Cookie / Authorization 等）只显示名称与长度，绝不回显原值；
     * 其它头保留原值但截断过长内容。顺序与 [MediaItem.headers] 一致。
     */
    fun maskedHeaders(item: MediaItem): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>(item.headers.size)
        for ((name, value) in item.headers) {
            val clean = sanitizeHeaderValue(value)
            val masked = if (name.trim().lowercase(Locale.ROOT) in SENSITIVE_HEADERS) {
                "••••••（已隐藏，共 ${clean.length} 字符）"
            } else if (clean.length > 120) {
                clean.take(117) + "…"
            } else {
                clean
            }
            out += name to masked
        }
        return out
    }

    private fun sanitizeHeaderValue(value: String): String =
        value.replace(Regex("[\\r\\n]+"), " ").trim()

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    /**
     * 生成 cURL 命令（只在用户点「复制为 cURL」时调用，不自动执行）。
     *
     * 包含 URL 与全部嗅探请求头；若 headers 里没有 Referer 而 item 有来源页，补上 `Referer`。
     * 请求头值里的换行会压成空格，避免复制出多行命令；单引号按 POSIX shell 规则转义。
     */
    fun curlCommand(item: MediaItem): String {
        val headers = LinkedHashMap<String, String>()
        val hasReferer = item.headers.keys.any { it.equals("Referer", ignoreCase = true) }
        val pageUrl = item.pageUrl?.takeIf { it.isNotBlank() }
        if (!hasReferer && pageUrl != null) headers["Referer"] = pageUrl
        for ((name, value) in item.headers) headers[name] = value

        val sb = StringBuilder("curl ")
        sb.append(shellQuote(item.url.trim()))
        for ((rawName, rawValue) in headers) {
            val name = rawName.replace(Regex("[\\r\\n:]"), "").trim()
            if (name.isEmpty()) continue
            val value = sanitizeHeaderValue(rawValue)
            sb.append(" \\\n  -H ").append(shellQuote("$name: $value"))
        }
        return sb.toString()
    }

    // ------------------------------------------------------------------ 刷新签名

    /**
     * 轮询刷新用的廉价签名：列表里任一条的标题 / 类型 / MIME / 大小 / 时长 / 加密 / extras
     * 变化都会改变签名（探测补齐时长、大小后能自动重绘）；顺序变化也会反映。
     */
    fun signature(items: List<MediaItem>): String = buildString {
        for (item in items) {
            append(item.url).append('|')
                .append(item.type.name).append('|')
                .append(item.mimeType.orEmpty()).append('|')
                .append(item.contentLength ?: -1L).append('|')
                .append(item.durationMs ?: -1L).append('|')
                .append(item.title.orEmpty()).append('|')
                .append(item.isEncrypted).append('|')
                .append(item.pageUrl.orEmpty()).append('|')
                .append(item.pageTitle.orEmpty()).append('|')
                .append(item.extras.toSortedMap().entries.joinToString(",") { "${it.key}=${it.value}" })
            append('\n')
        }
    }

    /** 当前页条目的选中键：同一标签页、同一来源页、同一 URL 唯一。 */
    fun pageEntryKey(tabId: Long, item: MediaItem): String =
        "p:$tabId:${item.pageUrl.orEmpty()}\u0000${item.url}"

    /** 最近嗅探条目的选中键：最近记录按 URL + 来源页去重。 */
    fun recentEntryKey(item: MediaItem): String =
        "r:${item.pageUrl.orEmpty()}\u0000${item.url}"
}
