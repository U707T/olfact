package cn.olfact.app.ui.ai

import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import cn.olfact.ai.AiFacade
import cn.olfact.ai.summarize.ReadabilityExtractor
import cn.olfact.ai.summarize.SummaryEvent
import cn.olfact.ai.translate.translationCompletionStatus
import cn.olfact.app.data.ActiveSurface
import cn.olfact.app.nav.Nav
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONTokener

/**
 * 主菜单里的两个 AI 入口：网页总结（抽正文 → 分块摘要）与划词翻译。
 *
 * 页面内容通过 [ActiveSurface] 里的渲染器 `evaluateJavascript` 取，不依赖 web 模块实现；
 * 供应商与密钥由 `AiFacade` 统一管理（Key 存在 Keystore 里，界面上只显示掩码）。
 */
object AiActions {

    /** 整页翻译取正文的上限（约 4k token 以内，避免一次请求过大）。 */
    private const val MAX_PAGE_CHARS = 6000

    fun summarize(activity: ComponentActivity) {
        if (!cn.olfact.app.data.AppSettings.get(cn.olfact.app.data.K.AI_SUMMARY)) {
            Nav.toast("已在设置里关闭「网页总结」")
            return
        }
        val ctx = prepare(activity) ?: return
        val surface = ActiveSurface.current
        if (surface == null) {
            Nav.toast("当前没有打开的网页")
            return
        }
        val sheet = AiSheet(activity, "AI 总结")
        sheet.show()
        sheet.setStatus("正在读取页面正文…")

        surface.evaluateJavascript("(function(){return document.documentElement.outerHTML})()") { raw ->
            if (!sheet.isActive()) return@evaluateJavascript
            val html = unquote(raw)
            val url = surface.url().orEmpty()
            launchRequest(activity, sheet) {
                val article = withContext(Dispatchers.Default) {
                    runCatching { ReadabilityExtractor.extract(html, url) }.getOrNull()
                }
                if (article == null || article.text.isBlank()) {
                    sheet.finish("这个页面没有抽到正文（可能是纯图或需要登录）")
                    return@launchRequest
                }
                sheet.setStatus("正文 ${article.text.length} 字，开始总结…")
                // 失败可重试：复用已经抽好的正文，不重新抓页面。
                fun runSummary() {
                    launchRequest(activity, sheet, retry = { runSummary() }) {
                        ctx.facade.summarizer.summarize(ctx.provider, ctx.apiKey, article)
                            .collect { event ->
                                when (event) {
                                    is SummaryEvent.Progress ->
                                        sheet.setStatus("${event.stage}（${event.index}/${event.total}）")
                                    is SummaryEvent.Delta -> sheet.append(event.text)
                                    is SummaryEvent.Done -> sheet.finish(
                                        if (event.result.truncated) {
                                            "完成 · 达到输出上限，已保留前面内容；可在设置 → AI 供应商调高最大 Tokens"
                                        } else {
                                            "完成 · ${event.result.markdown.length} 字"
                                        }
                                    )
                                    is SummaryEvent.Failed ->
                                        sheet.finish(
                                            "失败：${event.error.message ?: "未知错误"}",
                                            retry = { runSummary() }
                                        )
                                }
                            }
                    }
                }
                runSummary()
            }
        }
    }

