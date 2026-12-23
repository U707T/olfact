package cn.olfact.core.adblock

import cn.olfact.core.b4.B4Log

/**
 * 规则表解析器：一份文本 → 网络规则 + 元素隐藏规则。
 *
 * 设计取舍：
 * - 不认识/不支持的选项一律**丢弃整条规则**。宁可少拦，不能误杀（误杀会直接表现为网页白屏）。
 * - scriptlet（`##+js(...)`）、过程化过滤器（`:has-text()`）、样式注入（`#$#`）全部丢弃：
 *   它们需要页面侧运行时，TECH-PLAN §1.2 已明确不实现规则引擎。
 */
object FilterListParser {

    /**
     * Kotlin 降级引擎的默认规则上限（AdBlockConfig / EngineFactory / parse / parseFair 共用）。
     *
     * 30,000 的依据：EasyList China 实测约 17.2k 条（11,093 网络 + 6,123 元素），
     * 加两条内置节选约 17.3k；旧上限 20,000 只要用户再启用 AdGuard 中文过滤器就会截断。
     * 30,000 留出约 1.7 倍余量，且 Kotlin 引擎是倒排桶 + 域名后缀表，3 万条建索引/查询仍可接受。
     */
    const val DEFAULT_RULE_LIMIT = 30_000

    private const val MAX_PATTERN_LENGTH = 1024
    private const val MAX_SELECTOR_LENGTH = 512
    private const val MAX_DOMAIN_PART_LENGTH = 512

    /** 只看前若干行即可判断格式，避免对 8MB 订阅做全量扫描。 */
    private const val MAX_SNIFF_LINES = 2048

    private val HOSTS_FILE = Regex("^(?:0\\.0\\.0\\.0|127\\.0\\.0\\.1|::1)\\s+(\\S+)\\s*$")
    private val UNSUPPORTED_PSEUDO = listOf(        ":has-text(", ":contains(", ":xpath(", ":style(", ":remove(", ":matches-",
        ":upward(", ":watch-attr(", ":min-text-length(", ":others(", ":if(", ":if-not(",
        ":nth-ancestor(", ":shadow(", ":remove-attr(", ":remove-class("
    )
    private val COSMETIC_MARKERS = listOf("#@?#", "#@\$#", "#@#", "#?#", "#\$#", "##")

    data class Result(
        val networkRules: List<NetworkRule>,
        val cosmeticRules: List<CosmeticRule>,
        val totalLines: Int,
        val skipped: Int,
        val skippedSamples: List<String>,
        /** 本次解析归属的订阅 id（合并解析时为 `combined(...)` / `fair(...)`）。 */
        val sourceId: String = "",
        /** 解析是否因为 [limit] 上限提前停止：界面要能提示"规则被截断"，不能只写日志。 */
        val limitHit: Boolean = false,
        /** 被上限截断、规则没有完整加载的订阅 id。 */
        val truncatedSources: List<String> = emptyList()
    ) {
        val ruleCount: Int get() = networkRules.size + cosmeticRules.size

        companion object {
            val EMPTY = Result(emptyList(), emptyList(), 0, 0, emptyList())
        }
    }

    /** 一份订阅的规则文本。[id] 用于截断归因（设置页按订阅标"未完整加载"）。 */
    data class Source(val id: String, val text: CharSequence)

