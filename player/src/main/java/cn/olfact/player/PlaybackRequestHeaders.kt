package cn.olfact.player

import java.net.URI

/**
 * 播放请求头策略：嗅探到的会话 Cookie / Authorization 只发给与媒体 URL 同源的请求。
 *
 * 下载链路（`download/util/Http.kt`）在 rc16 已做过同样的同源过滤；播放器此前把
 * `source.headers` 全部当默认请求头，HLS 播放列表解析出的分片/密钥若在另一个 CDN 域名，
 * 也会带上浏览器的会话 Cookie。这里与下载链路统一口径，抽成纯函数便于 JVM 单测。
 *
 * 注意（未覆盖边界）：Media3 的 `DefaultHttpDataSource` 在**单次 open 内部**跟随时重定向
 * 时会沿用同一份请求头，逐跳剥离需要自定义 `HttpDataSource`。本项目对「带敏感头」的播放
 * 请求改用 `SecureHttpDataSource`（显式逐跳判定 origin），其余走 Media3 默认实现；
 * 跨跳行为仍需真机抓包确认（审计原文证据等级就是推断）。
 */
internal object PlaybackRequestHeaders {

    /** 跨源时必须剥离的敏感头（按小写比较）。 */
    private val SENSITIVE = setOf("cookie", "cookie2", "authorization", "proxy-authorization")

    fun isSensitive(name: String): Boolean = name.lowercase() in SENSITIVE

    /** 非敏感头：可作为 DataSource 默认属性，重定向到任何域都不会带出凭据。 */
    fun nonSensitive(headers: Map<String, String>): Map<String, String> =
        headers.filterKeys { it.isNotBlank() && !isSensitive(it) }

    /**
     * 只有请求 URL 与媒体 URL 同源时才返回敏感头；解析失败/跨源一律返回空表。
     *
     * 宁可少带凭据（个别跨域鉴权媒体失败），也不能把会话 Cookie 发给第三方 CDN。
     */
    fun sensitiveFor(
        headers: Map<String, String>,
        mediaUrl: String,
        requestUrl: String
    ): Map<String, String> =
        if (sameOrigin(mediaUrl, requestUrl)) headers.filterKeys { isSensitive(it) } else emptyMap()

    /**
     * 单跳重定向后仍可发送的请求头。
     *
     * 同源：原样保留；跨源：剥离全部敏感头，且**不回加**——即使后续又跳回原域，也不会
     * 因为「已经回到原 origin」而重新拿到 Cookie（与下载链路 `Http.execute` 同一口径：
     * 一旦离开过原 origin，凭据就不该再出现在这条 DataSpec 的请求里）。
     */
    fun headersAfterRedirect(
        headers: Map<String, String>,
        fromUrl: String,
        toUrl: String
    ): Map<String, String> =
        if (sameOrigin(fromUrl, toUrl)) headers else nonSensitive(headers)

    fun sameOrigin(first: String, second: String): Boolean {
        val a = origin(first) ?: return false
        return a == origin(second)
    }

    private fun origin(url: String): Triple<String, String, Int>? = runCatching {
        val uri = URI(url)
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase() ?: return null
        val port = when {
            uri.port >= 0 -> uri.port
            scheme == "http" -> 80
            scheme == "https" -> 443
            else -> -1
        }
        if (port < 0) return null
        Triple(scheme, host, port)
    }.getOrNull()
}
