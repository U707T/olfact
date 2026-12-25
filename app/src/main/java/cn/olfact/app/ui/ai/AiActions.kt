package cn.olfact.app.ui.ai

import androidx.activity.ComponentActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import cn.olfact.ai.AiFacade
import cn.olfact.ai.AiProvider
import cn.olfact.ai.ProviderStore
import cn.olfact.ai.summarize.ReadabilityExtractor
import cn.olfact.app.data.ActiveSurface
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.K
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.browser.BrowserFragment
import cn.olfact.app.ui.tools.ToolsFragment
import cn.olfact.core.api.BrowserSurface
import cn.olfact.core.api.AiProvider as PanelProvider
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.uikit.dpF
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
 * 例外：[openBilingual]（整页双语对照）不进入会话，逐段翻译后直接注入当前页面，
 * 实现见 [BilingualTranslateAction]；它和 [translatePage] 是两个并列入口。
 *
 * 页面正文在**导航到会话页之前**从 [ActiveSurface] 抓取（打开会话会销毁浏览器页的
 * View、渲染器的 attachHost(null) 会清掉 ActiveSurface），抓到的正文随参数带进会话，
 * 之后每次追问都注入这份正文作为上下文。
 *
 * 抓取是异步的（最多 [CAPTURE_TIMEOUT_MS]）：返回时若用户已经返回/切页/换标签/页面跳转，
 * 就丢弃这份旧页快照、不进入会话，并给出中文提示（不能静默 return，那样入口看起来像坏了）；
 * 总结/整页翻译没抓到正文时留在原页提示重试。
 *
 * 工具箱用 add 叠在浏览器页上面，抓取前后核对同一个入口实例，不修改返回栈。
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

    /** 总结/整页翻译没抓到正文时的提示（留在原页，不进入会话）。 */
    internal const val NO_PAGE_CONTENT_MESSAGE = "没有读取到网页正文，请等待页面加载完成后重试"

    /** 划词翻译没有可用选区时的提示。 */
    internal const val NO_SELECTION_MESSAGE = "请先在页面里选中要翻译的文字"

    /** 抓正文期间页面被销毁/切换，本次入口作废时的提示（不进入会话）。 */
    internal const val ENTRY_CHANGED_MESSAGE = "当前网页已切换，本次 AI 请求已取消，请回到网页上重新发起"

    /** 上一个入口还在抓页面正文时再次点击的提示（不让两个入口各起一条抓取/叠两个会话页）。 */
    internal const val CAPTURE_BUSY_MESSAGE = "正在读取页面内容，请稍候"

    /** 同一时间只允许一个入口在抓取/进入会话（参考 BilingualTranslateAction.running）。 */
    @Volatile
    private var running: Job? = null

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

            AiMode.TRANSLATE_SELECTION -> if (!AppSettings.get(K.AI_SELECTION)) {
                Nav.toast("已在设置里关闭「划词翻译」")
                return
            }
            AiMode.CHAT -> Unit
        }
        // 已经停在会话页时不再叠一层：Nav 的事务是异步的，重复点击也可能追到这里。
        if (Nav.current() is AiAssistantFragment) return
        // 上一次入口还在抓正文：提示并返回，避免两个协程各抓一页、叠出两个会话页。
        if (running?.isActive == true) {
            Nav.toast(CAPTURE_BUSY_MESSAGE)
            return
        }
        // 自动发请求的模式先确保供应商可用，避免打开页面后才失败；
        // 缺供应商/缺 Key 时弹快速配置对话框，保存成功后通过 continuation 自动继续原动作。
        // 纯对话允许先打开空会话，由会话里的「立即配置」入口收尾。
        if (mode != AiMode.CHAT &&
            prepare(activity, onReady = { openAssistant(activity, mode, seedText) }) == null
        ) return

        val surface = ActiveSurface.current
        val preset = seedText?.trim().orEmpty()
        if (surface == null) {
            when (mode) {
                AiMode.SUMMARY, AiMode.TRANSLATE_PAGE -> {
                    Nav.toast("当前没有打开的网页")
                    return
                }
                // 划词入口允许调用方直接给定选区文本；没有选区且没有网页时留在原地提示。
                AiMode.TRANSLATE_SELECTION -> if (preset.isEmpty()) {
                    Nav.toast(NO_SELECTION_MESSAGE)
                    return
                }
                AiMode.CHAT -> Unit
            }
            Nav.push(AiAssistantFragment.newInstance(mode, seedText))
            return
        }
        val entry = Nav.current()
        val entryUrl = surface.url().orEmpty()
        val entryTabId = BrowserSession.current()?.id
        // 先抓正文再导航：会话页替换浏览器页后 ActiveSurface 会被清空，
        // 但此时已经拿到正文快照，多轮追问仍能带着它作为上下文。
        val job = activity.lifecycleScope.launch {
            // 渲染器可能在后台/已销毁：给抓取一个上限，超时按抓到空内容处理，
            // 不让用户卡在点击后没有任何反馈的状态。
            val context = withTimeoutOrNull(CAPTURE_TIMEOUT_MS) { capturePageContext(surface, mode, seedText) }
            // 抓取期间用户可能返回/切页/换标签/页面跳转：别把旧页（或别的页）的正文带进会话。
            // 失败时给提示：以前静默 return，工具箱等入口点了没有任何反馈，用户以为按钮坏了。
            if (!entryStillCurrent(activity, surface, entryTabId, entryUrl, entry)) {
                if (!activity.isFinishing && !activity.isDestroyed) Nav.toast(ENTRY_CHANGED_MESSAGE)
                return@launch
            }
            // 总结/整页翻译/划词没抓到内容时留在原页提示，不进入一个注定报「没有网页」的会话；
            // CHAT 没有正文也能进入。
            captureBlockMessage(mode, context)?.let { message ->
                Nav.toast(message)
                return@launch
            }
            // 正文走进程内快照而不是 arguments：整篇正文进 Bundle 会在长文 + 会话历史时
            // 触发 TransactionTooLargeException（审计 2026-12-22 P2）。
            AiPageContextHolder.set(context)
            Nav.push(AiAssistantFragment.newInstance(mode, seedText, contextInMemory = true))
        }
        running = job
        // 完成/取消都要清掉标志：页面切换/Activity 销毁时不能让入口永久卡在「正在读取」。
        job.invokeOnCompletion { if (running === job) running = null }
    }

    /**
     * 抓正文之后的进入判断：返回非空字符串表示「留在原页 toast 这条提示、不进入会话」；
     * 返回 null 表示可以带着 [context] 进入会话。CHAT 没有正文也返回 null。
     */
    internal fun captureBlockMessage(mode: AiMode, context: String?): String? = when (mode) {
        AiMode.SUMMARY, AiMode.TRANSLATE_PAGE ->
            if (context.isNullOrBlank()) NO_PAGE_CONTENT_MESSAGE else null
        AiMode.TRANSLATE_SELECTION ->
            if (context.isNullOrBlank()) NO_SELECTION_MESSAGE else null
        AiMode.CHAT -> null
    }

    /**
     * 抓正文返回时校验：仍是同一个前台渲染器、同一个浏览器或工具箱入口、标签页没换且地址没变。
     * 任一条件不满足都放弃这次 AI 入口（用户已经离开/换了页面），避免把旧页内容带进新会话。
     */
    internal fun entryStillCurrent(
        activity: ComponentActivity,
        surface: BrowserSurface,
        entryTabId: Long?,
        entryUrl: String,
        entry: Fragment? = Nav.current() as? BrowserFragment,
    ): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        if (ActiveSurface.current !== surface) return false
        if (entry == null || (entry !is BrowserFragment && entry !is ToolsFragment)) return false
        if (Nav.current() !== entry || entry.activity !== activity || entry.isStateSaved) return false
        val tab = BrowserSession.current() ?: return false
        if (entryTabId != null && tab.id != entryTabId) return false
        if (tab.url.isBlank()) return false
        if (entryUrl.isNotBlank() && tab.url != entryUrl) return false
        val surfaceUrl = surface.url().orEmpty()
        if (entryUrl.isNotBlank() && surfaceUrl.isNotBlank() && surfaceUrl != entryUrl) return false
        return true
    }

    // ---------------------------------------------------------------- 旧入口（保留签名）

    fun summarize(activity: ComponentActivity) = openAssistant(activity, AiMode.SUMMARY)

    fun translatePage(activity: ComponentActivity) = openAssistant(activity, AiMode.TRANSLATE_PAGE)

    fun translateSelection(activity: ComponentActivity) = openAssistant(activity, AiMode.TRANSLATE_SELECTION)

    /**
     * 整页双语对照（与「AI 翻译本页」并列的另一个入口，不替代它）：
     * 逐段翻译后把译文直接插到页面原文段落后面，留在原页，不进入会话。
     *
     * 实现见 [BilingualTranslateAction]；普通整页翻译 [translatePage] 仍是「正文 → 会话」，
     * 两者共用同一个「整页翻译」开关（[K.AI_TRANSLATE]）。
     */
    fun openBilingual(activity: ComponentActivity) = BilingualTranslateAction.openBilingual(activity)

    /** 抓取会话要用的正文快照：总结用 Readability 抽正文，翻译/问答用 innerText，划词用选区。 */
    internal suspend fun capturePageContext(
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
                    // 必须在主线程取地址：WebView.getUrl() 只能在创建它的主线程调用。
                    // 之前把 surface.url() 写在 withContext(Dispatchers.Default) 里，后台线程
                    // 调 WebView 抛 WebViewMethodCalledOnWrongThreadViolation，被 runCatching
                    // 吞掉后返回 null → 用户只看到「没有读取到网页正文」，AI 总结永远起不来。
                    val pageUrl = surface.url()
                    withContext(Dispatchers.Default) {
                        runCatching { ReadabilityExtractor.extract(html, pageUrl).text }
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
     * 检查当前供应商是否可用；不可用时直接弹出对应的快速配置框并返回 null：
     * 没有供应商 → [promptAddProvider]；缺 API Key（新装预置供应商的默认状态）→ [promptApiKey]。
     * 保存成功后通过 [onReady] 继续原来的动作（打开总结/翻译、继续发送或重试）。
     * 本地 / 显式 Authorization 供应商可以不填单独 API Key。
     *
     * @param providers 仅测试注入临时存储；生产传 null 时使用 [AiFacade] 的本机存储（与 Keystore 同一份）。
     */
    internal fun prepare(
        activity: ComponentActivity,
        onReady: (() -> Unit)? = null,
        providers: ProviderStore? = null,
    ): Ready? {
        val facade = AiFacade.get(activity)
        val store = providers ?: facade.providers
        val provider = store.selected()
        if (provider == null) {
            promptAddProvider(activity, onSaved = onReady, providers = store)
            return null
        }
        val apiKey = store.apiKey(provider)
        if (provider.requiresApiKey() && apiKey.isNullOrBlank()) {
            promptApiKey(activity, provider, onReady = onReady, providers = store)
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

    /**
     * 用户从浏览器主界面点 AI 时，供应商不可用 → 给出「立即添加供应商」的输入对话框，
     * 不用先离开当前页面进设置。保存后自动设为当前供应商并回到浏览器。
     * 远端供应商必须填写 API Key（否则保存后仍会被 [prepare] 挡住）；仅本机
     * Ollama / localhost / 127.0.0.1 / ::1 可以留空。
     *
     * @param providers 仅测试注入临时存储；生产传 null 时优先走 [OlfactServices.aiProviders]
     *   （[cn.olfact.app.data.AiAdapter] 与 [AiFacade] 的 ProviderStore 是同一份，Key 都进同一个 SecretBox）。
     * @return true = 已经弹出添加框（调用方不必再走旧的「去设置」提示）。
     */
    fun promptAddProvider(
        activity: ComponentActivity,
        onSaved: (() -> Unit)? = null,
        providers: ProviderStore? = null,
    ): Boolean {
        val facade = AiFacade.get(activity)
        val container = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(
                activity.dpF(20f), activity.dpF(8f),
                activity.dpF(20f), activity.dpF(4f)
            )
        }
        fun field(hint: String, value: String = ""): android.widget.EditText =
            android.widget.EditText(activity).apply {
                this.hint = hint
                setText(value)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(0, activity.dpF(10f), 0, activity.dpF(10f))
                isSingleLine = true
            }
        val presets = listOf(
            Triple("DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"),
            Triple("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"),
            Triple("本地 Ollama", "http://127.0.0.1:11434/v1", "qwen2.5:7b")
        )
        val name = field("名称", presets[0].first)
        val base = field("Base URL", presets[0].second)
        val model = field("模型", presets[0].third)
        val key = field("API Key（本地 Ollama 可留空）").apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val presetRow = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            setPadding(0, activity.dpF(4f), 0, activity.dpF(4f))
        }
        presets.forEach { preset ->
            presetRow.addView(android.widget.TextView(activity).apply {
                text = preset.first
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(androidx.core.content.ContextCompat.getColor(activity, cn.olfact.app.R.color.text_secondary))
                setPadding(activity.dpF(10f), activity.dpF(6f), activity.dpF(10f), activity.dpF(6f))
                background = cn.olfact.core.uikit.roundedBg(
                    androidx.core.content.ContextCompat.getColor(activity, cn.olfact.app.R.color.soft), 12f
                )
                setOnClickListener {
                    name.setText(preset.first)
                    base.setText(preset.second)
                    model.setText(preset.third)
                }
            }, android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = activity.dpF(8f) })
        }
        container.addView(presetRow)
        listOf(name, base, model, key).forEach { container.addView(it) }
        val dialog = androidx.appcompat.app.AlertDialog.Builder(activity)
            .setTitle("添加 AI 供应商")
            .setMessage("兼容 OpenAI 接口；远端供应商必须填写 API Key，本机 Ollama / localhost 可留空。")
            .setView(cn.olfact.app.ui.common.ImeInput.scrollWrap(activity, container))
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val providerName = name.text.toString().trim()
                val baseUrl = base.text.toString().trim().trimEnd('/')
                val modelName = model.text.toString().trim()
                if (providerName.isBlank() || baseUrl.isBlank() || modelName.isBlank()) {
                    Nav.toast("名称、Base URL 与模型必填")
                    return@setOnClickListener
                }
                if (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://")) {
                    Nav.toast("Base URL 需以 http:// 或 https:// 开头")
                    return@setOnClickListener
                }
                val rawKey = key.text.toString().trim()
                val aiProvider = AiProvider(
                    id = java.util.UUID.randomUUID().toString(),
                    name = providerName,
                    baseUrl = baseUrl,
                    model = modelName,
                    maxTokens = 4096,
                    enabled = true
                )
                // 远端供应商空 Key 保存等于保存一个仍不可用的当前项：先挡住并留在对话框里补 Key。
                if (aiProvider.requiresApiKey() && rawKey.isEmpty()) {
                    Nav.toast("这个供应商需要 API Key，请填写后再保存（仅本机 Ollama / localhost 可留空）")
                    return@setOnClickListener
                }
                val provider = PanelProvider(
                    id = aiProvider.id,
                    name = providerName,
                    baseUrl = baseUrl,
                    apiKey = rawKey,
                    model = modelName,
                    enabled = true,
                    maxTokens = 4096
                )
                runCatching {
                    if (providers != null) {
                        // 临时存储（测试）：与 AiAdapter.save 等价，配置与 Key 一起写入同一份 ProviderStore。
                        providers.upsert(aiProvider, apiKey = rawKey.ifBlank { null })
                        providers.select(aiProvider.id)
                    } else {
                        val panel = OlfactServices.aiProviders
                        if (panel != null) {
                            // AiAdapter.save 会把非空 apiKey 写入 SecretBox，save 后统一设当前。
                            panel.save(provider)
                            panel.setActive(provider.id)
                        } else {
                            facade.providers.upsert(aiProvider, apiKey = rawKey.ifBlank { null })
                            facade.providers.select(aiProvider.id)
                        }
                    }
                }.onSuccess {
                    dialog.dismiss()
                    Nav.toast("已保存并设为当前供应商")
                    onSaved?.invoke()
                }.onFailure {
                    Nav.toast("保存失败：${it.message ?: "存储错误"}")
                }
            }
        }
        dialog.show()
        cn.olfact.app.ui.common.ImeInput.open(dialog, name)
        return true
    }

    /**
     * 缺 API Key（新装预置 OpenAI / DeepSeek 等但还没填 Key）时的快速配置框：
     * 密码输入框只写入本机 Keystore（[ProviderStore.setApiKey]），说明 Key 属于哪个供应商；
     * 非空校验通过并保存成功后关闭对话框、执行 [onReady] 继续原动作。
     *
     * @param providers 仅测试注入临时存储（可配内存 SecretBox）；生产传 null 时写 [AiFacade] 本机存储。
     * @return true = 已经弹出输入框。
     */
    internal fun promptApiKey(
        activity: ComponentActivity,
        provider: AiProvider,
        onReady: (() -> Unit)? = null,
        providers: ProviderStore? = null,
    ): Boolean {
        val container = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(
                activity.dpF(20f), activity.dpF(8f),
                activity.dpF(20f), activity.dpF(4f)
            )
        }
        val input = android.widget.EditText(activity).apply {
            hint = "API Key"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, activity.dpF(10f), 0, activity.dpF(10f))
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        container.addView(input)
        val dialog = androidx.appcompat.app.AlertDialog.Builder(activity)
            .setTitle("填写 API Key")
            .setMessage(
                "供应商「${provider.name} · ${provider.model}」还没有 API Key。\n" +
                    "Key 只写入本机 Android Keystore 加密存储，不会进入备份或随网页上传。"
            )
            .setView(cn.olfact.app.ui.common.ImeInput.scrollWrap(activity, container))
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .setNeutralButton("管理供应商", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val raw = input.text.toString().trim()
                if (raw.isEmpty()) {
                    Nav.toast("请填写 API Key")
                    return@setOnClickListener
                }
                runCatching {
                    (providers ?: AiFacade.get(activity).providers).setApiKey(provider, raw)
                }.onSuccess {
                    dialog.dismiss()
                    Nav.toast("已保存「${provider.name}」的 API Key")
                    onReady?.invoke()
                }.onFailure {
                    Nav.toast("保存失败：${it.message ?: "存储错误"}")
                }
            }
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                dialog.dismiss()
                Nav.push(cn.olfact.app.ui.settings.pages.AiFragment())
            }
        }
        dialog.show()
        cn.olfact.app.ui.common.ImeInput.open(dialog, input)
        return true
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
