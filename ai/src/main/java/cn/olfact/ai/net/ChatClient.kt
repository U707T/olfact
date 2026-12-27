package cn.olfact.ai.net

import cn.olfact.ai.AiProvider
import cn.olfact.ai.ChatDelta
import cn.olfact.ai.ChatMessage
import cn.olfact.ai.ChatParams
import cn.olfact.ai.TokenUsage
import cn.olfact.ai.error.AiError
import cn.olfact.ai.error.AiErrorMapper
import cn.olfact.core.net.AppDns
import cn.olfact.core.network.requireAtMost
import cn.olfact.core.network.withCancellableResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.util.concurrent.TimeUnit

/** OpenAI-compatible SSE and non-streaming requests. Only retry before any result text. */
class ChatClient(
    private val client: OkHttpClient = defaultClient(),
    /** Backoff wait, injectable for tests; the default [delay] follows the caller's coroutine. */
    private val retryDelay: suspend (Long) -> Unit = { delay(it) },
) {

    fun stream(
        provider: AiProvider,
        apiKey: String?,
        messages: List<ChatMessage>,
        params: ChatParams = ChatParams(
            temperature = provider.temperature,
            maxTokens = provider.maxTokens,
            topP = provider.topP,
        ),
        /** 首字之前的瞬时失败是否重试；测活（[ModelProbe]）传 false，避免重试掩盖失败或扭曲延迟。 */
        allowRetry: Boolean = true,
    ): Flow<ChatDelta> = channelFlow {
        var sentText = false
        var retries = 0L
        while (true) {
            try {
                val request = buildRequest(provider, apiKey, OpenAiWire.requestBody(provider, messages, params, stream = true))
                client.newCall(request).withCancellableResponse { response ->
                    checkHttp(response)
                    val source = response.body.source()
                    val framer = SseFramer()
                    var hasText = false
                    var finish: String? = null

                    suspend fun accept(event: SseEvent): Boolean {
                        val data = event.data.trim()
                        if (data == "[DONE]") return true
                        if (data.isEmpty()) return false
                        OpenAiWire.parseError(data)?.let { throw AiError.Unknown(it) }
                        val delta = OpenAiWire.parseChunk(data) ?: return false
                        if (delta.text.isNotBlank()) hasText = true
                        delta.finishReason?.let { finish = it }
                        send(delta.copy(done = false))
                        if (delta.text.isNotEmpty()) sentText = true
                        return false
                    }

                    var done = false
                    while (!done) {
                        currentCoroutineContext().ensureActive()
                        if (source.exhausted()) {
                            done = framer.end()?.let { accept(it) } == true
                            break
                        }
                        val newline = source.indexOf('\n'.code.toByte(), 0, MAX_SSE_LINE_BYTES + 1)
                        val line = if (newline >= 0) {
                            source.readUtf8LineStrict(MAX_SSE_LINE_BYTES)
                        } else {
                            if (source.request(MAX_SSE_LINE_BYTES + 1)) throw AiError.Unknown("AI 响应单行过大")
                            source.readUtf8()
                        }
                        val event = framer.feedLine(line) ?: continue
                        done = accept(event)
                    }
                    if (!done && finish == null) throw AiError.Network("AI 响应意外中断，请重试")
                    // `length` 不是失败：服务端已把能给的正文流完，只是被输出上限截断。
                    // 抛出会丢掉已收到的内容并提示用户去一个不存在的入口调参（现在设置页有了）。
                    checkFinish(finish, allowTruncated = true)
                    if (!hasText) throw AiError.Unknown("服务端返回了空内容")
                    send(ChatDelta(done = true, finishReason = finish, truncated = finish == "length"))
                }
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                val error = AiErrorMapper.fromThrowable(e)
                if (!canRetry(error, retries, producedContent = sentText, allowRetry = allowRetry)) {
                    // Signal failure through the channel so an in-flight delta is not cancelled.
                    close(error)
                    break
                }
                awaitRetry(++retries)
            }
        }
    }.buffer(0)

    /** 一次性返回（用于分块摘要等中间步骤）。 */
    suspend fun complete(
        provider: AiProvider,
        apiKey: String?,
        messages: List<ChatMessage>,
        params: ChatParams = ChatParams(
            temperature = provider.temperature,
            maxTokens = provider.maxTokens,
            topP = provider.topP,
            stream = false,
        ),
    ): String {
        var retries = 0L
        while (true) {
            try {
                val request = buildRequest(provider, apiKey, OpenAiWire.requestBody(provider, messages, params, stream = false))
                return client.newCall(request).withCancellableResponse { response ->
                    checkHttp(response)
                    val body = response.body.requireAtMost(MAX_COMPLETION_BYTES).string()
                    OpenAiWire.parseError(body)?.let { throw AiError.Unknown(it) }
                    // 非流式没有"保留已收到内容"的语义，截断必须让调用方知道（否则摘要会静默缺尾）。
                    checkFinish(OpenAiWire.parseCompletionFinishReason(body), allowTruncated = false)
                    OpenAiWire.parseCompletion(body)?.takeIf { it.isNotBlank() }
                        ?: throw AiError.Unknown("服务端返回了空内容")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                val error = AiErrorMapper.fromThrowable(e)
                // 非流式在完整响应校验通过后才返回正文，抛错时调用方还没有可消费内容。
                if (!canRetry(error, retries, producedContent = false)) throw error
                awaitRetry(++retries)
                currentCoroutineContext().ensureActive()
            }
        }
    }

    /** Retry only transient failures, with a bounded number of retries. */
    private fun canRetry(
        error: AiError,
        retries: Long,
        producedContent: Boolean,
        allowRetry: Boolean = true,
    ): Boolean =
        allowRetry && !producedContent && retries < MAX_RETRIES && AiErrorMapper.isRetryable(error)

    /**
     * 拉取 OpenAI 兼容模型列表：`GET {base}/models`，解析 `data[].id`。
     * 不重试；HTTP 错误按 [AiErrorMapper] 映射，返回空列表表示服务端没有给出可用模型。
     */
    suspend fun listModels(provider: AiProvider, apiKey: String?): List<String> {
        try {
            val request = buildGetRequest(provider, apiKey, provider.modelsEndpoint())
            return client.newCall(request).withCancellableResponse { response ->
                checkHttp(response)
                val body = response.body.requireAtMost(MAX_MODELS_BYTES).string()
                OpenAiWire.parseError(body)?.let { throw AiError.Unknown(it) }
                OpenAiWire.parseModelIds(body)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw AiErrorMapper.fromThrowable(e)
        }
    }

    /** 1st retry waits 900 ms, 2nd 1800 ms; cancellation of the wait propagates to the caller. */
    private suspend fun awaitRetry(retryNumber: Long) {
        retryDelay(RETRY_BASE_MS shl (retryNumber - 1).toInt())
    }

    private fun checkHttp(response: Response) {
        if (response.isSuccessful) return
        val errorBody = response.peekBody(MAX_ERROR_BYTES).string()
        throw AiErrorMapper.fromHttp(response.code, errorBody)
    }

    private fun checkFinish(reason: String?, allowTruncated: Boolean) {
        when (reason) {
            "length" -> if (!allowTruncated) {
                throw AiError.Unknown("结果达到供应商输出上限，请在设置 → AI 供应商中调高「最大输出 Tokens」后重试")
            }
            "content_filter" -> throw AiError.Unknown("供应商过滤了部分输出，无法取得完整结果")
        }
    }

    private fun buildRequest(provider: AiProvider, apiKey: String?, body: String): Request {
        val builder = Request.Builder()
            .url(provider.endpoint())
            .post(body.toRequestBody(JSON))
        authorize(builder, provider, apiKey)
        return builder.build()
    }

    private fun buildGetRequest(provider: AiProvider, apiKey: String?, url: String): Request {
        val builder = Request.Builder().url(url).get()
        authorize(builder, provider, apiKey)
        return builder.build()
    }

    private fun authorize(builder: Request.Builder, provider: AiProvider, apiKey: String?) {
        if (!provider.enabled) throw AiError.ProviderNotConfigured("供应商「${provider.name}」已禁用")
        val key = apiKey?.takeIf { it.isNotBlank() }
        if (key == null && provider.requiresApiKey()) {
            throw AiError.ProviderNotConfigured("供应商「${provider.name}」还没填 API Key")
        }
        key?.let { builder.header("Authorization", "Bearer $it") }
        provider.extraHeaders.forEach { (name, value) -> builder.header(name, value) }
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private const val MAX_RETRIES = 2L
        private const val RETRY_BASE_MS = 900L
        private const val MAX_ERROR_BYTES = 16L * 1024
        private const val MAX_SSE_LINE_BYTES = 1024L * 1024
        private const val MAX_COMPLETION_BYTES = 4L * 1024 * 1024
        private const val MAX_MODELS_BYTES = 2L * 1024 * 1024

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .dns(AppDns)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(true)
            .build()

        fun mergeUsage(current: TokenUsage?, incoming: TokenUsage?): TokenUsage? = incoming ?: current
    }
}
