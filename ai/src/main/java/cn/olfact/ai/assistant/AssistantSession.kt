package cn.olfact.ai.assistant

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 本地持久化的一轮会话：只有拿到回答的轮次才会落盘。 */
data class AssistantSessionTurn(
    val prompt: String,
    val answer: String? = null,
)

/**
 * 当前会话的页面上下文（由「AI 总结本页」的长文分块摘要成稿产生）。
 *
 * [title]/[url] 用来校验摘要是否仍属于当前网页：只在地址一致时，后续 CHAT 追问才
 * 优先使用摘要；换了页面就退回原来的正文前 6000 字逻辑，避免把旧页面摘要当依据。
 */
data class AssistantPageSummary(
    val summary: String,
    val title: String? = null,
    val url: String? = null,
)

/** 一次落盘/恢复的会话快照：最近若干轮对话 + 可选的页面摘要上下文。 */
data class AssistantSessionSnapshot(
    val turns: List<AssistantSessionTurn> = emptyList(),
    val summary: AssistantPageSummary? = null,
)

/**
 * 会话摘要上下文与本地持久化的纯逻辑（不依赖 Android）。
 *
 * 两类职责：
 *
 * 1. **长文摘要回灌**：`summaryContext` 把分块摘要成稿（附页面标题/地址）拼成后续追问的
 *    pageContext；`matchesPage` 校验摘要与当前 URL 是否仍是同一页；`maxChars` 与
 *    [AssistantConversation.DEFAULT_MAX_CONTEXT_CHARS] 对齐，超长时截断并留省略号。
 * 2. **会话持久化**：`encode`/`decode` 用一份 JSON 存最近 [MAX_PERSISTED_TURNS] 轮；
 *    `persistable` 过滤无回答的轮次、限制单条回答长度与总字符数，避免 SharedPreferences
 *    无限增长。解码遇到坏 JSON / 缺字段 / 类型不符一律退化为空快照，不崩溃。
 */
object AssistantSession {

    /** 本地持久化保留的最近轮数（user + assistant 记作一轮）。 */
    const val MAX_PERSISTED_TURNS: Int = 8

    /** 单条回答落盘的最大字符数；超长时截断并加省略号。 */
    const val MAX_PERSISTED_ANSWER_CHARS: Int = 8000

    /** 所有轮次（prompt + answer）合计字符上限；超出时丢弃最旧的轮次，最新一轮始终保留。 */
    const val MAX_PERSISTED_TOTAL_CHARS: Int = 32_000

    /** 摘要成稿落盘的最大字符数。 */
    const val MAX_PERSISTED_SUMMARY_CHARS: Int = 6000

    /** 注入给模型的摘要上下文前缀；界面与测试依赖这段固定文案。 */
    const val SUMMARY_CONTEXT_HEADER: String =
        "本页长文摘要（「AI 总结本页」分块总结后的成稿，作为后续追问的页面上下文；摘要未覆盖的细节请如实说明）："

    private const val FORMAT_VERSION = 1
    private const val KEY_VERSION = "version"
    private const val KEY_TURNS = "turns"
    private const val KEY_PROMPT = "prompt"
    private const val KEY_ANSWER = "answer"
    private const val KEY_SUMMARY = "summary"
    private const val KEY_TEXT = "text"
    private const val KEY_TITLE = "title"
    private const val KEY_URL = "url"

    // ------------------------------------------------------------------ 摘要上下文

    /**
     * 摘要是否仍属于当前网页：只比较地址（去掉首尾空白）。两侧都为空时视为同一页
     * （例如标签页快照不可用的会话）；摘要带地址而当前页地址不同/为空时不匹配。
     */
    fun matchesPage(summary: AssistantPageSummary, pageUrl: String?): Boolean =
        summary.url?.trim().orEmpty() == pageUrl?.trim().orEmpty()

    /**
     * 把分块摘要成稿拼成 pageContext，附页面标题/地址（有才加）。
     * 结果总长不超过 [maxChars]（与短文本路径的 6000 字上限一致），截断时用省略号。
     * 摘要为空或上限非正返回 null。
     */
    fun summaryContext(
        summary: AssistantPageSummary,
        maxChars: Int = AssistantConversation.DEFAULT_MAX_CONTEXT_CHARS,
    ): String? {
        val body = summary.summary.trim()
        if (body.isEmpty() || maxChars <= 0) return null
        val head = buildList {
            add(SUMMARY_CONTEXT_HEADER)
            summary.title?.trim()?.takeIf { it.isNotEmpty() }?.let { add("页面标题：$it") }
            summary.url?.trim()?.takeIf { it.isNotEmpty() }?.let { add("页面地址：$it") }
        }.joinToString("\n")
        if (head.length >= maxChars) return head.take(maxChars)
        // head + "\n" 之后剩下的预算全部给摘要正文；预留 1 个字符给截断省略号，
        // normalizeContext 负责不拆代理对，整段结果不会超过 maxChars。
        val budget = maxChars - head.length - 1 - AssistantConversation.TRUNCATED_MARK.length
        if (budget <= 0) return head.take(maxChars)
        val kept = AssistantConversation.normalizeContext(body, budget) ?: return head
        return "$head\n$kept"
    }

