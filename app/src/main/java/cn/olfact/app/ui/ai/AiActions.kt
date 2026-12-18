package cn.olfact.app.ui.ai

import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import cn.olfact.ai.AiFacade
import cn.olfact.ai.AiProvider
import cn.olfact.ai.summarize.ReadabilityExtractor
import cn.olfact.app.data.ActiveSurface
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.app.nav.Nav
import cn.olfact.core.api.BrowserSurface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONTokener
import kotlin.coroutines.resume

/**
 * AI 统一入口。
 *
 * 网页总结 / 整页翻译 / 划词翻译 现在都进入会话式 [AiAssistantFragment]：
 * 原来的三个一次性面板入口改成「打开会话并自动发出第一轮请求」，
 * 用户可以在结果后面继续追问。旧的 `summarize/translatePage/translateSelection`
 * 签名保留（其他调用方仍可编译），内部转调 [openAssistant]。
 *
 * 页面正文在**导航到会话页之前**从 [ActiveSurface] 抓取（打开会话会销毁浏览器页的
 * View、渲染器的 attachHost(null) 会清掉 ActiveSurface），抓到的正文随参数带进会话，
 * 之后每次追问都注入这份正文作为上下文。
 */
object AiActions {

    /** 读取页面正文/整页翻译时截断的字符上限，避免一次请求过大。 */
    internal const val MAX_PAGE_CHARS = 6000

    /** 取整页 HTML，交给 ReadabilityExtractor 抽正文（与旧总结逻辑一致）。 */
    internal const val JS_PAGE_HTML = "(function(){return document.documentElement.outerHTML})()"

    /** 取整页可见正文（与旧整页翻译逻辑一致）。 */
    internal fun jsPageText(maxChars: Int = MAX_PAGE_CHARS): String =
        "(function(){var t=document.body?document.body.innerText:'';return t?t.slice(0,$maxChars):''})()"

    /** 取当前选区文本（划词翻译）。 */
    internal const val JS_SELECTION = "(function(){return String(window.getSelection())})()"

    /**
     * 打开 AI 助手会话。
     *
     * @param activity 用于供应商标配检查时的对话框、页面正文抓取与跳转。
     * @param mode 入口模式：[AiMode.CHAT] 空会话；其余模式打开后自动发出第一轮请求。
     * @param seedText 预填/预置文本：聊天模式下预填输入框；划词翻译模式下作为选中文本。
     */
    fun openAssistant(activity: ComponentActivity, mode: AiMode, seedText: String? = null) {
        // 与原入口保持一致：被开关关闭的功能不从菜单/快捷动作进入。
        when (mode) {
            AiMode.SUMMARY -> if (!AppSettings.get(K.AI_SUMMARY)) {
                Nav.toast("已在设置里关闭「网页总结」")
                return
            }

            AiMode.TRANSLATE_PAGE -> if (!AppSettings.get(K.AI_TRANSLATE)) {
                Nav.toast("已在设置里关闭「整页翻译」")
                return
            }

            AiMode.CHAT, AiMode.TRANSLATE_SELECTION -> Unit
        }
        // 自动发请求的模式先确保供应商可用，避免打开页面后才失败；
        // 纯对话允许先打开空会话，由页面里的「去设置」入口收尾。
        if (mode != AiMode.CHAT && prepare(activity) == null) return

        val surface = ActiveSurface.current
        if (surface == null) {
            if (mode == AiMode.SUMMARY || mode == AiMode.TRANSLATE_PAGE) {
                Nav.toast("当前没有打开的网页")
                return
            }
            Nav.push(AiAssistantFragment.newInstance(mode, seedText))
            return
        }
        // 先抓正文再导航：会话页替换浏览器页后 ActiveSurface 会被清空，
        // 但此时已经拿到正文快照，多轮追问仍能带着它作为上下文。
        activity.lifecycleScope.launch {
            // 渲染器可能在后台/已销毁：给抓取一个上限，超时就按「没有正文」进入会话，
            // 不让用户卡在点击后没有任何反馈的状态。
            val context = withTimeoutOrNull(CAPTURE_TIMEOUT_MS) { capturePageContext(surface, mode, seedText) }
            if (activity.isFinishing || activity.isDestroyed) return@launch
            Nav.push(AiAssistantFragment.newInstance(mode, seedText, context))
        }
    }

    // ---------------------------------------------------------------- 旧入口（保留签名）

