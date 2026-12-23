package cn.olfact.core.script

import cn.olfact.core.b4.B4Log
import cn.olfact.core.b4.StoreFiles
import cn.olfact.core.network.requireAtMost
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * `@require` / `@resource` 的下载与本地缓存。
 *
 * 设计要点（rc28 计划 §6.F.1）：
 * - **不阻塞页面**：命中脚本缺依赖时只在后台线程排队下载，本次注入直接跳过；
 *   下一次页面加载（或用户点「刷新依赖」）就能用上缓存。
 * - **按 URL 内容寻址**：缓存文件名是 URL 的 SHA-1，同一 URL 多脚本共享一份，
 *   不依赖脚本 id / 安装顺序。
 * - **失败降级**：HTTP 失败 / 超限 / 网络异常都只记日志并标记失败，不抛给调用方；
 *   失败项在本次进程内不再重试，避免每页都打一次网络请求。
 * - 依赖缓存在 `userscripts/dependencies/`，跟脚本在同一目录下，备份/清理天然一致。
 */
class ScriptDependencyStore(
    private val dir: File,
    private val http: OkHttpClient,
    /** 测试里设 false：只读缓存、不发起任何网络请求。 */
    private val autoDownload: Boolean = true,
    private val maxBytes: Long = MAX_DEPENDENCY_BYTES
) {

    private val executor: ExecutorService = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "olfact-script-deps").apply { isDaemon = true }
    }
    private val inFlight: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val failed: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val loggedMissing: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val pending = AtomicInteger(0)

    init {
        StoreFiles.ensureDir(dir)
    }

    data class CachedDependency(val url: String, val code: String)

    /** 缓存文件路径（公开给单测直接写缓存，验证注入顺序）。 */
    fun cacheFile(url: String): File = File(dir, fileNameOf(url))

    fun isCached(url: String): Boolean {
        val file = cacheFile(url)
        return file.isFile && file.length() > 0
    }

    /** 按脚本声明顺序返回已缓存依赖；缺的跳过（并记一条日志）。 */
    fun requiresFor(script: UserScript): List<CachedDependency> {
        if (script.requires.isEmpty()) return emptyList()
        val out = ArrayList<CachedDependency>(script.requires.size)
        for (url in script.requires) {
            val file = cacheFile(url)
            if (!file.isFile || file.length() <= 0) {
                noteMissing(script, url)
                prefetch(script, url)
                continue
            }
            val code = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
            if (code.isNullOrEmpty()) {
                noteMissing(script, url)
                continue
            }
            out.add(CachedDependency(url, code))
        }
        return out
    }

    /** `GM_getResourceText`：读缓存文本；没有就返回 null（JS 侧拿到 null 自行降级）。 */
    fun resourceText(url: String): String? {
        val file = cacheFile(url)
        if (!file.isFile || file.length() <= 0) {
            prefetchUrl(url)
            return null
        }
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }

    /**
     * `GM_getResourceURL`：把缓存内容转成 `data:` URL。
     *
     * 为什么不返回 file://：应用私有目录不在 WebView 的允许加载范围内，http(s) 页面里
     * 加载 file:// 会被静默拦掉；data URL 没有来源限制，图标/样式这类小资源足够用。
     */
    fun resourceDataUrl(url: String): String? {
        val file = cacheFile(url)
        if (!file.isFile || file.length() <= 0) {
            prefetchUrl(url)
            return null
        }
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        if (bytes.isEmpty() || bytes.size > DATA_URL_MAX_BYTES) return null
        val mime = mimeOf(url, bytes)
        val encoded = base64Encode(bytes)
        return "data:$mime;base64,$encoded"
    }

    /** 自动预取只补缺；手动刷新重取同 URL 内容，成功写入前继续使用旧缓存。 */
    fun prefetch(scripts: Collection<UserScript>, refresh: Boolean = false) {
        if (!autoDownload) return
        val urls = linkedSetOf<String>()
        scripts.forEach { script ->
            if (!script.enabled || !script.hasDependencies) return@forEach
            urls.addAll(script.requires)
            script.resources.mapTo(urls) { it.url }
        }
        urls.forEach { prefetchUrl(it, refresh) }
    }

    fun prefetch(script: UserScript) = prefetch(listOf(script))

    /** 清掉失败标记：用户点「刷新依赖」时允许重新尝试之前失败的 URL。 */
    fun clearFailures() {
        failed.clear()
        loggedMissing.clear()
    }

    data class Status(val total: Int, val cached: Int) {
        val missing: Int get() = (total - cached).coerceAtLeast(0)
    }

    /** 按 URL 统计（外观层模型 `core/api/UserScript` 的依赖也能直接算）。 */
    fun status(urls: Collection<String>): Status {
        var total = 0
        var cached = 0
        urls.forEach { url ->
            total++
            if (isCached(url)) cached++
        }
        return Status(total, cached)
    }

    /** 按脚本仓库模型统计（`ScriptSourceImpl.refreshDependencies` 用）。 */
    fun scriptStatus(scripts: Collection<UserScript>): Status =
        status(scripts.flatMap { it.requires + it.resources.map { resource -> resource.url } })

    /** 正在后台下载的依赖数（脚本页「刷新依赖」后可显示进度提示）。 */
    fun pendingCount(): Int = pending.get()

    fun shutdown() {
        executor.shutdownNow()
        inFlight.clear()
    }

    // ------------------------------------------------------------------ 内部

    private fun prefetch(script: UserScript, url: String) {
        if (script.enabled) prefetchUrl(url)
    }

    private fun prefetchUrl(url: String, refresh: Boolean = false) {
        if (!autoDownload) return
        if (!refresh && (isCached(url) || url in failed)) return
        if (!inFlight.add(url)) return
        pending.incrementAndGet()
        executor.execute {
            try {
                download(url, refresh)
            } catch (t: Throwable) {
                failed.add(url)
                B4Log.w(TAG, "依赖下载失败（已跳过）：$url", t)
            } finally {
                inFlight.remove(url)
                pending.decrementAndGet()
            }
        }
    }

    private fun download(url: String, refresh: Boolean) {
        val request = Request.Builder()
            .url(url)
            .apply { if (refresh) cacheControl(CacheControl.FORCE_NETWORK) }
            .header("User-Agent", USER_AGENT)
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                failed.add(url)
                B4Log.w(TAG, "依赖下载失败 HTTP ${response.code}（已跳过）：$url")
                return
            }
            val body = response.body.requireAtMost(maxBytes)
            val bytes = body.bytes()
            if (bytes.isEmpty()) {
                failed.add(url)
                B4Log.w(TAG, "依赖内容为空（已跳过）：$url")
                return
            }
            StoreFiles.writeAtomic(cacheFile(url)) { out -> out.write(bytes) }
            failed.remove(url)
            B4Log.d(TAG, "已缓存依赖 ${bytes.size} 字节：$url")
        }
    }

    /** 缺依赖只在日志里提示一次（每个脚本+URL），否则每页加载都会刷一行。 */
    private fun noteMissing(script: UserScript, url: String) {
        val key = "${script.id}|$url"
        if (!loggedMissing.add(key)) return
        B4Log.w(TAG, "脚本 ${script.name} 的依赖尚未缓存，本次注入跳过：$url")
    }

    private fun fileNameOf(url: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(url.toByteArray(Charsets.UTF_8))
        val hash = digest.joinToString("") { String.format(Locale.US, "%02x", it) }
        return "$hash.${extensionOf(url)}"
    }

    private fun extensionOf(url: String): String {
        val path = url.substringBefore('#').substringBefore('?')
        val ext = path.substringAfterLast('.', "").lowercase(Locale.US)
        return if (ext.length in 1..5 && ext.all { it.isLetterOrDigit() }) ext else "bin"
    }

    private fun mimeOf(url: String, bytes: ByteArray): String {
        val ext = extensionOf(url)
        val byExt = when (ext) {
            "js" -> "text/javascript"
            "css" -> "text/css"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "svg" -> "image/svg+xml"
            "json" -> "application/json"
            "txt" -> "text/plain"
            else -> null
        }
        if (byExt != null) return byExt
        // 扩展名不可信时按魔数猜（@resource 很常见的是图标）。
        if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
        ) {
            return "image/png"
        }
        return "application/octet-stream"
    }

    /**
     * 自带一个最小 Base64 编码器。
     *
     * 不用 `android.util.Base64`：这个类要能在纯 JVM 单测里编译；
     * 也不用 `java.util.Base64`：它是 API 26+，minSdk 24 会在 24/25 设备上崩。
     */
    private fun base64Encode(bytes: ByteArray): String {
        val table = BASE64_TABLE
        val out = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else -1
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else -1
            out.append(table[b0 shr 2])
            out.append(
                when {
                    b1 < 0 -> table[(b0 and 0x03) shl 4]
                    else -> table[((b0 and 0x03) shl 4) or (b1 shr 4)]
                }
            )
            when {
                b1 < 0 -> out.append('=')
                b2 < 0 -> {
                    out.append(table[(b1 and 0x0F) shl 2])
                    out.append('=')
                }
                else -> {
                    out.append(table[((b1 and 0x0F) shl 2) or (b2 shr 6)])
                    out.append(table[b2 and 0x3F])
                }
            }
            i += 3
        }
        return out.toString()
    }

    companion object {
        private const val TAG = "ScriptDeps"
        private const val MAX_DEPENDENCY_BYTES = 2L * 1024 * 1024
        private const val DATA_URL_MAX_BYTES = 256 * 1024
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14) olfact/0.1 (userscript)"
        private const val BASE64_TABLE =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    }
}
