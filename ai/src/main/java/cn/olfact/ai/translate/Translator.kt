package cn.olfact.ai.translate

import cn.olfact.ai.AiProvider
import cn.olfact.ai.ChatMessage
import cn.olfact.ai.ChatParams
import cn.olfact.ai.net.ChatClient
import cn.olfact.ai.summarize.Prompts
import cn.olfact.ai.summarize.TextChunker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/**
 * 划词 / 整页翻译的统一入口。
 * 长文本自动分块（保持段落结构），逐块流式吐译文。
 */
class Translator(
    private val chatClient: ChatClient = ChatClient(),
) {

    /**
     * 逐块流式翻译。
     *
     * @param onTruncated 某个分块以 `finish_reason=length` 结束时回调（正文保留，只提示截断）；
     *   以前这里把 `length` 当失败抛出，长文本翻译在结尾必失败且提示指向不存在的设置项。
     */
    fun translate(
        provider: AiProvider,
        apiKey: String?,
        text: String,
        targetLanguage: String? = null,
        onTruncated: (() -> Unit)? = null,
    ): Flow<String> = flow {
        val target = targetLanguage?.takeIf { it.isNotBlank() } ?: detectTarget(text)
        val chunks = TextChunker.chunk(text, maxChars = MAX_CHUNK_CHARS, overlapChars = 0)
        if (chunks.isEmpty()) return@flow
        chunks.forEachIndexed { index, chunk ->
            if (index > 0) emit("\n\n")
            chatClient
                .stream(
                    provider,
                    apiKey,
                    buildMessages(target, chunk),
                    ChatParams(temperature = 0.2, maxTokens = provider.maxTokens),
                )
                .collect { delta ->
                    if (delta.truncated) onTruncated?.invoke()
                    if (delta.text.isNotEmpty()) emit(delta.text)
                }
        }
    }.flowOn(Dispatchers.IO)

    suspend fun translateText(
        provider: AiProvider,
        apiKey: String?,
        text: String,
        targetLanguage: String? = null,
    ): String = withContext(Dispatchers.IO) {
        val target = targetLanguage?.takeIf { it.isNotBlank() } ?: detectTarget(text)
        val chunks = TextChunker.chunk(text, maxChars = MAX_CHUNK_CHARS, overlapChars = 0)
        val builder = StringBuilder()
        for (chunk in chunks) {
            if (builder.isNotEmpty()) builder.append("\n\n")
            builder.append(
                chatClient.complete(
                    provider,
                    apiKey,
                    buildMessages(target, chunk),
                    ChatParams(temperature = 0.2, maxTokens = provider.maxTokens, stream = false),
                ).trim()
            )
        }
        builder.toString()
    }

    private fun buildMessages(target: String, text: String): List<ChatMessage> = listOf(
        ChatMessage.system(Prompts.translate(target)),
        ChatMessage.user(text),
    )

    /** 中文占多数 → 译成英文；否则译成简体中文。 */
    fun detectTarget(text: String): String {
        if (text.isBlank()) return "简体中文"
        val cjk = text.count { it.code in 0x4E00..0x9FFF }
        val letters = text.count { it.isLetter() }
        return if (letters > 0 && cjk.toDouble() / letters >= 0.3) "English" else "简体中文"
    }

    companion object {
        private const val MAX_CHUNK_CHARS = 3500
    }
}

/** 流式翻译被输出上限截断时的统一提示；保留已收到的译文，但完成态不能伪装成完整结果。 */
const val TRANSLATION_TRUNCATED_NOTICE =
    "达到输出上限，译文可能被截断；可在设置 → AI 供应商调高「最大输出 Tokens」"

fun translationCompletionStatus(truncated: Boolean): String =
    if (truncated) "完成 · $TRANSLATION_TRUNCATED_NOTICE" else "完成 · 可长按复制"

fun translationDisplayText(text: String, truncated: Boolean): String =
    if (truncated) "$text\n\n提示：$TRANSLATION_TRUNCATED_NOTICE" else text
