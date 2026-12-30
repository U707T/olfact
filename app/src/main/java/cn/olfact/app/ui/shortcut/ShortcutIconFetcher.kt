package cn.olfact.app.ui.shortcut

import android.content.Context
import android.os.Handler
import android.os.Looper
import cn.olfact.app.data.DohAwareHttp
import cn.olfact.core.home.HomeShortcutIconCandidate
import cn.olfact.core.home.HomeShortcutIconExtractor
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.Charset
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 读取用户填写的网页并提取图标候选。只在后台线程做网络访问，主线程回调结果。
 *
 * 流程：
 * 1. 读取网页 HTML（最多 512 KB，跟随 5 次重定向，超时 5 秒）；
 * 2. 解析 link/meta/base 图标声明，并读取页面声明的 web app manifest 补充高分辨率图标；
 * 3. 在后台并行下载每个候选，验证确实能解码并读取真实宽高；
 * 4. 只返回可用候选，按像素面积从大到小排序，避免把 404 图标或 16×16 小图排在前面。
 *
 * 第 3 步有总时长上限（8 秒），候选再多也不会把弹窗卡很久。
 */
object ShortcutIconFetcher {
    private const val MAX_HTML_BYTES = 512 * 1024
    private const val MAX_MANIFEST_BYTES = 256 * 1024
    private const val TIMEOUT_MS = 5_000
    private const val VALIDATE_TIMEOUT_SECONDS = 8L
    private const val MAX_CANDIDATES = 16
    private const val MAX_VALIDATED = 12
    private const val MIN_USABLE_ICON_PX = 32
    private const val MANIFEST_TIMEOUT_MS = 3_000
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36"
    private val main = Handler(Looper.getMainLooper())

    fun fetchCandidates(
        context: Context,
        pageUrl: String,
        onDone: (List<HomeShortcutIconCandidate>) -> Unit,
        onError: (String) -> Unit = {}
    ) {
        val normalized = pageUrl.trim()
        if (!normalized.startsWith("http://", true) && !normalized.startsWith("https://", true)) {
            onError("请先填写有效的 http/https 网页地址")
            return
        }
        val appContext = context.applicationContext
        Thread({
            val result = runCatching {
                val raw = fetch(normalized)
                validate(appContext, raw, normalized)
            }
            main.post {
                result.fold(
                    onSuccess = { onDone(it) },
                    onFailure = { onError(it.message ?: "读取网页失败") }
                )
            }
        }, "shortcut-icon-fetch").apply { isDaemon = true }.start()
    }

    /** 只做网页/manifest 解析，不下载校验；保留给单测与离线排查。 */
    internal fun fetch(pageUrl: String): List<HomeShortcutIconCandidate> {
        val page = fetchDocument(
            pageUrl,
            accept = "text/html,application/xhtml+xml;q=0.9,*/*;q=0.5",
            maxBytes = MAX_HTML_BYTES
        )
        val html = decodeText(page.bytes, page.contentType)
        val candidates = LinkedHashMap<String, HomeShortcutIconCandidate>()
        // 页面自己声明的图标优先；manifest 只作补充，manifest 慢/失败不阻塞页面图标。
        HomeShortcutIconExtractor.extract(html, page.url).forEach { candidates.putIfAbsent(it.url, it) }
        val manifestUrl = HomeShortcutIconExtractor.extractManifestUrl(html, page.url)
        if (manifestUrl != null) {
            val manifest = runCatching {
                fetchDocument(
                    manifestUrl,
                    accept = "application/manifest+json,application/json,*/*;q=0.5",
                    maxBytes = MAX_MANIFEST_BYTES,
                    timeoutMs = MANIFEST_TIMEOUT_MS
                )
            }.getOrNull()
            if (manifest != null) {
                val manifestIcons = HomeShortcutIconExtractor.extractManifestIcons(
                    decodeText(manifest.bytes, manifest.contentType),
                    manifest.url
                )
                manifestIcons.forEach { candidates.putIfAbsent(it.url, it) }
            }
        }
        return candidates.values.take(MAX_CANDIDATES)
    }