    fun parse(text: CharSequence, sourceId: String, limit: Int = DEFAULT_RULE_LIMIT): Result {
        val network = ArrayList<NetworkRule>(1024)
        val cosmetic = ArrayList<CosmeticRule>(256)
        val badFilterKeys = HashSet<String>()
        val seen = HashSet<String>(2048)
        var totalLines = 0
        var skipped = 0
        var limitHit = false
        val samples = ArrayList<String>(8)

        fun skip(line: String) {
            skipped++
            if (samples.size < 8) samples.add(line.take(120))
        }

        for (rawLine in text.lineSequence()) {
            totalLines++
            if (network.size + cosmetic.size >= limit) {
                // 记下"被上限截断"这件事：调用方（AdBlockManager/设置页）要能提示，
                // 否则用户只看到"当前上限条数"，不知道靠后的订阅整份没生效。
                limitHit = true
                skipped++
                continue
            }
            var line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("!") || line.startsWith("[") || line.startsWith("//")) continue
            if (line.startsWith("#") && COSMETIC_MARKERS.none { line.contains(it) }) continue

            // hosts 文件写法 → `||domain^`
            HOSTS_FILE.matchEntire(line)?.let { m ->
                val host = m.groupValues[1].lowercase()
                if (host.isNotEmpty() && !host.contains('/')) {
                    val rule = buildNetwork("||$host^", sourceId, false, "||$host^") ?: run {
                        skip(line); return@let
                    }
                    if (seen.add(rule.raw)) network.add(rule) else skipped++
                }
                return@let
            }
            if (HOSTS_FILE.matches(line)) continue

            val marker = COSMETIC_MARKERS.firstOrNull { line.contains(it) }
            if (marker != null && !line.startsWith("@@")) {
                val rule = parseCosmetic(line, marker, sourceId)
                if (rule == null) skip(line) else if (seen.add(rule.raw)) cosmetic.add(rule) else skipped++
                continue
            }
            // 首字符白名单：ABP 特殊前缀（@@、|、/）与 * 通配之外，以 -、_、.、~ 开头的
            // 合法路径型规则（如 `-ad.png`）也是网络规则，旧实现会把它们整条跳过。
            if (line.startsWith("@@") || line.startsWith("|") || line.startsWith("/") || line[0].isLetterOrDigit() ||
                line[0] == '*' || line[0] == '-' || line[0] == '_' || line[0] == '.' || line[0] == '~'
            ) {
                val rule = parseNetwork(line, sourceId)
                if (rule == null) {
                    skip(line)
                    continue
                }
                if (rule.raw.contains("\$badfilter")) {
                    badFilterKeys.add(rule.canonicalKey())
                    continue
                }
                if (seen.add(rule.raw)) network.add(rule) else skipped++
                continue
            }
            skip(line)
        }

