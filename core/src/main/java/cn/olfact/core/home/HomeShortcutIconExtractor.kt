package cn.olfact.core.home

import java.net.URI
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** 从网页地址提取出的一个图标候选。 */
data class HomeShortcutIconCandidate(
    val url: String,
    val title: String,
    /** 页面 / manifest 声明的尺寸（0 = 未声明）；app 下载校验后会回填真实尺寸。 */
    val width: Int = 0,
    val height: Int = 0
)

/**
 * 从网页 HTML 中提取图标候选：
 * - `<link rel="icon">` / shortcut icon / apple-touch-icon / fluid-icon；
 * - Windows 磁贴（`msapplication-*logo` / TileImage）；
 * - `og:logo`，以及页面没有显式图标时的 `og:image` / `twitter:image`；
 * - 同源常见兜底路径（favicon.ico、apple-touch-icon.png 等）；
 * - web app manifest 地址（图标需要 app 层再取一次 manifest JSON，见 [extractManifestIcons]）。
 *
 * 只做纯文本解析，网络读取由 app 层负责，便于 JVM 单测。
 *
 * SVG（包括 mask-icon 与 favicon.svg）会被跳过：快捷方式图标由 Android BitmapFactory 预览，
 * 不能解码 SVG；把不可用的候选摆出来会让用户选了之后只看到默认地球。常见站点同时声明了
 * PNG/ICO 版本，跳过 SVG 后这些版本自然排在前面。
 *
 * 安全约束：只接受解析后仍为 http(s) 的绝对地址；data:、javascript:、blob: 等一律丢弃。
 */
