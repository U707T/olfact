package cn.olfact.core.script

/**
 * 计算 document-start 脚本允许注入的 WebView origin 规则。
 *
 * 背景（审计 🟡-3）：脚本此前统一用 `"*"` 注册，而 `@match` 只按主框架 URL 过滤，结果是
 * 匹配 A 站的脚本会注入到 A 页面内嵌的 B 站 iframe 里执行，属于脚本作用域越界。
 *
 * 处理原则：
 * - 脚本有明确的 `@match`/`@include` 规则时，允许注入的 origin 收窄为**当前页面 origin**
 *   （规则只表达 scheme+host+port，无法表达 path；脚本命中判断仍由 [UserScript.matches]
 *   按完整 URL 完成，两者是「先按 URL 选脚本，再限制 frame origin」）；
 * - 没有匹配规则 → 语义就是全站，保留不限来源；
 * - `<all_urls>` / file 页面 / IPv6 字面量等无法安全表达成 origin 规则 → 保留不限来源，
 *   不猜格式，避免 WebView 因规则非法整条拒绝注入。
 *
 * 纯函数，便于 JVM 单测；调用方把空集合映射成 `"*"`。
 */
object ScriptOriginRules {

    /** 空集合 = 不限来源（调用方转成 `"*"`）。 */
    fun forScript(script: UserScript, pageUrl: String): Set<String> {
        // 没有任何匹配规则 = 用户明确希望「所有网站都跑」。
        if (script.matches.isEmpty() && script.includes.isEmpty()) return emptySet()
        // <all_urls> 语义上包含 file/其它协议，origin 规则无法等价表达。
        if (script.matches.any { it.trim() == "<all_urls>" }) return emptySet()
        val rule = originRuleOf(pageUrl) ?: return emptySet()
        return setOf(rule)
    }

    /**
     * 页面 URL → `scheme://host[:port]`（默认端口省略）；无法安全表达时返回 null。
     *
     * 只接受 http/https 与普通主机名：WebView 的 origin 规则格式对 IPv6 / IDN 的写法
     * 没有把握，宁可退回「不限来源」，也不要传一条非法规则让整条脚本注册失败。
     */
    fun originRuleOf(url: String): String? = runCatching {
        val uri = java.net.URI(url)
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase() ?: return null
        if (host.isEmpty() || host.contains(':')) return null
        val port = uri.port
        val defaultPort = if (scheme == "http") 80 else 443
        if (port < 0 || port == defaultPort) "$scheme://$host" else "$scheme://$host:$port"
    }.getOrNull()
}