        val filtered = if (badFilterKeys.isEmpty()) network else network.filterNot { it.canonicalKey() in badFilterKeys }
        if (skipped > 0) {
            B4Log.d("FilterList", "$sourceId: ${totalLines} 行，规则 ${filtered.size}+${cosmetic.size}，跳过 $skipped")
        }
        if (limitHit) {
            B4Log.w("FilterList", "$sourceId: 规则数达到上限 $limit，后续规则被截断")
        }
        return Result(
            filtered,
            cosmetic,
            totalLines,
            skipped,
            samples,
            sourceId = sourceId,
            limitHit = limitHit,
            truncatedSources = if (limitHit) listOf(sourceId) else emptyList()
        )
    }

    /**
     * 多订阅公平分配上限。
     *
     * 旧实现把所有订阅拼成一份文本再按顺序解析：谁在前谁通吃，靠后的订阅整份为 0。
     * 这里先按「上限 / 订阅数」给每份配额，再把小清单吃剩的名额补给被截断的清单（第二轮），
     * 保证每份启用的清单都有代表规则；被截断的订阅 id 通过 [Result.truncatedSources] 暴露给界面。
     */
    fun parseFair(sources: List<Source>, limit: Int = DEFAULT_RULE_LIMIT): Result {
        val usable = sources.filter { it.text.isNotBlank() }
        if (usable.isEmpty()) return Result.EMPTY
        val quota = (limit / usable.size).coerceAtLeast(1)
        var parts = usable.map { it to parse(it.text, it.id, quota) }
        val used = parts.sumOf { it.second.ruleCount }
        val squeezed = parts.filter { it.second.limitHit }
        if (used < limit && squeezed.isNotEmpty()) {
            // 小清单（内置规则少）用不完自己的配额：把剩余名额均分给被截断的清单，
            // 让总量尽量接近上限，而不是白白留空。
            val extra = (limit - used) / squeezed.size
            if (extra > 0) {
                val squeezedIds = squeezed.mapTo(HashSet()) { it.first.id }
                parts = parts.map { (source, result) ->
                    if (source.id in squeezedIds) source to parse(source.text, source.id, quota + extra) else source to result
                }
            }
        }

        val network = ArrayList<NetworkRule>(minOf(limit, parts.sumOf { it.second.networkRules.size }))
        val cosmetic = ArrayList<CosmeticRule>(256)
        val seen = HashSet<String>(4096)
        val samples = ArrayList<String>(8)
        val truncated = LinkedHashSet<String>()
        var totalLines = 0
        var skipped = 0
        for ((source, result) in parts) {
            totalLines += result.totalLines
            skipped += result.skipped
            if (result.limitHit) truncated.add(source.id)
            result.skippedSamples.forEach { if (samples.size < 8) samples.add(it) }
            // 先网络规则再元素隐藏规则：和单份解析的产出顺序保持一致的语义。
            for (rule in result.networkRules) {
                if (network.size + cosmetic.size >= limit) {
                    truncated.add(source.id)
                    skipped++
                    continue
                }
                if (seen.add(rule.raw)) network.add(rule) else skipped++
            }
            for (rule in result.cosmeticRules) {
                if (network.size + cosmetic.size >= limit) {
                    truncated.add(source.id)
                    skipped++
                    continue
                }
                if (seen.add(rule.raw)) cosmetic.add(rule) else skipped++
            }
        }
        return Result(
            network,
            cosmetic,
            totalLines,
            skipped,
            samples,
            sourceId = "fair(${usable.size})",
            limitHit = truncated.isNotEmpty(),
            truncatedSources = truncated.toList()
        )
    }

    /**
     * 订阅内容"像不像规则文件"的轻量判定，口径与解析器一致。
     *
     * 审计 🟡-7：旧校验只认 `!` / `##` / `||`，把只有 `0.0.0.0 domain` 行与 `#` 注释的
     * hosts 清单判成"不像规则文件"，导致这类订阅每次更新都失败——但 [parse] 本来就支持
     * hosts 写法。这里补上 hosts 行和 `#` 注释（HTML 页面已由调用方先行拒绝）。
     */
    fun looksLikeRuleFile(text: CharSequence): Boolean {
        if (text.isBlank()) return false
        var scanned = 0
        for (rawLine in text.lineSequence()) {
            if (++scanned > MAX_SNIFF_LINES) break
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("!") || line.startsWith("[")) return true
            if (line.contains("||") || line.contains("##")) return true
            // hosts 清单：0.0.0.0 / 127.0.0.1 / ::1 + 域名
            if (HOSTS_FILE.matches(line)) return true
            // hosts 常见注释；ABP 也用 # 作注释。
            if (line.startsWith("#")) return true
        }
        return false
    }

    // ---------------------------------------------------------------- network

    private fun parseNetwork(line: String, sourceId: String): NetworkRule? {
        if (line.length > MAX_PATTERN_LENGTH) return null
        val isException = line.startsWith("@@")
        val body = if (isException) line.substring(2) else line
        if (body.isEmpty()) return null

        val (main, optionsRaw) = splitOptions(body)
        if (main.isEmpty()) return null
        val opts = parseOptions(optionsRaw ?: "") ?: return null
        return buildNetwork(main, sourceId, isException, line, opts)
    }

    private fun buildNetwork(pattern: String, sourceId: String, isException: Boolean, raw: String, opts: Opts? = null): NetworkRule? {
        val o = opts ?: Opts()
        if (pattern.length > MAX_PATTERN_LENGTH) return null
        val regex = try {
            if (pattern.length > 2 && pattern.startsWith("/") && pattern.endsWith("/")) {
                PatternCompiler.compileRawRegex(pattern.substring(1, pattern.length - 1), o.matchCase)
            } else {
                PatternCompiler.compile(pattern, o.matchCase)
            }
        } catch (t: Throwable) {
            return null
        }
        return NetworkRule(
            raw = raw,
            pattern = pattern,
            isException = isException,
            regex = regex,
            types = o.types,
            typesExcluded = o.typesExcluded,
            thirdParty = o.thirdParty,
            domainsInclude = o.domainsInclude,
            domainsExcluded = o.domainsExcluded,
            important = o.important,
            matchCase = o.matchCase,
            sourceId = sourceId,
            bucketToken = UrlTools.bucketTokenOf(pattern)
        )
    }

    private fun splitOptions(body: String): Pair<String, String?> {
        val idx = body.lastIndexOf('$')
        if (idx <= 0) return body to null
        val tail = body.substring(idx + 1)
        if (tail.isEmpty() || tail.contains('/') || tail.contains(' ')) return body to null
        return body.substring(0, idx) to tail
    }

    private class Opts {
        val types = HashSet<ResourceType>(4)
        val typesExcluded = HashSet<ResourceType>(4)
        val domainsInclude = ArrayList<String>(2)
        val domainsExcluded = ArrayList<String>(2)
        var thirdParty: Boolean? = null
        var important = false
        var matchCase = false
    }

    /** 返回 null 表示「有无法识别的选项」→ 整条规则丢弃。 */
    private fun parseOptions(raw: String): Opts? {
        val o = Opts()
        if (raw.isEmpty()) return o
        for (tokenRaw in raw.split(',')) {
            val token = tokenRaw.trim()
            if (token.isEmpty()) continue
            when {
                token == "third-party" || token == "3p" -> o.thirdParty = true
                token == "~third-party" || token == "~3p" -> o.thirdParty = false
                token == "important" -> o.important = true
                token == "match-case" -> o.matchCase = true
                token == "badfilter" -> Unit
                token == "all" -> o.types.addAll(ResourceType.entries)
                token.startsWith("domain=") -> {
                    if (!parseDomains(token.substringAfter("domain="), o)) return null
                }
                token.startsWith("~") -> {
                    val name = token.substring(1)
                    val type = ResourceType.fromOption(name) ?: return null
                    o.typesExcluded.add(type)
                }
                else -> {
                    val type = ResourceType.fromOption(token) ?: return null
                    o.types.add(type)
                }
            }
        }
        return o
    }

    private fun parseDomains(value: String, o: Opts): Boolean {
        if (value.length > MAX_DOMAIN_PART_LENGTH) return false
        for (dRaw in value.split('|')) {
            val d = dRaw.trim().lowercase()
            if (d.isEmpty()) continue
            if (!isValidDomain(d.removePrefix("~"))) return false
            if (d.startsWith("~")) o.domainsExcluded.add(d.substring(1)) else o.domainsInclude.add(d)
        }
        return true
    }

    private fun isValidDomain(d: String): Boolean {
        if (d.isEmpty() || d.length > 255) return false
        var labels = 0
        for (part in d.split('.')) {
            if (part.isEmpty()) continue
            labels++
            if (!part.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '*' }) return false
        }
        return labels > 0
    }

    // --------------------------------------------------------------- cosmetic

    private fun parseCosmetic(line: String, marker: String, sourceId: String): CosmeticRule? {
        val idx = line.indexOf(marker)
        if (idx < 0) return null
        val domainPart = line.substring(0, idx)
        val selector = line.substring(idx + marker.length).trim()
        if (selector.isEmpty() || selector.length > MAX_SELECTOR_LENGTH) return null
        if (marker == "#?#" || marker == "#\$#" || marker == "#@?#" || marker == "#@\$#") return null
        if (selector.startsWith("+js(") || selector.startsWith("^")) return null
        if (selector.contains('{') || selector.contains('}') || selector.contains('\n')) return null
        if (UNSUPPORTED_PSEUDO.any { selector.contains(it) }) return null
        if (selector.startsWith(":") && !selector.startsWith("::")) {
            // 纯伪类选择器（如 `:has(...)`）不具备隐藏目标，丢掉
            if (selector.contains('(')) return null
        }

        val include = ArrayList<String>(2)
        val exclude = ArrayList<String>(2)
        if (domainPart.isNotEmpty()) {
            if (domainPart.length > MAX_DOMAIN_PART_LENGTH) return null
            for (part in domainPart.split(',')) {
                val d = part.trim().lowercase()
                if (d.isEmpty()) continue
                if (!isValidDomain(d.removePrefix("~"))) return null
                if (d.startsWith("~")) exclude.add(d.substring(1)) else include.add(d)
            }
        }
        return CosmeticRule(
            raw = line,
            selector = selector,
            domainsInclude = include,
            domainsExcluded = exclude,
            isException = marker.startsWith("#@"),
            sourceId = sourceId
        )
    }
}
