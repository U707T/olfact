package cn.olfact.app.ui.shortcut

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import cn.olfact.app.R
import cn.olfact.app.data.DohAwareHttp
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * 快捷方式图标加载：内存 LRU + `cacheDir/shortcut_icons` 二级缓存，后台下载，
 * 按目标尺寸降采样解码，避免把整张 og:image 解进内存导致低端机抖动。
 *
 * 缓存要点：
 * - 磁盘缓存按 URL 存原始字节，显示时再按当前目标尺寸解码（同一 URL 可在弹窗 42dp、
 *   选择器 46dp、首页 50dp 以不同尺寸使用）；
 * - 内存缓存键包含目标尺寸，避免先按小尺寸解码的位图被大尺寸请求复用而放大发糊。
 */
object ShortcutIconLoader {
    private const val MAX_BYTES = 2 * 1024 * 1024
    private const val TIMEOUT_MS = 5_000
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36"

    data class ImageInfo(val width: Int, val height: Int)

    private val cache = object : LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(3) { runnable ->
        Thread(runnable, "shortcut-icon-load").apply { isDaemon = true }
    }

    /** 失败负缓存：404/被墙的图标不在每次回首页时重复请求（TTL 内直接返回失败）。 */
    private val failures = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** 同一 URL 正在下载时，后来的请求挂到同一批回调上，避免重复占满线程。 */
    private val inFlight =
        java.util.concurrent.ConcurrentHashMap<String, MutableList<(Bitmap?) -> Unit>>()
    private const val FAILURE_TTL_MS = 10 * 60 * 1000L
    private const val MAX_CACHE_FILES = 96

    /**
     * 异步读取图标。回调一定在主线程，且即使失败也会以 null 回调一次。
     * 同一 URL 的缓存命中不额外发请求。
     *
     * [referer] 传快捷方式所属网页地址（不是图标地址）：不少站点/图床会校验 Referer，
     * 不带或带错会被拒绝，表现为「提取得到但显示不出来」。
     */
    fun load(
        context: Context,
        url: String,
        targetPx: Int,
        referer: String? = null,
        onResult: (Bitmap?) -> Unit
    ) {
        val key = url.trim()
        if (!key.startsWith("http://", true) && !key.startsWith("https://", true)) {
            main.post { onResult(null) }
            return
        }
        val target = targetPx.coerceIn(16, 512)
        val memoryKey = "$key@$target"
        cache.get(memoryKey)?.let {
            main.post { onResult(it) }
            return
        }
        val failedAt = failures[key]
        if (failedAt != null && System.currentTimeMillis() - failedAt < FAILURE_TTL_MS) {
            main.post { onResult(null) }
            return
        }
        val appContext = context.applicationContext
        val waiters = java.util.Collections.synchronizedList(ArrayList<(Bitmap?) -> Unit>())
        waiters.add(onResult)
        val running = inFlight.putIfAbsent(key, waiters)
        if (running != null) {
            running.add(onResult)
            return
        }
        executor.execute {
            val bitmap = readFile(appContext, key, target)
                ?: fetch(appContext, key, target, referer)
            if (bitmap != null) {
                cache.put(memoryKey, bitmap)
                failures.remove(key)
            } else {
                failures[key] = System.currentTimeMillis()
            }
            val listeners = inFlight.remove(key) ?: waiters
            main.post { listeners.toList().forEach { it(bitmap) } }
        }
    }

    /** 给 ImageView 设置占位后再替换为网络图标；View 已被复用时按 tag 丢弃旧结果。 */
    fun loadInto(
        context: Context,
        url: String,
        view: ImageView,
        targetPx: Int,
        referer: String? = null,
        onLoaded: (Bitmap) -> Unit = {},
        onFailed: () -> Unit = {}
    ) {
        // 用独立 id 的 keyed tag 记录请求，不能占用 view.tag：弹窗/测试还会用 view.tag 标记视图。
        view.setTag(R.id.olfact_icon_request, url)
        load(context, url, targetPx, referer) { bitmap ->
            if (view.getTag(R.id.olfact_icon_request) != url) return@load
            if (bitmap != null) {
                view.setImageBitmap(bitmap)
                onLoaded(bitmap)
            } else {
                onFailed()
            }
        }
    }

