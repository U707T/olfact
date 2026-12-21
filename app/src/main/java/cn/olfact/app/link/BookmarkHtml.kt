package cn.olfact.app.link

import java.util.Locale

/**
 * Netscape 书签 HTML 解析（Chrome / Edge / Firefox / 原版「导出书签」）。
 *
 * 抽成纯 Kotlin 对象的原因：导入解析是**没有 UI 可观测**的一段逻辑，出错只能靠用户反馈
 * （例如 Firefox 无引号 HREF 被整份判成「格式有误」）。这里不依赖 Android / JSON，
 * 可以直接进 `app/tools/test-ui-pure.ps1` 的离线用例。
 *
 * 支持：
 * - `<DT><H3>文件夹</H3><DL>` 维护层级栈（`<DT>` 与标签之间允许空白）；
 * - `<DT><A HREF="…">标题</A>`，HREF 支持双引号、单引号与无引号；
 * - `&amp;` / `&#...;` / `&#x...;` 实体反转义（只拆一次，重复转义的内容不会被解两遍）；
 * - 没有 H3 包裹的条目落到「默认」。
 */
object BookmarkHtml {

    data class Entry(val title: String, val url: String, val folder: String)

    /** 解析上限：浏览器导出的书签 HTML 通常只有几十 KB，这里防止恶意/误选文件撑爆内存。 */
    const val DEFAULT_LIMIT = 5_000

    private val TOKEN = Regex(
        "(?is)<DT[^>]*>\\s*<H3[^>]*>(.*?)</H3>" +
            "|<DT[^>]*>\\s*<A[^>]*?HREF\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))[^>]*>(.*?)</A>" +
            "|</DL\\s*>|<DL[^>]*>"
    )

    private val TAG = Regex("(?is)<[^>]+>")

    private val ENTITY = Regex("&(#(?:[xX][0-9a-fA-F]+|[0-9]+)|[a-zA-Z][a-zA-Z0-9]*);")

    fun parse(html: String, limit: Int = DEFAULT_LIMIT): List<Entry> {
        if (html.isBlank() || limit <= 0) return emptyList()
        val result = ArrayList<Entry>()
        val stack = ArrayList<String>()
        var pendingFolder: String? = null
        for (match in TOKEN.findAll(html)) {
            if (result.size >= limit) break
            val value = match.value
            when {
                value.startsWith("<DT", true) && match.groupValues[1].isNotEmpty() -> {
                    pendingFolder = cleanText(match.groupValues[1])
                }

                value.startsWith("<DT", true) -> {
                    val rawUrl = match.groupValues[2]
                        .ifEmpty { match.groupValues[3] }
                        .ifEmpty { match.groupValues[4] }
                    val url = decodeEntities(rawUrl).trim()
                    if (url.isNotBlank()) {
                        val folder = if (stack.isEmpty()) "默认" else stack.joinToString("/")
                        result.add(
                            Entry(
                                title = cleanText(match.groupValues[5]).ifBlank { url },
                                url = url,
                                folder = folder
                            )
                        )
                    }
                }

                value.startsWith("</DL", true) -> {
                    if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
                }

                else -> {
                    val name = pendingFolder
                    if (!name.isNullOrBlank()) stack.add(name)
                    pendingFolder = null
                }
            }
        }
        return result
    }

    /** 去标签 + 反转义 + 去首尾空白。 */
    fun cleanText(raw: String): String = decodeEntities(TAG.replace(raw, "")).trim()

    /** HREF 与文本都只反转义一次；重复转义过的内容不会被解码两遍。 */
    fun decodeEntities(raw: String): String = ENTITY.replace(raw) { match ->
        val body = match.groupValues[1]
        val decoded = when {
            body.startsWith("#x", ignoreCase = true) ->
                body.substring(2).toIntOrNull(16)?.let(::codePointToString)
            body.startsWith("#") ->
                body.substring(1).toIntOrNull()?.let(::codePointToString)
            else -> when (body.lowercase(Locale.ROOT)) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                "nbsp" -> " "
                else -> null
            }
        }
        decoded ?: match.value
    }

    private fun codePointToString(codePoint: Int): String? =
        if (codePoint in 0..0x10FFFF && codePoint !in 0xD800..0xDFFF) {
            String(Character.toChars(codePoint))
        } else {
            null
        }
}
