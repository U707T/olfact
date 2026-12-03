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
}
