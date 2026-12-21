package cn.olfact.core.home

import java.net.URI
import java.util.Locale

/** 从网页地址提取出的一个图标候选。 */
data class HomeShortcutIconCandidate(
    val url: String,
    val title: String
)

/**
 * 从网页 HTML 中提取 `<link rel="icon">` / apple-touch-icon / shortcut icon 候选，并补一个
 * 同源 `/favicon.ico` 兜底。只做纯文本解析，网络读取由 app 层负责，便于 JVM 单测。
 *
 * SVG（包括 mask-icon 与 favicon.svg）会被跳过：快捷方式图标由 Android BitmapFactory 预览，
 * 不能解码 SVG；把不可用的候选摆出来会让用户选了之后只看到默认地球。常见站点同时声明了
 * PNG/ICO 版本，跳过 SVG 后这些版本自然排在前面。
 *
 * 安全约束：只接受解析后仍为 http(s) 的绝对地址；data:、javascript:、blob: 等一律丢弃。
 */
object HomeShortcutIconExtractor {
    private val TAG = Regex("""<(?:link|meta)\b[^>]*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val ATTR = Regex("""([A-Za-z_:][\w:.-]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))""")
    private val FALLBACK_LIMIT = 12

    /** 返回顺序即优先级。同一 URL 只保留第一次（优先级最高）的候选。 */
    fun extract(html: String?, pageUrl: String): List<HomeShortcutIconCandidate> {
        val base = pageUrl.trim()
        if (!isHttp(base)) return emptyList()
        val found = LinkedHashMap<String, Pair<Int, HomeShortcutIconCandidate>>()
        var hasIconLink = false

        fun add(href: String?, title: String, priority: Int): Boolean {
            val url = resolveHttp(base, href) ?: return false
            val old = found[url]
            if (old == null || priority < old.first) {
                found[url] = priority to HomeShortcutIconCandidate(url, title)
            }
            return true
        }

        if (!html.isNullOrBlank()) {
            TAG.findAll(html.take(1_000_000)).forEach { match ->
                val attrs = parseAttrs(match.value)
                val tag = match.value.trimStart('<').takeWhile { it.isLetter() }.lowercase(Locale.ROOT)
                if (tag == "link") {
                    val rel = attrs["rel"].orEmpty().lowercase(Locale.ROOT)
                    val tokens = rel.split(Regex("\\s+")).filter { it.isNotEmpty() }
                    val iconRel = tokens.any {
                        it == "icon" || it == "apple-touch-icon" || it == "apple-touch-icon-precomposed"
                    }
                    if (!iconRel) return@forEach
                    val href = attrs["href"]
                    val type = attrs["type"].orEmpty().lowercase(Locale.ROOT)
                    if (type.contains("svg") || looksLikeSvg(href)) return@forEach
                    val sizes = attrs["sizes"]?.takeIf { it.isNotBlank() && !it.equals("any", true) }
                    val title = when {
                        rel.contains("apple-touch-icon") -> "Apple 图标" + sizes?.let { " · $it" }.orEmpty()
                        else -> "站点图标" + formatLabel(href) + sizes?.let { " · $it" }.orEmpty()
                    }
                    val priority = when {
                        rel.contains("apple-touch-icon") -> 0
                        else -> 1
                    }
                    if (add(href, title, priority)) hasIconLink = true
                } else {
                    val key = attrs["property"]?.lowercase(Locale.ROOT) ?: attrs["name"]?.lowercase(Locale.ROOT).orEmpty()
                    when (key) {
                        "og:logo" -> add(attrs["content"], "站点 Logo（og:logo）", 3)
                        "og:image", "twitter:image" -> if (!hasIconLink) {
                            add(attrs["content"], "社交预览图（页面声明）", 5)
                        }
                    }
                }
            }
        }

        // 即使页面没有显式声明，也给一个站内常用路径；失败时由图片加载器降级为默认地球图标。
        runCatching { URI(base).resolve("/favicon.ico").toString() }.getOrNull()?.let { fallback ->
            if (isHttp(fallback)) add(fallback, "默认 favicon.ico", 9)
        }

        return found.values.sortedBy { it.first }.map { it.second }.take(FALLBACK_LIMIT)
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
        return runCatching {
            val resolved = URI(base.replace(" ", "%20")).resolve(href.replace(" ", "%20")).toString()
            resolved.takeIf(::isHttp)
        }.getOrNull()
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
