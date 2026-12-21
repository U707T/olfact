package cn.olfact.app.ui.shortcut

import android.os.Handler
import android.os.Looper
import cn.olfact.core.home.HomeShortcutIconCandidate
import cn.olfact.core.home.HomeShortcutIconExtractor
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.Charset

/**
 * 读取用户填写的网页并提取图标候选。只在后台线程做网络访问，主线程回调结果。
 * 最多读取 512 KB HTML，最多跟随 5 次重定向，超时 5 秒，失败不阻塞编辑弹窗。
 */
object ShortcutIconFetcher {
    private const val MAX_HTML_BYTES = 512 * 1024
    private const val MAX_REDIRECTS = 5
    private const val TIMEOUT_MS = 5_000
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36"
    private val main = Handler(Looper.getMainLooper())

    fun fetchCandidates(
        pageUrl: String,
        onDone: (List<HomeShortcutIconCandidate>) -> Unit,
        onError: (String) -> Unit = {}
    ) {
        val normalized = pageUrl.trim()
        if (!normalized.startsWith("http://", true) && !normalized.startsWith("https://", true)) {
            onError("请先填写有效的 http/https 网页地址")
            return
        }
        Thread({
            val result = runCatching { fetch(normalized) }
            main.post {
                result.fold(
                    onSuccess = { onDone(it) },
                    onFailure = { onError(it.message ?: "读取网页失败") }
                )
            }
        }, "shortcut-icon-fetch").apply { isDaemon = true }.start()
    }

    internal fun fetch(pageUrl: String): List<HomeShortcutIconCandidate> {
        var current = URL(pageUrl)
        var connection: HttpURLConnection? = null
        try {
            for (attempt in 0..MAX_REDIRECTS) {
                if (current.protocol.lowercase() != "http" && current.protocol.lowercase() != "https") {
                    throw IOException("不支持的网页协议")
                }
                connection = (current.openConnection() as HttpURLConnection).apply {
                    connectTimeout = TIMEOUT_MS
                    readTimeout = TIMEOUT_MS
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty("Accept", "text/html,application/xhtml+xml;q=0.9,*/*;q=0.5")
                    setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.5")
                }
                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection.getHeaderField("Location")
                        ?: throw IOException("网页重定向缺少目标地址")
                    if (attempt == MAX_REDIRECTS) throw IOException("网页重定向次数过多")
                    val next = URI(current.toString()).resolve(location).toString()
                    if (!next.startsWith("http://", true) && !next.startsWith("https://", true)) {
                        throw IOException("网页重定向到了不支持的地址")
                    }
                    current = URL(next)
                    continue
                }
                if (code !in 200..299) throw IOException("网站返回 HTTP $code")
                val bytes = connection.inputStream.use { readLimited(it, MAX_HTML_BYTES) }
                val charset = charsetOf(connection.contentType)
                val html = bytes.toString(charset)
                return HomeShortcutIconExtractor.extract(html, current.toString())
            }
            return emptyList()
        } finally {
            runCatching { connection?.disconnect() }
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

    private fun charsetOf(contentType: String?): Charset {
        val name = Regex("""charset\s*=\s*["']?([A-Za-z0-9._-]+)""", RegexOption.IGNORE_CASE)
            .find(contentType.orEmpty())?.groupValues?.getOrNull(1)
        return runCatching { Charset.forName(name) }.getOrDefault(Charsets.UTF_8)
    }
}
