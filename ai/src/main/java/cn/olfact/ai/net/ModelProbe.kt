package cn.olfact.ai.net

import cn.olfact.ai.AiProvider
import cn.olfact.ai.ChatMessage
import cn.olfact.ai.error.AiError
import cn.olfact.ai.error.AiErrorMapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withTimeout

/** 一次连通性测试的结果：首字用时（无正文前为 null）、完整用时与回传文本。 */
data class ModelProbeResult(
    val firstTokenMs: Long?,
    val totalMs: Long,
    val reply: String,
)

/**
 * AI 供应商连通性测试：用测试提示词发一次流式请求，统计首字用时与完整用时。
 *
 * - 只测一次，不走 [ChatClient] 的瞬时失败重试，避免重试掩盖失败或扭曲延迟；
 * - 整体超时、流式响应没有正文（空流）都按失败抛出 [AiError]；
 * - HTTP/网络错误沿用 [AiErrorMapper]，消息可直接展示给用户。
 *
 * 调用方主动取消（离开页面等）时按 [CancellationException] 继续抛出；
 * 只有 [probe] 的超时到点才转成 [AiError.Timeout]。
 */
class ModelProbe(
    private val chat: ChatClient,
    /** 纳秒时钟；单测可注入固定步进的假时钟，默认 [System.nanoTime]。 */
    private val clock: () -> Long = { System.nanoTime() },
    private val defaultTimeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {

    suspend fun probe(
        provider: AiProvider,
        apiKey: String?,
        prompt: String = DEFAULT_PROMPT,
        timeoutMs: Long = defaultTimeoutMs,
    ): ModelProbeResult {
        val started = clock()
        var firstTokenMs: Long? = null
        val reply = StringBuilder()
        try {
            withTimeout(timeoutMs) {
                chat.stream(
                    provider = provider,
                    apiKey = apiKey,
                    messages = listOf(ChatMessage.user(prompt.trim().ifBlank { DEFAULT_PROMPT })),
                    allowRetry = false,
                ).collect { delta ->
                    // 结束帧/usage 帧没有正文，不计入首字；首个有内容的增量才算首字。
                    if (delta.done || delta.text.isEmpty()) return@collect
                    if (firstTokenMs == null) firstTokenMs = elapsedSince(started)
                    reply.append(delta.text)
                }
            }
        } catch (e: TimeoutCancellationException) {
            throw AiError.Timeout("连通性测试超时（${timeoutMs} ms 内没有完成响应）")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw AiErrorMapper.fromThrowable(e)
        }
        if (reply.isEmpty()) throw AiError.Unknown("服务端返回了空内容")
        return ModelProbeResult(
            firstTokenMs = firstTokenMs,
            totalMs = elapsedSince(started),
            reply = reply.toString(),
        )
    }

    private fun elapsedSince(started: Long): Long =
        ((clock() - started) / 1_000_000L).coerceAtLeast(0L)

    companion object {
        const val DEFAULT_PROMPT = "你好"
        const val DEFAULT_TIMEOUT_MS = 20_000L
    }
}
