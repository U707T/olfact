package cn.olfact.core.script

import cn.olfact.core.api.UserScript

/**
 * 脚本库搜索：名称 / 域名 / 匹配规则 / 描述。
 *
 * 放 core 而不是 Fragment 里，是为了能纯 JVM 单测（脚本页的搜索行为不依赖 Android）。
 * 匹配策略：整个查询串先按空白拆词，**每个词都要命中**某一条字段（AND），
 * 这样「bilibili 去广告」能精确收敛，而不是命中所有带「去广告」的脚本。
 */
object ScriptLibraryFilter {

    fun filter(scripts: List<UserScript>, query: String): List<UserScript> {
        val tokens = tokensOf(query)
        if (tokens.isEmpty()) return scripts
        return scripts.filter { matchesAll(it, tokens) }
    }

    fun matches(script: UserScript, query: String): Boolean {
        val tokens = tokensOf(query)
        return tokens.isEmpty() || matchesAll(script, tokens)
    }

    private fun matchesAll(script: UserScript, tokens: List<String>): Boolean {
        val haystack = haystackOf(script)
        return tokens.all { token -> haystack.any { it.contains(token, ignoreCase = true) } }
    }

    private fun tokensOf(query: String): List<String> =
        query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

    /** 预先展开成一组可比较的文本（名称/版本/域名/规则/描述/来源）。 */
    private fun haystackOf(script: UserScript): List<String> {
        val out = ArrayList<String>(8)
        out.add(script.name)
        out.add(script.version)
        out.add(script.description)
        out.add(script.sourceUrl)
        out.addAll(script.grants)
        out.addAll(script.requires)
        out.addAll(script.resources)
        (script.matches + script.includes).forEach { rule ->
            out.add(rule)
            // 用户更可能输入 `bilibili.com` 而不是 `*://*.bilibili.com/*`，
            // 因此再从匹配规则里抽出 host/域名参与比较。
            out.addAll(domainsOf(rule))
        }
        return out.filter { it.isNotBlank() }
    }

    /** 从 @match 规则、`<all_urls>` 或普通 URL 里抽宿主名。 */
    fun domainsOf(rule: String): List<String> {
        val text = rule.trim()
        if (text.isEmpty() || text == "<all_urls>" || text == "*") return emptyList()
        val afterScheme = text.substringAfter("://", text)
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty()) return emptyList()
        val host = authority.substringAfterLast('@').substringBefore(':')
        val trimmed = host.trim().trimStart('.').removePrefix("*.")
        if (trimmed.isEmpty() || trimmed == "*") return emptyList()
        // 同时给出完整 host 和去一层子域的结果：`www.example.com` 也能用 `example.com` 搜到。
        val out = LinkedHashSet<String>()
        out.add(trimmed)
        val parts = trimmed.split('.')
        if (parts.size > 2 && !trimmed.contains('*')) out.add(parts.takeLast(2).joinToString("."))
        return out.toList()
    }
}
