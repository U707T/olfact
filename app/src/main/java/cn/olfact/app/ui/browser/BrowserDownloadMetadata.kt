package cn.olfact.app.ui.browser

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings

/**
 * 下载请求头快照：页面内下载（`DownloadListener`）与长按菜单「下载」共用。
 *
 * 两个入口对同一份资源的请求头口径必须一致：页面内下载带 WebView Cookie/UA 能成功，
 * 长按菜单缺这些头时，登录态资源会 403 或拿回登录页 HTML。
 */
object BrowserDownloadMetadata {

    /** Cookie 串 → 下载请求头；空白返回空表（不发送 "Cookie: "）。 */
    fun headers(cookie: String?): Map<String, String> =
        cookie?.takeIf { it.isNotBlank() }?.let { mapOf("Cookie" to it) }.orEmpty()

    /** 取 WebView 对某个 URL 的 Cookie（长按菜单用；页面内下载直接传请求 URL）。 */
    fun cookieFor(url: String): String? = runCatching {
        CookieManager.getInstance().getCookie(url)
    }.getOrNull()

    fun headersFor(url: String): Map<String, String> = headers(cookieFor(url))

    /**
     * WebView 默认 UA。长按路径拿不到具体渲染器实例，用系统默认 UA 兜底；
     * 用户自定义 UA 的网页走页面内下载入口（带真实 `request.userAgent`）。
     */
    fun defaultUserAgent(context: Context): String? = runCatching {
        WebSettings.getDefaultUserAgent(context.applicationContext)
    }.getOrNull()?.takeIf { it.isNotBlank() }
}
