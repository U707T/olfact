package cn.olfact.core.script

import java.util.Locale

/**
 * `@require` / `@resource` 的解析与 URL 规整规则。
 *
 * 故意只接受 http(s)：WebView 里的 file/data/blob 依赖既无法用 OkHttp 下载，
 * 也不该由脚本元数据把页面引向本地文件。相对地址按 Tampermonkey 语义不支持
 * （需要脚本安装来源做基准，而备份恢复后来源可能已经丢了），直接跳过并记一条警告。
 */
object ScriptDependencyRules {

    /** 单个脚本最多拉多少个依赖：防止一个脚本把首次启动的网络队列塞满。 */
    const val MAX_DEPENDENCIES = 32

    /** 依赖 URL 的长度上限；超长的多半是被拼接坏的地址。 */
    private const val MAX_URL_LENGTH = 2048

    data class ParsedResource(val name: String, val url: String)

    /** 规整 `@require` / `@resource` 的 URL；不受支持的返回 null。 */
    fun normalizeUrl(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text.length > MAX_URL_LENGTH) return null
        if (text.any { it.isWhitespace() }) return null
        val lower = text.lowercase(Locale.US)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        // 至少要有 host：`https://` 这种残片会让 OkHttp 抛异常。
        val host = text.substringAfter("://", "").substringBefore('/').substringBefore('?').substringBefore('#')
        if (host.isEmpty() || host == ".") return null
        return text
    }

    /**
     * 解析一行 `@resource`：
     * - `@resource name https://.../a.png`（Tampermonkey 标准写法）
     * - `@resource https://.../a.png`（简写，name 取 URL 文件名）
     */
    fun parseResource(raw: String?): ParsedResource? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        val space = text.indexOfFirst { it.isWhitespace() }
        val first = if (space < 0) text else text.substring(0, space)
        val rest = if (space < 0) "" else text.substring(space + 1).trim()
        val firstIsUrl = normalizeUrl(first) != null
        return if (firstIsUrl || rest.isEmpty()) {
            val url = normalizeUrl(first) ?: return null
            ParsedResource(nameFor(url), url)
        } else {
            val url = normalizeUrl(rest) ?: return null
            val name = sanitizeResourceName(first)
            if (name.isEmpty()) ParsedResource(nameFor(url), url) else ParsedResource(name, url)
        }
    }

    /** `@resource` 没写名字时的默认名：URL 最后一段去掉 query 与扩展名。 */
    fun nameFor(url: String): String {
        val path = url.substringBefore('#').substringBefore('?')
        val last = path.trimEnd('/').substringAfterLast('/')
        val name = last.substringBeforeLast('.')
        return sanitizeResourceName(name).ifEmpty { "resource" }
    }

    private fun sanitizeResourceName(raw: String): String {
        val cleaned = raw.trim().filterNot { it.isWhitespace() || it == '/' || it == '\\' || it < ' ' }
        return if (cleaned.length > 64) cleaned.take(64) else cleaned
    }
}
