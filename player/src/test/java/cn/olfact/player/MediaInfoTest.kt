package cn.olfact.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 嗅探结果里的「时长 / 大小」解析（P1-5）：纯文本/响应头解析，不联网。 */
class MediaInfoTest {

    @Test
    fun `HLS 时长按 EXTINF 汇总`() {
        val playlist = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:10
            #EXTINF:9.009,片头
            seg0.ts
            #EXTINF:9.009,
            seg1.ts
            #EXTINF:3.5,
            seg2.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        // 9.009 + 9.009 + 3.5 = 21.518s → 21518ms
        assertEquals(21_518L, MediaInfo.hlsDurationMs(playlist))
    }

    @Test
    fun `master playlist 没有时长`() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
            360p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1600000,RESOLUTION=1280x720
            720p/index.m3u8
        """.trimIndent()
        assertEquals(MediaInfo.TIME_UNSET, MediaInfo.hlsDurationMs(master))
    }

    @Test
    fun `非法或空的播放列表`() {
        assertEquals(MediaInfo.TIME_UNSET, MediaInfo.hlsDurationMs(""))
        assertEquals(MediaInfo.TIME_UNSET, MediaInfo.hlsDurationMs("#EXTM3U\n#EXT-X-ENDLIST"))
        assertEquals(MediaInfo.TIME_UNSET, MediaInfo.hlsDurationMs("#EXTINF:abc,\nseg.ts"))
        assertEquals(MediaInfo.TIME_UNSET, MediaInfo.hlsDurationMs("#EXTINF:-1,\nseg.ts"))
    }

    @Test
    fun `大小优先取 Content-Length`() {
        assertEquals(1234L, MediaInfo.contentLengthOf("1234", "bytes 0-0/9999"))
        assertEquals(1234L, MediaInfo.contentLengthOf(" 1234 ", null))
    }

    @Test
    fun `没有 Content-Length 时取 Content-Range 总量`() {
        assertEquals(9_999L, MediaInfo.contentLengthOf(null, "bytes 0-0/9999"))
        assertEquals(5L, MediaInfo.contentLengthOf("0", "bytes 0-4/5"))
    }

    @Test
    fun `未知大小返回 -1`() {
        assertEquals(MediaInfo.TIME_UNSET, MediaInfo.contentLengthOf(null, null))
        assertEquals(MediaInfo.TIME_UNSET, MediaInfo.contentLengthOf("-1", "bytes */0"))
        assertEquals(MediaInfo.TIME_UNSET, MediaInfo.contentLengthOf(null, "bytes 0-0/*"))
    }

    @Test
    fun `是否需要探测`() {
        assertTrue(MediaInfo.needsDurationProbe(null))
        assertTrue(MediaInfo.needsDurationProbe(0))
        assertFalse(MediaInfo.needsDurationProbe(90_000))
        assertTrue(MediaInfo.needsSizeProbe(null))
        assertFalse(MediaInfo.needsSizeProbe(1024))
    }

    @Test
    fun `大小格式化`() {
        assertEquals("512.0 B", MediaInfo.formatSize(512))
        assertEquals("1.0 KB", MediaInfo.formatSize(1024))
        assertEquals("1.5 MB", MediaInfo.formatSize(1024L * 1024 + 512L * 1024))
        assertEquals("2.0 GB", MediaInfo.formatSize(2L * 1024 * 1024 * 1024))
        assertNull(MediaInfo.formatSize(0))
        assertNull(MediaInfo.formatSize(-1))
    }
}
