package cn.olfact.web.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 网络日志纯逻辑：环形裁剪、状态回填、资源类型推断。 */
class NetworkLogTest {

    private fun entry(
        url: String,
        method: String = "GET",
        status: Int = 0,
        blocked: Boolean = false,
        at: Long = 0L
    ) = NetworkLogEntry(
        method = method,
        url = url,
        host = "example.com",
        kind = ResourceKind.OTHER,
        status = status,
        blocked = blocked,
        atMillis = at
    )

    @Test
    fun keepsOnlyNewestEntriesWhenCapacityExceeded() {
        val buffer = NetworkLogBuffer(capacity = 3)
        (1..5).forEach { buffer.record(entry("https://example.com/$it.js")) }
        val urls = buffer.snapshot().map { it.url }
        assertEquals(listOf(
            "https://example.com/3.js",
            "https://example.com/4.js",
            "https://example.com/5.js"
        ), urls)
        assertEquals(3, buffer.size())
    }

    @Test
    fun clearEmptiesBuffer() {
        val buffer = NetworkLogBuffer(capacity = 10)
        buffer.record(entry("https://example.com/a"))
        buffer.clear()
        assertEquals(0, buffer.size())
        assertTrue(buffer.snapshot().isEmpty())
    }

    @Test
    fun updateStatusFillsNewestUnknownEntryOnly() {
        val buffer = NetworkLogBuffer(capacity = 10)
        buffer.record(entry("https://example.com/api", status = 0))
        buffer.record(entry("https://example.com/other", status = 0))
        assertFalse(buffer.updateStatus("https://example.com/missing", 404))
        assertTrue(buffer.updateStatus("https://example.com/api", 500))
        val api = buffer.snapshot().first { it.url.endsWith("/api") }
        assertEquals(500, api.status)
        assertEquals("500", api.statusLabel)
        // 第二条没动
        assertEquals(0, buffer.snapshot().first { it.url.endsWith("/other") }.status)
    }

    @Test
    fun updateStatusSkipsKnownStatusAndNeedsPositiveCode() {
        val buffer = NetworkLogBuffer(capacity = 10)
        buffer.record(entry("https://example.com/a", status = 200))
        assertFalse(buffer.updateStatus("https://example.com/a", 404))
        assertFalse(buffer.updateStatus("https://example.com/a", 0))
    }

    @Test
    fun entryPathDropsSchemeAndHost() {
        val item = entry("https://cdn.example.com/img/a.png?x=1#frag")
        // 路径保留查询串与片段：排查时「哪个变体被请求」正是关键信息。
        assertEquals("/img/a.png?x=1#frag", item.path)
        assertEquals("/", entry("https://example.com").path)
    }

    @Test
    fun blockedEntryIsLabelledAsIntercepted() {
        val item = entry("https://ads.example.com/x.js", blocked = true)
        assertEquals("拦截", item.statusLabel)
    }

    @Test
    fun resourceKindPrefersMainFrameDocument() {
        assertEquals(
            ResourceKind.DOCUMENT,
            ResourceKind.of("https://example.com/a.css", emptyMap(), isMainFrame = true)
        )
    }

    @Test
    fun resourceKindUsesSecFetchDestHeaderCaseInsensitively() {
        assertEquals(
            ResourceKind.IMAGE,
            ResourceKind.of("https://example.com/a", mapOf("Sec-Fetch-Dest" to "image"), false)
        )
        assertEquals(
            ResourceKind.XHR,
            ResourceKind.of("https://example.com/a", mapOf("sec-fetch-dest" to "empty"), false)
        )
    }

    @Test
    fun resourceKindFallsBackToExtension() {
        assertEquals(ResourceKind.SCRIPT, ResourceKind.of("https://example.com/app.js?v=2", emptyMap(), false))
        assertEquals(ResourceKind.STYLESHEET, ResourceKind.of("https://example.com/site.css", emptyMap(), false))
        assertEquals(ResourceKind.FONT, ResourceKind.of("https://example.com/f.woff2", emptyMap(), false))
        assertEquals(ResourceKind.MEDIA, ResourceKind.of("https://example.com/live.m3u8", emptyMap(), false))
        assertEquals(ResourceKind.DOCUMENT, ResourceKind.of("https://example.com/page/", emptyMap(), false))
        assertEquals(ResourceKind.OTHER, ResourceKind.of("https://example.com/file.bin", emptyMap(), false))
    }

    @Test
    fun headerLookupIgnoresCaseAndReturnsNullWhenMissing() {
        val headers = mapOf("Accept" to "*/*", "user-agent" to "x")
        assertEquals("*/*", ResourceKind.headerOf(headers, "accept"))
        assertEquals("x", ResourceKind.headerOf(headers, "User-Agent"))
        assertNull(ResourceKind.headerOf(headers, "cookie"))
    }

    @Test
    fun webRequestLogRecordNormalizesMethodAndHost() {
        WebRequestLog.clear()
        WebRequestLog.record(
            method = "",
            url = "https://example.com/a.js",
            headers = emptyMap(),
            isMainFrame = false,
            elapsedMs = 12
        )
        val item = WebRequestLog.snapshot().single()
        assertEquals("GET", item.method)
        assertEquals("example.com", item.host)
        assertEquals(12L, item.elapsedMs)
        WebRequestLog.clear()
        assertEquals(0, WebRequestLog.size())
    }
}
