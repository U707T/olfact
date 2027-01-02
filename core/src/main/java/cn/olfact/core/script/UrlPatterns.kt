package cn.olfact.core.script

/**
 * 两种 URL 匹配：
 * - `@match`  → Chrome match pattern（scheme、host、path 三段，`*` 通配）
 * - `@include/@exclude` → 通配串（`*` 匹配任意字符，含 `/`）
 *   或 Tampermonkey 风格的 `/正则/flags`（支持 i/m/s/x 标志）
 *
 * 都编译成锚定正则并按 pattern 缓存，避免每个请求重复构造。
 *
 * 安全边界：正则来自脚本元数据，可能非法、超长或存在灾难性回溯。这里限制规则长度
 * （512 字符）与待匹配 URL 长度（8192 字符），编译/匹配异常一律按「不命中」处理；
 * 不引入额外的正则超时线程（JVM 无法安全中止正在回溯的正则）。
 */
object UrlPatterns {

    /** 有界 LRU：规则数再多也不会无限增长。 */
    private val cache = object : LinkedHashMap<String, Regex?>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Regex?>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    private const val MAX_CACHE_ENTRIES = 256
    internal const val MAX_PATTERN_LENGTH = 2048
    private const val MAX_REGEX_PATTERN_LENGTH = 512
    internal const val MAX_URL_LENGTH = 8192

    /** 解析后的 `/pattern/flags` 规则；仅描述语法，是否可编译由 [buildRegex] 决定。 */
    private data class RegexRule(val pattern: String, val flags: String)

    /** 只有带 host 的网页地址才值得注入脚本（http/https；本地 file 调试也算）。 */
    fun isRunnablePage(url: String): Boolean {
        val scheme = url.substringBefore(':', "").lowercase()
        return scheme == "http" || scheme == "https" || scheme == "file"
    }

    fun isValidMatchPattern(pattern: String): Boolean =
        pattern.length <= MAX_PATTERN_LENGTH && regexFor("m:$pattern", ::buildMatchPattern) != null

    fun matchesMatchPattern(pattern: String, url: String): Boolean {
        if (url.length > MAX_URL_LENGTH || pattern.length > MAX_PATTERN_LENGTH) return false
        return safeMatch(regexFor("m:" + pattern) { buildMatchPattern(it) }, url)
    }

    fun matchesGlob(pattern: String, url: String): Boolean {
        if (url.length > MAX_URL_LENGTH || pattern.length > MAX_PATTERN_LENGTH) return false
        val rule = parseRegexRule(pattern)
        val regex = if (rule != null) {
            regexFor("r:" + rule.pattern + "/" + rule.flags) { buildRegex(rule) }
        } else {
            // 不是合法 `/pattern/flags`（例如以 `/` 开头的路径通配 `/foo/bar`）时仍按通配串处理。
            regexFor("g:" + pattern) { buildGlob(it) }
        }
        return safeMatch(regex, url)
    }

    /**
     * 给 JS 运行时 frame 守卫生成器用：编译单条 `@match` 规则。
     *
     * 复用 [matchesMatchPattern] 同一套长度上限、缓存与 [buildMatchPattern]，非法/超长返回
     * null（调用方按「不命中」处理），保证守卫与 [UserScript.matches] 看到的是同一份正则。
     */
    internal fun matchPatternRegex(pattern: String): Regex? {
        if (pattern.length > MAX_PATTERN_LENGTH) return null
        return regexFor("m:" + pattern) { buildMatchPattern(it) }
    }

    /**
     * 给 JS 运行时 frame 守卫生成器用：编译单条 `@include/@exclude` 规则。
     *
     * 复用 [matchesGlob] 的同一套分派：`/pattern/flags` 走 [buildRegex]，其余走 [buildGlob]；
     * 非法/超长返回 null（调用方按「不命中」处理）。
     */
    internal fun globRegex(pattern: String): Regex? {
        if (pattern.length > MAX_PATTERN_LENGTH) return null
        val rule = parseRegexRule(pattern)
        return if (rule != null) {
            regexFor("r:" + rule.pattern + "/" + rule.flags) { buildRegex(rule) }
        } else {
            regexFor("g:" + pattern) { buildGlob(it) }
        }
    }

    /** 解析 `/pattern/flags`；非正则语法、空模式、超长或未知 flag 返回 null。 */
    private fun parseRegexRule(pattern: String): RegexRule? {
        val p = pattern.trim()
        if (p.length < 2 || p[0] != '/') return null
        val lastSlash = p.lastIndexOf('/')
        if (lastSlash <= 0) return null
        val body = p.substring(1, lastSlash)
        val flags = p.substring(lastSlash + 1)
        // 结尾不是合法 flag 的（如以 `/` 开头的路径通配 `/foo/bar`）交给通配匹配。
        if (flags.length > 6 || flags.any { it !in "imsxugydv" }) return null
        if (body.isEmpty() || body.length > MAX_REGEX_PATTERN_LENGTH) return null
        return RegexRule(body, flags)
    }

