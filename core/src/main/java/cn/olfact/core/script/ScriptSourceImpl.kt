package cn.olfact.core.script

import cn.olfact.core.api.DocumentStartScript
import cn.olfact.core.api.ScriptSource
import cn.olfact.core.b4.B4Log
import java.io.File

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
 *
 * rc28：`@require` 依赖按声明顺序拼在脚本体之前（GM prelude 之后、脚本体之前），
 * `@resource` 缓存供页面里的 `GM_getResourceText` / `GM_getResourceURL` 读取。
 * 依赖缺失时本次注入跳过该段（不阻塞页面），并在后台补下载；日志只提示一次。
 */
class ScriptSourceImpl(
    /** 脚本仓库；脚本页的「检查更新」也要用到它（版本比较与安装）。 */
    val store: ScriptStore,
    val bridge: GmBridge,
    /** 测试可注入只读缓存版本；app 装配时用默认实现（缓存目录在脚本仓库下）。 */
    private val dependencies: ScriptDependencyStore = ScriptDependencyStore(
        File(store.directory(), "dependencies"),
        GmBridge.defaultClient()
    )
) : ScriptSource {

    init {
        // 启动时把已安装脚本的依赖排进后台队列：首次打开页面时大概率已经缓存好。
        // 只排队、不等待，模块初始化不被网络拖慢。
        runCatching { dependencies.prefetch(store.list()) }
            .onFailure { B4Log.w(TAG, "脚本依赖预取失败", it) }
        // GM_getResourceText / GM_getResourceURL 由这里接到依赖缓存上：
        // GmBridge 不认识脚本仓库，只按 URL 取内容，保持可测。
        bridge.resourceText = { url -> dependencies.resourceText(url) }
        bridge.resourceDataUrl = { url -> dependencies.resourceDataUrl(url) }
        // GM_download → 下载中心。下载中心在 app 装配时注册（见 ScriptPlatform 的注释），
        // 这里只做延迟查找：脚本模块初始化早于/晚于下载模块都能工作。
        bridge.downloadHandler = { detailsJson ->
            ScriptDownloadBridge.enqueueFromJson(detailsJson, ScriptPlatform.downloadCenter())
        }
    }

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
            out.add(InjectedScript(script, bridge.wrap(script, withRequires(script, body), capability.orEmpty())))
        }
        return out
    }

    /**
     * document-start 的桥引导脚本：只要当前页有任一阶段的用户脚本命中，就先锁住原生桥
     * 与回包入口，避免页面脚本在 document-end 注入前替换它们窃取 capability/回包。
     * 独立于 [documentStartScriptsFor]，不改变已有脚本列表的数量与 origin 规则。
     */
    fun gmBootstrapFor(url: String): DocumentStartScript? {
        if (url.isBlank()) return null
        if (RunAt.entries.none { store.enabledFor(url, it).isNotEmpty() }) return null
        val js = bridge.bootstrapScript() ?: return null
        return DocumentStartScript(js = js, allowedOriginRules = emptySet())
    }

    fun allFor(url: String): List<InjectedScript> {
        val out = ArrayList<InjectedScript>(4)
        for (runAt in RunAt.entries) out.addAll(scriptsFor(url, runAt))
        return out
    }

    /**
     * `@require` 按声明顺序拼在脚本体前。
     *
     * 每段包一层 `// ==require: <url> ==` 注释，页面 sourcemap/报错里能看出是哪份依赖；
     * 用 try/catch 包住单个依赖：一个坏依赖不该让脚本体整段不执行。
     */
    private fun withRequires(script: UserScript, body: String): String {
        if (script.requires.isEmpty()) return body
        val cached = dependencies.requiresFor(script)
        if (cached.isEmpty()) return body
        return buildString(body.length + 256 + cached.sumOf { it.code.length }) {
            for (dependency in cached) {
                append("/* ==require: ")
                append(dependency.url.replace("*/", "* /"))
                append(" == */\ntry {\n")
                append(dependency.code)
                append("\n} catch (__olfactRequireErr) {")
                append(" try { if (window.console && console.error) console.error('[olfact] @require 执行失败: ' + ")
                append(GmBridge.jsString(dependency.url))
                append(", __olfactRequireErr); } catch (e) {} }\n")
            }
            append(body)
        }
    }

    /**
     * 已缓存/缺失依赖数量（脚本页展示 + 「刷新依赖」后提示）。
     *
     * 接 `core/api/UserScript`：脚本页只有外观层模型，不该为了两项计数去反查仓库正文。
     */
    fun dependencyStatus(scripts: List<cn.olfact.core.api.UserScript>): ScriptDependencyStore.Status =
        dependencies.status(scripts.flatMap { it.requires + it.resources })

    /** 安装和编辑后只补缺，不重复下载其他脚本已缓存的依赖。 */
    fun prefetchDependencies() = dependencies.prefetch(store.list())

    /** 脚本页手动刷新：即使地址不变也重新下载。 */
    fun refreshDependencies(): ScriptDependencyStore.Status {
        dependencies.clearFailures()
        val scripts = store.list().filter { it.enabled }
        dependencies.prefetch(scripts, refresh = true)
        return dependencies.scriptStatus(scripts)
    }

    fun shutdown() {
        dependencies.shutdown()
    }
}

private const val TAG = "ScriptSource"
