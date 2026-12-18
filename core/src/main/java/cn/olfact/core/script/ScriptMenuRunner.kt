package cn.olfact.core.script

/**
 * 脚本菜单命令的执行入口。
 *
 * 浏览器主菜单/脚本页要跑一条 `GM_registerMenuCommand` 命令时，把「当前页地址」和
 * 「在页面里执行 JS 的能力」交给 [run]，由它做站点校验并注入调用：
 * ```kotlin
 * ScriptMenuRunner.run(command, host = object : ScriptMenuHost {
 *     override fun currentUrl() = webView.url
 *     override fun evaluateJavascript(script: String, callback: (String) -> Unit) =
 *         webView.evaluateJavascript(script, callback)
 * })
 * ```
 * 命令回调只存在于注册它的文档里，所以换页/换标签后执行会得到 [Result.CALLBACK_MISSING]，
 * 界面应提示「请回到脚本注册的页面」而不是静默失败。
 */
object ScriptMenuRunner {

    interface ScriptMenuHost {
        /** 当前页地址；null 表示没有打开的网页。 */
        fun currentUrl(): String?

        /**
         * 在页面执行 JS 并把结果回传（`evaluateJavascript` 的原始 JSON 串）。
         * `BrowserSurface.evaluateJavascript(script, callback)` 的参数顺序与这里一致，可直接适配。
         */
        fun evaluateJavascript(script: String, callback: (String) -> Unit)
    }

    enum class Result {
        /** 已注入调用，页面里的回调确实执行了。 */
        STARTED,

        /** 当前没有打开的网页。 */
        NO_PAGE,

        /** 当前页与命令注册页不同站点。 */
        WRONG_SITE,

        /** 页面里找不到回调（换页/脚本没跑/已卸载）。 */
        CALLBACK_MISSING,

        /** 执行回调抛异常，或渲染器不支持执行 JS。 */
        FAILED
    }

    fun run(command: ScriptMenuStore.Command, host: ScriptMenuHost, onResult: (Result) -> Unit) =
        run(command, { host.currentUrl() }, { js, callback -> host.evaluateJavascript(js, callback) }, onResult)

    /**
     * 回调版本，方便 B 组的 WebView/ActiveSurface 直接接线（不用再包一层接口）。
     * 注入是异步的：真正的结果（回调是否执行）通过 [onResult] 回传；
     * 没有网页/站点不符时 [onResult] 会被同步调用。
     */
    fun run(
        command: ScriptMenuStore.Command,
        currentUrl: () -> String?,
        evaluate: (String, (String) -> Unit) -> Unit,
        onResult: (Result) -> Unit
    ) {
        val url = currentUrl()
        if (url.isNullOrBlank()) {
            onResult(Result.NO_PAGE)
            return
        }
        if (!sameSite(url, command.pageUrl)) {
            onResult(Result.WRONG_SITE)
            return
        }
        try {
            evaluate(invocationScript(command.id)) { raw ->
                onResult(when {
                    raw.contains("true") -> Result.STARTED
                    raw.contains("false") -> Result.CALLBACK_MISSING
                    else -> Result.FAILED
                })
            }
        } catch (_: Throwable) {
            onResult(Result.FAILED)
        }
    }

    fun invocationScript(commandId: String): String =
        "(function(){try{return !!(window.__olfactGmMenuInvoke&&window.__olfactGmMenuInvoke(" +
            GmBridge.jsString(commandId) + "));}catch(e){return false;}})()"

    /**
     * 同站点判断（host 相同即可，忽略 scheme/端口）。
     *
     * 命令注册页可能是 http，站点重定向到 https 后回调仍然有效；反过来只看 host
     * 也足够挡掉「在 A 站点的标签上跑 B 站点脚本命令」的误触。
     */
    fun sameSite(currentUrl: String, registeredUrl: String): Boolean {
        val a = hostOf(currentUrl) ?: return false
        val b = hostOf(registeredUrl) ?: return false
        return a.equals(b, ignoreCase = true)
    }

    fun hostOf(url: String): String? {
        val text = url.trim()
        if (text.isEmpty()) return null
        val lower = text.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        val authority = text.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
        val host = authority.substringAfterLast('@').substringBefore(':')
        return host.trim().trimStart('.').ifEmpty { null }
    }
}