    /**
     * 同步下载（或读缓存）并返回图片真实尺寸；失败/非图片返回 null。
     *
     * 供「提取图标」在后台线程逐个校验候选：只保留真正能解码的图片，并按分辨率排序，
     * 避免把 404 的 favicon 或 16×16 的小图当成可用候选。成功时顺带把原始字节写进磁盘缓存，
     * 用户选用后显示无需再下一次。
     */
    fun probe(context: Context, url: String, referer: String? = null): ImageInfo? {
        val key = url.trim()
        if (!key.startsWith("http://", true) && !key.startsWith("https://", true)) return null
        val appContext = context.applicationContext
        val bytes = readCachedBytes(appContext, key) ?: fetchBytes(key, referer)?.also {
            writeFile(appContext, key, it)
        } ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            runCatching { cacheFile(appContext, key).delete() }
            return null
        }
        return ImageInfo(bounds.outWidth, bounds.outHeight)
    }

    private fun fetch(context: Context, url: String, targetPx: Int, referer: String?): Bitmap? {
        val bytes = fetchBytes(url, referer) ?: return null
        val bitmap = decode(bytes, targetPx) ?: return null
        writeFile(context, url, bytes)
        return bitmap
    }

    private fun fetchBytes(url: String, referer: String?): ByteArray? {
        val headers = buildMap {
            put("User-Agent", USER_AGENT)
            // 优先要老设备也能解码的格式：AVIF 在 Android 12 以下 BitmapFactory 不认。
            put("Accept", "image/png,image/webp,image/x-icon,image/*;q=0.8,*/*;q=0.5")
            put("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.5")
            refererHeader(referer)?.let { put("Referer", it) }
        }
        // 与图片预览/二维码识别共用 OkHttp + AppDns：开启 DoH 时图标下载也走同一条解析链路。
        return DohAwareHttp.fetchBytes(url, headers, TIMEOUT_MS, MAX_BYTES)
    }

    /** Referer 只保留页面来源，避免把带查询串的隐私地址发给图床；非法值直接不发。 */
    private fun refererHeader(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        // 必须剥掉 userinfo：rawAuthority 会把 user:pass@ 一起带出去，Referer 发给第三方图床就是泄密。
        val authority = uri.rawAuthority
            ?.substringAfterLast('@')
            ?.takeIf { it.isNotBlank() }
            ?: return null
        return "$scheme://$authority/"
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
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        )
    }

    private fun readCachedBytes(context: Context, url: String): ByteArray? {
        val file = cacheFile(context, url)
        if (!file.isFile || file.length() <= 0) return null
        return runCatching { file.readBytes() }.getOrNull()
    }

    private fun readFile(context: Context, url: String, targetPx: Int): Bitmap? {
        val bytes = readCachedBytes(context, url) ?: return null
        val bitmap = runCatching { decode(bytes, targetPx) }.getOrNull()
        if (bitmap == null) runCatching { cacheFile(context, url).delete() }
        return bitmap
    }

    private fun writeFile(context: Context, url: String, bytes: ByteArray) {
        runCatching {
            val file = cacheFile(context, url)
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + "." + Thread.currentThread().id + ".tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) {
                file.writeBytes(bytes)
                tmp.delete()
            }
            trimCache(file.parentFile)
        }
    }

    /** 图标缓存只增不减会持续占空间（单个上限 2MB）；按数量 + 时间淘汰一批旧文件。 */
    private fun trimCache(dir: File?) {
        if (dir == null) return
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        if (files.size <= MAX_CACHE_FILES) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_CACHE_FILES)
            .forEach { runCatching { it.delete() } }
    }

    private fun cacheFile(context: Context, url: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        val name = digest.joinToString("") { "%02x".format(it) }.take(32)
        return File(File(context.cacheDir, "shortcut_icons"), name)
    }

}
