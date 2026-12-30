package cn.olfact.app.ui.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import cn.olfact.app.ui.browser.BrowserDownloadMetadata
import cn.olfact.core.api.MediaItem
import cn.olfact.core.api.MediaType
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * 嗅探结果缩略图：图片直接降采样下载；视频用系统 [MediaMetadataRetriever] 抽一帧；
 * 音频尝试内嵌封面。全部异步、有界、失败静默（返回 null，由界面显示占位图标）。
 *
 * - 内存 LRU（按 byteCount 计，12MB）+ 同 URL 并发去重；不落盘。
 * - 只请求 http(s) 资源；blob:/data: 直接失败，不触碰页面对象。
 * - 请求头与下载/播放同口径：默认 UA、来源页 Referer、WebView 对该 URL 的 Cookie；
 *   重定向到其它主机时不再携带 Cookie。不发送嗅探到的 Authorization 等额外凭据。
 * - 解码按目标尺寸降采样，避免 4K 封面/截图直接进内存。
 */
internal object SnifferThumbnailLoader {

    private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024
    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val READ_TIMEOUT_MS = 8_000
    private const val MAX_REDIRECTS = 5
    private const val CACHE_KB = 12 * 1024
    /** 抽帧/取封面总超时：直播源/弱网下 setDataSource 会一直阻塞，占死线程池并让预览永远转圈。 */
    private const val FRAME_TIMEOUT_MS = 8_000L

    /** 失败结果保持多久不再重试：抽帧/拉流失败的地址每次绑行都重试会把线程池占死。 */
    private const val FAILURE_TTL_MS = 5L * 60 * 1000

    private val cache = object : LruCache<String, Bitmap>(CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(3) { runnable ->
        Thread(runnable, "olfact-sniffer-thumb").apply { isDaemon = true }
    }
    /** 负缓存：key → 失败时刻（`elapsedRealtime`）。列表每次 submit 都会重新绑定可见行。 */
    private val failures = object : LruCache<String, Long>(256) {}
    /** 同一缓存键正在加载时的等待者：只发一次网络请求。 */
    private val waiters = ConcurrentHashMap<String, MutableList<(Bitmap?) -> Unit>>()

    /**
     * 异步取缩略图；回调一定在主线程（缓存命中也会 post）。失败时以 null 回调。
     * [targetPx] 是解码后的最长边像素上限。
     */
    fun load(context: Context, item: MediaItem, targetPx: Int, onResult: (Bitmap?) -> Unit) {
        if (!SnifferUi.isPreviewable(item)) {
            main.post { onResult(null) }
            return
        }
        val px = targetPx.coerceIn(64, 1280)
        val key = "${item.type.name}|${item.url}|$px"
        cache.get(key)?.let { bitmap ->
            main.post { onResult(bitmap) }
            return
        }
        val failedAt = failures.get(key)
        if (failedAt != null && android.os.SystemClock.elapsedRealtime() - failedAt < FAILURE_TTL_MS) {
            main.post { onResult(null) }
            return
        }
        val appContext = context.applicationContext
        val added = ArrayList<(Bitmap?) -> Unit>()
        synchronized(waiters) {
            val existing = waiters[key]
            if (existing != null) {
                existing += onResult
                return
            }
            waiters[key] = arrayListOf(onResult)
        }
        executor.execute {
            val bitmap = runCatching { loadBlocking(appContext, item, px) }.getOrNull()
            if (bitmap != null) {
                cache.put(key, bitmap)
                failures.remove(key)
            } else {
                failures.put(key, android.os.SystemClock.elapsedRealtime())
            }
            synchronized(waiters) {
                waiters.remove(key)?.let { added.addAll(it) }
            }
            main.post { added.forEach { runCatching { it(bitmap) } } }
        }
    }

    /** 清空内存缓存（测试/退出清数据用）。 */
    fun clearCache() {
        cache.evictAll()
        failures.evictAll()
    }

    private fun loadBlocking(context: Context, item: MediaItem, targetPx: Int): Bitmap? = when {
        item.type == MediaType.AUDIO -> audioCover(item)
        SnifferUi.categoryOf(item) == SnifferUi.CategoryFilter.IMAGE -> imageThumbnail(context, item, targetPx)
        else -> videoFrame(item, targetPx)
    }

    // ------------------------------------------------------------------ 图片

    private fun imageThumbnail(context: Context, item: MediaItem, targetPx: Int): Bitmap? {
        var current = runCatching { URL(item.url.trim()) }.getOrNull() ?: return null
        if (!isHttp(current)) return null
        val originalHost = current.host
        val cookie = BrowserDownloadMetadata.cookieFor(item.url)
        val referer = refererOf(item)
        val ua = BrowserDownloadMetadata.defaultUserAgent(context) ?: DEFAULT_UA
        for (attempt in 0..MAX_REDIRECTS) {
            val connection = runCatching { current.openConnection() as? HttpURLConnection }.getOrNull() ?: return null
            try {
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = READ_TIMEOUT_MS
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.setRequestProperty("User-Agent", ua)
                connection.setRequestProperty("Accept", "image/avif,image/webp,image/png,image/*,*/*;q=0.8")
                referer?.let { connection.setRequestProperty("Referer", it) }
                if (!cookie.isNullOrBlank() && current.host.equals(originalHost, true)) {
                    connection.setRequestProperty("Cookie", cookie)
                }
                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection.getHeaderField("Location") ?: return null
                    val next = runCatching { URL(current, location) }.getOrNull() ?: return null
                    if (!isHttp(next)) return null
                    current = next
                    continue
                }
                if (code !in 200..299) return null
                val bytes = connection.inputStream.use { readLimited(it, MAX_IMAGE_BYTES) } ?: return null
                return decodeImage(bytes, targetPx)
            } catch (_: Throwable) {
                return null
            } finally {
                runCatching { connection.disconnect() }
            }
        }
        return null
    }

