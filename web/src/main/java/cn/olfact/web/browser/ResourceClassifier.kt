package cn.olfact.web.browser

import cn.olfact.core.api.MediaType
import java.net.URI
import java.util.Locale

/**
 * 资源分类器（对齐 cat-catch `findMedia` / `CheckExtension` / `CheckType` 的思路）。
 *
 * 与旧实现的区别：**没有白名单**。旧版只认固定扩展名表里的 GET 媒体请求；这里把所有
 * http(s) 资源都纳入嗅探，按「响应头 Content-Type > Content-Disposition 文件名 >
 * URL 扩展名 > 请求用途（Sec-Fetch-Dest / Accept）」的顺序推断类别，推不出来时归到
 * [Category.OTHER]，仍然展示给用户，而不是静默丢弃。
 *
 * 纯 Kotlin、不依赖 Android，可在纯 JVM 测试里直接跑。
 */
object ResourceClassifier {

    /** 界面上的资源类别（[MediaItem.extras] 的 `category` 键使用这里的 wire 名）。 */
    enum class Category(val wire: String) {
        VIDEO("video"),
        AUDIO("audio"),
        IMAGE("image"),
        DOCUMENT("document"),
        SCRIPT("script"),
        STYLE("style"),
        XHR("xhr"),
        FONT("font"),
        OTHER("other");

        companion object {
            fun fromWire(value: String?): Category =
                entries.firstOrNull { it.wire == value } ?: OTHER
        }
    }

    /** 一次判定的输入：来自 WebResourceRequest（只有请求侧信息）或页面钩子/探测（有响应侧信息）。 */
    data class Input(
        val url: String,
        val mime: String? = null,
        val contentDisposition: String? = null,
        val contentLength: Long? = null,
        val contentRange: String? = null,
        val method: String = "GET",
        val secFetchDest: String? = null,
        val accept: String? = null,
        val resourceType: String? = null,
        val suggestedExt: String? = null
    )

    data class Result(
        val category: Category,
        val mediaType: MediaType,
        val ext: String?,
        val mime: String?,
        val title: String?,
        val contentLength: Long?,
        val playable: Boolean,
        val fromResponse: Boolean
    )

    private const val KIND_VIDEO = "video"
    private const val KIND_AUDIO = "audio"
    private const val KIND_IMAGE = "image"
    private const val KIND_STREAM = "stream"
    private const val KIND_DOC = "document"
    private const val KIND_SCRIPT = "script"
    private const val KIND_STYLE = "style"
    private const val KIND_XHR = "xhr"
    private const val KIND_FONT = "font"
    private const val KIND_OTHER = "other"

