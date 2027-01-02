package cn.olfact.web.browser

import android.webkit.JavascriptInterface

/**
 * 页面内资源钩子（cat-catch `catch-script` 的 Android WebView 版本）的落点。
 *
 * 注入到每个文档（document-start，含 iframe）的脚本会把观察到的资源——XHR/fetch 的
 * responseURL 与 MIME、`performance.getEntriesByType('resource')` 里的所有子资源、
 * `<video>/<audio>/<source>/<img>` 的 src/currentSrc/poster、`<a download>`、动态插入节点、
 * MediaSource/MediaStream 的 blob: 地址——合并后批量 `JSON.stringify` 上报给本接口的
 * [report] 方法。每条消息带创建 WebView 时生成的一次性 capability；接口对象名也带随机后缀，
 * 页面脚本无法靠猜固定名调用。原生侧（[BrowserView]）校验通过后转给 [onResources]。
 *
 * 注意：`report` 运行在 WebView 的 JavaBridge 线程，不得直接做 UI 操作。
 */
class PageSnifferBridge internal constructor(
    private val capability: String,
    /** 已解析的页面资源列表；调用方（[BrowserView] → 浏览器外壳）负责切线程与去重。 */
    private val onResources: (List<PageResource>) -> Unit
) {
    /** 页面钩子上报的一条资源（字段全部来自页面，按不可信输入处理）。 */
    data class PageResource(
        val url: String,
        val kind: String? = null,
        val mime: String? = null,
        val size: Long? = null,
        val detectedBy: String? = null,
        val frame: String? = null,
        val ext: String? = null,
        val title: String? = null,
        val durationMs: Long? = null,
        val status: Int? = null,
        /** 发现该资源时所在文档；不能让迟到的批次跟随当前标签的新地址。 */
        val pageUrl: String? = null
    )

    @JavascriptInterface
    fun report(capability: String?, payload: String?) {
        if (capability != this.capability) return
        val text = payload?.takeIf { it.length <= MAX_PAYLOAD_CHARS && it.isNotBlank() } ?: return
        val list = runCatching { parse(text) }.getOrNull() ?: return
        if (list.isEmpty()) return
        runCatching { onResources(list) }
    }

    companion object {
        const val MAX_PAYLOAD_CHARS = 128 * 1024
        const val MAX_ITEMS_PER_REPORT = 64

        internal fun parse(payload: String): List<PageResource> {
            val array = org.json.JSONArray(payload)
            val out = ArrayList<PageResource>(minOf(array.length(), MAX_ITEMS_PER_REPORT))
            val n = minOf(array.length(), MAX_ITEMS_PER_REPORT)
            for (i in 0 until n) {
                val o = array.optJSONObject(i) ?: continue
                val url = o.optString("url").trim().take(4096)
                if (url.isEmpty()) continue
                val scheme = url.substringBefore(':', "").lowercase()
                if (scheme != "http" && scheme != "https" && scheme != "blob" && scheme != "data") continue
                out += PageResource(
                    url = url,
                    kind = o.optString("kind").takeIf { it.isNotBlank() }?.take(24),
                    mime = o.optString("mime").takeIf { it.isNotBlank() }?.take(120),
                    size = o.optLong("size", -1L).takeIf { it >= 0L },
                    detectedBy = o.optString("by").takeIf { it.isNotBlank() }?.take(16),
                    frame = o.optString("frame").takeIf { it.isNotBlank() }?.take(8),
                    ext = o.optString("ext").takeIf { it.isNotBlank() }?.take(12),
                    title = o.optString("title").takeIf { it.isNotBlank() }?.take(300),
                    durationMs = o.optLong("duration", -1L).takeIf { it > 0L },
                    status = o.optInt("status", -1).takeIf { it > 0 },
                    pageUrl = o.optString("pageUrl").trim().take(4096).takeIf { it.isNotBlank() }
                )
            }
            return out
        }

        /** 把一条页面资源转成统一的 [cn.olfact.core.api.MediaItem]，交给分类器补齐类别。 */
        fun toMediaItem(resource: PageResource, pageUrl: String?, pageTitle: String?): cn.olfact.core.api.MediaItem? {
            val url = resource.url
            if (url.isBlank()) return null
            val result = ResourceClassifier.classify(
                ResourceClassifier.Input(
                    url = url,
                    mime = resource.mime,
                    contentLength = resource.size,
                    suggestedExt = resource.ext,
                    resourceType = resource.kind
                )
            )
            val extras = LinkedHashMap<String, String>()
            extras["category"] = result.category.wire
            result.ext?.let { extras["ext"] = it }
            resource.mime?.let { extras["mime"] = it }
            resource.detectedBy?.let { extras["detectedBy"] = it }
            resource.frame?.let { extras["frame"] = it }
            resource.kind?.let { extras["domKind"] = it }
            resource.status?.let { extras["status"] = it.toString() }
            if (url.startsWith("blob:", true)) extras["mse"] = "1"
            return cn.olfact.core.api.MediaItem(
                url = url,
                type = result.mediaType,
                title = resource.title ?: result.title,
                pageUrl = pageUrl,
                pageTitle = pageTitle,
                mimeType = result.mime ?: resource.mime,
                contentLength = result.contentLength,
                durationMs = resource.durationMs,
                headers = emptyMap(),
                extras = extras
            )
        }
    }
}
