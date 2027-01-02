package cn.olfact.web.browser

import cn.olfact.core.api.MediaItem
import cn.olfact.core.api.MediaSniffer
import cn.olfact.core.api.MediaType
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 嗅探的响应侧补全（对齐 cat-catch `webRequest.onResponseStarted` 用响应头判断资源类型）。
 *
 * WebView 的 `shouldInterceptRequest` 只给得到**请求**，拿不到 Chromium 的响应头；旧实现因此
 * 只能按 URL 扩展名猜类型。这里对页面实际发出的资源做一次轻量、异步、有界的 HEAD/Range 探测，
 * 用真实 `Content-Type` / `Content-Disposition` / `Content-Length` 补全 [ResourceClassifier] 的判定。
 *
 * 约束：
 * - 绝不阻塞 WebView 的拦截线程；独立 2 线程 + 有界队列，满了直接丢弃（可随时重探）。
 * - 每个 URL 只探测一次（[PROBED_LIMIT] 有界 LRU 去重），不跟随到别的资源。
 * - 只带本次请求自己的 Referer/UA/Cookie/Authorization/Origin（与下载重放同口径）；
 *   3xx 跨主机跳转时主动丢掉 Cookie / Authorization / Proxy-Authorization
 *   （[requestFollowingRedirects]），避免登录态被重发到 CDN 或第三方域。
 * - 不读取响应体（只拿头）；Range: bytes=0-0 只取 1 字节以内，避免把整段视频下载一遍。
 * - 仅用于页面自己的资源：主文档、被拦截的请求、非 http(s)、blob/data 都不探测。
 */