    // ------------------------------------------------------------------ 持久化

    /**
     * 落盘前的清洗：只留「有提问且有回答」的轮次，按时间取最近 [MAX_PERSISTED_TURNS] 轮；
     * 单条回答截到 [MAX_PERSISTED_ANSWER_CHARS]；总字符超过 [MAX_PERSISTED_TOTAL_CHARS] 时
     * 从最旧的轮次开始丢，但最新一轮始终保留（与 saved state 的恢复口径一致）。
     */
    fun persistable(snapshot: AssistantSessionSnapshot): AssistantSessionSnapshot {
        val answered = snapshot.turns.filter { it.prompt.isNotBlank() && !it.answer.isNullOrBlank() }
        val limited = answered.takeLast(MAX_PERSISTED_TURNS).map { turn ->
            AssistantSessionTurn(
                prompt = turn.prompt.trim(),
                answer = AssistantConversation.normalizeContext(turn.answer, MAX_PERSISTED_ANSWER_CHARS),
            )
        }
        val kept = ArrayDeque<AssistantSessionTurn>()
        var total = 0
        for (turn in limited.asReversed()) {
            val cost = turn.prompt.length + (turn.answer?.length ?: 0)
            if (kept.isNotEmpty() && total + cost > MAX_PERSISTED_TOTAL_CHARS) break
            kept.addFirst(turn)
            total += cost
        }
        val summary = snapshot.summary?.let { raw ->
            val text = raw.summary.trim()
            if (text.isEmpty()) {
                null
            } else {
                AssistantPageSummary(
                    summary = AssistantConversation.normalizeContext(text, MAX_PERSISTED_SUMMARY_CHARS)!!,
                    title = raw.title?.trim()?.takeIf { it.isNotEmpty() },
                    url = raw.url?.trim()?.takeIf { it.isNotEmpty() },
                )
            }
        }
        return AssistantSessionSnapshot(turns = kept.toList(), summary = summary)
    }

    /** 编码成单行 JSON 字符串（v1）：`{version, turns:[{prompt, answer}], summary:{text,title,url}}`。 */
    fun encode(snapshot: AssistantSessionSnapshot): String {
        val clean = persistable(snapshot)
        return buildJsonObject {
            put(KEY_VERSION, FORMAT_VERSION)
            put(KEY_TURNS, buildJsonArray {
                clean.turns.forEach { turn ->
                    add(buildJsonObject {
                        put(KEY_PROMPT, turn.prompt)
                        turn.answer?.let { put(KEY_ANSWER, it) }
                    })
                }
            })
            clean.summary?.let { summary ->
                put(KEY_SUMMARY, buildJsonObject {
                    put(KEY_TEXT, summary.summary)
                    summary.title?.let { put(KEY_TITLE, it) }
                    summary.url?.let { put(KEY_URL, it) }
                })
            }
        }.toString()
    }

    /**
     * 解码本地会话。任何异常（null、空白、坏 JSON、字段类型不对）都退化为空快照；
     * 单条坏轮次跳过，不影响其它轮次。旧版本缺少 `summary`/`version` 也能读。
     */
    fun decode(raw: String?): AssistantSessionSnapshot {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return AssistantSessionSnapshot()
        val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: return AssistantSessionSnapshot()
        val turns = (root[KEY_TURNS] as? JsonArray).orEmpty().mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val prompt = obj.string(KEY_PROMPT)?.trim().orEmpty()
            if (prompt.isEmpty()) return@mapNotNull null
            AssistantSessionTurn(prompt, obj.string(KEY_ANSWER)?.takeIf { it.isNotBlank() })
        }
        val summaryObject = root[KEY_SUMMARY] as? JsonObject
        val summaryText = summaryObject?.string(KEY_TEXT)?.trim().orEmpty()
        val summary = summaryText.takeIf { it.isNotEmpty() }?.let {
            AssistantPageSummary(
                summary = it,
                title = summaryObject?.string(KEY_TITLE),
                url = summaryObject?.string(KEY_URL),
            )
        }
        return persistable(AssistantSessionSnapshot(turns = turns, summary = summary))
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
