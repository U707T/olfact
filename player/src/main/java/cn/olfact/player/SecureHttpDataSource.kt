package cn.olfact.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.HttpDataSource.HttpDataSourceException
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.URL

/**
 * 逐跳剥离敏感头的 [HttpDataSource]。
 *
 * 为什么不用 `DefaultHttpDataSource`：开启 `setAllowCrossProtocolRedirects(true)` 后，它在
 * **单次 open 内部自己跟随重定向**，并且每一跳都原样套用 `DataSpec.httpRequestHeaders`。
 * 防盗链站点把 m3u8/分片 302 到第三方 CDN 时，Media3 没有逐跳回调钩子，会话 Cookie 就会
 * 被发到 CDN 域。Media3 的默认实现（关掉跨协议重定向）把重定向交给平台 HttpURLConnection，
 * 行为同样依赖实现细节；这里显式做逐跳判定，行为可读、可解释。
 *
 * 口径与下载链路 `download/util/Http.execute` 一致：
 * - 默认只发非敏感头；Cookie/Authorization 由 [MediaItemFactory] 的 ResolvingDataSource
 *   **只对与媒体 URL 同源的资源**附加到 DataSpec；
 * - 每次 3xx 比较 origin，跨源立即剥离敏感头，且之后**不会**因跳回原域而恢复；
 * - 只处理 GET（媒体播放/字幕/密钥都是 GET），Range 语义与 DefaultHttpDataSource 一致；
 * - 允许跨协议重定向（http→https），每跳仍做 origin 判定。
 *
 * 未覆盖：`dataSpec.httpBody`（POST）不发送；Media3 播放链路不会走到。
 */