    /**
     * 扩展名 → 大类。合并 cat-catch 默认的 Ext 列表（媒体/流/分段）与常见图片/文档/脚本/样式/字体。
     * 注意：这里只是「提示」，不是白名单；不在表里的扩展名仍会被分类到 OTHER 并展示。
     */
    private val EXT_KINDS: Map<String, String> = LinkedHashMap<String, String>().apply {
        fun add(kind: String, vararg exts: String) { for (e in exts) put(e, kind) }
        // 视频 / 流媒体 / 分段（cat-catch 默认 Ext + 常见变体）
        add(KIND_STREAM, "m3u8", "m3u", "mpd", "m4s", "m2ts", "mts", "f4m", "ism", "isml", "m4f")
        // ts 在 cat-catch 默认关闭（分段太多）；这里按「所有资源」保留为 OTHER（不自动播放）。
        add(KIND_OTHER, "ts")
        add(KIND_VIDEO, "mp4", "m4v", "webm", "mkv", "flv", "hlv", "f4v", "mov", "avi", "wmv", "asf", "mpeg", "mpg", "divx", "mpeg4", "vid", "ogv", "3gp", "3g2", "rm", "rmvb", "vob", "mxf", "movie")
        // 音频（m4a 属音频，不放进流媒体；cat-catch 默认表也把它当音频）
        add(KIND_AUDIO, "m4a", "mp3", "wav", "wma", "aac", "acc", "ogg", "opus", "flac", "weba", "m4b", "aiff", "aif", "ape", "mid", "midi", "amr", "mka", "ra", "ac3", "eac3", "dts")
        // 图片
        add(KIND_IMAGE, "jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "ico", "avif", "heic", "heif", "tif", "tiff", "apng", "jfif", "psd")
        // 文档
        add(KIND_DOC, "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "rtf", "odt", "ods", "odp", "csv", "epub", "mobi", "azw3", "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "apk", "apks", "xapk", "exe", "msi", "dmg", "iso", "bin", "xml", "json")
        // 脚本 / 样式 / 字体
        add(KIND_SCRIPT, "js", "mjs", "cjs", "jsx", "wasm")
        add(KIND_STYLE, "css", "less", "scss", "sass")
        add(KIND_FONT, "woff", "woff2", "ttf", "otf", "eot")
    }

    private val MIME_KINDS: Map<String, String> = buildMap {
        put("application/vnd.apple.mpegurl", KIND_STREAM)
        put("application/x-mpegurl", KIND_STREAM)
        put("application/mpegurl", KIND_STREAM)
        put("application/octet-stream-m3u8", KIND_STREAM)
        put("audio/mpegurl", KIND_STREAM)
        put("audio/x-mpegurl", KIND_STREAM)
        put("application/dash+xml", KIND_STREAM)
        put("application/m4s", KIND_STREAM)
        put("application/vnd.ms-sstr+xml", KIND_STREAM)
        put("application/f4m+xml", KIND_STREAM)
        put("application/ogg", KIND_AUDIO)
        put("application/pdf", KIND_DOC)
        put("application/msword", KIND_DOC)
        put("application/vnd.openxmlformats-officedocument.wordprocessingml.document", KIND_DOC)
        put("application/vnd.ms-excel", KIND_DOC)
        put("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", KIND_DOC)
        put("application/vnd.ms-powerpoint", KIND_DOC)
        put("application/vnd.openxmlformats-officedocument.presentationml.presentation", KIND_DOC)
        put("application/zip", KIND_DOC)
        put("application/x-rar-compressed", KIND_DOC)
        put("application/vnd.rar", KIND_DOC)
        put("application/x-7z-compressed", KIND_DOC)
        put("application/gzip", KIND_DOC)
        put("application/x-tar", KIND_DOC)
        put("application/vnd.android.package-archive", KIND_DOC)
        put("application/epub+zip", KIND_DOC)
        put("text/plain", KIND_DOC)
        put("text/csv", KIND_DOC)
        put("text/html", KIND_DOC)
        put("application/xhtml+xml", KIND_DOC)
        put("application/xml", KIND_DOC)
        put("text/xml", KIND_DOC)
        put("application/json", KIND_XHR)
        put("text/json", KIND_XHR)
        put("application/x-ndjson", KIND_XHR)
        put("application/ld+json", KIND_XHR)
        put("application/problem+json", KIND_XHR)
        put("text/event-stream", KIND_XHR)
        put("application/javascript", KIND_SCRIPT)
        put("text/javascript", KIND_SCRIPT)
        put("application/x-javascript", KIND_SCRIPT)
        put("application/ecmascript", KIND_SCRIPT)
        put("text/ecmascript", KIND_SCRIPT)
        put("application/wasm", KIND_SCRIPT)
        put("text/css", KIND_STYLE)
        put("font/woff", KIND_FONT)
        put("font/woff2", KIND_FONT)
        put("font/ttf", KIND_FONT)
        put("font/otf", KIND_FONT)
        put("application/font-woff", KIND_FONT)
        put("application/font-woff2", KIND_FONT)
        put("application/x-font-ttf", KIND_FONT)
        put("application/x-font-opentype", KIND_FONT)
        put("application/vnd.ms-fontobject", KIND_FONT)
        put("image/svg+xml", KIND_IMAGE)
        put("image/x-icon", KIND_IMAGE)
        put("image/vnd.microsoft.icon", KIND_IMAGE)
    }

    /** cat-catch `GENERIC_SUBTYPES`：这类 MIME 不能代表真实格式，要按 URL/用途兜底。 */
    private val GENERIC_SUBTYPES = setOf(
        "octet-stream", "binary", "x-binary", "force-download", "download", "x-download", "unknown", "x-unknown", "x-octet-stream"
    )

    /** 没有扩展名时由 MIME 子类型反推的扩展名。 */
    private val MIME_EXT: Map<String, String> = mapOf(
        "video/mp4" to "mp4", "video/webm" to "webm", "video/x-matroska" to "mkv", "video/x-flv" to "flv",
        "video/quicktime" to "mov", "video/x-msvideo" to "avi", "video/mpeg" to "mpeg", "video/ogg" to "ogv",
        "video/3gpp" to "3gp", "video/mp2t" to "ts", "video/iso.segment" to "m4s",
        "audio/mpeg" to "mp3", "audio/mp4" to "m4a", "audio/x-m4a" to "m4a", "audio/aac" to "aac",
        "audio/wav" to "wav", "audio/x-wav" to "wav", "audio/ogg" to "ogg", "audio/opus" to "opus",
        "audio/flac" to "flac", "audio/webm" to "weba", "audio/x-ms-wma" to "wma",
        "application/vnd.apple.mpegurl" to "m3u8", "application/x-mpegurl" to "m3u8",
        "application/mpegurl" to "m3u8", "audio/mpegurl" to "m3u8", "audio/x-mpegurl" to "m3u8",
        "application/octet-stream-m3u8" to "m3u8", "application/dash+xml" to "mpd", "application/m4s" to "m4s",
        "image/jpeg" to "jpg", "image/png" to "png", "image/gif" to "gif", "image/webp" to "webp",
        "image/bmp" to "bmp", "image/svg+xml" to "svg", "image/x-icon" to "ico", "image/vnd.microsoft.icon" to "ico",
        "image/avif" to "avif", "image/heic" to "heic", "image/heif" to "heif", "image/tiff" to "tiff",
        "application/pdf" to "pdf", "application/json" to "json", "application/javascript" to "js",
        "text/javascript" to "js", "text/css" to "css", "text/html" to "html", "text/plain" to "txt",
        "application/zip" to "zip", "application/x-rar-compressed" to "rar", "application/vnd.rar" to "rar",
        "application/x-7z-compressed" to "7z", "application/vnd.android.package-archive" to "apk",
        "application/epub+zip" to "epub", "font/woff" to "woff", "font/woff2" to "woff2", "font/ttf" to "ttf",
        "font/otf" to "otf", "application/wasm" to "wasm", "text/event-stream" to "txt"
    )

    private val KIND_TO_CATEGORY = mapOf(
        KIND_VIDEO to Category.VIDEO, KIND_AUDIO to Category.AUDIO, KIND_IMAGE to Category.IMAGE,
        KIND_STREAM to Category.VIDEO, KIND_DOC to Category.DOCUMENT, KIND_SCRIPT to Category.SCRIPT,
        KIND_STYLE to Category.STYLE, KIND_XHR to Category.XHR, KIND_FONT to Category.FONT,
        KIND_OTHER to Category.OTHER
    )

    /** 页面内联脚本的默认扩展名列表（写入注入脚本前由 Kotlin 拼成 JSON 数组，避免两处不一致）。 */
    val VIDEO_EXT_HINT: List<String> = EXT_KINDS.filterValues { it == KIND_VIDEO || it == KIND_STREAM }.keys.sorted()
    val AUDIO_EXT_HINT: List<String> = EXT_KINDS.filterValues { it == KIND_AUDIO }.keys.sorted()
    val IMAGE_EXT_HINT: List<String> = EXT_KINDS.filterValues { it == KIND_IMAGE }.keys.sorted()

    fun classify(input: Input): Result {
        val uri = runCatching { URI(input.url) }.getOrNull()
        val path = uri?.rawPath.orEmpty()
        val pathExt = extOf(path)
        val fileName = fileNameOf(path, input.contentDisposition)
        val headerName = dispositionFileName(input.contentDisposition)
        val normalizedMime = normalizeMime(input.mime)
        val mimeSub = normalizedMime?.substringAfter('/', "")?.lowercase(Locale.US).orEmpty()
        val generic = normalizedMime != null && mimeSub in GENERIC_SUBTYPES
        val headerExt = extOf(headerName)
        val urlExt = (input.suggestedExt ?: pathExt)?.lowercase(Locale.US)?.takeIf { it.isNotBlank() }

        val extHintKind = (headerExt ?: urlExt)?.let { EXT_KINDS[it] }
        val mimeKind = normalizedMime?.let { mimeKindOf(it) }
        // 1) 有意义的响应 MIME 优先（cat-catch: CheckType）；generic 类型忽略，交给扩展名/用途。
        var kind: String? = if (generic) null else mimeKind
        // 2) 无响应或通用类型：URL / Content-Disposition 扩展名提示。
        if (kind == null) {
            if (extHintKind != null) kind = extHintKind
        } else if (extHintKind != null && extHintKind != KIND_DOC && extHintKind != KIND_OTHER &&
            (kind == KIND_DOC || kind == KIND_OTHER) && normalizedMime !in HTML_MIMES) {
            // 例如 .m3u8 被标成 text/plain（kind=DOC）：扩展名更具体，按流媒体处理。
            // HTML/XHTML 则通常是登录页或软 404，不能被媒体扩展名提升成可播放资源。
            kind = extHintKind
        }
        // 3) 扩展名也没有：按请求用途（Sec-Fetch-Dest / Accept）归类（cat-catch: data.type == "media"）。
        if (kind == null) kind = kindFromUsage(input)
        // 4) 页面钩子/资源类型提示
        if (kind == null) kind = kindFromResourceType(input.resourceType)
        if (kind == null) kind = KIND_OTHER

        val category = KIND_TO_CATEGORY[kind] ?: Category.OTHER
        val mediaType = mediaTypeOf(kind, normalizedMime, extHintKind, urlExt)
        val ext = headerExt ?: urlExt ?: MIME_EXT[normalizedMime]
        val length = parseLength(input.contentLength, input.contentRange)
        val title = headerName?.takeIf { it.isNotBlank() } ?: fileName?.takeIf { it.isNotBlank() }
        val playable = mediaType != MediaType.OTHER
        return Result(
            category = category,
            mediaType = mediaType,
            ext = ext,
            mime = normalizedMime,
            title = title,
            contentLength = length,
            playable = playable,
            fromResponse = normalizedMime != null && !generic
        )
    }

    /** URL 本身是否可能是媒体/资源地址（只用于快速路径；不是白名单——所有 URL 都会进嗅探）。 */
    fun looksPlayable(url: String): Boolean = classify(Input(url = url)).playable

    fun categoryOf(item: cn.olfact.core.api.MediaItem): Category {
        item.extras["category"]?.let { wire -> Category.entries.firstOrNull { it.wire == wire }?.let { return it } }
        return inferCategoryFromItem(item)
    }

    fun inferCategoryFromItem(item: cn.olfact.core.api.MediaItem): Category = when (item.type) {
        MediaType.HLS, MediaType.DASH, MediaType.MP4 -> Category.VIDEO
        MediaType.AUDIO -> Category.AUDIO
        MediaType.OTHER -> when {
            extOf(item.url)?.let { EXT_KINDS[it] } == KIND_AUDIO -> Category.AUDIO
            extOf(item.url)?.let { EXT_KINDS[it] } == KIND_IMAGE -> Category.IMAGE
            item.mimeType?.let { mimeKindOf(normalizeMime(it) ?: "") } == KIND_IMAGE -> Category.IMAGE
            else -> Category.OTHER
        }
    }

    private fun mediaTypeOf(kind: String, mime: String?, extKind: String?, ext: String?): MediaType {
        val byMime = when {
            mime == null -> null
            mime.contains("mpegurl") || mime == "application/vnd.apple.mpegurl" || mime == "application/octet-stream-m3u8" -> MediaType.HLS
            mime == "application/dash+xml" -> MediaType.DASH
            mime.startsWith("video/") && mime != "video/mp2t" && mime != "video/iso.segment" -> MediaType.MP4
            mime.startsWith("audio/") && mime != "audio/mpegurl" && mime != "audio/x-mpegurl" -> MediaType.AUDIO
            mime == "application/ogg" -> MediaType.AUDIO
            else -> null
        }
        if (byMime != null) return byMime
        // 非媒体类别（图片/文档/脚本/XHR…）即使 URL 带 .mp4 也不能当可播放媒体：
        // 例如 /api/video.mp4 返回 JSON 的接口，MIME 已判定为 XHR。
        if (kind != KIND_VIDEO && kind != KIND_AUDIO && kind != KIND_STREAM) return MediaType.OTHER
        val e = ext ?: return when (kind) {
            // 无扩展名、只有用途提示（Sec-Fetch-Dest / Accept / 页面钩子）：按可播媒体对待
            // （cat-catch 同样把 `data.type == "media"` 直接纳入，并把 generic 子类型按用途补成 mp4/mp3）。
            KIND_VIDEO -> MediaType.MP4
            KIND_AUDIO -> MediaType.AUDIO
            else -> MediaType.OTHER
        }
        return when (e) {
            "m3u8", "m3u" -> MediaType.HLS
            "mpd", "f4m", "ism", "isml" -> MediaType.DASH
            "mp4", "m4v", "webm", "mkv", "flv", "hlv", "f4v", "mov", "avi", "wmv", "asf", "mpeg", "mpg", "divx", "mpeg4", "vid", "ogv", "3gp", "3g2", "rm", "rmvb", "vob", "mxf" -> MediaType.MP4
            "mp3", "m4a", "m4b", "wav", "aac", "acc", "ogg", "opus", "flac", "weba", "wma", "aiff", "aif", "ape", "amr", "mka", "ra", "ac3", "eac3", "dts" -> MediaType.AUDIO
            else -> if (kind == KIND_AUDIO) MediaType.AUDIO else MediaType.OTHER
        }
    }

    private fun kindFromUsage(input: Input): String? {
        when (input.secFetchDest?.lowercase(Locale.US)) {
            "video" -> return KIND_VIDEO
            "audio" -> return KIND_AUDIO
            "image" -> return KIND_IMAGE
            "script", "worker", "sharedworker", "serviceworker" -> return KIND_SCRIPT
            "style" -> return KIND_STYLE
            "font" -> return KIND_FONT
            "document", "iframe", "frame", "embed", "object" -> return KIND_DOC
        }
        val accept = input.accept?.lowercase(Locale.US).orEmpty()
        if (accept.isNotBlank()) {
            if (accept.startsWith("image/")) return KIND_IMAGE
            if (accept.contains("mpegurl") || accept.contains("dash+xml")) return KIND_STREAM
            if (accept.startsWith("audio/")) return KIND_AUDIO
            if (accept.startsWith("video/")) return KIND_VIDEO
            if (accept.startsWith("text/css")) return KIND_STYLE
            if (accept.contains("javascript")) return KIND_SCRIPT
        }
        return null
    }

    private fun kindFromResourceType(resourceType: String?): String? = when (resourceType?.lowercase(Locale.US)) {
        "media", "video" -> KIND_VIDEO
        "audio" -> KIND_AUDIO
        "image", "img" -> KIND_IMAGE
        "script" -> KIND_SCRIPT
        "stylesheet", "style", "css" -> KIND_STYLE
        "font" -> KIND_FONT
        "xmlhttprequest", "fetch", "xhr", "beacon" -> KIND_XHR
        "document", "iframe", "frame" -> KIND_DOC
        else -> null
    }

    /** 返回归一化 MIME（去参数、小写）；空串返回 null。 */
    fun normalizeMime(value: String?): String? {
        val mime = value?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        return mime.takeIf { it.isNotBlank() }
    }

    private fun mimeKindOf(mime: String): String? {
        if (mime.isEmpty()) return null
        MIME_KINDS[mime]?.let { return it }
        return when {
            mime.startsWith("video/") -> KIND_VIDEO
            mime.startsWith("audio/") -> KIND_AUDIO
            mime.startsWith("image/") -> KIND_IMAGE
            mime.startsWith("font/") -> KIND_FONT
            mime.contains("mpegurl") -> KIND_STREAM
            mime.contains("dash+xml") -> KIND_STREAM
            mime.endsWith("+json") || mime.endsWith("+xml") && !mime.contains("xhtml") -> KIND_XHR
            mime.startsWith("text/") -> when (mime) {
                "text/css" -> KIND_STYLE
                "text/javascript", "text/ecmascript" -> KIND_SCRIPT
                "text/html", "text/plain", "text/csv", "text/xml" -> KIND_DOC
                else -> KIND_DOC
            }
            mime.contains("javascript") || mime.contains("ecmascript") -> KIND_SCRIPT
            mime.contains("font") -> KIND_FONT
            mime.contains("zip") || mime.contains("pdf") || mime.contains("msword") || mime.contains("officedocument") || mime.contains("rar") || mime.contains("7z") || mime.contains("gzip") -> KIND_DOC
            else -> null
        }
    }

    private val HTML_MIMES = setOf("text/html", "application/xhtml+xml")

    /** 从 URL 路径（或 Content-Disposition 文件名）取小写扩展名；没有返回 null。 */
    fun extOf(pathOrName: String?): String? {
        if (pathOrName.isNullOrBlank()) return null
        val clean = pathOrName.substringBefore('#').substringBefore('?')
        val name = clean.substringAfterLast('/').substringAfterLast('\\')
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) return null
        val ext = name.substring(dot + 1).lowercase(Locale.US)
        if (ext.length !in 1..8 || ext.any { !it.isLetterOrDigit() }) return null
        return ext
    }

