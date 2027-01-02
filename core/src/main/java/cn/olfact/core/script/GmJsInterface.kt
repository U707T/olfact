package cn.olfact.core.script

import android.webkit.JavascriptInterface

/**
 * 注入到 WebView 的固定名对象：`addJavascriptInterface(GmJsInterface(...), "__olfactGmBridge")`。
 * 每个 WebView 的 capability 不同；dispatch 先做常数时间校验，再把回包 emit 绑定到该 WebView。
 * capability 校验逻辑放在 [GmBridge.capabilityMatches]，方便纯 JVM 单测覆盖。
 */
class GmJsInterface(
    private val bridge: GmBridge,
    private val emit: (String) -> Unit,
    private val capability: String,
    /** 当前 WebView 的「新标签」动作；缺省时回退到 bridge 的全局钩子。 */
    private val openTab: ((String) -> Boolean)? = null,
) {

    @JavascriptInterface
    fun dispatch(capability: String, scriptId: String, callId: String, method: String, argsJson: String): String {
        if (!GmBridge.capabilityMatches(this.capability, capability)) return ""
        return bridge.dispatch(scriptId, callId, method, argsJson, emit, openTab)
    }
}