class ResponseProbe(
    private val maxConcurrency: Int = 2,
    private val maxQueue: Int = 64,
    private val connectTimeoutMs: Int = 5_000,
    private val readTimeoutMs: Int = 6_000,
    /** 可注入的 HTTP 传输（单测用）；返回响应头，失败返回 null。 */
    private val fetcher: ((ProbeRequest) -> ProbeResponse?)? = null
) {
    data class ProbeRequest(val url: String, val headers: Map<String, String>)
    data class ProbeResponse(
        val status: Int = 0,
        val headers: Map<String, String> = emptyMap(),
        val finalUrl: String? = null
    )

    private val executor = ThreadPoolExecutor(
        maxConcurrency, maxConcurrency, 30L, TimeUnit.SECONDS,
        LinkedBlockingQueue(maxQueue),
        { runnable -> Thread(runnable, "olfact-sniff-probe").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy()
    ).apply { allowCoreThreadTimeOut(true) }

    private val control = ThreadPoolExecutor(
        1, 1, 10L, TimeUnit.SECONDS,
        LinkedBlockingQueue<Runnable>(),
        { runnable -> Thread(runnable, "olfact-sniff-probe-control").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardPolicy()
    ).apply { allowCoreThreadTimeOut(true) }

    private val probed = object : LinkedHashMap<String, Boolean>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > PROBED_LIMIT
    }

    @Volatile private var closed = false
    /** 全局嗅探总开关：关闭后队列里的探测立即取消，排队中/运行中的结果不再回传。 */
    @Volatile private var enabled = true
    /** 每次关闭递增；旧代次的探测结果即使晚到也会被丢弃。 */
    @Volatile private var generation = 0L

    /**
     * 异步探测 [item] 的响应头，完成后回调 [onResult]（探测线程上调用，调用方自行切线程）。
     * 返回 true 表示已排队；已探测过/队列满/关闭/非 http(s) 返回 false。
     */
    fun probe(item: MediaItem, onResult: (MediaItem) -> Unit): Boolean {
        if (closed || !enabled) return false
        val url = item.url
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return false
        synchronized(probed) {
            if (probed.containsKey(url)) return false
            probed[url] = true
        }
        val request = ProbeRequest(url, item.headers.toMap())
        val probeGeneration = generation
        return try {
            executor.execute {
                if (closed || !enabled || probeGeneration != generation) return@execute
                // 注入了传输就完全用它：以前 fetcher 返回 null 会再走真实网络，
                // 单测里「模拟失败」实际变成了真连接（CI 上还会挂 5s 超时）。
                val response = runCatching {
                    if (fetcher != null) fetcher.invoke(request) else fetch(request)
                }.getOrNull()
                if (closed || !enabled || probeGeneration != generation) return@execute
                if (response == null) {
                    // 网络失败（超时/DNS/连接被拒）不是「这个 URL 不值得探测」：
                    // 以前失败也留在 probed 里，一次抖动就会让该资源整个会话都不再补全。
                    synchronized(probed) { probed.remove(url) }
                    return@execute
                }
                if (response.status !in 200..399) return@execute
                val enriched = merge(item, response) ?: return@execute
                runCatching { onResult(enriched) }
            }
            true
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            synchronized(probed) { probed.remove(url) }
            false
        }
    }

    fun close() {
        closed = true
        executor.shutdownNow()
        control.shutdownNow()
    }

    /**
     * 嗅探总开关变化：关闭时清空排队中的探测并让已运行的结果失效（网络 IO 的 interrupt
     * 不会中断阻塞中的连接，但结果会在返回时被代次检查丢弃）；开启时恢复接受新探测。
     * 关闭后再次开启会允许同一 URL 重新探测。
     */
    fun syncEnabled(on: Boolean) {
        if (closed) return
        enabled = on
        if (on) return
        generation++
        synchronized(probed) { probed.clear() }
        // 清理队列放到控制线程：调用方通常在主线程，不能因为探测线程忙而阻塞 UI。
        runCatching {
            control.execute {
                val drained = ArrayList<Runnable>()
                executor.queue.drainTo(drained)
                for (runnable in drained) runCatching { executor.remove(runnable) }
            }
        }
    }

    /** 把响应头合并进 [item]：分类、MIME、扩展名、文件名、大小都按响应修正。 */
    fun merge(item: MediaItem, response: ProbeResponse): MediaItem? {
        val headers = response.headers.entries.associate { (k, v) -> k.lowercase() to v }
        val mime = headers["content-type"]
        val disposition = headers["content-disposition"]
        val contentRange = headers["content-range"]
        val contentLength = headers["content-length"]?.trim()?.toLongOrNull()
            ?.takeIf { it >= 0L && !(contentRange != null && contentRange.trim().startsWith("bytes", true)) }
        val result = ResourceClassifier.classify(
            ResourceClassifier.Input(
                url = item.url,
                mime = mime,
                contentDisposition = disposition,
                contentLength = contentLength,
                contentRange = contentRange,
                suggestedExt = item.extras["ext"]
            )
        )
        val extras = LinkedHashMap(item.extras)
        extras["category"] = result.category.wire
        extras["probed"] = "1"
        result.mime?.let { extras["mime"] = it }
        result.ext?.let { extras["ext"] = it }
        // 请求侧（BrowserClient）会先用 URL 末段当 title。响应头给出的文件名更准确时替换它；
        // 页面/用户给出的其它标题保持不动。
        val urlFileName = urlFileName(item.url)
        val title = when {
            result.title == null -> item.title
            item.title == null -> result.title
            item.title == urlFileName && result.title != urlFileName -> result.title
            else -> item.title
        }
        if (title != item.title && result.title != null) extras["probeTitle"] = result.title
        // generic 响应（例如 m3u8 却标成 octet-stream）不降级为 OTHER；明确 JSON/HTML 等
        // 响应则必须允许纠正请求侧的扩展名猜测，否则“类别=XHR、点击仍播放 MP4”。
        val type = when {
            result.fromResponse -> result.mediaType
            result.mediaType != MediaType.OTHER -> result.mediaType
            else -> item.type
        }
        val size = result.contentLength ?: item.contentLength
        val changed = type != item.type || size != item.contentLength ||
            result.mime != item.mimeType || extras != item.extras ||
            title != item.title
        if (!changed) return null
        return item.copy(
            type = type,
            mimeType = result.mime ?: item.mimeType,
            contentLength = size,
            title = title,
            extras = extras
        )
    }

    /** URL 路径末段（URL 解码后）；与 `ResourceClassifier` 的 URL 文件名口径一致。 */
    private fun urlFileName(url: String): String? {
        val path = runCatching { java.net.URI(url).rawPath }.getOrNull().orEmpty()
        val raw = path.substringAfterLast('/').takeIf { it.isNotBlank() } ?: return null
        return runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
    }

    private fun fetch(request: ProbeRequest): ProbeResponse? {
        var last: ProbeResponse? = null
        // 先 HEAD；被 405/403/501 拒绝时退回 Range GET（只取 1 字节以内，拿 Content-Range 的总长）。
        for (method in listOf("HEAD", "GET")) {
            val response = runCatching { requestFollowingRedirects(request, method) }.getOrNull()
            if (response == null) return last
            last = response
            if (method == "HEAD" && response.status in 200..399) {
                // HEAD 没给出 Content-Type 时再试 Range GET；否则直接采用。
                if (!response.headers.keys.any { it.equals("Content-Type", true) }) continue
                return response
            }
            if (response.status !in listOf(403, 405, 501)) return response
        }
        return last
    }

    /**
     * 手动跟随 3xx（上限 [MAX_REDIRECTS] 跳）。
     *
     * `HttpURLConnection` 的 `instanceFollowRedirects` 在跳到别的主机时仍会把
     * `setRequestProperty` 设的 Cookie / Authorization 原样重发，等于把登录态交给
     * 重定向目标（CDN、第三方域）。这里改成自己跟随，每跳比较 host，跨域就剥掉敏感头。
     */
    private fun requestFollowingRedirects(request: ProbeRequest, method: String): ProbeResponse? {
        var currentUrl = request.url
        var headers = request.headers
        var hop = 0
        while (true) {
            val conn = (runCatching { java.net.URL(currentUrl).openConnection() }
                .getOrNull() as? java.net.HttpURLConnection) ?: return null
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = connectTimeoutMs
                conn.readTimeout = readTimeoutMs
                conn.useCaches = false
                conn.requestMethod = method
                conn.setRequestProperty("Accept", "*/*")
                for ((k, v) in headers) {
                    if (k.isBlank() || v.isBlank()) continue
                    if (k.equals("Accept-Encoding", true)) continue
                    conn.setRequestProperty(k, v)
                }
                if (method == "GET") conn.setRequestProperty("Range", "bytes=0-0")
                conn.connect()
                val status = conn.responseCode
                val location = conn.getHeaderField("Location")
                if (status in REDIRECT_STATUS && hop < MAX_REDIRECTS && !location.isNullOrBlank()) {
                    val next = runCatching {
                        java.net.URL(java.net.URL(currentUrl), location).toString()
                    }.getOrNull() ?: return snapshot(conn, status)
                    hop++
                    if (!sameHost(currentUrl, next)) {
                        headers = headers.filterKeys { it.lowercase() !in SENSITIVE_HEADERS }
                    }
                    currentUrl = next
                    continue
                }
                return snapshot(conn, status)
            } finally {
                runCatching { conn.disconnect() }
            }
        }
    }

    private fun snapshot(conn: java.net.HttpURLConnection, status: Int): ProbeResponse {
        val headers = HashMap<String, String>()
        for ((k, values) in conn.headerFields) {
            if (k != null && !values.isNullOrEmpty()) headers[k] = values.first()
        }
        return ProbeResponse(status, headers, conn.url?.toString())
    }

    private fun sameHost(a: String, b: String): Boolean {
        val hostA = runCatching { java.net.URL(a).host?.lowercase() }.getOrNull()
        val hostB = runCatching { java.net.URL(b).host?.lowercase() }.getOrNull()
        return hostA != null && hostA == hostB
    }

    companion object {
        private const val PROBED_LIMIT = 2048
        private const val MAX_REDIRECTS = 5
        private val REDIRECT_STATUS = setOf(301, 302, 303, 307, 308)

        /** 跨主机跳转时必须丢掉的头（与下载模块 `SensitiveHeaders` 同口径）。 */
        private val SENSITIVE_HEADERS = setOf("cookie", "authorization", "proxy-authorization")

        /** 不探测这些明显不是资源的请求（主文档由页面钩子/DOM 处理，避免重复请求）。 */
        fun shouldProbe(item: MediaItem, requestHeaders: Map<String, String>): Boolean {
            val url = item.url
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return false
            // 这些静态资源仍上报，但不额外发 HEAD/Range 请求。
            when (item.extras["category"]) {
                ResourceClassifier.Category.SCRIPT.wire, ResourceClassifier.Category.STYLE.wire,
                ResourceClassifier.Category.FONT.wire -> return false
            }
            val mime = item.mimeType
            // 响应头已经给出明确非通用类型的（页面钩子已带 MIME）不用再探。
            if (!mime.isNullOrBlank() && !mime.contains("octet-stream", true) && mime != "binary/octet-stream") return false
            val accept = requestHeaders.entries.firstOrNull { it.key.equals("Accept", true) }?.value.orEmpty()
            // 媒体/文档/图片通常值得探测；xhr/json/html 也可以探测以拿到真实 MIME。
            if (accept.startsWith("image/avif") || accept.startsWith("image/webp")) return false
            return true
        }
    }
}