    /**
     * 整页翻译：取 `document.body.innerText`（截断到 6000 字控制 token），
     * 走 [cn.olfact.ai.translate.Translator] 流式输出到面板。
     *
     * 与「划词翻译」共用同一套供应商与密钥；整页翻译更常用，所以放在长按菜单里。
     */
    fun translatePage(activity: ComponentActivity) {
        if (!cn.olfact.app.data.AppSettings.get(cn.olfact.app.data.K.AI_TRANSLATE)) {
            Nav.toast("已在设置里关闭「整页翻译」")
            return
        }
        val ctx = prepare(activity) ?: return
        val surface = ActiveSurface.current
        if (surface == null) {
            Nav.toast("当前没有打开的网页")
            return
        }
        val sheet = AiSheet(activity, "AI 翻译")
        sheet.show()
        sheet.setStatus("正在读取页面正文…")
        surface.evaluateJavascript(
            "(function(){var t=document.body?document.body.innerText:'';return t?t.slice(0,$MAX_PAGE_CHARS):''})()"
        ) { raw ->
            if (!sheet.isActive()) return@evaluateJavascript
            val text = unquote(raw).trim()
            if (text.isEmpty()) {
                sheet.finish("这个页面没有可翻译的正文")
                return@evaluateJavascript
            }
            sheet.setStatus("正文 ${text.length} 字，翻译中…")
            // 整页翻译失败可重试：正文已经取到，重试只重发 AI 请求。
            fun runTranslate() {
                launchRequest(activity, sheet, retry = { runTranslate() }) {
                    // `finish_reason=length` 不再当失败：已收到的译文保留，只提示被输出上限截断。
                    val truncated = java.util.concurrent.atomic.AtomicBoolean(false)
                    ctx.facade.translator.translate(
                        ctx.provider,
                        ctx.apiKey,
                        text,
                        onTruncated = { truncated.set(true) }
                    ).collect { delta -> sheet.append(delta) }
                    sheet.finish(translationCompletionStatus(truncated.get()))
                }
            }
            runTranslate()
        }
    }

    fun translateSelection(activity: ComponentActivity) {
        val ctx = prepare(activity) ?: return
        val surface = ActiveSurface.current
        if (surface == null) {
            Nav.toast("当前没有打开的网页")
            return
        }

        val sheet = AiSheet(activity, "翻译")
        sheet.show()
        sheet.setStatus("正在读取选中文本…")
        surface.evaluateJavascript("(function(){return String(window.getSelection())})()") { raw ->
            if (!sheet.isActive()) return@evaluateJavascript
            val selected = unquote(raw).trim()
            if (selected.isEmpty()) {
                sheet.finish("请先在页面里选中要翻译的文字")
                return@evaluateJavascript
            }
            sheet.setStatus("选中 ${selected.length} 字，翻译中…")
            // 划词翻译失败可重试：选中的文本已拿到，重试只重发 AI 请求。
            fun runSelection() {
                launchRequest(activity, sheet, retry = { runSelection() }) {
                    val truncated = java.util.concurrent.atomic.AtomicBoolean(false)
                    ctx.facade.translator.translate(
                        ctx.provider,
                        ctx.apiKey,
                        selected,
                        onTruncated = { truncated.set(true) },
                    )
                        .collect { delta -> sheet.append(delta) }
                    sheet.finish(translationCompletionStatus(truncated.get()))
                }
            }
            runSelection()
        }
    }

    // ------------------------------------------------------------------ 公共

    private class Ctx(
        val facade: AiFacade,
        val provider: cn.olfact.ai.AiProvider,
        val apiKey: String?
    )

    private fun launchRequest(
        activity: ComponentActivity,
        sheet: AiSheet,
        retry: (() -> Unit)? = null,
        action: suspend () -> Unit
    ) {
        val job: Job = activity.lifecycleScope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                if (sheet.isActive()) sheet.finish("已取消")
            } catch (failure: Throwable) {
                sheet.finish("失败：${failure.message ?: "网络错误"}", retry)
            }
        }
        sheet.attach(job)
    }

    /** 供应商没配置好才提示去配；本地或显式 Authorization 供应商可不填单独 API Key。 */
    private fun prepare(activity: ComponentActivity): Ctx? {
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
        return Ctx(facade, provider, apiKey)
    }

    /** 断头路改成直达：对话框的「去设置」直接打开 AI 供应商页。 */
    private fun showProviderDialog(activity: ComponentActivity, title: String, message: String) {
        androidx.appcompat.app.AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("去设置") { _, _ ->
                Nav.push(cn.olfact.app.ui.settings.pages.AiFragment())
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** `evaluateJavascript` 回传的是 JSON 字符串字面量，去掉引号与转义。 */
    private fun unquote(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return runCatching { JSONTokener(raw).nextValue() as? String ?: raw }.getOrDefault(raw)
    }
}