    fun summarize(activity: ComponentActivity) = openAssistant(activity, AiMode.SUMMARY)

    fun translatePage(activity: ComponentActivity) = openAssistant(activity, AiMode.TRANSLATE_PAGE)

    fun translateSelection(activity: ComponentActivity) = openAssistant(activity, AiMode.TRANSLATE_SELECTION)

    /** 抓取会话要用的正文快照：总结用 Readability 抽正文，翻译/问答用 innerText，划词用选区。 */
    private suspend fun capturePageContext(
        surface: BrowserSurface,
        mode: AiMode,
        seedText: String?,
    ): String? {
        val preset = seedText?.trim().orEmpty()
        if (mode == AiMode.TRANSLATE_SELECTION && preset.isNotEmpty()) return preset
        return when (mode) {
            AiMode.SUMMARY -> {
                val html = awaitJs(surface, JS_PAGE_HTML)
                if (html.isBlank()) {
                    null
                } else {
                    withContext(Dispatchers.Default) {
                        runCatching { ReadabilityExtractor.extract(html, surface.url()).text }
                            .getOrNull()
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                    }
                }
            }

            AiMode.TRANSLATE_PAGE, AiMode.CHAT ->
                awaitJs(surface, jsPageText()).trim().takeIf { it.isNotEmpty() }

            AiMode.TRANSLATE_SELECTION ->
                awaitJs(surface, JS_SELECTION).trim().takeIf { it.isNotEmpty() }
        }
    }

    /** 在渲染器里执行 JS 并挂起等待结果；渲染器不支持时返回空串而不是抛错。 */
    private suspend fun awaitJs(surface: BrowserSurface, script: String): String =
        suspendCancellableCoroutine { continuation ->
            try {
                surface.evaluateJavascript(script) { raw ->
                    if (continuation.isActive) continuation.resume(unquote(raw))
                }
            } catch (_: Throwable) {
                if (continuation.isActive) continuation.resume("")
            }
        }

    // ---------------------------------------------------------------- 供应商准备（会话/Fragment 共用）

    /** 一次可用请求所需的门面、当前供应商与已解密 Key。 */
    internal class Ready(
        val facade: AiFacade,
        val provider: AiProvider,
        val apiKey: String?,
    )

    /**
     * 检查当前供应商是否可用；不可用时弹「去设置」对话框并返回 null。
     * 本地 / 显式 Authorization 供应商可以不填单独 API Key。
     */
    internal fun prepare(activity: ComponentActivity): Ready? {
        val facade = AiFacade.get(activity)
        val provider = facade.providers.selected()
        if (provider == null) {
            showProviderDialog(activity, "还没有 AI 供应商", "先添加一个兼容供应商；本机 Ollama / localhost 可不填 API Key。")
            return null
        }
        val apiKey = facade.providers.apiKey(provider)
        if (provider.requiresApiKey() && apiKey.isNullOrBlank()) {
            showProviderDialog(activity, "供应商还缺 API Key", "「${provider.name}」还没有填 Key，填完即可使用。")
            return null
        }
        return Ready(facade, provider, apiKey)
    }

    /** 只读检查，不弹窗：用于会话标题栏的供应商 chip 与空态提示。 */
    internal fun currentProvider(activity: ComponentActivity): AiProvider? {
        val facade = AiFacade.get(activity)
        val provider = facade.providers.selected() ?: return null
        val apiKey = facade.providers.apiKey(provider)
        if (provider.requiresApiKey() && apiKey.isNullOrBlank()) return null
        return provider
    }

    /** 断头路改成直达：对话框的「去设置」直接打开 AI 供应商页。 */
    internal fun showProviderDialog(activity: ComponentActivity, title: String, message: String) {
        androidx.appcompat.app.AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("去设置") { _, _ ->
                Nav.push(cn.olfact.app.ui.settings.pages.AiFragment())
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 当前页面渲染器（取正文用）；没有打开的网页时为 null。 */
    internal fun activeSurface() = ActiveSurface.current

    /** 页面正文抓取超时（毫秒）：超时按没有正文处理，保证会话一定能打开。 */
    private const val CAPTURE_TIMEOUT_MS = 4000L

    /** `evaluateJavascript` 回传的是 JSON 字符串字面量，去掉引号与转义。 */
    internal fun unquote(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return runCatching { JSONTokener(raw).nextValue() as? String ?: raw }.getOrDefault(raw)
    }
}