    private fun isHttp(url: URL): Boolean =
        url.protocol.equals("http", true) || url.protocol.equals("https", true)

    private fun decodeImage(bytes: ByteArray, targetPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetPx || bounds.outHeight / (sample * 2) >= targetPx) sample *= 2
        return runCatching {
            BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )
        }.getOrNull()
    }

    // ------------------------------------------------------------------ 视频帧 / 音频封面

    private fun videoFrame(item: MediaItem, targetPx: Int): Bitmap? {
        if (!item.url.startsWith("http://", true) && !item.url.startsWith("https://", true)) return null
        val retriever = MediaMetadataRetriever()
        return try {
            withFrameTimeout(retriever) {
                retriever.setDataSource(item.url, mediaHeaders(item))
                val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()?.takeIf { it > 0L }
                    ?: item.durationMs?.takeIf { it > 0L }
                // 取靠前的一帧（10%，最多 3 秒），避免抽到片头黑屏。
                val atMs = durationMs?.let { minOf(it / 10L, 3_000L) } ?: 1_000L
                val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(
                        atMs * 1000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        targetPx,
                        targetPx
                    )
                } else {
                    retriever.getFrameAtTime(atMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
                raw?.let { scaleDown(it, targetPx) }
            }
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun audioCover(item: MediaItem): Bitmap? {
        if (!item.url.startsWith("http://", true) && !item.url.startsWith("https://", true)) return null
        val retriever = MediaMetadataRetriever()
        return try {
            withFrameTimeout(retriever) {
                retriever.setDataSource(item.url, mediaHeaders(item))
                retriever.embeddedPicture?.let { decodeImage(it, 512) }
            }
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * 在独立线程里跑阻塞的 [MediaMetadataRetriever] 调用并限时等待。
     * 超时后取消任务并尝试 release 让底层 IO 尽快返回；调用方拿到 null，界面不再永远转圈。
     */
    private fun withFrameTimeout(
        retriever: MediaMetadataRetriever,
        block: () -> Bitmap?
    ): Bitmap? {
        val task = java.util.concurrent.FutureTask<Bitmap?> { block() }
        Thread(task, "olfact-sniffer-frame").apply { isDaemon = true }.start()
        return try {
            task.get(FRAME_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            task.cancel(true)
            runCatching { retriever.release() }
            null
        }
    }

    private fun scaleDown(bitmap: Bitmap, maxSide: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxSide || longest <= 0) return bitmap
        val scale = maxSide.toFloat() / longest
        val scaled = Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1),
            true
        )
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }

    /** 只带播放/图片请求必需的头：UA、Referer、WebView 对该 URL 的 Cookie。 */
    private fun mediaHeaders(item: MediaItem): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        out["User-Agent"] = item.headers.entries
            .firstOrNull { it.key.equals("User-Agent", true) }?.value?.takeIf { it.isNotBlank() }
            ?: DEFAULT_UA
        refererOf(item)?.let { out["Referer"] = it }
        BrowserDownloadMetadata.cookieFor(item.url)?.takeIf { it.isNotBlank() }?.let { out["Cookie"] = it }
        return out
    }

    private fun refererOf(item: MediaItem): String? =
        item.headers.entries.firstOrNull { it.key.equals("Referer", true) }?.value?.takeIf { it.isNotBlank() }
            ?: item.pageUrl?.takeIf { it.isNotBlank() }

    private fun readLimited(input: InputStream, limit: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (total + read > limit) return null
            out.write(buffer, 0, read)
            total += read
        }
        return out.toByteArray()
    }

    private const val DEFAULT_UA =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
}
