package cn.olfact.core.script

import cn.olfact.core.api.DocumentStartScript
import cn.olfact.core.api.ScriptSource

data class InjectedScript(
    val meta: UserScript,
    val js: String
)

/**
 * [ScriptSource] 实现。B2 只在 document-start 阶段调 [documentStartScripts]；
 * document-end / idle 阶段的注入用 [scriptsFor]，避免 B4 反向依赖 `web/`。
 *
 * document-start 条目带 origin 规则（见 [ScriptOriginRules]）：命中脚本不应注入到
 * 页面内跨源子框架里，否则 `@match` 的作用域承诺落空。
 */
class ScriptSourceImpl(
    private val store: ScriptStore,
    val bridge: GmBridge
) : ScriptSource {

    override fun documentStartScripts(url: String): List<DocumentStartScript> =
        documentStartScriptsFor(url, capability = "")

    /** 当前 WebView 专属 capability 版本的 document-start 列表；app 接线必须使用这个入口。 */
    fun documentStartScriptsFor(url: String, capability: String): List<DocumentStartScript> =
        scriptsFor(url, RunAt.DOCUMENT_START, capability).map { injected ->
            DocumentStartScript(
                js = injected.js,
                allowedOriginRules = ScriptOriginRules.forScript(injected.meta, url),
            )
        }

    fun scriptsFor(url: String, runAt: RunAt, capability: String? = null): List<InjectedScript> {
        if (url.isBlank()) return emptyList()
        val hits = store.enabledFor(url, runAt)
        if (hits.isEmpty()) return emptyList()
        val out = ArrayList<InjectedScript>(hits.size)
        for (script in hits) {
            val body = store.body(script.id) ?: continue
            out.add(InjectedScript(script, bridge.wrap(script, body, capability.orEmpty())))
        }
        return out
    }

    fun allFor(url: String): List<InjectedScript> {
        val out = ArrayList<InjectedScript>(4)
        for (runAt in RunAt.entries) out.addAll(scriptsFor(url, runAt))
        return out
    }
}
