package cn.olfact.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackRequestHeadersTest {

    private val headers = mapOf(
        "Cookie" to "sid=abc",
        "Authorization" to "Bearer token",
        "Origin" to "https://page.test",
        "X-Play" to "1"
    )

    @Test
    fun `same origin comparison ignores default ports and case`() {
        assertTrue(PlaybackRequestHeaders.sameOrigin("https://cdn.test/a.m3u8", "https://CDN.test:443/b.ts"))
        assertTrue(PlaybackRequestHeaders.sameOrigin("http://cdn.test/a", "http://cdn.test:80/b"))
        assertFalse(PlaybackRequestHeaders.sameOrigin("https://cdn.test/a", "https://other.test/b"))
        assertFalse(PlaybackRequestHeaders.sameOrigin("https://cdn.test/a", "http://cdn.test/b"))
        assertFalse(PlaybackRequestHeaders.sameOrigin("https://cdn.test/a", "https://cdn.test:8443/b"))
        assertFalse(PlaybackRequestHeaders.sameOrigin("https://cdn.test/a", "not a url"))
        assertFalse(PlaybackRequestHeaders.sameOrigin("file:///a", "file:///a"))
    }

    @Test
    fun `sensitive headers are only attached to same-origin requests`() {
        val same = PlaybackRequestHeaders.sensitiveFor(headers, "https://cdn.test/a.m3u8", "https://cdn.test/seg.ts")
        assertEquals(mapOf("Cookie" to "sid=abc", "Authorization" to "Bearer token"), same)

        val cross = PlaybackRequestHeaders.sensitiveFor(headers, "https://cdn.test/a.m3u8", "https://other.test/seg.ts")
        assertTrue("跨源必须剥离 Cookie/Authorization", cross.isEmpty())
    }

    @Test
    fun `non-sensitive headers keep referer and custom headers but drop credentials`() {
        val safe = PlaybackRequestHeaders.nonSensitive(headers)
        assertEquals(mapOf("Origin" to "https://page.test", "X-Play" to "1"), safe)
        assertFalse(safe.keys.any { PlaybackRequestHeaders.isSensitive(it) })
    }

    @Test
    fun `跨源重定向剥离敏感头且跳回原域也不恢复`() {
        val from = "https://cdn.test/a.m3u8"
        // 同源（默认端口归一后）重定向：保留全部请求头。
        assertEquals(
            headers,
            PlaybackRequestHeaders.headersAfterRedirect(headers, from, "https://CDN.test:443/b.ts")
        )
        // 跨源：Cookie/Authorization 剥离，Referer/自定义头保留。
        assertEquals(
            mapOf("Origin" to "https://page.test", "X-Play" to "1"),
            PlaybackRequestHeaders.headersAfterRedirect(headers, from, "https://other.test/b.ts")
        )
        // 协议从 https 变 http 也算跨源。
        assertEquals(
            mapOf("Origin" to "https://page.test", "X-Play" to "1"),
            PlaybackRequestHeaders.headersAfterRedirect(headers, from, "http://cdn.test/b.ts")
        )
        // 解析失败的目标保守按跨源处理。
        assertEquals(
            mapOf("Origin" to "https://page.test", "X-Play" to "1"),
            PlaybackRequestHeaders.headersAfterRedirect(headers, from, "not a url")
        )
    }
}