    private fun fileNameOf(path: String, disposition: String?): String? {
        dispositionFileName(disposition)?.let { return it }
        val raw = path.substringAfterLast('/').takeIf { it.isNotBlank() } ?: return null
        return runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
    }

    /** 解析 Content-Disposition 的 filename/filename*（对齐 cat-catch `reFilename`，并兼容 RFC 5987）。 */
    fun dispositionFileName(value: String?): String? {
        if (value.isNullOrBlank()) return null
        val star = Regex("filename\\*\\s*=\\s*([^;]+)", RegexOption.IGNORE_CASE).find(value)
        if (star != null) {
            var raw = star.groupValues[1].trim().trim('"')
            val quote = raw.indexOf("''")
            if (quote >= 0) raw = raw.substring(quote + 2)
            val decoded = runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
            if (decoded.isNotBlank()) return decoded
        }
        val quoted = Regex("filename\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE).find(value)
        if (quoted != null) return quoted.groupValues[1].trim()
        val plain = Regex("filename\\s*=\\s*([^;]+)", RegexOption.IGNORE_CASE).find(value)
        return plain?.groupValues?.get(1)?.trim()?.trim('"')?.takeIf { it.isNotBlank() }
    }

    /** Content-Length，或 Content-Range `bytes 0-0/12345` 的总大小；未知返回 null。 */
    fun parseLength(contentLength: Long?, contentRange: String?): Long? {
        if (contentLength != null && contentLength >= 0) return contentLength
        val range = contentRange ?: return null
        val total = range.substringAfterLast('/', "").trim()
        return total.toLongOrNull()?.takeIf { it >= 0 }
    }

    /** 去掉请求头里与嗅探无关的 Range（探测可能带 Range，长度从 Content-Range 取）。 */
    fun isSegmentLike(url: String, mime: String? = null): Boolean {
        val ext = extOf(url)
        return ext == "ts" || ext == "m4s" || ext == "m2ts" || ext == "mts" || mime == "video/mp2t" || mime == "video/iso.segment"
    }
}
