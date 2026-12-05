package cn.olfact.core.api

/**
 * 脚本来源。B4 实现（`core/script`），B2 负责用
 * `WebViewCompat.addDocumentStartJavaScript` 注入。
 *
 * 只返回脚本文本与注入范围，不关心 GM_* 桥接——那是 B4 的 JsBridge 的事。
 */
interface ScriptSource {
    /**
     * @param url 当前页面地址
     * @return 命中的 UserScript（已包好 IIFE）与每条脚本允许注入的 origin 规则，按顺序注入
     */
    fun documentStartScripts(url: String): List<DocumentStartScript>
}

/**
 * 一条 document-start 脚本 + 它允许注入的 frame origin 规则。
 *
 * @property allowedOriginRules 对应 `WebViewCompat.addDocumentStartJavaScript` 的
 * allowedOriginRules；空集合表示「不限来源」（脚本没有 @match/@include，语义本来就是全站，
 * 或规则无法用 origin 表达，如 `<all_urls>`、file 页面），注入端应映射成 `"*"`。
 * 非空时应只包含 `scheme://host[:port]` 形式，避免跨源子框架执行脚本。
 */
data class DocumentStartScript(
    val js: String,
    val allowedOriginRules: Set<String> = emptySet(),
)

