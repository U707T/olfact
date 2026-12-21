package cn.olfact.app.ui.shortcut

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * 快捷方式图标加载：内存 LRU + `cacheDir/shortcut_icons` 二级缓存，后台下载，
 * 按目标尺寸降采样解码，避免把整张 og:image 解进内存导致低端机抖动。
 */
object ShortcutIconLoader {
    private const val MAX_BYTES = 2 * 1024 * 1024
    private const val TIMEOUT_MS = 5_000
    private val cache = object : LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "shortcut-icon-load").apply { isDaemon = true }
    }

    /**
     * 异步读取图标。回调一定在主线程，且即使失败也会以 null 回调一次。
     * 同一 URL 的缓存命中不额外发请求。
     */
    fun load(
        context: Context,
        url: String,
        targetPx: Int,
        onResult: (Bitmap?) -> Unit
    ) {
        val key = url.trim()
        if (!key.startsWith("http://", true) && !key.startsWith("https://", true)) {
            main.post { onResult(null) }
            return
        }
        cache.get(key)?.let {
            main.post { onResult(it) }
            return
        }
        val appContext = context.applicationContext
        executor.execute {
            val bitmap = readFile(appContext, key, targetPx) ?: fetch(appContext, key, targetPx)
            if (bitmap != null) cache.put(key, bitmap)
            main.post { onResult(bitmap) }
        }
    }

    /** 给 ImageView 设置占位后再替换为网络图标；View 已被复用时按 tag 丢弃旧结果。 */
    fun loadInto(
        context: Context,
        url: String,
        view: ImageView,
        targetPx: Int,
        onLoaded: (Bitmap) -> Unit = {},
        onFailed: () -> Unit = {}
    ) {
        view.tag = url
        load(context, url, targetPx) { bitmap ->
            if (view.tag != url) return@load
            if (bitmap != null) {
                view.setImageBitmap(bitmap)
                onLoaded(bitmap)
            } else {
                onFailed()
            }
        }
    }

    private fun fetch(context: Context, url: String, targetPx: Int): Bitmap? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12) olfact-shortcut-icon")
                setRequestProperty("Accept", "image/avif,image/webp,image/png,image/*,*/*;q=0.8")
            }
            if (connection.responseCode !in 200..299) return null
            val bytes = connection.inputStream.use { readLimited(it, MAX_BYTES) }
            val bitmap = decode(bytes, targetPx) ?: return null
            writeFile(context, url, bytes)
            bitmap
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    private fun decode(bytes: ByteArray, targetPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetPx && bounds.outHeight / (sample * 2) >= targetPx) {
            sample *= 2
        }
        return BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample }
        )
    }

    private fun readFile(context: Context, url: String, targetPx: Int): Bitmap? {
        val file = cacheFile(context, url)
        if (!file.isFile || file.length() <= 0) return null
        val bitmap = runCatching { decode(file.readBytes(), targetPx) }.getOrNull()
        if (bitmap == null) runCatching { file.delete() }
        return bitmap
    }

    private fun writeFile(context: Context, url: String, bytes: ByteArray) {
        runCatching {
            val file = cacheFile(context, url)
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) {
                file.writeBytes(bytes)
                tmp.delete()
            }
        }
    }

    private fun cacheFile(context: Context, url: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        val name = digest.joinToString("") { "%02x".format(it) }.take(32)
        return File(File(context.cacheDir, "shortcut_icons"), name)
    }

    private fun readLimited(input: java.io.InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            val remaining = limit - total
            if (remaining <= 0) break
            val take = minOf(count, remaining)
            out.write(buffer, 0, take)
            total += take
        }
        return out.toByteArray()
    }
}
