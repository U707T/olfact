package cn.olfact.app.ui.player

import android.os.Handler
import android.os.Looper
import cn.olfact.app.data.AppLog
import cn.olfact.core.api.MediaItem
import cn.olfact.player.MediaInfo
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * 嗅探结果的 HLS 时长补齐（P1-5）。
 *
 * Web 的 ResponseProbe 已统一补 MIME / 普通文件大小，本层不再为 MP4、音频等重复 HEAD/Range。
 * 仅对仍缺时长的 HLS GET 前 256KB，按 `#EXTINF` 汇总。
 *
 * 全部异步、最多 2 个并发且有界队列；进行中与完成 TTL 都去重。关闭或总开关代次失效后，
 * 排队任务直接丢弃，运行中的网络结果也不得再写回。请求带嗅探到的 UA/Referer/Cookie。
 */
internal object MediaInfoProbe {

    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val READ_TIMEOUT_MS = 8_000
    private const val HLS_READ_LIMIT = 256 * 1024
    private const val MAX_QUEUE = 32

    private val executor = ThreadPoolExecutor(
        2, 2, 30L, TimeUnit.SECONDS,
        LinkedBlockingQueue(MAX_QUEUE),
        { runnable -> Thread(runnable, "olfact-media-probe").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy(),
    ).apply { allowCoreThreadTimeOut(true) }
    private val gate = MediaProbeGate()
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var enabled = true
    @Volatile private var closed = false

    /**
     * 补齐 [item] 缺失的 HLS 时长，成功后写回 [SnifferFeed]。
     *
     * @return true = 已排队探测；false = 不需要、重复、TTL 内已尝试、队列满或已关闭。
     * 既有签名保持不变；总开关变化由 SnifferControl/渲染器调用 syncEnabled 同步。
     */
    fun enrich(item: MediaItem): Boolean {
        if (closed || !enabled || !needsSnifferHlsProbe(item)) return false
        val claim = gate.start(item.url) ?: return false
        return try {
            executor.execute {
                if (closed || !enabled || !gate.isCurrent(claim)) return@execute
                var durationMs = MediaInfo.TIME_UNSET
                runCatching { durationMs = probeHlsDuration(item.url, item.headers) }
                    .onFailure { AppLog.d("sniff", "探测媒体信息失败：${it.message}") }
                val completed = gate.finish(claim)
                if (completed && durationMs > 0L) {
                    mainHandler.post {
                        // finish 后、主线程写回前也可能发生关闭/代次切换。
                        if (!closed && enabled && gate.isCurrentGeneration(claim.generation)) {
                            SnifferFeed.applyMetadata(
                                url = item.url,
                                pageUrl = item.pageUrl,
                                durationMs = durationMs.takeIf { it > 0L },
                                contentLength = null,
                            )
                        }
                    }
                }
            }
            true
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            gate.cancel(claim)
            false
        }
    }

    /** 总开关关闭：清队列、完成缓存和旧代次；运行中的网络返回后也不得写回。 */
    fun syncEnabled(on: Boolean) {
        if (closed) return
        enabled = on
        if (on) return
        gate.invalidate()
        executor.queue.clear()
    }

    /** 渲染器/模块释放：永久关闭，不响应之后的 enrich 或旧任务回调。 */
    fun close() {
        if (closed) return
        closed = true
        enabled = false
        gate.invalidate()
        executor.shutdownNow()
    }

    private fun probeHlsDuration(url: String, headers: Map<String, String>): Long {
        val connection = open(url, headers) ?: return MediaInfo.TIME_UNSET
        return try {
            connection.requestMethod = "GET"
            connection.setRequestProperty("Range", "bytes=0-${HLS_READ_LIMIT - 1}")
            connection.connect()
            if (connection.responseCode !in 200..299) return MediaInfo.TIME_UNSET
            val text = connection.inputStream.use { stream ->
                stream.readNBytesCompat(HLS_READ_LIMIT).toString(Charsets.UTF_8)
            }
            MediaInfo.hlsDurationMs(text)
        } catch (error: Exception) {
            AppLog.d("sniff", "HLS 时长探测失败：${error.message}")
            MediaInfo.TIME_UNSET
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    private fun open(url: String, headers: Map<String, String>): HttpURLConnection? = runCatching {
        (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            useCaches = false
            setRequestProperty("Accept", "*/*")
            headers.forEach { (key, value) ->
                if (key.isNotBlank() && value.isNotBlank()) setRequestProperty(key, value)
            }
            // 部分站点按 UA 拒绝空 UA 请求。
            if (headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                setRequestProperty("User-Agent", DEFAULT_UA)
            }
        }
    }.getOrNull()

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val buffer = ByteArray(limit)
        var total = 0
        while (total < limit) {
            val read = read(buffer, total, limit - total)
            if (read <= 0) break
            total += read
        }
        return buffer.copyOf(total)
    }

    private const val DEFAULT_UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36"
}
