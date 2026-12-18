package cn.olfact.app.ui.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 媒体直链判断与 MIME 猜测（纯 JVM）。 */
class CastMediaTest {

    @Test
    fun onlyHttpAndHttpsUrlsAreCastable() {
        assertTrue(CastMedia.isSupportedUrl("http://example.com/a.mp4"))
        assertTrue(CastMedia.isSupportedUrl("HTTPS://example.com/a.m3u8"))
        assertFalse(CastMedia.isSupportedUrl("ftp://example.com/a.mp4"))
        assertFalse(CastMedia.isSupportedUrl("magnet:?xt=urn:btih:abc"))
        assertFalse(CastMedia.isSupportedUrl(""))
    }

    @Test
    fun mimeIsGuessedFromExtension() {
        assertEquals("video/mp4", CastMedia.mimeFromUrl("http://example.com/a.mp4"))
        assertEquals("video/mp4", CastMedia.mimeFromUrl("http://example.com/a.MP4?token=1&x=2"))
        assertEquals("video/x-matroska", CastMedia.mimeFromUrl("http://example.com/a.mkv"))
        assertEquals(
            "application/vnd.apple.mpegurl",
            CastMedia.mimeFromUrl("http://example.com/live/index.m3u8#frag")
        )
        assertEquals("audio/mpeg", CastMedia.mimeFromUrl("http://example.com/a.mp3"))
        assertNull(CastMedia.mimeFromUrl("http://example.com/play?id=1"))
        assertNull(CastMedia.mimeFromUrl("http://example.com/a"))
    }
}
