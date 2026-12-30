package cn.olfact.app.data

import cn.olfact.core.net.AppDns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 图片预览 / 二维码识别 / 查看源码等「按 URL 重新取一次」入口共用的 HTTP 客户端。
 *
 * 这些入口以前用 `java.net.URL.openConnection()` 直接走系统 DNS：开启 DoH 且系统 DNS
 * 被污染时，浏览器里能打开的站点这里全失败。现在统一走 OkHttp + [AppDns]
 * （`BackendInstall` 启动时把 DoH 的解析器挂到它上面），DoH 未启用时自动退回系统 DNS，
 * 与浏览器内核同一条解析链路。
 *
 * 全部为阻塞调用：调用方本来就在后台线程执行（`withContext(Dispatchers.IO)` 或
 * 自己的 `Thread`），超时、UA/Cookie/Referer 头与重定向行为保持原样。
 */
object DohAwareHttp {

    /** 三个入口原来的连接/读取超时都是 10–12 秒；默认取这一量级。 */
    const val DEFAULT_TIMEOUT_MS = 12_000

    private val baseClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(AppDns)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    private fun client(timeoutMs: Int): OkHttpClient =
        baseClient.newBuilder()
            .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .writeTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            // 只设 connect/read/write 挡不住「每读一点就重置 read timeout」的慢响应；
            // callTimeout 给整次请求一个总上限。
            .callTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .build()

    private fun buildRequest(url: String, headers: Map<String, String>): Request {
        val builder = Request.Builder().url(url).get()
        headers.forEach { (name, value) ->
            if (name.isNotBlank() && value.isNotBlank()) builder.header(name, value)
        }
        return builder.build()
    }

    /**
     * 同步 GET，把 2xx 响应交给 [consume]；非 2xx 抛 [IOException]（消息为 `HTTP <code>`），
     * 与旧的 `HttpURLConnection` 入口按状态码分类的失败文案保持一致。
     */
    fun <T> get(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Int = DEFAULT_TIMEOUT_MS,
        consume: (Response) -> T,
    ): T {
        client(timeoutMs).newCall(buildRequest(url, headers)).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            return consume(response)
        }
    }

    /**
     * 同步 GET 并读取字节；超过 [maxBytes] 立即放弃返回 null。
     *
     * 失败（网络 / 非 2xx / 超长）一律返回 null：调用方本来就把 null 当成「这张图取不到」。
     */
    fun fetchBytes(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Int = DEFAULT_TIMEOUT_MS,
        maxBytes: Int,
    ): ByteArray? = runCatching {
        get(url, headers, timeoutMs) { response ->
            val body = response.body
            val declared = body.contentLength()
            if (declared >= 0 && declared > maxBytes) return@get null
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0
            body.byteStream().use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > maxBytes) return@get null
                    out.write(buffer, 0, read)
                }
            }
            out.toByteArray()
        }
    }.getOrNull()
}
