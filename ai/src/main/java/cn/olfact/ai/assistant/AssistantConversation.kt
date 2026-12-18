package cn.olfact.ai.assistant

import cn.olfact.ai.ChatMessage
import cn.olfact.ai.ChatRole

/**
 * 会话式 AI 助手的上下文拼装。
 *
 * 纯 JVM、无 Android 依赖，便于单测。每次请求都重新拼一份消息列表，顺序固定为：
 *
 * 1. [system] 里的系统提示（供应商自定义提示词 + 本轮任务指令）；
 * 2. 当前网页正文（作为 system 上下文，按 [maxContextChars] 截断）；
 * 3. 历史对话（只保留 user/assistant，最近的 [maxHistoryMessages] 条）；
 * 4. 本轮用户输入。
 *
 * 这样多轮追问时页面正文始终在上下文里，而历史不会无限增长。
 */
object AssistantConversation {

    /** 注入正文的默认上限：约 6k 字符，兼顾上下文长度与主流供应商的 token 限制。 */
    const val DEFAULT_MAX_CONTEXT_CHARS: Int = 6000

    /** 默认保留的历史消息条数（user/assistant 各算一条，约 12 轮）。 */
    const val DEFAULT_MAX_HISTORY_MESSAGES: Int = 24

    /** 正文上下文的系统消息前缀；界面和测试都依赖这段固定文案。 */
    const val CONTEXT_HEADER: String = "当前网页内容（可能被截断，仅作为回答依据）："

    /** 截断标记：正文被裁剪时追加，让模型知道后面还有内容。 */
    const val TRUNCATED_MARK: String = "…"

    /**
     * 归一化网页正文：去掉首尾空白；超长时截到 [maxChars] 并在末尾加上 [TRUNCATED_MARK]。
     * 空内容或 [maxChars] <= 0 返回 null。
     */
    fun normalizeContext(raw: String?, maxChars: Int = DEFAULT_MAX_CONTEXT_CHARS): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || maxChars <= 0) return null
        if (text.length <= maxChars) return text
        // 截断时避免把代理对拆开：high surrogate 结尾就少取一个字符。
        val end = if (text[maxChars - 1].isHighSurrogate()) maxChars - 1 else maxChars
        return text.substring(0, end) + TRUNCATED_MARK
    }

    /**
     * 历史截断：只保留最近的 [maxMessages] 条 user/assistant 消息。
     *
     * - 丢弃空白内容，避免把失败占位消息当成有效历史；
     * - 历史里混进的 system 消息一律丢弃（系统提示由 [build] 统一放在最前面）；
     * - 截断后如果第一条是 assistant（上一轮的用户问题被裁掉了），丢掉它，
     *   保证发给模型的历史以 user 开头，避免部分供应商拒绝或错位。
     */
    fun truncateHistory(
        history: List<ChatMessage>,
        maxMessages: Int = DEFAULT_MAX_HISTORY_MESSAGES,
    ): List<ChatMessage> {
        if (maxMessages <= 0) return emptyList()
        val usable = history.filter {
            (it.role == ChatRole.USER || it.role == ChatRole.ASSISTANT) && it.content.isNotBlank()
        }
        val recent = if (usable.size <= maxMessages) usable else usable.takeLast(maxMessages)
        val firstUser = recent.indexOfFirst { it.role == ChatRole.USER }
        // 没有 user 的历史没有意义（例如只有一条被中断的助手回复），直接不注入。
        if (firstUser < 0) return emptyList()
        return recent.drop(firstUser)
    }

    /**
     * 拼装一次请求的消息列表。
     *
     * @param system 系统提示（供应商自定义提示词、本轮任务指令），空白的会被忽略并保持顺序。
     * @param pageContext 当前网页正文/选中文本，作为 system 上下文注入；空则不注入。
     * @param history 已完成的对话历史（user/assistant），按时间先后排列。
     * @param input 本轮用户输入；空白则不追加（只有快捷动作的请求仍可只带上下文）。
     */
    fun build(
        system: List<String> = emptyList(),
        pageContext: String? = null,
        history: List<ChatMessage> = emptyList(),
        input: String = "",
        maxHistoryMessages: Int = DEFAULT_MAX_HISTORY_MESSAGES,
        maxContextChars: Int = DEFAULT_MAX_CONTEXT_CHARS,
    ): List<ChatMessage> = buildList {
        system.forEach { prompt ->
            val text = prompt.trim()
            if (text.isNotEmpty()) add(ChatMessage.system(text))
        }
        normalizeContext(pageContext, maxContextChars)?.let { context ->
            add(ChatMessage.system(CONTEXT_HEADER + "\n" + context))
        }
        addAll(truncateHistory(history, maxHistoryMessages))
        val user = input.trim()
        if (user.isNotEmpty()) add(ChatMessage.user(user))
    }
}
