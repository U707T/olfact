package cn.olfact.app.ui.ai

import cn.olfact.ai.AiProvider
import cn.olfact.ai.assistant.AssistantConversation
import cn.olfact.ai.summarize.Article
import cn.olfact.ai.summarize.SummarizeParams
import cn.olfact.ai.summarize.SummaryEvent
import cn.olfact.ai.summarize.WebSummarizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow

/**
 * 长文分块摘要的 UI 回调：由 [AiAssistantFragment.runLongSummary] 里的匿名实现落到会话卡片上
 * （进度写状态行、增量追加正文）。单测用记录型假实现，不依赖 Android。
 */
internal interface LongSummaryHost {
    /** 进度文案（如「分段摘要 2/5」），写卡片状态行。 */
    fun onProgress(status: String)

    /** 成稿的流式增量，直接追加到卡片正文。 */
    fun onDelta(delta: String)
}

/**
 * 一次分块摘要的终态。
 *
 * [LongSummaryOutcome.Completed.answer] 已经是「首轮答案」的最终文本：`Done.result.markdown`，
 * 被输出上限截断时末尾追加 [LongSummaryController.TRUNCATED_NOTICE]。**不再把它发回模型做二次总结**。
 */
internal sealed interface LongSummaryOutcome {
    data class Completed(val answer: String, val truncated: Boolean) : LongSummaryOutcome

    /** [status] 是可直接显示的状态行文案（已含「失败：」前缀）；[LongSummaryController.retryable] 为 true。 */
    data class Failed(val status: String) : LongSummaryOutcome
}

/**
 * 「AI 总结本页」的长文分块路径（审计 M-A3：`WebSummarizer` 此前全仓零调用）。
 *
 * 现状：会话只把正文前 [AssistantConversation.DEFAULT_MAX_CONTEXT_CHARS]（6000）字注入模型，
 * 长文后半段直接丢掉。这里的做法是：
 *
 * 1. 只有 [AiMode.SUMMARY] 且正文超过 6000 字才走本路径；短文本/翻译/追问完全保持原逻辑；
 * 2. 复用 [WebSummarizer]：先逐块压要点（`Progress`），再合并成稿（`Delta` 流式）；
 * 3. `Done.markdown` 直接作为首轮 assistant 答案（**不再请求一次模型**），`truncated` 时补提示；
 * 4. `Failed` 变成可重试的失败态，不抛给界面崩溃；取消（`CancellationException`）原样传播，
 *    沿用 Fragment 的 `job`/`lifecycleScope` 取消语义。
 *
 * 本类是纯 JVM 的（除 [AiAssistantFragment] 传进来的回调外不碰 Android），阈值、进度文案、
 * 成稿拼接、失败状态、`Done` 处理与取消传播都由 `LongSummaryControllerTest` 覆盖。
 *
 * @param chunkChars 分块大小，默认与短文本路径的 6000 字上下文上限一致。
 * @param summarize 摘要实现（生产是 [WebSummarizer]）；单测注入 fake `Flow`，不联网。
 */
