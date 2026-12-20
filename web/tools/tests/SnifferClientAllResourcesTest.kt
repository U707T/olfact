package cn.olfact.web.browser

import android.webkit.WebResourceRequest
import android.webkit.WebView
import cn.olfact.core.api.MediaItem
import cn.olfact.core.api.MediaSniffer
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 全资源嗅探：BrowserClient 不再用扩展名白名单过滤（旧实现只有 .mp4/.m3u8 等 GET 会进入嗅探）。
 * 用纯 JVM 替身 WebView（web/tools/support）运行；Gradle 单测里的 android.jar WebView 是抽象类，
 * 本文件由 web/tools/test-web.ps1 的纯 JVM 入口编译执行（tests 目录）。
 */
class SnifferClientAllResourcesTest {

    /** 纯 JVM 入口的 android-webkit 替身把 WebResourceRequest 写成 Kotlin 属性（Gradle 用真实 SDK）。 */
    private class FakeRequest(
        private val u: String,
        private val m: String,
        private val h: Map<String, String>,
        private val main: Boolean
    ) : WebResourceRequest {
        override val url: Uri get() = Uri.parse(u)
        override val isForMainFrame: Boolean get() = main
        override val method: String get() = m
        override val requestHeaders: Map<String, String> get() = LinkedHashMap(h)
        override val isRedirect: Boolean get() = false
    }

    private fun request(url: String, method: String = "GET", dest: String? = null, main: Boolean = false) =
        FakeRequest(url, method, buildMap { if (dest != null) put("Sec-Fetch-Dest", dest) }, main)

    @Test fun `every resource kind reaches the sniffer without extension whitelist`() {
        val seen = ArrayList<MediaItem>()
        val sniffer = object : MediaSniffer {
            override fun onMediaDetected(item: MediaItem) { synchronized(seen) { seen += item } }
        }
        val client = BrowserClient("tab", { BrowserConfig() }, sniffer = sniffer)
        val view = WebView(android.content.Context())
        client.onPageStarted(view, "https://page.example/watch", null)
        assertNull(client.shouldInterceptRequest(view, request("https://page.example/watch", main = true)))
        assertNull(client.shouldInterceptRequest(view, request("https://cdn.example/play?id=7", dest = "video")))
        assertNull(client.shouldInterceptRequest(view, request("https://cdn.example/img", dest = "image")))
        assertNull(client.shouldInterceptRequest(view, request("https://cdn.example/api", method = "POST")))
        assertNull(client.shouldInterceptRequest(view, request("https://cdn.example/app.js")))
        assertEquals(5, seen.size)
        assertEquals("video", seen[1].extras["category"])
        assertEquals("image", seen[2].extras["category"])
        assertEquals("POST", seen[3].extras["method"])
        assertEquals("script", seen[4].extras["category"])
        assertEquals("https://page.example/watch", seen[2].pageUrl)
        assertEquals("network", seen[2].extras["detectedBy"])
    }

    @Test fun `sniffer disabled in config receives nothing`() {
        val seen = ArrayList<MediaItem>()
        val sniffer = object : MediaSniffer { override fun onMediaDetected(item: MediaItem) { seen += item } }
        val client = BrowserClient("tab", { BrowserConfig(snifferEnabled = false) }, sniffer = sniffer)
        val view = WebView(android.content.Context())
        client.onPageStarted(view, "https://page.example/", null)
        client.shouldInterceptRequest(view, request("https://cdn.example/v.mp4"))
        assertTrue(seen.isEmpty())
    }

    @Test fun `response probe results are delivered as enriched media`() {
        val seen = java.util.concurrent.CopyOnWriteArrayList<MediaItem>()
        val sniffer = object : MediaSniffer { override fun onMediaDetected(item: MediaItem) { seen += item } }
        val probe = ResponseProbe(fetcher = { ResponseProbe.ProbeResponse(200, mapOf("Content-Type" to "application/vnd.apple.mpegurl", "Content-Length" to "77")) })
        try {
            val client = BrowserClient("tab", { BrowserConfig() }, sniffer = sniffer, responseProbe = probe)
            val view = WebView(android.content.Context())
            client.onPageStarted(view, "https://page.example/", null)
            client.shouldInterceptRequest(view, request("https://cdn.example/stream?id=1", dest = "video"))
            val deadline = System.currentTimeMillis() + 3000
            while (seen.none { it.mimeType == "application/vnd.apple.mpegurl" } && System.currentTimeMillis() < deadline) {
                Thread.sleep(20)
            }
            val enriched = seen.firstOrNull { it.mimeType == "application/vnd.apple.mpegurl" }
            assertEquals(MediaTypeAccess.hls, enriched?.type)
            assertEquals(77L, enriched?.contentLength)
            assertEquals("1", enriched?.extras?.get("probed"))
        } finally { probe.close() }
    }

    private object MediaTypeAccess { val hls = cn.olfact.core.api.MediaType.HLS }
}