object HomeShortcutIconExtractor {
    private val TAG = Regex(
        """<(?:link|meta|base)\b[^>]*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val ATTR = Regex("""([A-Za-z_:][\w:.-]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))""")
    private val SIZE = Regex("""(\d+)\s*[xX]\s*(\d+)""")
    private val MANIFEST_JSON = Json { isLenient = true }
    private val FALLBACK_LIMIT = 12

    private const val PRIORITY_APPLE = 0
    private const val PRIORITY_MANIFEST = 1
    private const val PRIORITY_FLUID = 2
    private const val PRIORITY_ICON = 3
    private const val PRIORITY_TILE = 4
    private const val PRIORITY_OG_LOGO = 5
    private const val PRIORITY_OG_IMAGE = 7
    private const val PRIORITY_FALLBACK = 9

    /** 返回顺序即优先级。同一 URL 只保留第一次（优先级最高）的候选。 */
    fun extract(html: String?, pageUrl: String): List<HomeShortcutIconCandidate> {
        val page = pageUrl.trim()
        if (!isHttp(page)) return emptyList()
        val base = baseUrl(html, page)
        val found = LinkedHashMap<String, Pair<Int, HomeShortcutIconCandidate>>()
        var hasIconLink = false

        fun add(
            href: String?,
            title: String,
            priority: Int,
            width: Int = 0,
            height: Int = 0
        ): Boolean {
            val url = resolveHttp(base, href) ?: return false
            val old = found[url]
            if (old == null || priority < old.first) {
                found[url] = priority to HomeShortcutIconCandidate(url, title, width, height)
            }
            return true
        }

        if (!html.isNullOrBlank()) {
            TAG.findAll(html.take(1_000_000)).forEach { match ->
                val tag = match.value.trimStart('<').takeWhile { it.isLetter() }.lowercase(Locale.ROOT)
                if (tag == "base") return@forEach
                val attrs = parseAttrs(match.value)
                if (tag == "link") {
                    val rel = attrs["rel"].orEmpty().lowercase(Locale.ROOT)
                    val tokens = rel.split(Regex("\\s+")).filter { it.isNotEmpty() }
                    val isIcon = tokens.any {
                        it == "icon" ||
                            it == "apple-touch-icon" ||
                            it == "apple-touch-icon-precomposed" ||
                            it == "fluid-icon"
                    }
                    if (!isIcon) return@forEach
                    val href = attrs["href"]
                    val type = attrs["type"].orEmpty().lowercase(Locale.ROOT)
                    if (type.contains("svg") || looksLikeSvg(href)) return@forEach
                    val sizes = attrs["sizes"]?.takeIf { it.isNotBlank() && !it.equals("any", true) }
                    val (width, height) = parseSizes(sizes)
                    val title = when {
                        tokens.any { it == "apple-touch-icon" || it == "apple-touch-icon-precomposed" } ->
                            "Apple 图标" + sizes?.let { " · $it" }.orEmpty()
                        tokens.any { it == "fluid-icon" } ->
                            "高分辨率图标" + sizes?.let { " · $it" }.orEmpty()
                        else -> "站点图标" + formatLabel(href) + sizes?.let { " · $it" }.orEmpty()
                    }
                    val priority = when {
                        tokens.any { it == "apple-touch-icon" || it == "apple-touch-icon-precomposed" } ->
                            PRIORITY_APPLE
                        tokens.any { it == "fluid-icon" } -> PRIORITY_FLUID
                        else -> PRIORITY_ICON
                    }
                    if (add(href, title, priority, width, height)) hasIconLink = true
                } else {
                    val key = attrs["property"]?.lowercase(Locale.ROOT)
                        ?: attrs["name"]?.lowercase(Locale.ROOT).orEmpty()
                    when {
                        key == "og:logo" -> add(attrs["content"], "站点 Logo（og:logo）", PRIORITY_OG_LOGO)
                        key == "og:image" || key == "twitter:image" -> if (!hasIconLink) {
                            add(attrs["content"], "社交预览图（页面声明）", PRIORITY_OG_IMAGE)
                        }
                        key.startsWith("msapplication-") && key.contains("logo") ||
                            key == "msapplication-tileimage" -> {
                            val sizes = when {
                                key.contains("310x310") -> "310x310"
                                key.contains("150x150") -> "150x150"
                                key.contains("70x70") -> "70x70"
                                else -> ""
                            }
                            val (w, h) = parseSizes(sizes)
                            add(
                                attrs["content"],
                                "Windows 磁贴" + sizes.takeIf { it.isNotEmpty() }?.let { " · $it" }.orEmpty(),
                                PRIORITY_TILE,
                                w,
                                h
                            )
                        }
                    }
                }
            }
        }

        // 即使页面没有显式声明，也给几个站内常用路径；app 层会实际下载校验，失败的直接过滤掉。
        // 顺序即优先级：/favicon.ico 最常见，其次 Apple 设备默认请求的两个路径。
        listOf(
            "/favicon.ico" to "默认 favicon.ico",
            "/apple-touch-icon.png" to "默认 apple-touch-icon.png",
            "/apple-touch-icon-precomposed.png" to "默认 apple-touch-icon-precomposed.png"
        ).forEachIndexed { index, (path, title) ->
            // 兜底路径按文档自身域名解析；<base> 只影响页面里写出来的相对图标地址。
            runCatching { URI(page).resolve(path).toString() }.getOrNull()?.let { fallback ->
                if (isHttp(fallback)) add(fallback, title, PRIORITY_FALLBACK + index)
            }
        }

        return found.values.sortedBy { it.first }.map { it.second }.take(FALLBACK_LIMIT)
    }

    /** 页面声明的 web app manifest 地址；没有或不是 http(s) 返回 null。 */
    fun extractManifestUrl(html: String?, pageUrl: String): String? {
        val page = pageUrl.trim()
        if (!isHttp(page)) return null
        if (html.isNullOrBlank()) return null
        val base = baseUrl(html, page)
        var result: String? = null
        TAG.findAll(html.take(1_000_000)).forEach { match ->
            if (result != null) return@forEach
            val tag = match.value.trimStart('<').takeWhile { it.isLetter() }.lowercase(Locale.ROOT)
            if (tag != "link") return@forEach
            val attrs = parseAttrs(match.value)
            val tokens = attrs["rel"].orEmpty().lowercase(Locale.ROOT)
                .split(Regex("\\s+")).filter { it.isNotEmpty() }
            if ("manifest" !in tokens) return@forEach
            result = resolveHttp(base, attrs["href"])
        }
        return result
    }

    /** 解析 web app manifest 里的 icons 数组；[manifestUrl] 用于解析相对地址。 */
    fun extractManifestIcons(manifestJson: String?, manifestUrl: String): List<HomeShortcutIconCandidate> {
        val manifestBase = manifestUrl.trim()
        if (!isHttp(manifestBase) || manifestJson.isNullOrBlank()) return emptyList()
        val root = runCatching {
            MANIFEST_JSON.parseToJsonElement(manifestJson.take(1_000_000)).jsonObject
        }.getOrNull() ?: return emptyList()
        val icons = runCatching { root["icons"]?.jsonArray }.getOrNull() ?: return emptyList()
        val out = ArrayList<HomeShortcutIconCandidate>()
        for (element in icons) {
            val obj = runCatching { element.jsonObject }.getOrNull() ?: continue
            val src = runCatching { obj["src"]?.jsonPrimitive?.content }.getOrNull() ?: continue
            val type = runCatching { obj["type"]?.jsonPrimitive?.content }.getOrNull().orEmpty()
            if (type.contains("svg", ignoreCase = true) || looksLikeSvg(src)) continue
            val sizes = runCatching { obj["sizes"]?.jsonPrimitive?.content }.getOrNull()
                ?.takeIf { it.isNotBlank() && !it.equals("any", true) }
            val (width, height) = parseSizes(sizes)
            val url = resolveHttp(manifestBase, src) ?: continue
            val title = "站点图标（manifest）" + sizes?.let { " · $it" }.orEmpty()
            if (out.none { it.url == url }) {
                out.add(HomeShortcutIconCandidate(url, title, width, height))
            }
        }
        return out
    }

    private fun baseUrl(html: String?, pageUrl: String): String {
        if (html.isNullOrBlank()) return pageUrl
        var base: String? = null
        TAG.findAll(html.take(1_000_000)).forEach { match ->
            if (base != null) return@forEach
            val tag = match.value.trimStart('<').takeWhile { it.isLetter() }.lowercase(Locale.ROOT)
            if (tag != "base") return@forEach
            val href = parseAttrs(match.value)["href"] ?: return@forEach
            base = resolveHttp(pageUrl, href)
        }
        return base ?: pageUrl
    }

    private fun parseSizes(raw: String?): Pair<Int, Int> {
        if (raw.isNullOrBlank()) return 0 to 0
        var bestW = 0
        var bestH = 0
        SIZE.findAll(raw).forEach { m ->
            val w = m.groupValues[1].toIntOrNull() ?: 0
            val h = m.groupValues[2].toIntOrNull() ?: 0
            if (w.toLong() * h > bestW.toLong() * bestH) {
                bestW = w
                bestH = h
            }
        }
        return bestW to bestH
    }

    private fun parseAttrs(tag: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        ATTR.findAll(tag).forEach { m ->
            val key = m.groupValues[1].lowercase(Locale.ROOT)
            val value = m.groupValues[2].ifEmpty { m.groupValues[3].ifEmpty { m.groupValues[4] } }
            out[key] = decodeEntities(value).trim()
        }
        return out
    }

    private fun resolveHttp(base: String, raw: String?): String? {
        val href = raw?.trim().orEmpty()
        if (href.isEmpty() || href.startsWith("data:", true) || href.startsWith("javascript:", true)) return null
        runCatching {
            val encodedBase = UrlEncoding.encodeLoose(base)
            val encodedHref = UrlEncoding.encodeLoose(href)
            val resolved = URI(encodedBase).resolve(encodedHref).toString()
            resolved.takeIf(::isHttp)
        }.getOrNull()?.let { return it }
        // 中文域名（IDN）或含中文路径的绝对地址：整体百分号编码会把 host 编坏导致 URI.host 为空，
        // 这里改走「host 用 IDN、路径用百分号编码」的兜底。
        val absolute = when {
            href.startsWith("http://", true) || href.startsWith("https://", true) -> href
            href.startsWith("//") -> {
                val scheme = runCatching { URI(base).scheme }.getOrNull() ?: "https"
                "$scheme:$href"
            }
            else -> {
                val b = runCatching { URI(base) }.getOrNull() ?: return null
                val origin = "${b.scheme}://${b.rawAuthority}"
                if (href.startsWith("/")) {
                    origin + href
                } else {
                    val dir = base.substringBefore('#').substringBefore('?').substringBeforeLast('/', "")
                    "$dir/$href"
                }
            }
        }
        return normalizeAbsolute(absolute)
    }

    /** 把 http(s) 绝对地址规范成可解析形式：host 转 ASCII（IDN），路径部分做百分号编码。 */
    private fun normalizeAbsolute(raw: String): String? {
        val schemeEnd = raw.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = raw.substring(0, schemeEnd).lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null
        val rest = raw.substring(schemeEnd + 3)
        val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
            .let { if (it < 0) rest.length else it }
        val authority = rest.substring(0, authorityEnd)
        if (authority.isBlank()) return null
        val userInfo = if (authority.contains('@')) authority.substringBeforeLast('@') + "@" else ""
        val hostPort = authority.substringAfterLast('@')
        val host = hostPort.substringBefore(':')
        val port = if (hostPort.contains(':')) ":" + hostPort.substringAfter(':') else ""
        val asciiHost = runCatching { java.net.IDN.toASCII(host) }.getOrDefault(host)
        if (asciiHost.isBlank()) return null
        val tail = UrlEncoding.encodeLoose(rest.substring(authorityEnd))
        val url = "$scheme://$userInfo$asciiHost$port$tail"
        return url.takeIf(::isHttp)
    }

    /** 部分站点只用 `favicon.svg` 而不写 type；按路径后缀判断，查询串和锚点不影响判断。 */
    private fun looksLikeSvg(href: String?): Boolean {
        val path = href.orEmpty().trim().substringBefore('#').substringBefore('?').lowercase(Locale.ROOT)
        return path.endsWith(".svg") || path.endsWith(".svgz")
    }

    private fun formatLabel(href: String?): String {
        val path = href.orEmpty().trim().substringBefore('#').substringBefore('?').lowercase(Locale.ROOT)
        return when {
            path.endsWith(".png") -> " · PNG"
            path.endsWith(".ico") -> " · ICO"
            path.endsWith(".webp") -> " · WebP"
            path.endsWith(".jpg") || path.endsWith(".jpeg") -> " · JPG"
            else -> ""
        }
    }

    private fun isHttp(url: String): Boolean {
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return false
        return runCatching { URI(url).host?.isNotBlank() == true }.getOrDefault(false)
    }

    private fun decodeEntities(value: String): String = value
        .replace("&amp;", "&", ignoreCase = true)
        .replace("&quot;", "\"", ignoreCase = true)
        .replace("&#39;", "'")
        .replace("&#x27;", "'", ignoreCase = true)
}
