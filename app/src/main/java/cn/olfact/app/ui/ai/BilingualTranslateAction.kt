package cn.olfact.app.ui.ai

import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import cn.olfact.ai.ChatMessage
import cn.olfact.ai.ChatParams
import cn.olfact.ai.translate.BilingualInjector
import cn.olfact.app.data.ActiveSurface
import cn.olfact.app.data.AppLog
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.app.nav.Nav
import cn.olfact.core.api.BrowserSurface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import kotlin.coroutines.resume

/**
 * 整页双语对照：把当前网页按段落逐条翻译成简体中文，再通过 [BilingualInjector]
 * 把译文直接插到原文段落后面（不进入 AI 会话页，也不替换现有的「AI 翻译本页」）。
 *
 * 流程（审计 M-A1：`BilingualInjector` 此前零调用）：
 * 1. [AiActions.prepare] 检查供应商/Key，缺配置时弹现有快速配置框，保存后自动继续；
 * 2. 取 [ActiveSurface.current]，用 `collectParagraphsScript` 拿段落数组；
 * 3. 页面已有 `.olfact-bilingual` 时按同一个入口做「清除」切换；
 * 4. 段落上限 60 段 / 12k 字符，超出只翻前 N 段并在 toast 说明；
 * 5. 一次 `chat.complete`（system + 段落 JSON），解析出**同长度**的译文数组；
 * 6. 再校验仍停在原页/原渲染器后注入，toast 插入段数。
 *
 * 失败/边界（无页面、无正文、无网络、供应商报错、输出被截断、模型不听话）都只 toast
 * 并留在原页，不崩溃、不跳会话页。解析、截断、对齐都是本文件里的纯函数，由 JVM 单测覆盖。
 */
object BilingualTranslateAction {

    /** 单次最多翻译的段落数（长页只翻开头这些段）。 */
    internal const val MAX_PARAGRAPHS = 60

    /** 单次请求的段落总字符上限，避免把超长页面整页塞进模型。 */
    internal const val MAX_TOTAL_CHARS = 12_000

    /** 与 [BilingualInjector.collectParagraphsScript] 的默认最小段落长度保持一致。 */
    internal const val MIN_PARAGRAPH_CHARS = 20

    /** 页面里已存在几段双语译文（用于把入口做成「翻译 ↔ 清除」切换）。 */
    internal const val JS_BILINGUAL_COUNT =
        "(function(){return document.querySelectorAll('.olfact-bilingual').length})()"

    /**
     * 模型只输出一个与输入等长的 JSON 字符串数组；不要 Markdown/编号/解释。
     * 明确「第 i 项对应第 i 段」，这样后端才能按顺序插回原文段落（不靠模型编号）。
     */
    internal val SYSTEM_PROMPT = """
        你是网页双语对照翻译引擎。输入是一个 JSON 字符串数组，数组每一项是一段网页正文。
        请把每一项翻译成简体中文，严格要求：
        1. 只输出一个 JSON 字符串数组，长度与输入数组完全相同；
        2. 第 i 项必须是输入第 i 项的译文，顺序不能变、不能合并、不能拆分、不能漏项；
        3. 不要输出编号、Markdown 代码围栏、解释、前后缀或任何数组之外的文字；
        4. 保留原文中的专有名词、产品名、人名、代码、URL 与数字；
        5. 输入项本身已经是简体中文时，原样返回该项。
    """.trimIndent()

    // ---------------------------------------------------------------- 文案

