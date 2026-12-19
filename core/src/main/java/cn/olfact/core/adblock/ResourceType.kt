package cn.olfact.core.adblock

/**
 * 请求类型。数值与 Rust 侧 `adblock::request::ResourceType` 的映射在 [NativeAdBlockEngine] 里统一维护，
 * 不要随手改枚举顺序。
 */
enum class ResourceType(val code: Int, val optionName: String) {
    DOCUMENT(0, "document"),
    SUBDOCUMENT(1, "subdocument"),
    STYLESHEET(2, "stylesheet"),
    SCRIPT(3, "script"),
    IMAGE(4, "image"),
    FONT(5, "font"),
    MEDIA(6, "media"),
    OBJECT(7, "object"),
    XMLHTTPREQUEST(8, "xmlhttprequest"),
    PING(9, "ping"),
    WEBSOCKET(10, "websocket"),
    OTHER(11, "other");

    companion object {
        private val byOption: Map<String, ResourceType> = entries.associateBy { it.optionName }
        private val byCode: Map<Int, ResourceType> = entries.associateBy { it.code }

        /**
         * 规则选项名 → 资源类型。ABP 标准名是 `xmlhttprequest`；uBO / AdGuard 清单里也常见
         * 更短的 `xhr` / `fetch` 别名，这里一并认作 [XMLHTTPREQUEST]（同时保留标准名）。
         */
        private val optionAliases: Map<String, ResourceType> = mapOf(
            "xhr" to XMLHTTPREQUEST,
            "fetch" to XMLHTTPREQUEST
        )

        fun fromOption(name: String): ResourceType? {
            val normalized = name.trim().lowercase()
            return byOption[normalized] ?: optionAliases[normalized]
        }

        fun fromCode(code: Int): ResourceType = byCode[code] ?: OTHER

        /**
         * 把 WebView 请求的 hints 映射为规则引擎的资源类型。
         *
         * WebView 不直接提供 Chromium 的 ResourceType：优先看 `Sec-Fetch-Dest`（现代内核），
         * 再看 `Accept`（老内核或普通导航），最后按 URL 后缀猜。
         *
         * 导航类目标的真实语义（`$document` / `$subdocument` 依赖它）：
         * - 主框架导航（[isForMainFrame] = true）→ [DOCUMENT]；
         * - 子框架导航（`Sec-Fetch-Dest: document` 但非主框架，或 `iframe/frame/fencedframe`，
         *   或没有提示的 `Accept: text/html`）→ [SUBDOCUMENT]。
         *   `$document` 规则因此不会误中 iframe；`$subdocument` 规则也能命中子框架。
         * - `Sec-Fetch-Dest: empty` 是 fetch()/XHR；JSON/SSE/表单编码等 `Accept` 也按
         *   [XMLHTTPREQUEST] 处理。
         *
         * 取舍：没有 `Sec-Fetch-Dest` 且 Accept 只有通配 `*`/`*`、URL 也没有扩展名时（典型的 fetch/XHR
         * 与图片/脚本/其它资源在 WebView 里长得一样），无法可靠区分，保守归 [OTHER]。
         * 把这类请求一律当 XHR 会让 `$xmlhttprequest` 规则扩大到普通资源、造成误杀；
         * 代价是这类无扩展名 XHR 只有命中不带类型限制的规则才会被拦，待真机确认 WebView
         * 是否回传 `Sec-Fetch-Dest`（Chromium 内核的 fetch/XHR 应为 `empty`）后再考虑放宽。
         */
        fun fromRequest(
            url: String,
            accept: String?,
            secFetchDest: String?,
            isForMainFrame: Boolean = false
        ): ResourceType {
            val dest = secFetchDest?.trim()?.lowercase().orEmpty()
            when (dest) {
                "script", "worker", "sharedworker", "serviceworker" -> return SCRIPT
                "style" -> return STYLESHEET
                "image" -> return IMAGE
                "font" -> return FONT
                "video", "audio", "track" -> return MEDIA
                "iframe", "frame", "fencedframe" -> return SUBDOCUMENT
                // document 是导航目标：主框架才是 DOCUMENT，子框架导航同样是子文档。
                "document" -> return if (isForMainFrame) DOCUMENT else SUBDOCUMENT
                // fetch()/XHR 在 Chromium 的 Sec-Fetch-Dest 里是 empty，不是 other；
                // 按 uBO/ABP 语义它们属于 xmlhttprequest，否则 $xhr 类规则会失效。
                "empty" -> return XMLHTTPREQUEST
                "object", "embed" -> return OBJECT
                "manifest", "report", "audioworklet", "paintworklet", "xslt" -> return OTHER
            }
            // 没有可识别 dest 的顶层导航在 Chromium 里类型就是 document：即使 URL 以 .json/.js
            // 结尾也不能当 XHR/脚本，否则 $script/$xmlhttprequest 规则会误伤整页导航。
            if (isForMainFrame && dest.isEmpty()) return DOCUMENT

            // Accept 可能是 `application/json, text/plain, */*` 这样的列表，按出现顺序取第一个
            // 可识别的媒体类型；`*/*` 本身不提供信息，跳过。
            for (raw in accept.orEmpty().split(',')) {
                val mime = raw.substringBefore(';').trim().lowercase()
                if (mime.isEmpty() || mime == "*/*") continue
                when {
                    mime == "text/html" || mime == "application/xhtml+xml" ->
                        return if (isForMainFrame) DOCUMENT else SUBDOCUMENT
                    mime == "text/css" -> return STYLESHEET
                    mime.startsWith("image/") -> return IMAGE
                    mime.startsWith("video/") || mime.startsWith("audio/") -> return MEDIA
                    mime.startsWith("font/") || mime == "application/font-woff" -> return FONT
                    mime.contains("javascript") || mime.contains("ecmascript") -> return SCRIPT
                    // fetch/XHR 常见的 Accept：JSON、SSE、表单编码、XML 接口与纯文本。
                    mime == "application/json" || mime == "text/json" || mime.endsWith("+json") ->
                        return XMLHTTPREQUEST
                    mime == "text/event-stream" -> return XMLHTTPREQUEST
                    mime == "application/x-www-form-urlencoded" -> return XMLHTTPREQUEST
                    mime == "application/xml" || mime == "text/xml" || mime.endsWith("+xml") ->
                        return XMLHTTPREQUEST
                    mime == "text/plain" -> return XMLHTTPREQUEST
                }
            }
            val guessed = guess(url)
            if (guessed != OTHER) return guessed
            // 没有 Accept / dest 提示时，页面扩展名仍能说明是（子）文档导航。
            val ext = url.substringBefore('#').substringBefore('?').substringAfterLast('.', "").lowercase()
            if (ext == "html" || ext == "htm" || ext == "xhtml" || ext == "shtml") {
                return if (isForMainFrame) DOCUMENT else SUBDOCUMENT
            }
            return OTHER
        }

        /** WebView 只给 URL/headers，没有类型时按后缀猜一个，够用且不会误伤。 */
        fun guess(url: String): ResourceType {
            val path = url.substringBefore('#').substringBefore('?').lowercase()
            val ext = path.substringAfterLast('.', "")
            return when {
                path.endsWith(".m3u8") || path.endsWith(".mpd") -> MEDIA
                ext in IMAGE_EXT -> IMAGE
                ext in SCRIPT_EXT -> SCRIPT
                ext in STYLE_EXT -> STYLESHEET
                ext in FONT_EXT -> FONT
                ext in MEDIA_EXT -> MEDIA
                ext == "json" || ext == "xml" -> XMLHTTPREQUEST
                else -> OTHER
            }
        }

        private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "ico", "avif")
        private val SCRIPT_EXT = setOf("js", "mjs", "jsx", "ts")
        private val STYLE_EXT = setOf("css")
        private val FONT_EXT = setOf("woff", "woff2", "ttf", "otf", "eot")
        private val MEDIA_EXT = setOf("mp4", "m4v", "webm", "ts", "mp3", "aac", "m4a", "flv", "mkv")
    }
}
