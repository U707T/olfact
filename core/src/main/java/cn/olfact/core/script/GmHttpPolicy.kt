package cn.olfact.core.script

import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import java.io.IOException

/** GM 原生 HTTP 的重定向、敏感请求头与文本解码策略。 */
internal object GmHttpPolicy {
    const val MAX_REDIRECTS = 20

    private val REDIRECT_CODES = setOf(300, 301, 302, 303, 307, 308)
    private val SENSITIVE_HEADERS = setOf("Cookie", "Cookie2", "Authorization", "Proxy-Authorization")

    fun sameOrigin(first: HttpUrl, second: HttpUrl): Boolean =
        first.scheme == second.scheme && first.host.equals(second.host, ignoreCase = true) &&
            first.port == second.port

    fun stripSensitiveHeaders(request: Request): Request = request.newBuilder().apply {
        SENSITIVE_HEADERS.forEach(::removeHeader)
    }.build()

    fun stripCookies(request: Request): Request = request.newBuilder()
        .removeHeader("Cookie")
        .removeHeader("Cookie2")
        .build()

    /**
     * 采用 OkHttp 的常见改写规则；Location 由 OkHttp 规范化，支持相对地址。
     * 不识别或没有 Location 的 3xx 留给调用方作为最终响应读取。
     */
    fun followUpRequest(response: Response): Request? {
        if (response.code !in REDIRECT_CODES) return null
        val location = response.header("Location") ?: return null
        val target = response.request.url.resolve(location)
            ?: throw IOException("无效的 GM_xmlhttpRequest 重定向地址")
        val oldMethod = response.request.method.uppercase()
        val toGet = (response.code == 303 && oldMethod != "HEAD") ||
            ((response.code == 301 || response.code == 302) && oldMethod != "GET" && oldMethod != "HEAD")
        return response.request.newBuilder()
            .url(target)
            .method(if (toGet) "GET" else response.request.method, if (toGet) null else response.request.body)
            .build()
    }

    /** 显式 charset 优先，BOM 可识别 UTF-8/16；默认与既有实现一致为 UTF-8。 */
    fun decodeText(bytes: ByteArray, contentType: String?): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        val charset = runCatching {
            contentType?.toMediaTypeOrNull()?.charset(Charsets.UTF_8)
        }.getOrNull() ?: Charsets.UTF_8
        return String(bytes, charset)
    }
}