    internal const val TOAST_SETTING_OFF = "已在设置里关闭「整页翻译」"
    internal const val TOAST_NO_PAGE = "当前没有打开的网页"
    internal const val TOAST_NO_PARAGRAPHS = "没有读取到可翻译的正文段落，请等待页面加载完成后重试"
    internal const val TOAST_CLEARED = "已清除双语对照"
    internal const val TOAST_PARAGRAPH_LIMIT = "页面较长，仅翻译前 60 段"
    internal const val TOAST_CHAR_LIMIT_PREFIX = "正文过长，仅翻译前 "
    internal const val TOAST_PARTIAL_PREFIX = "部分段落未返回译文（"
    internal const val TOAST_NOT_ALIGNABLE = "模型未返回可对齐的译文"
    internal const val TOAST_INSERTED_PREFIX = "已插入 "
    internal const val TOAST_INSERTED_SUFFIX = " 段双语译文"
    internal const val TOAST_NOT_INSERTED = "未能插入译文，页面可能已刷新，请重试"
    internal const val TOAST_PAGE_CHANGED = "页面已切换，未插入双语译文"
    internal const val TOAST_BUSY = "正在进行整页双语翻译，请稍候"
    internal const val TOAST_FAILED_PREFIX = "双语翻译失败："

    /** `evaluateJavascript` 回调超时：渲染器卡死时不把用户挂在“正在翻译”。 */
    private const val JS_TIMEOUT_MS = 4_000L

    /** 同一时间只允许一个整页翻译任务（重复点击不叠加请求）。 */
    @Volatile
    private var running: Job? = null

    // ---------------------------------------------------------------- 入口流程

    /** 入口：浏览器 AI 悬浮按钮弹层 / 工具箱 AI 工具组都会走到这里。 */
    fun openBilingual(activity: ComponentActivity) {
        if (!AppSettings.get(K.AI_TRANSLATE)) {
            Nav.toast(TOAST_SETTING_OFF)
            return
        }
        // 同一时间只允许一个任务：进行中的请求不叠加（避免重复注入/重复计费）。
        if (running?.isActive == true) {
            Nav.toast(TOAST_BUSY)
            return
        }
        // 缺供应商/缺 Key：沿用现有的快速配置对话框，保存成功后通过 onReady 继续原动作。
        val ready = AiActions.prepare(activity, onReady = { openBilingual(activity) }) ?: return
        val surface = ActiveSurface.current
        if (surface == null) {
            Nav.toast(TOAST_NO_PAGE)
            return
        }
        val entryUrl = surface.url().orEmpty()
        if (entryUrl.isBlank()) {
            Nav.toast(TOAST_NO_PAGE)
            return
        }
        val job = activity.lifecycleScope.launch {
            try {
                translateAndInject(activity, surface, entryUrl, ready)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                // 无网络 / 供应商报错 / 输出上限截断（ChatClient 对 length 直接抛错）都落到这里：
                // 只提示原因，留在原页，不打开会话页。
                Nav.toast(TOAST_FAILED_PREFIX + (failure.message ?: "网络错误"))
            }
        }
        running = job
        job.invokeOnCompletion { if (running === job) running = null }
    }

