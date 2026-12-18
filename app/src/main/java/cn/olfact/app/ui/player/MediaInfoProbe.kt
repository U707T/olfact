package cn.olfact.app.ui.player

import android.os.Handler
import android.os.Looper
import cn.olfact.app.data.AppLog
import cn.olfact.core.api.MediaItem
import cn.olfact.core.api.MediaType
import cn.olfact.player.MediaInfo
import cn.olfact.player.MediaKind
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * 嗅探结果的「时长 / 大小」补齐（P1-5）。
 *
 * 嗅探层只能拿到 URL 与部分响应头，时长/大小往往为空：
 * - **HLS**：GET 前 256KB 的 m3u8，按 `#EXTINF` 汇总总时长（[MediaInfo.hlsDurationMs]）；
 * - **MP4/进度式**：先 HEAD 取 `Content-Length`，被拒再发 `Range: bytes=0-0` 读
 *   `Content-Range` 的总量。
 *
 * 全部异步、最多 2 个并发、失败静默（拿不到就不显示，不阻塞嗅探也不弹错误）。
 * 请求会带嗅探到的 UA/Referer/Cookie，否则防盗链站点直接 403。
 */
internal object MediaInfoProbe {

    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val READ_TIMEOUT_MS = 8_000

    /** m3u8 只读前 256KB：够覆盖几千个分片的超长列表。 */
    private const val HLS_READ_LIMIT = 256 * 1024

    private val executor = Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "olfact-media-probe").apply { isDaemon = true }
    }
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * 补齐 [item] 缺失的时长/大小，成功后写回 [SnifferFeed]。
     *
     * @return true = 已排队探测；false = 不需要探测（已有数据/不是可探测类型/正在探测）。
     */
    fun enrich(item: MediaItem): Boolean {
        val needDuration = MediaInfo.needsDurationProbe(item.durationMs)
        val needSize = MediaInfo.needsSizeProbe(item.contentLength)
        if (!needDuration && !needSize) return false
        if (item.type == MediaType.OTHER) return false
        val url = item.url
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) {
            return false
        }
        if (!inFlight.add(url)) return false
        // 在内存里先标记正在探测有「时长或大小」的条目，避免同一页反复探测。
        executor.execute {
            var durationMs = MediaInfo.TIME_UNSET
            var contentLength = MediaInfo.TIME_UNSET
            runCatching {
                val kind = MediaKind.detect(url, item.mimeType)
                if (kind == MediaKind.HLS) {
                    if (needDuration) durationMs = probeHlsDuration(url, item.headers)
                } else if (needSize) {
                    contentLength = probeSize(url, item.headers)
                }
            }.onFailure { AppLog.d("sniff", "探测媒体信息失败：${it.message}") }
            inFlight.remove(url)
            if (durationMs > 0L || contentLength > 0L) {
                mainHandler.post {
                    SnifferFeed.applyMetadata(
                        url = url,
                        pageUrl = item.pageUrl,
                        durationMs = durationMs.takeIf { it > 0L },
                        contentLength = contentLength.takeIf { it > 0L },
                    )
                }
            }
        }
        return true
    }

    private fun probeHlsDuration(url: String, headers: Map<String, String>): Long {
        val connection = open(url, headers) ?: return MediaInfo.TIME_UNSET
        return try {
            connection.requestMethod = "GET"
            connection.setRequestProperty("Range", "bytes=0-$HLS_READ_LIMIT")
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

    private fun probeSize(url: String, headers: Map<String, String>): Long {
        // 先 HEAD：多数 CDN 支持，代价最小。
        val head = open(url, headers)?.let { connection ->
            try {
                connection.requestMethod = "HEAD"
                connection.connect()
                if (connection.responseCode in 200..299) {
                    MediaInfo.contentLengthOf(
                        connection.getHeaderField("Content-Length"),
                        connection.getHeaderField("Content-Range")
                    )
                } else {
                    MediaInfo.TIME_UNSET
                }
            } catch (error: Exception) {
                AppLog.d("sniff", "HEAD 探测失败：${error.message}")
                MediaInfo.TIME_UNSET
            } finally {
                runCatching { connection.disconnect() }
            }
        } ?: MediaInfo.TIME_UNSET
        if (head > 0L) return head
        // HEAD 被拒 / 没有长度：用 1 字节 Range 读 Content-Range 的总量。
        val ranged = open(url, headers) ?: return MediaInfo.TIME_UNSET
        return try {
            ranged.requestMethod = "GET"
            ranged.setRequestProperty("Range", "bytes=0-0")
            ranged.connect()
            if (ranged.responseCode !in 200..299) return MediaInfo.TIME_UNSET
            MediaInfo.contentLengthOf(
                ranged.getHeaderField("Content-Length"),
                ranged.getHeaderField("Content-Range")
            )
        } catch (error: Exception) {
            AppLog.d("sniff", "Range 大小探测失败：${error.message}")
            MediaInfo.TIME_UNSET
        } finally {
            runCatching { ranged.disconnect() }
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
