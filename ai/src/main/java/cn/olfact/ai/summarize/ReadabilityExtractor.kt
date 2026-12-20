package cn.olfact.ai.summarize

data class Article(
    val title: String,
    val text: String,
    val siteName: String? = null,
    val url: String? = null,
    val charCount: Int = text.length,
    val paragraphCount: Int = 0,
)

/**
 * 轻量 Readability：不引 jsoup，用正则做"去噪 + 段落打分"。
 * 目标不是 100% 准确，而是把正文捞出来喂给模型；抽不到就退回全文。
 */
object ReadabilityExtractor {

    private val scriptRegex = Regex("""<script\b[^>]*>.*?</script>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val styleRegex = Regex("""<style\b[^>]*>.*?</style>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val noisyBlocks = Regex(
        """<(nav|header|footer|aside|form|noscript|template|svg|iframe|canvas)\b[^>]*>.*?</\1>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val commentRegex = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)
    private val titleTagRegex = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val h1Regex = Regex("""<h1[^>]*>(.*?)</h1>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val ogTitleRegex = Regex("""<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    private val ogSiteRegex = Regex("""<meta[^>]+property=["']og:site_name["'][^>]+content=["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    private val paragraphRegex = Regex("""<p\b[^>]*>(.*?)</p>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val articleRegex = Regex("""<article\b[^>]*>(.*?)</article>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    /**
     * Video.js 会把播放器控件（含无障碍提示和弹窗文案）塞进页面 DOM；本页甚至落在
     * `<p class="videoP">` 里成为超长「段落」，挤占摘要正文。这些是界面文本，不是文章。
     */
    private val playerNoiseRegex = Regex(
        """(?i)\b(?:video-js|vjs-[a-z0-9-]+|Video Player is loading|Beginning of dialog window|End of dialog window|This is a modal window)\b"""
    )
    private val tagRegex = Regex("""<[^>]+>""")
    private val whitespaceRegex = Regex("""[ \t\u00A0]+""")
    private val blankLinesRegex = Regex("""\n{3,}""")

    fun extract(html: String, url: String? = null): Article {
        val cleaned = html
            .replace(commentRegex, " ")
            .replace(scriptRegex, " ")
            .replace(styleRegex, " ")
            .replace(noisyBlocks, " ")

        val title = firstNonBlank(
            ogTitleRegex.find(html)?.groupValues?.getOrNull(1),
            titleTagRegex.find(html)?.groupValues?.getOrNull(1),
            h1Regex.find(cleaned)?.groupValues?.getOrNull(1),
        ).orEmpty().let(::plainText).trim()

        val siteName = ogSiteRegex.find(html)?.groupValues?.getOrNull(1)?.let(::plainText)?.trim()

        val candidates = buildList {
            paragraphRegex.findAll(cleaned).forEach { match ->
                if (!playerNoiseRegex.containsMatchIn(match.value)) add(plainText(match.groupValues[1]))
            }
            if (size < MIN_PARAGRAPHS) {
                articleRegex.findAll(cleaned).forEach { match ->
                    match.groupValues[1].split("\n").forEach { add(plainText(it)) }
                }
            }
        }.map { it.trim() }
            // 中文短讯、图集/视频导语常每段只有 4–19 个字（新京报这页正文是 5–11 字）。
            // 门槛 20 会把整篇正文滤掉、只剩报料邮箱或播放器控件；只丢弃 1–3 字的按钮/杂项。
            .filter { it.length >= MIN_PARAGRAPH_CHARS }
            .distinct()

        val selected = if (candidates.isNotEmpty()) assemble(candidates) else bounded(plainText(cleaned))

        return Article(
            title = title.ifBlank { url?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "网页" },
            text = selected.trim(),
            siteName = siteName,
            url = url,
            charCount = selected.length,
            paragraphCount = candidates.size,
        )
    }

    /** 按长度 + 标点密度打分，取到字符预算为止。 */
    private fun assemble(paragraphs: List<String>): String {
        val scored = paragraphs.indices.sortedByDescending { index ->
            val text = paragraphs[index]
            text.length + punctuationCount(text) * 12
        }
        val selected = ArrayList<Int>()
        var remaining = MAX_CHARS
        for (index in scored) {
            val length = paragraphs[index].length + if (selected.isEmpty()) 0 else 2
            if (length > remaining) continue
            remaining -= length
            selected += index
        }
        return if (selected.isEmpty()) bounded(paragraphs.first())
        else selected.sorted().joinToString("\n\n") { paragraphs[it] }
    }

    private fun bounded(text: String): String {
        if (text.length <= MAX_CHARS) return text
        val end = if (text[MAX_CHARS].isLowSurrogate()) MAX_CHARS - 1 else MAX_CHARS
        return text.substring(0, end)
    }

    private fun punctuationCount(text: String): Int =
        text.count { it == '，' || it == '。' || it == ',' || it == '.' || it == '！' || it == '?' }

    fun plainText(html: String): String = decodeEntities(html.replace(tagRegex, " "))
        .replace(whitespaceRegex, " ")
        .replace("\r", "")
        .replace(blankLinesRegex, "\n\n")
        .trim()

    fun decodeEntities(input: String): String {
        if (!input.contains('&')) return input
        var text = input
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace("&hellip;", "…")
        text = NUMERIC_ENTITY.replace(text) { match ->
            val code = match.groupValues[1].toIntOrNull() ?: return@replace match.value
            runCatching { String(Character.toChars(code)) }.getOrDefault(match.value)
        }
        return text
    }

    private fun firstNonBlank(vararg candidates: String?): String? =
        candidates.firstOrNull { !it.isNullOrBlank() }

    private val NUMERIC_ENTITY = Regex("""&#(\d+);""")

    private const val MIN_PARAGRAPHS = 2
    private const val MIN_PARAGRAPH_CHARS = 4
    private const val MAX_CHARS = 48_000
}