    private suspend fun translateAndInject(
        activity: ComponentActivity,
        surface: BrowserSurface,
        entryUrl: String,
        ready: AiActions.Ready,
    ) {
        // 再次点同一入口 = 清除：页面上已有 .olfact-bilingual 就不重复翻译。
        if (awaitJsInt(surface, JS_BILINGUAL_COUNT) > 0) {
            awaitJs(surface, BilingualInjector.clearScript())
            Nav.toast(TOAST_CLEARED)
            return
        }
        val collected = parseParagraphs(
            awaitJs(surface, BilingualInjector.collectParagraphsScript(MIN_PARAGRAPH_CHARS))
        )
        if (collected.isEmpty()) {
            Nav.toast(TOAST_NO_PARAGRAPHS)
            return
        }
        // 段落/字符上限：超出只翻前 N 段，先提示用户，再去请求模型。
        val selection = selectParagraphs(collected)
        if (selection.paragraphs.isEmpty()) {
            Nav.toast(TOAST_NO_PARAGRAPHS)
            return
        }
        limitNotice(selection)?.let { Nav.toast(it) }
        if (!pageStillCurrent(activity, surface, entryUrl)) {
            Nav.toast(TOAST_PAGE_CHANGED)
            return
        }
        // 整页翻译是长请求（弱网/长文 10–60 秒）：发出请求前给一句反馈，
        // 否则菜单收起后页面毫无变化，用户会以为没点上而重复点。
        Nav.toast("正在整页双语翻译，请稍候…")

        val response = withContext(Dispatchers.IO) {
            ready.facade.chat.complete(
                ready.provider,
                ready.apiKey,
                listOf(
                    ChatMessage.system(SYSTEM_PROMPT),
                    ChatMessage.user(jsonArrayOf(selection.paragraphs)),
                ),
                ChatParams(
                    temperature = 0.2,
                    maxTokens = ready.provider.maxTokens,
                    stream = false,
                ),
            )
        }
        // 请求期间用户可能返回/换页/切标签：旧页的译文不能插到新页上。
        if (!pageStillCurrent(activity, surface, entryUrl)) {
            Nav.toast(TOAST_PAGE_CHANGED)
            return
        }

        val parsed = parseTranslations(response, selection.paragraphs.size)
        if (parsed == null) {
            Nav.toast(TOAST_NOT_ALIGNABLE)
            return
        }
        val aligned = alignTranslations(parsed, selection.paragraphs.size)
        if (aligned.translations.isEmpty()) {
            Nav.toast(TOAST_NOT_ALIGNABLE)
            return
        }
        if (aligned.partial) Nav.toast(partialNotice(aligned))

        val inserted = awaitJsInt(
            surface,
            BilingualInjector.applyTranslationsScript(jsSafeJson(jsonArrayOf(aligned.translations))),
        )
        if (inserted > 0) {
            AppLog.i("bilingual", "整页双语对照：插入 $inserted 段（页面共 ${selection.total} 段）")
            Nav.toast(insertedNotice(inserted))
        } else {
            Nav.toast(TOAST_NOT_INSERTED)
        }
    }