    /**
     * 给解析器用：规则采用 `/pattern/flags` 语法但无法使用时返回错误说明；
     * 合法正则或普通通配串返回 null。解析器据此给出警告并让该条规则不命中。
     */
    internal fun regexSyntaxError(pattern: String): String? {
        val p = pattern.trim()
        if (p.length < 2 || p[0] != '/') return null
        val lastSlash = p.lastIndexOf('/')
        if (lastSlash <= 0) return null
        val trailing = p.substring(lastSlash + 1)
        // 只对「看起来就是正则」的写法报错：空 flag 或全由 flag 字母组成。
        if (trailing.isNotEmpty() && trailing.any { it !in "imsxugydv" }) return null
        val rule = parseRegexRule(p) ?: return "正则语法、标志或长度不受支持"
        return runCatching { buildRegex(rule) }
            .exceptionOrNull()
            ?.let { it.message ?: it.javaClass.simpleName }
    }

    private fun buildRegex(rule: RegexRule): Regex? {
        val options = HashSet<RegexOption>()
        for (flag in rule.flags) {
            when (flag) {
                'i' -> options.add(RegexOption.IGNORE_CASE)
                'm' -> options.add(RegexOption.MULTILINE)
                's' -> options.add(RegexOption.DOT_MATCHES_ALL)
                'x' -> options.add(RegexOption.COMMENTS)
                // JS 的状态性/Unicode 标志在 Java 正则里没有一一对应；u 默认按 Unicode 处理，忽略。
                'u', 'g', 'y', 'd', 'v' -> Unit
                else -> return null
            }
        }
        return Regex(rule.pattern, options)
    }

    private fun safeMatch(regex: Regex?, url: String): Boolean {
        if (regex == null) return false
        return runCatching { regex.containsMatchIn(url) }.getOrDefault(false)
    }

    @Synchronized
    private fun regexFor(key: String, builder: (String) -> Regex?): Regex? {
        if (cache.containsKey(key)) return cache[key]
        val body = key.substring(2)
        val regex = runCatching { builder(body) }.getOrNull()
        cache[key] = regex
        return regex
    }

    /** Chrome match pattern；返回 null 表示 pattern 非法（该条规则忽略）。 */
    private fun buildMatchPattern(pattern: String): Regex? {
        val p = pattern.trim()
        if (p.isEmpty()) return null
        if (p == "<all_urls>") return Regex("^(?:https?|file|ftp|wss?)://.*$", RegexOption.IGNORE_CASE)

        val schemeEnd = p.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = p.substring(0, schemeEnd)
        val rest = p.substring(schemeEnd + 3)
        val slash = rest.indexOf('/')
        val hostPart = if (slash < 0) rest else rest.substring(0, slash)
        val pathPart = if (slash < 0) "/" else rest.substring(slash)
        if (hostPart.isEmpty()) return null
        if (!pathPart.startsWith("/")) return null

        val sb = StringBuilder("^")
        sb.append(if (scheme == "*") "(?:https?|wss?)" else escapeLiteral(scheme))
        sb.append("://")
        when {
            hostPart == "*" -> sb.append("[^/?#]+")
            hostPart.startsWith("*.") -> {
                sb.append("(?:[^./?#]+\\.)*")
                sb.append(escapeLiteral(hostPart.substring(2)))
            }
            hostPart.startsWith(".") -> {
                sb.append("(?:[^./?#]+\\.)*")
                sb.append(escapeLiteral(hostPart.substring(1)))
            }
            else -> sb.append(escapeLiteral(hostPart))
        }
        sb.append("(?::\\d+)?")
        sb.append(globToRegexBody(pathPart))
        sb.append("$")
        return Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }

    private fun buildGlob(pattern: String): Regex? {
        val p = pattern.trim()
        if (p.isEmpty()) return null
        val sb = StringBuilder("^")
        if (p.startsWith("*://")) {
            sb.append("(?:https?|wss?)://")
            sb.append(globToRegexBody(p.substring(4)))
        } else if (p.startsWith("//")) {
            sb.append("(?:https?|wss?):")
            sb.append(globToRegexBody(p))
        } else {
            sb.append(globToRegexBody(p))
        }
        sb.append("$")
        return Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }

    /** `*` → `.*`，`?` → `.`，其它字符转义。 */
    private fun globToRegexBody(pattern: String): String {
        val sb = StringBuilder(pattern.length * 2)
        for (c in pattern) {
            when (c) {
                '*' -> sb.append(".*")
                '?' -> sb.append('.')
                else -> appendEscaped(sb, c)
            }
        }
        return sb.toString()
    }

    private fun escapeLiteral(text: String): String {
        val sb = StringBuilder(text.length * 2)
        for (c in text) appendEscaped(sb, c)
        return sb.toString()
    }

    private fun appendEscaped(sb: StringBuilder, c: Char) {
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '_' || c == '~') {
            sb.append(c)
            return
        }
        when (c) {
            '\\', '.', '+', '(', ')', '[', ']', '{', '}', '^', '$', '|', '?', '*', '/' -> sb.append('\\').append(c)
            else -> sb.append(c)
        }
    }
}