@androidx.annotation.OptIn(UnstableApi::class)
class SecureHttpDataSource private constructor(
    private val userAgent: String?,
    private val connectTimeoutMs: Int,
    private val readTimeoutMs: Int,
    defaultHeaders: Map<String, String>,
) : BaseDataSource(/* isNetwork = */ true), HttpDataSource {

    private val defaultHeaders: Map<String, String> = LinkedHashMap(defaultHeaders)
    private val requestProperties = HttpDataSource.RequestProperties()

    private var currentUri: Uri? = null
    private var currentDataSpec: DataSpec? = null
    private var connection: HttpURLConnection? = null
    private var responseStream: InputStream? = null
    private var responseCode = -1
    private var responseHeaders: Map<String, List<String>> = emptyMap()
    private var bytesToRead = LENGTH_UNSET
    private var bytesRead = 0L
    private var started = false
    private var strictBodyLength = false
    /** 同一资源在此前响应中已经确认过的总长；只在源实例内复用，跨资源不复用。 */
    private var knownTotal: Long? = null
    private var knownTotalKey: String? = null

    override fun getUri(): Uri? = currentUri

    override fun getResponseCode(): Int = responseCode

    override fun getResponseHeaders(): Map<String, List<String>> = responseHeaders

    override fun setRequestProperty(name: String, value: String) {
        requestProperties.set(name, value)
    }

    override fun clearRequestProperty(name: String) {
        requestProperties.remove(name)
    }

    override fun clearAllRequestProperties() {
        requestProperties.clear()
    }

    override fun open(dataSpec: DataSpec): Long {
        resetState()
        currentDataSpec = dataSpec
        currentUri = dataSpec.uri
        transferInitializing(dataSpec)
        try {
            val connected = followRedirects(dataSpec)
            connection = connected.connection
            responseCode = connected.responseCode
            responseHeaders = headerFieldsOf(connected.connection)
            currentUri = Uri.parse(connected.url.toString())

            if (responseCode < 200 || responseCode > 299) {
                if (responseCode == 416) {
                    val documentSize = parseUnsatisfiedRange(
                        connected.connection.getHeaderField("Content-Range")
                    )
                    if (documentSize != LENGTH_UNSET && dataSpec.position == documentSize) {
                        started = true
                        transferStarted(dataSpec)
                        return if (dataSpec.length != LENGTH_UNSET) dataSpec.length else 0L
                    }
                }
                val errorBody = runCatching { readErrorBody(connected.connection) }
                    .getOrDefault(ByteArray(0))
                throw HttpDataSource.InvalidResponseCodeException(
                    responseCode,
                    connected.connection.responseMessage,
                    null,
                    responseHeaders,
                    dataSpec,
                    errorBody,
                )
            }

            val resourceKey = resourceKey(dataSpec)
            val bytesToSkip = if (responseCode == 200 && dataSpec.position != 0L) dataSpec.position else 0L
            val partialRange = if (responseCode == 206) {
                // 206 的 Content-Range/Content-Length 必须与本次请求精确一致；
                // position=0 也不例外，Media3 会直接采用这里的长度和字节边界。
                validatePartialContent(connected.connection, dataSpec, resourceKey).also {
                    strictBodyLength = true
                    rememberTotal(resourceKey, it.total)
                }
            } else {
                null
            }
            bytesToRead = when {
                partialRange != null -> partialRange.length
                dataSpec.length != LENGTH_UNSET -> dataSpec.length
                else -> {
                    val total = parseContentLength(connected.connection.getHeaderField("Content-Length"))
                    if (total != LENGTH_UNSET) (total - bytesToSkip).coerceAtLeast(0L)
                    else LENGTH_UNSET
                }
            }
            responseStream = connected.connection.inputStream
            started = true
            transferStarted(dataSpec)
            skipFully(bytesToSkip, dataSpec)
            if (responseCode == 200) {
                val total = parseContentLength(connected.connection.getHeaderField("Content-Length"))
                if (total >= 0L) rememberTotal(resourceKey, total)
            }
            return bytesToRead
        } catch (e: HttpDataSourceException) {
            closeConnectionQuietly()
            throw e
        } catch (e: IOException) {
            closeConnectionQuietly()
            throw HttpDataSourceException.createForIOException(e, dataSpec, HttpDataSourceException.TYPE_OPEN)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val dataSpec = currentDataSpec
        try {
            val maxLength = if (bytesToRead == LENGTH_UNSET) {
                length
            } else {
                minOf(length.toLong(), bytesToRead - bytesRead).toInt()
            }
            if (maxLength == 0) return C.RESULT_END_OF_INPUT
            val read = responseStream?.read(buffer, offset, maxLength) ?: C.RESULT_END_OF_INPUT
            if (read == -1) {
                if (strictBodyLength && bytesToRead != LENGTH_UNSET && bytesRead < bytesToRead) {
                    throw IOException("206 响应正文提前结束：预期 $bytesToRead 字节，实际 $bytesRead")
                }
                return C.RESULT_END_OF_INPUT
            }
            bytesRead += read
            bytesTransferred(read)
            return read
        } catch (e: IOException) {
            if (dataSpec == null) throw e
            throw HttpDataSourceException.createForIOException(e, dataSpec, HttpDataSourceException.TYPE_READ)
        }
    }

    override fun close() {
        val dataSpec = currentDataSpec
        val stream = responseStream
        responseStream = null
        try {
            stream?.close()
        } catch (e: IOException) {
            if (dataSpec != null) {
                throw HttpDataSourceException.createForIOException(e, dataSpec, HttpDataSourceException.TYPE_CLOSE)
            }
        } finally {
            connection?.disconnect()
            connection = null
            if (started) {
                started = false
                transferEnded()
            }
            currentDataSpec = null
            currentUri = null
            responseCode = -1
            responseHeaders = emptyMap()
            bytesToRead = LENGTH_UNSET
            bytesRead = 0L
            strictBodyLength = false
        }
    }

    // ---------- 内部 ----------

    private class Connected(
        val connection: HttpURLConnection,
        val url: URL,
        val responseCode: Int,
    )

    /**
     * 手动跟随重定向。每一跳都基于 [PlaybackRequestHeaders.headersAfterRedirect] 重新计算
     * 可发送的请求头：跨 origin 即剥离敏感头，之后一直保持剥离。
     */
    private fun followRedirects(dataSpec: DataSpec): Connected {
        var url = try {
            URL(dataSpec.uri.toString())
        } catch (e: MalformedURLException) {
            throw HttpDataSourceException(
                e,
                dataSpec,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                HttpDataSourceException.TYPE_OPEN,
            )
        }
        var headers = initialHeaders(dataSpec)
        var redirects = 0
        while (true) {
            val current = openConnection(url)
            try {
                applyRequestHeaders(current, headers)
                current.connect()
                val code = current.responseCode
                val location = if (code in REDIRECT_CODES) current.getHeaderField("Location") else null
                if (location == null) return Connected(current, url, code)
                if (redirects++ >= MAX_REDIRECTS) {
                    current.disconnect()
                    throw HttpDataSourceException(
                        "重定向次数过多",
                        dataSpec,
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                        HttpDataSourceException.TYPE_OPEN,
                    )
                }
                val next = try {
                    URL(url, location)
                } catch (e: MalformedURLException) {
                    throw HttpDataSourceException(
                        e,
                        dataSpec,
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                        HttpDataSourceException.TYPE_OPEN,
                    )
                }
                val protocol = next.protocol.lowercase()
                if (protocol != "http" && protocol != "https") {
                    throw HttpDataSourceException(
                        "不支持的重定向协议：$protocol",
                        dataSpec,
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                        HttpDataSourceException.TYPE_OPEN,
                    )
                }
                headers = PlaybackRequestHeaders.headersAfterRedirect(
                    headers = headers,
                    fromUrl = url.toString(),
                    toUrl = next.toString(),
                )
                current.disconnect()
                url = next
            } catch (e: IOException) {
                current.disconnect()
                throw e
            }
        }
    }

    private fun openConnection(url: URL): HttpURLConnection =
        (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            instanceFollowRedirects = false
            requestMethod = "GET"
        }

    private fun initialHeaders(dataSpec: DataSpec): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        headers.putAll(defaultHeaders)
        headers.putAll(requestProperties.getSnapshot())
        dataSpec.httpRequestHeaders.forEach { (name, value) ->
            if (name.isNotBlank() && value.isNotBlank()) headers[name] = value
        }
        return headers
    }

    private fun applyRequestHeaders(connection: HttpURLConnection, headers: Map<String, String>) {
        headers.forEach { (name, value) ->
            if (name.isNotBlank() && value.isNotBlank()) connection.setRequestProperty(name, value)
        }
        if (!userAgent.isNullOrBlank()) connection.setRequestProperty("User-Agent", userAgent)
        // 显式要求不压缩：Range/Content-Length 语义保持简单，避免 gzip 与 seek 组合出错。
        connection.setRequestProperty("Accept-Encoding", "identity")
        val dataSpec = currentDataSpec ?: return
        val range = buildRangeHeader(dataSpec.position, dataSpec.length)
        if (range != null) connection.setRequestProperty("Range", range)
    }

    private fun skipFully(bytesToSkip: Long, dataSpec: DataSpec) {
        if (bytesToSkip == 0L) return
        val buffer = ByteArray(4096)
        var remaining = bytesToSkip
        while (remaining > 0L) {
            if (Thread.currentThread().isInterrupted) {
                throw HttpDataSourceException(
                    InterruptedIOException(),
                    dataSpec,
                    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                    HttpDataSourceException.TYPE_OPEN,
                )
            }
            val read = responseStream?.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt()) ?: -1
            if (read == -1) {
                throw HttpDataSourceException(
                    dataSpec,
                    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                    HttpDataSourceException.TYPE_OPEN,
                )
            }
            remaining -= read
            bytesTransferred(read)
        }
    }

    private fun validatePartialContent(
        connection: HttpURLConnection,
        dataSpec: DataSpec,
        resourceKey: String,
    ): ContentRange {
        val raw = connection.getHeaderField("Content-Range")
        val range = parseContentRange(raw) ?: throw IOException(
            if (raw.isNullOrBlank()) "206 响应缺少 Content-Range" else "206 响应 Content-Range 无效：$raw"
        )
        if (range.start != dataSpec.position) {
            throw IOException("206 响应起点 ${range.start} 与请求 ${dataSpec.position} 不一致")
        }
        val known = knownTotalFor(resourceKey)
        if (known != null) {
            if (range.total == null) throw IOException("206 响应缺少此前已确认的总长 $known")
            if (range.total != known) throw IOException("206 响应总长 ${range.total} 与已确认总长 $known 不一致")
        }
        val requestedEnd = if (dataSpec.length == LENGTH_UNSET) {
            null
        } else if (dataSpec.length <= 0L) {
            throw IOException("206 响应不应出现在长度为 ${dataSpec.length} 的请求中")
        } else if (dataSpec.position > Long.MAX_VALUE - (dataSpec.length - 1)) {
            Long.MAX_VALUE
        } else {
            dataSpec.position + dataSpec.length - 1
        }
        val total = range.total ?: known
        val expectedEnd = when {
            // 未指定长度表示请求 position 到资源末尾；已知总长时必须正好到 total-1。
            requestedEnd == null -> total?.let { it - 1 }
            // 请求可能越过资源末尾，合法的 206 会在末尾截断。
            total != null -> minOf(requestedEnd, total - 1)
            else -> requestedEnd
        }
        if (expectedEnd != null && range.end != expectedEnd) {
            throw IOException("206 响应结束位置 ${range.end} 与预期 $expectedEnd 不一致")
        }
        for (rawLength in contentLengthValues(connection)) {
            val contentLength = rawLength.trim().toLongOrNull()
            if (contentLength == null || contentLength < 0L) {
                throw IOException("206 响应 Content-Length 无效：$rawLength")
            }
            if (contentLength != range.length) {
                throw IOException("206 响应 Content-Length $contentLength 与字节范围长度 ${range.length} 不一致")
            }
        }
        return range
    }

    private fun contentLengthValues(connection: HttpURLConnection): List<String> =
        connection.headerFields?.entries
            ?.filter { it.key?.equals("Content-Length", ignoreCase = true) == true }
            ?.flatMap { it.value.orEmpty() }
            .orEmpty()

    private fun resourceKey(dataSpec: DataSpec): String =
        dataSpec.key?.takeIf { it.isNotBlank() } ?: dataSpec.uri.toString()

    private fun rememberTotal(resourceKey: String, total: Long?) {
        if (total == null) return
        knownTotalKey = resourceKey
        knownTotal = total
    }

    private fun knownTotalFor(resourceKey: String): Long? =
        knownTotal?.takeIf { knownTotalKey == resourceKey }

    private class ContentRange(
        val start: Long,
        val end: Long,
        val total: Long?,
    ) {
        /** 已经由 [parseContentRange] 保证不会溢出。 */
        val length: Long get() = end - start + 1L
    }

    private fun closeConnectionQuietly() {
        runCatching { responseStream?.close() }
        responseStream = null
        runCatching { connection?.disconnect() }
        connection = null
    }

    private fun resetState() {
        runCatching { responseStream?.close() }
        runCatching { connection?.disconnect() }
        responseStream = null
        connection = null
        if (started) {
            started = false
            runCatching { transferEnded() }
        }
        currentDataSpec = null
        currentUri = null
        responseCode = -1
        responseHeaders = emptyMap()
        bytesToRead = LENGTH_UNSET
        bytesRead = 0L
        strictBodyLength = false
    }

    private fun headerFieldsOf(connection: HttpURLConnection): Map<String, List<String>> {
        val fields = connection.headerFields ?: return emptyMap()
        val out = LinkedHashMap<String, List<String>>(fields.size)
        for ((name, values) in fields) {
            if (name != null) out[name] = values ?: emptyList()
        }
        return out
    }

    private fun readErrorBody(connection: HttpURLConnection): ByteArray {
        val stream = connection.errorStream ?: return ByteArray(0)
        return stream.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            var total = 0
            while (total < MAX_ERROR_BYTES) {
                val read = input.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                total += read
            }
            out.toByteArray()
        }
    }

    /** Media3 的 Range 语义：position=0 且长度未知时不带 Range。 */
    private fun buildRangeHeader(position: Long, length: Long): String? {
        if (position == 0L && length == LENGTH_UNSET) return null
        return if (length == LENGTH_UNSET) {
            "bytes=$position-"
        } else {
            "bytes=$position-${position + length - 1}"
        }
    }

    private fun parseContentLength(raw: String?): Long =
        raw?.trim()?.toLongOrNull() ?: LENGTH_UNSET

    /** `Content-Range: bytes start-end/total`；格式、顺序或总长不自洽时返回 null。 */
    private fun parseContentRange(raw: String?): ContentRange? {
        val match = CONTENT_RANGE.matchEntire(raw.orEmpty().trim()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        if (end < start) return null
        // end-start+1 溢出（只有 start=0、end=Long.MAX_VALUE）视为非法。
        if (start == 0L && end == Long.MAX_VALUE) return null
        val totalText = match.groupValues[3]
        val total = if (totalText == "*") {
            null
        } else {
            totalText.toLongOrNull() ?: return null
        }
        if (total != null && total <= end) return null
        return ContentRange(start, end, total)
    }

    /** `Content-Range: bytes *\/N`（416 响应）→ N；解析失败返回 [C.LENGTH_UNSET]。 */
    private fun parseUnsatisfiedRange(raw: String?): Long {
        val match = UNSATISFIED_RANGE.matchEntire(raw.orEmpty().trim()) ?: return LENGTH_UNSET
        return match.groupValues[1].toLongOrNull() ?: LENGTH_UNSET
    }

    /** 数据源工厂：默认头只应包含非敏感头，敏感头由调用方按资源同源判定后放进 DataSpec。 */
    class Factory(
        private val userAgent: String?,
        private val connectTimeoutMs: Int,
        private val readTimeoutMs: Int,
        private val defaultHeaders: Map<String, String> = emptyMap(),
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            SecureHttpDataSource(userAgent, connectTimeoutMs, readTimeoutMs, defaultHeaders)
    }

    companion object {
        /** Media3 的 `C.LENGTH_UNSET` 是 Int；这里统一转成 Long 比较，避免 Kotlin 混型报错。 */
        private val LENGTH_UNSET: Long = C.LENGTH_UNSET.toLong()
        private const val MAX_REDIRECTS = 20
        private const val MAX_ERROR_BYTES = 16 * 1024
        private val REDIRECT_CODES = setOf(300, 301, 302, 303, 307, 308)
        private val CONTENT_RANGE = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)
        private val UNSATISFIED_RANGE = Regex("""bytes\s+\*/(\d+)""")
    }
}
