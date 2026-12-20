package cn.olfact.web.browser

import cn.olfact.core.api.MediaType

/**
 * 从 URL 判断媒体类型。旧实现只看路径扩展名，作为「白名单」决定是否嗅探；
 * 现在只保留为**分类提示**（例如浏览器「继续播放提示」用它判断是不是可播地址），
 * 嗅探入口不再用它过滤请求，统一走 [ResourceClassifier]。
 */
object MediaTypes {

    /** URL 本身能推断出可播放媒体类型时返回；推不出返回 null（不代表不是资源）。 */
    fun of(url: String): MediaType? {
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return null
        if (!uri.scheme.equals("http", true) && !uri.scheme.equals("https", true)) return null
        if (uri.rawAuthority.isNullOrEmpty()) return null
        val result = ResourceClassifier.classify(ResourceClassifier.Input(url = url))
        return result.mediaType.takeIf { it != MediaType.OTHER }
    }

    /** Preserve request context, not Chromium's byte range, validators, or transport headers. */
    internal fun replayHeaders(request: Map<String, String>, userAgent: String?): Map<String, String> = buildMap {
        for (name in listOf("Referer", "User-Agent", "Cookie", "Authorization", "Origin")) {
            val value = request.entries.firstOrNull { it.key.equals(name, true) }?.value
                ?: userAgent.takeIf { name == "User-Agent" }
            if (!value.isNullOrBlank()) put(name, value)
        }
    }

    fun isMedia(url: String): Boolean = of(url) != null
}
