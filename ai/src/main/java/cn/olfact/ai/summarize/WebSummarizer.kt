package cn.olfact.ai.summarize

import cn.olfact.ai.AiProvider
import cn.olfact.ai.ChatMessage
import cn.olfact.ai.TokenUsage
import cn.olfact.ai.net.ChatClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

data class SummarizeParams(
    val language: String = "中文",
    val maxBullets: Int = 7,
    val chunkChars: Int = 6000,
    /** 单次最多处理的分块数；超长网页只总结前 N 块，避免几十次串行请求。 */
    val maxChunks: Int = 12,
    /** 分块摘要阶段并发数；太大容易被限流。 */
    val chunkConcurrency: Int = 1,
)

data class SummaryResult(
    val title: String,
    val markdown: String,
    val chunkCount: Int,
    val usage: TokenUsage? = null,
    val article: Article? = null,
    /** 输入正文超过 [SummarizeParams.maxChunks] 被截断（不是输出截断）。 */
    val inputTruncated: Boolean = false,
    /** 成稿被供应商输出上限（`finish_reason=length`）截断：界面不能显示"完成"了事。 */
    val truncated: Boolean = false,
) {
    val bullets: List<String>
        get() = markdown.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("- ") }
            .map { it.removePrefix("- ").trim() }
            .filter { it.isNotEmpty() }
            .toList()
}

sealed interface SummaryEvent {
    data class Progress(val stage: String, val index: Int, val total: Int) : SummaryEvent

    /** 最终成稿的流式增量（可直接追加到卡片上）。 */
    data class Delta(val text: String) : SummaryEvent

    data class Done(val result: SummaryResult) : SummaryEvent

    data class Failed(val error: Throwable) : SummaryEvent
}

/**
 * 网页总结：Readability 抽正文 → 分块 → 逐块摘要 → 合并成稿（流式）。
 * 短文章直接单次流式；长文章先并发（默认串行）压成要点，再合成，避免超上下文。
 */
class WebSummarizer(
    private val chatClient: ChatClient = ChatClient(),
) {

    fun summarize(
        provider: AiProvider,
        apiKey: String?,
        article: Article,
        params: SummarizeParams = SummarizeParams(),
    ): Flow<SummaryEvent> = flow {
        try {
            val text = article.text.trim()
            if (text.isEmpty()) {
                emit(SummaryEvent.Failed(IllegalArgumentException("这个页面没有抽到正文")))
                return@flow
            }

            val allChunks = TextChunker.chunk(text, params.chunkChars)
            val inputTruncated = allChunks.size > params.maxChunks.coerceAtLeast(1)
            val chunks = if (inputTruncated) allChunks.take(params.maxChunks.coerceAtLeast(1)) else allChunks
            val system = provider.systemPrompt?.takeIf { it.isNotBlank() }

            if (chunks.size <= 1) {
                emit(SummaryEvent.Progress("总结中", 1, 1))
                val messages = buildList {
                    system?.let { add(ChatMessage.system(it)) }
                    add(ChatMessage.system(Prompts.directSummary(params.language, params.maxBullets)))
                    add(ChatMessage.user(chunks.single()))
                }
                val result = streamFinal(provider, apiKey, messages) { text ->
                    emit(SummaryEvent.Delta(text))
                }
                emit(
                    SummaryEvent.Done(
                        SummaryResult(
                            title = article.title,
                            markdown = result.text,
                            chunkCount = 1,
                            usage = result.usage,
                            article = article,
                            inputTruncated = inputTruncated,
                            truncated = result.truncated,
                        )
                    )
                )
                return@flow
            }

            val partials = ArrayList<String>(chunks.size)
            var usage: TokenUsage? = null
            for ((index, chunk) in chunks.withIndex()) {
                emit(SummaryEvent.Progress("分段摘要", index + 1, chunks.size))
                val messages = buildList {
                    system?.let { add(ChatMessage.system(it)) }
                    add(ChatMessage.user(Prompts.chunkSummary(index + 1, chunks.size, params.language)))
                    add(ChatMessage.user(chunk))
                }
                val content = withContext(Dispatchers.IO) {
                    chatClient.complete(
                        provider,
                        apiKey,
                        messages,
                        cn.olfact.ai.ChatParams(
                            temperature = 0.2,
                            // 与截断错误中建议调整的供应商设置一致，不能另设不可调整的 800 上限。
                            maxTokens = provider.maxTokens,
                            topP = 1.0,
                            stream = false,
                        ),
                    )
                }
                partials += content.trim()
            }

            emit(SummaryEvent.Progress("合并成稿", chunks.size, chunks.size))
            val messages = buildList {
                system?.let { add(ChatMessage.system(it)) }
                add(ChatMessage.system(Prompts.finalSummary(params.language, params.maxBullets)))
                add(ChatMessage.user(partials.joinToString("\n\n")))
            }
            val finalResult = streamFinal(provider, apiKey, messages) { text ->
                emit(SummaryEvent.Delta(text))
            }
            usage = finalResult.usage
            emit(
                SummaryEvent.Done(
                    SummaryResult(
                        title = article.title,
                        markdown = finalResult.text,
                        chunkCount = chunks.size,
                        usage = usage,
                        article = article,
                        inputTruncated = inputTruncated,
                        truncated = finalResult.truncated,
                    )
                )
            )
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (t: Throwable) {
            emit(SummaryEvent.Failed(t))
        }
    }.flowOn(Dispatchers.IO)

    private class FinalText(
        val text: String,
        val usage: TokenUsage?,
        val truncated: Boolean,
    )

    private suspend fun streamFinal(
        provider: AiProvider,
        apiKey: String?,
        messages: List<ChatMessage>,
        onDelta: suspend (String) -> Unit,
    ): FinalText {
        val builder = StringBuilder()
        var usage: TokenUsage? = null
        // `finish_reason=length` 在 ChatClient 里已转成 delta.truncated（不抛错、保留正文），
        // 这里必须把标记带回结果：否则长文章/低 maxTokens 时摘要会在句中截断却显示"完成"。
        var truncated = false
        chatClient
            .stream(
                provider,
                apiKey,
                messages,
                cn.olfact.ai.ChatParams(temperature = 0.3, maxTokens = provider.maxTokens),
            )
            .collect { delta ->
                if (delta.text.isNotEmpty()) {
                    builder.append(delta.text)
                    onDelta(delta.text)
                }
                if (delta.usage != null) usage = delta.usage
                if (delta.truncated) truncated = true
            }
        return FinalText(builder.toString().trim(), usage, truncated)
    }
}