    /**
     * 并行探测候选图片：404、非图片、超时的全部丢掉；返回的候选带真实宽高并按分辨率降序。
     */
    internal fun validate(
        context: Context,
        candidates: List<HomeShortcutIconCandidate>,
        pageUrl: String
    ): List<HomeShortcutIconCandidate> {
        if (candidates.isEmpty()) return emptyList()
        val limited = candidates.take(MAX_VALIDATED)
        val pool = Executors.newFixedThreadPool(minOf(4, limited.size)) { runnable ->
            Thread(runnable, "shortcut-icon-validate").apply { isDaemon = true }
        }
        return try {
            val tasks = limited.mapIndexed { index, candidate ->
                Callable {
                    val info = ShortcutIconLoader.probe(context, candidate.url, pageUrl)
                    if (info == null) null else index to candidate.copy(
                        width = info.width,
                        height = info.height,
                        title = withDimensions(candidate.title, info.width, info.height)
                    )
                }
            }
            val futures = pool.invokeAll(tasks, VALIDATE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            val valid = futures.mapNotNull { future ->
                if (future.isCancelled) return@mapNotNull null
                runCatching { future.get() }.getOrNull()
            }
                .sortedWith(
                    compareByDescending<Pair<Int, HomeShortcutIconCandidate>> {
                        it.second.width.toLong() * it.second.height.toLong()
                    }.thenBy { it.first }
                )
                .map { it.second }
                .distinctBy { it.url }
            // 1×1 跟踪像素 / 16×16 小图标选中后首页会糊成一团：有更大的候选时直接过滤；
            // 整页只有小图标时仍返回（总比没有强），标题里的真实尺寸会提示它很小。
            val usable = valid.filter {
                it.width >= MIN_USABLE_ICON_PX && it.height >= MIN_USABLE_ICON_PX
            }
            if (usable.isNotEmpty()) usable else valid
        } finally {
            pool.shutdownNow()
        }
    }

    private fun withDimensions(title: String, width: Int, height: Int): String {
        if (width <= 0 || height <= 0) return title
        val w = width.toString()
        val h = height.toString()
        if (title.contains("${w}x${h}") || title.contains("${w}×${h}")) return title
        return "$title · ${w}×${h}"
    }

    private data class Document(val bytes: ByteArray, val contentType: String?, val url: String)

    private fun fetchDocument(
        pageUrl: String,
        accept: String,
        maxBytes: Int,
        timeoutMs: Int = TIMEOUT_MS
    ): Document {
        val headers = mapOf(
            "User-Agent" to USER_AGENT,
            "Accept" to accept,
            "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.5"
        )
        // OkHttp 自动跟随重定向/解压 gzip，并复用 AppDns（DoH 开启时不再被系统 DNS 拖垮）。
        return DohAwareHttp.get(pageUrl, headers, timeoutMs) { response ->
            val bytes = response.body.byteStream().use { readLimited(it, maxBytes) }
            Document(bytes, response.header("Content-Type"), response.request.url.toString())
        }
    }

    private fun readLimited(input: InputStream, limit: Int): ByteArray {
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

    private fun decodeText(bytes: ByteArray, contentType: String?): String {
        val charset = charsetOf(contentType, bytes)
        return bytes.toString(charset)
    }

    private fun charsetOf(contentType: String?, bytes: ByteArray): Charset {
        val header = Regex("""charset\s*=\s*["']?([A-Za-z0-9._-]+)""", RegexOption.IGNORE_CASE)
            .find(contentType.orEmpty())?.groupValues?.getOrNull(1)
        val meta = Regex(
            """<meta[^>]+charset\s*=\s*["']?\s*([A-Za-z0-9._-]+)""",
            RegexOption.IGNORE_CASE
        ).find(bytes.copyOfRange(0, minOf(bytes.size, 4096)).toString(Charsets.ISO_8859_1))
            ?.groupValues?.getOrNull(1)
        return runCatching { Charset.forName(header ?: meta) }.getOrDefault(Charsets.UTF_8)
    }
}