    /**
     * 注入前的页面校验：Activity 还活着、仍是同一个前台渲染器、地址没变。
     *
     * 不用 [AiActions.entryStillCurrent] 是因为工具箱入口是从覆盖层打开的
     * （`Nav.current()` 是工具箱而不是浏览器），但底下仍是同一个网页渲染器，
     * 这里只需要「同一 surface + 同一 URL」。
     */
    internal fun pageStillCurrent(
        activity: ComponentActivity,
        surface: BrowserSurface,
        entryUrl: String,
    ): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        if (ActiveSurface.current !== surface) return false
        val currentUrl = surface.url().orEmpty()
        if (entryUrl.isNotBlank() && currentUrl.isNotBlank() && currentUrl != entryUrl) return false
        return true
    }

    // ---------------------------------------------------------------- 段落解析/上限（纯函数）

    /** 把 `collectParagraphsScript` 回传的 JSON 数组转成非空段落列表；解析失败按空处理。 */
    internal fun parseParagraphs(rawJson: String): List<String> {
        if (rawJson.isBlank()) return emptyList()
        val array = runCatching { JSONArray(rawJson) }.getOrNull() ?: return emptyList()
        val out = ArrayList<String>(array.length())
        for (index in 0 until array.length()) {
            val value = array.opt(index) as? String ?: continue
            val text = value.trim()
            if (text.isNotEmpty()) out += text
        }
        return out
    }

    internal enum class TruncationReason { NONE, PARAGRAPH_LIMIT, CHAR_LIMIT }

    internal data class ParagraphSelection(
        val paragraphs: List<String>,
        /** 页面收集到的原始段落数（含被上限丢掉的）。 */
        val total: Int,
        val reason: TruncationReason,
    ) {
        val truncated: Boolean get() = reason != TruncationReason.NONE
    }

    /**
     * 段落上限：最多 60 段、总字符 12k。只保留**连续前缀**——注入端按顺序把译文插回
     * 前 N 个段落，跳过中间任何一段都会让后面的译文错位，所以到上限就整体截断。
     */
    internal fun selectParagraphs(
        paragraphs: List<String>,
        maxParagraphs: Int = MAX_PARAGRAPHS,
        maxChars: Int = MAX_TOTAL_CHARS,
    ): ParagraphSelection {
        val cleaned = paragraphs.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) {
            return ParagraphSelection(emptyList(), 0, TruncationReason.NONE)
        }
        val capped = cleaned.take(maxParagraphs)
        val selected = ArrayList<String>(capped.size)
        var chars = 0
        var charLimited = false
        for (paragraph in capped) {
            if (selected.isNotEmpty() && chars + paragraph.length > maxChars) {
                charLimited = true
                break
            }
            if (selected.isEmpty() && paragraph.length > maxChars) {
                // 极端情况：第一段就超过预算。截短这一段也要给出译文，否则整页无法翻译。
                selected += paragraph.substring(0, maxChars)
                chars = maxChars
                charLimited = true
                break
            }
            selected += paragraph
            chars += paragraph.length
        }
        val reason = when {
            charLimited -> TruncationReason.CHAR_LIMIT
            cleaned.size > maxParagraphs -> TruncationReason.PARAGRAPH_LIMIT
            else -> TruncationReason.NONE
        }
        return ParagraphSelection(selected, cleaned.size, reason)
    }

    /** 截断提示：段数超限按需求固定说「仅翻译前 60 段」；字符超限按实际段数说明。 */
    internal fun limitNotice(selection: ParagraphSelection): String? = when (selection.reason) {
        TruncationReason.NONE -> null
        TruncationReason.PARAGRAPH_LIMIT -> TOAST_PARAGRAPH_LIMIT
        TruncationReason.CHAR_LIMIT -> TOAST_CHAR_LIMIT_PREFIX + selection.paragraphs.size + " 段"
    }

    // ---------------------------------------------------------------- 响应解析/对齐（纯函数）

    /** 模型返回的译文数组；[viaFallback] 表示走了「按行拆分」兜底（模型没按 JSON 输出）。 */
    internal data class TranslationParse(
        val translations: List<String>,
        val viaFallback: Boolean,
        /** 响应里能看到的槽位数（含空串/被截掉的项），用于诊断实际只回了多少。 */
        val slots: Int,
    )

    internal data class AlignedTranslations(
        val translations: List<String>,
        val alignedCount: Int,
        val paragraphCount: Int,
    ) {
        val missing: Int get() = (paragraphCount - alignedCount).coerceAtLeast(0)
        val partial: Boolean get() = missing > 0
    }

    /**
     * 解析模型响应成译文列表；无法对齐时返回 null。
     *
     * 顺序：先取第一个 `[` 到最后一个 `]` 交给 [JSONArray]（模型爱在前后加解释/Markdown 围栏）；
     * 失败再按行拆分（过滤空行、编号、Markdown 围栏）。JSON 数组里的空串视为「这一段没译文」，
     * 从该位置起停止对齐——**绝不跳过去继续用后面的译文**，否则插回页面会整体错位。
     */
    internal fun parseTranslations(raw: String, expected: Int): TranslationParse? {
        if (expected <= 0) return null
        val text = raw.trim()
        if (text.isEmpty()) return null

        val json = extractJsonArray(text)
        if (json != null) {
            val array = runCatching { JSONArray(json) }.getOrNull()
            if (array != null) {
                val slots = array.length()
                val out = ArrayList<String>(minOf(slots, expected))
                for (index in 0 until minOf(slots, expected)) {
                    val translated = (array.opt(index) as? String)?.trim().orEmpty()
                    if (translated.isEmpty()) break
                    out += translated
                }
                // 合法 JSON 但全是空串/非字符串：模型返回了不可用内容，不再拿原文去按行猜。
                if (out.isEmpty()) return null
                return TranslationParse(out, viaFallback = false, slots = slots)
            }
        }

        val lines = splitTranslationLines(text)
        // 兜底只接受「行数足够」的响应：模型道歉/解释只有一两行时，不能把道歉当译文插进第一段。
        if (lines.size < expected) return null
        return TranslationParse(lines.take(expected), viaFallback = true, slots = lines.size)
    }

    /** 取响应里第一个 `[` 到最后一个 `]`，把模型夹在数组前后的客套话/代码围栏丢掉。 */
    internal fun extractJsonArray(raw: String): String? {
        val start = raw.indexOf('[')
        if (start < 0) return null
        val end = raw.lastIndexOf(']')
        if (end <= start) return null
        return raw.substring(start, end + 1)
    }

    /** 模型没按 JSON 输出时的兜底：一行一段，过滤空行、编号、列表符号与 Markdown 围栏。 */
    internal fun splitTranslationLines(raw: String): List<String> {
        val out = ArrayList<String>()
        for (rawLine in raw.lineSequence()) {
            var line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("```")) continue
            if (line == "[" || line == "]" || line == "],") continue
            line = stripListMarkers(line).trim()
            // 逐行拼接的残缺数组标记行不是译文（完整 JSON 会先被 JSONArray 解析走）。
            if (line.startsWith("[") && line.endsWith("]")) continue
            // 先去掉行尾逗号，再脱掉 JSON 数组元素行的引号（模型常见的「一行一项」非严格 JSON）。
            line = line.trimEnd(',', '，').trim()
            if (line.length >= 2 && line.startsWith("\"") && line.endsWith("\"")) {
                line = line.substring(1, line.length - 1).trim()
            }
            line = line.trimEnd(',', '，').trim()
            if (line.isEmpty()) continue
            out += line
        }
        return out
    }

    /** 把解析结果截到段落长度：只注入能按顺序对齐的前 N 段。 */
    internal fun alignTranslations(parsed: TranslationParse, paragraphCount: Int): AlignedTranslations {
        val count = minOf(parsed.translations.size, paragraphCount).coerceAtLeast(0)
        return AlignedTranslations(parsed.translations.take(count), count, paragraphCount)
    }

    internal fun partialNotice(aligned: AlignedTranslations): String =
        TOAST_PARTIAL_PREFIX + aligned.alignedCount + "/" + aligned.paragraphCount + "）"

    internal fun insertedNotice(count: Int): String =
        TOAST_INSERTED_PREFIX + count + TOAST_INSERTED_SUFFIX

    private val LIST_MARKER = Regex("""^(?:[-*•]\s+|\d{1,3}[.)、:：]\s*)""")

    private fun stripListMarkers(line: String): String {
        var text = line
        while (true) {
            val next = LIST_MARKER.replaceFirst(text, "").trimStart()
            if (next == text) return text
            text = next
        }
    }

    // ---------------------------------------------------------------- JS / JSON 辅助

    private fun jsonArrayOf(values: List<String>): String = JSONArray(values).toString()

    /** JSON 里的 U+2028/U+2029 在旧 WebView 的 JS 字符串字面量里会被当换行，转成转义序列。 */
    private fun jsSafeJson(json: String): String =
        json.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")

    private suspend fun awaitJs(surface: BrowserSurface, script: String): String =
        withTimeoutOrNull(JS_TIMEOUT_MS) { awaitJsRaw(surface, script) } ?: ""

    private suspend fun awaitJsInt(surface: BrowserSurface, script: String): Int =
        awaitJs(surface, script).trim().toDoubleOrNull()?.toInt() ?: 0

    private suspend fun awaitJsRaw(surface: BrowserSurface, script: String): String =
        suspendCancellableCoroutine { continuation ->
            try {
                surface.evaluateJavascript(script) { raw ->
                    if (continuation.isActive) continuation.resume(AiActions.unquote(raw))
                }
            } catch (_: Throwable) {
                if (continuation.isActive) continuation.resume("")
            }
        }
}