internal class LongSummaryController(
    private val chunkChars: Int = AssistantConversation.DEFAULT_MAX_CONTEXT_CHARS,
    private val summarize: (
        provider: AiProvider,
        apiKey: String?,
        article: Article,
        params: SummarizeParams,
    ) -> Flow<SummaryEvent> = { provider, apiKey, article, params ->
        WebSummarizer().summarize(provider, apiKey, article, params)
    },
) {

    /**
     * 分块路径的判定：只有「AI 总结本页」且正文（去首尾空白后）**超过** [threshold] 才走。
     *
     * 边界是严格大于：正好 6000 字仍走原来的单轮会话，与 [AssistantConversation] 的截断上限对齐；
     * CHAT / TRANSLATE_PAGE / TRANSLATE_SELECTION 一律不走（翻译和问答仍只带前 6000 字）。
     */
    fun needsChunkedSummary(
        task: AiMode,
        context: String?,
        threshold: Int = AssistantConversation.DEFAULT_MAX_CONTEXT_CHARS,
    ): Boolean = task == AiMode.SUMMARY && (context?.trim()?.length ?: 0) > threshold

    /**
     * 跑一次分块摘要并收集事件。
     *
     * 成功返回 [LongSummaryOutcome.Completed]；任何失败（`Failed` 事件、流抛错、没有
     * `Done` 或成稿为空）返回 [LongSummaryOutcome.Failed]；取消原样抛出，交给调用方的
     * `job?.cancel()` / `lifecycleScope` 收尾（保留已流出的部分正文）。
     */
    suspend fun run(
        provider: AiProvider,
        apiKey: String?,
        article: Article,
        host: LongSummaryHost,
    ): LongSummaryOutcome {
        var answer: String? = null
        var truncated = false
        var inputTruncated = false
        var chunkCount = 0
        var failure: String? = null
        try {
            summarize(
                provider,
                apiKey,
                article,
                SummarizeParams(
                    language = SUMMARY_LANGUAGE,
                    maxBullets = MAX_BULLETS,
                    chunkChars = chunkChars,
                    maxChunks = MAX_CHUNKS
                ),
            )
                .collect { event ->
                    when (event) {
                        is SummaryEvent.Progress -> host.onProgress(progressText(event))
                        is SummaryEvent.Delta -> if (event.text.isNotEmpty()) host.onDelta(event.text)
                        is SummaryEvent.Done -> {
                            truncated = event.result.truncated
                            inputTruncated = event.result.inputTruncated
                            chunkCount = event.result.chunkCount
                            answer = composeAnswer(event.result.markdown, truncated, inputTruncated, chunkCount)
                        }

                        is SummaryEvent.Failed -> failure = failureStatus(event.error)
                    }
                }
        } catch (cancelled: CancellationException) {
            // 用户返回/切页/停止：让上层 finally 清理，绝不吞掉取消。
            throw cancelled
        } catch (failure1: Throwable) {
            return LongSummaryOutcome.Failed(failureStatus(failure1))
        }
        failure?.let { return LongSummaryOutcome.Failed(it) }
        val finalText = answer?.takeIf { it.isNotBlank() }
            ?: return LongSummaryOutcome.Failed(MISSING_RESULT_STATUS)
        return LongSummaryOutcome.Completed(finalText, truncated)
    }

    companion object {
        /** 进入分块路径时状态行的初始文案（第一个 Progress 到达前）。 */
        const val START_STATUS = "长文分块摘要…"

        /** 成稿写完后的状态行：明确告知后续追问会以这份摘要作为页面上下文。 */
        const val SUMMARY_CONTEXT_READY_STATUS = "长文摘要完成 · 后续追问将以此摘要为页面上下文"

        /** 成稿被供应商输出上限截断时追加在末尾的提示。 */
        const val TRUNCATED_NOTICE = "（输出被模型上限截断）"

        /** 输入正文超过 [MAX_CHUNKS] 块时的提示；不同网页块数不同，文案动态拼接。 */
        const val INPUT_TRUNCATED_PREFIX = "（原文过长，仅总结前 "
        const val INPUT_TRUNCATED_SUFFIX = " 个分块）"

        /** 流正常结束但没有可用成稿。 */
        const val MISSING_RESULT_STATUS = "失败：摘要没有返回结果"

        private const val STAGE_CHUNK = "分段摘要"
        private const val FAILED_PREFIX = "失败："
        private const val DEFAULT_ERROR = "网络错误"

        /** 与短文本路径的 `Prompts.directSummary("中文", 8)` 对齐：长文最终也是不超过 8 条要点。 */
        private const val SUMMARY_LANGUAGE = "中文"
        private const val MAX_BULLETS = 8
        private const val MAX_CHUNKS = 12

        /**
         * 进度文案：分块阶段显示「分段摘要 2/5」；单块总结/合并成稿显示「合并成稿…」这类不带
         * 计数的文案（合并阶段的 index/total 表示块数，显示成 5/5 会被误读）。
         */
        fun progressText(progress: SummaryEvent.Progress): String =
            if (progress.stage == STAGE_CHUNK && progress.total > 1) {
                "$STAGE_CHUNK ${progress.index}/${progress.total}"
            } else {
                progress.stage + "…"
            }

        /**
         * 首轮答案：`Done.markdown` 原样（去首尾空白）；[truncated] 时在末尾补
         * [TRUNCATED_NOTICE]，避免摘要被输出上限截断却显示「完成」。
         */
        fun composeAnswer(
            markdown: String,
            truncated: Boolean,
            inputTruncated: Boolean = false,
            chunkCount: Int = 0
        ): String {
            val body = markdown.trim()
            val notices = buildList {
                if (inputTruncated && chunkCount > 0) {
                    add(INPUT_TRUNCATED_PREFIX + chunkCount + INPUT_TRUNCATED_SUFFIX)
                }
                if (truncated) add(TRUNCATED_NOTICE)
            }
            return when {
                notices.isEmpty() -> body
                body.isEmpty() -> notices.joinToString("\n\n")
                else -> body + "\n\n" + notices.joinToString("\n\n")
            }
        }

        /** 失败状态行文案；异常没有 message 时退化为「网络错误」，不显示空原因。 */
        fun failureStatus(error: Throwable?): String =
            FAILED_PREFIX + (error?.message?.takeIf { it.isNotBlank() } ?: DEFAULT_ERROR)

        /** 只有失败态给「重试」按钮；[LongSummaryOutcome.Completed] 已是首轮答案，重试没有意义。 */
        fun retryable(outcome: LongSummaryOutcome): Boolean = outcome is LongSummaryOutcome.Failed
    }
}
