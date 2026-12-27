package cn.olfact.download

import cn.olfact.download.m3u8.M3u8Parser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M3u8ParserTest {

    private val mediaPlaylist = """
        #EXTM3U
        #EXT-X-VERSION:3
        #EXT-X-TARGETDURATION:10
        #EXT-X-MEDIA-SEQUENCE:7
        #EXTINF:9.009,
        seg0.ts
        #EXTINF:9.009,
        https://cdn.example.com/seg1.ts?token=abc
        #EXT-X-DISCONTINUITY
        #EXTINF:3.003,广告时间
        ads/ad2.ts
        #EXT-X-ENDLIST
    """.trimIndent()

    @Test
    fun `解析 media playlist 的基本字段`() {
        val playlist = M3u8Parser.parse(mediaPlaylist, "https://cdn.example.com/path/index.m3u8")
        assertEquals(false, playlist.isMaster)
        assertEquals(3, playlist.segmentCount)
        assertEquals(10, playlist.targetDurationSec)
        assertEquals(7L, playlist.mediaSequence)
        assertTrue(playlist.ended)
        assertEquals(21_021L, playlist.totalDurationMs)
        assertEquals("https://cdn.example.com/path/seg0.ts", playlist.segments[0].uri)
        assertEquals("https://cdn.example.com/seg1.ts?token=abc", playlist.segments[1].uri)
        assertEquals(7L, playlist.segments[0].sequence)
        assertEquals(9L, playlist.segments[2].sequence)
        assertTrue(playlist.segments[2].discontinuity)
        assertEquals("广告时间", playlist.segments[2].title)
    }

    @Test
    fun `master playlist 选最高码率`() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,CODECS="avc1.42e01e,mp4a.40.2"
            360p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2400000,RESOLUTION=1280x720,CODECS="avc1.4d401f,mp4a.40.2"
            720p/index.m3u8
        """.trimIndent()
        val playlist = M3u8Parser.parse(master, "https://cdn.example.com/live/master.m3u8")
        assertTrue(playlist.isMaster)
        assertEquals(2, playlist.variants.size)
        assertEquals("https://cdn.example.com/live/720p/index.m3u8", playlist.bestVariant()?.uri)
        assertEquals(2400000L, playlist.bestVariant()?.bandwidth)
        assertEquals(720, playlist.bestVariant()?.height)
        assertEquals("https://cdn.example.com/live/360p/index.m3u8", playlist.variantFor(400)?.uri)
    }

    @Test
    fun `AES-128 密钥与 IV 解析`() {
        val encrypted = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-KEY:METHOD=AES-128,URI="https://keys.example.com/k1",IV=0x000102030405060708090A0B0C0D0E0F
            #EXTINF:6.0,
            a.ts
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:6.0,
            b.ts
        """.trimIndent()
        val playlist = M3u8Parser.parse(encrypted, "https://cdn.example.com/v/index.m3u8")
        assertTrue(playlist.hasEncryption)
        val key = playlist.segments[0].key
        assertNotNull(key)
        assertTrue(key!!.isAes128)
        assertEquals("https://keys.example.com/k1", key.uri)
        assertEquals("0x000102030405060708090A0B0C0D0E0F", key.ivHex)
        assertNull(playlist.segments[1].key?.uri)
        assertEquals(false, playlist.segments[1].key!!.isEncrypted)
    }

    @Test
    fun `CUE-OUT 区间内的分片标记为广告`() {
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.0,
            normal1.ts
            #EXT-X-CUE-OUT:30
            #EXTINF:6.0,
            ad1.ts
            #EXTINF:6.0,
            ad2.ts
            #EXT-X-CUE-IN
            #EXTINF:6.0,
            normal2.ts
        """.trimIndent()
        val parsed = M3u8Parser.parse(playlist, "https://cdn.example.com/v/index.m3u8")
        assertEquals(listOf(false, true, true, false), parsed.segments.map { it.adBreak })
    }

    @Test
    fun `带时长的普通 DATERANGE 不会把后续分片标成广告`() {
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.0,
            normal1.ts
            #EXT-X-DATERANGE:ID="broadcast-1",CLASS="com.example.download",START-DATE="2026-01-01T00:00:00Z",DURATION=60.0
            #EXTINF:6.0,
            normal2.ts
            #EXTINF:6.0,
            normal3.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val parsed = M3u8Parser.parse(playlist, "https://cdn.example.com/v/index.m3u8")
        assertEquals(listOf(false, false, false), parsed.segments.map { it.adBreak })
    }

    @Test
    fun `无时长的普通 DATERANGE 以及 UUID 含 ad 不会把后续分片标成广告`() {
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.0,
            normal1.ts
            #EXT-X-DATERANGE:ID="download-550e8400-e29b-41d4-a716-446655440000",CLASS="com.example.broadcast",START-DATE="2026-01-01T00:00:00Z"
            #EXTINF:6.0,
            normal2.ts
            #EXTINF:6.0,
            normal3.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val parsed = M3u8Parser.parse(playlist, "https://cdn.example.com/v/index.m3u8")
        assertEquals(listOf(false, false, false), parsed.segments.map { it.adBreak })
    }

    @Test
    fun `明确的 DATERANGE 广告标记仍会标记区间`() {
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.0,
            normal1.ts
            #EXT-X-DATERANGE:ID="ad-break-1",DURATION=12.0
            #EXTINF:6.0,
            ad1.ts
            #EXTINF:6.0,
            ad2.ts
            #EXTINF:6.0,
            normal2.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val parsed = M3u8Parser.parse(playlist, "https://cdn.example.com/v/index.m3u8")
        assertEquals(listOf(false, true, true, false), parsed.segments.map { it.adBreak })
    }

    @Test
    fun `EXT-X-MAP 与 BYTERANGE`() {
        val playlist = """
            #EXTM3U
            #EXT-X-MAP:URI="init.mp4"
            #EXT-X-BYTERANGE:1000@0
            #EXTINF:4.0,
            file.mp4
        """.trimIndent()
        val segment = M3u8Parser.parse(playlist, "https://cdn.example.com/v/index.m3u8").segments.single()
        assertEquals("https://cdn.example.com/v/init.mp4", segment.mapUri)
        assertEquals(1000L, segment.byteRangeLength)
        assertEquals(0L, segment.byteRangeOffset)
    }

    @Test
    fun `属性解析支持引号内逗号`() {
        val attrs = M3u8Parser.parseAttributes(
            """BANDWIDTH=1000,CODECS="avc1.4d401f,mp4a.40.2",RESOLUTION=1280x720"""
        )
        assertEquals("1000", attrs["BANDWIDTH"])
        assertEquals("avc1.4d401f,mp4a.40.2", attrs["CODECS"])
        assertEquals("1280x720", attrs["RESOLUTION"])
    }

    @Test(expected = IllegalArgumentException::class)
    fun `非 m3u8 内容直接抛错`() {
        M3u8Parser.parse("<html>404</html>", "https://a.com/x.m3u8")
    }

    @Test fun `implicit ranges are resolved before any ad filtering`() {
        val parsed = M3u8Parser.parse("""
            #EXTM3U
            #EXT-X-MAP:URI="all.mp4",BYTERANGE="12@0"
            #EXT-X-BYTERANGE:20@12
            #EXTINF:1,
            all.mp4
            #EXT-X-BYTERANGE:30
            #EXTINF:1,
            all.mp4
        """.trimIndent(), "https://example.com/index.m3u8")
        assertEquals(listOf(12L, 32L), parsed.segments.map { it.byteRangeOffset })
        assertEquals(12L, parsed.segments.first().mapByteRangeLength)
        assertEquals(0L, parsed.segments.first().mapByteRangeOffset)
    }

    @Test fun `external audio group is linked from master variant`() {
        val parsed = M3u8Parser.parse("""
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="English",URI="audio/en.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=900000,AUDIO="aud"
            video/index.m3u8
        """.trimIndent(), "https://example.com/master.m3u8")
        assertEquals(setOf("aud"), parsed.externalAudioGroupIds)
        assertEquals("aud", parsed.bestVariant()?.audioGroupId)
    }

    @Test fun `audio renditions record uri group name default and language`() {
        val parsed = M3u8Parser.parse("""
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="English",LANGUAGE="en",DEFAULT=YES,URI="audio/en.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Chinese",LANGUAGE="zh",URI="audio/zh.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Embedded"
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="English",URI="subs/en.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=900000,AUDIO="aud"
            video/index.m3u8
        """.trimIndent(), "https://example.com/master.m3u8")
        assertEquals(2, parsed.audioRenditions.size)
        val english = parsed.audioRenditions[0]
        assertEquals("https://example.com/audio/en.m3u8", english.uri)
        assertEquals("aud", english.groupId)
        assertEquals("English", english.name)
        assertEquals("en", english.language)
        assertTrue(english.default)
        assertTrue(english.autoselect.not())
        assertEquals("https://example.com/audio/zh.m3u8", parsed.audioRenditions[1].uri)
        // 没有独立 URI 的 rendition 不能被选中（复用视频内嵌音轨）；字幕 rendition 不混入音频列表。
        assertEquals("English", parsed.audioRenditionFor("aud")?.name)
        assertNull(parsed.audioRenditionFor("subs"))
    }

    @Test fun `audio rendition selection prefers default then autoselect then first`() {
        fun parsed(lines: String) = M3u8Parser.parse(
            "#EXTM3U\n$lines\n#EXT-X-STREAM-INF:BANDWIDTH=100,AUDIO=\"aud\"\nv.m3u8",
            "https://example.com/master.m3u8"
        )
        assertEquals("B", parsed(
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"A\",URI=\"a.m3u8\"\n" +
                "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"B\",AUTOSELECT=YES,URI=\"b.m3u8\""
        ).audioRenditionFor("aud")?.name)
        assertEquals("C", parsed(
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"A\",AUTOSELECT=YES,URI=\"a.m3u8\"\n" +
                "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"C\",DEFAULT=YES,URI=\"c.m3u8\""
        ).audioRenditionFor("aud")?.name)
        assertNull(parsed("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"other\",NAME=\"A\",URI=\"a.m3u8\"")
            .audioRenditionFor("aud"))
    }

    @Test fun `map captures key and IV active at declaration rather than later media key`() {
        val parsed = M3u8Parser.parse("""
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="map.key",IV=0x00000000000000000000000000000001
            #EXT-X-MAP:URI="init.mp4"
            #EXT-X-KEY:METHOD=AES-128,URI="segment.key",IV=0x00000000000000000000000000000002
            #EXTINF:1,
            segment.ts
        """.trimIndent(), "https://example.com/index.m3u8").segments.single()
        assertEquals("https://example.com/map.key", parsed.mapKey?.uri)
        assertEquals("0x00000000000000000000000000000001", parsed.mapKey?.ivHex)
        assertEquals("https://example.com/segment.key", parsed.key?.uri)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `implicit byte range cannot continue a different resource`() {
        M3u8Parser.parse("#EXTM3U\n#EXT-X-BYTERANGE:3@0\na.ts\n#EXT-X-BYTERANGE:3\nb.ts",
            "https://example.com/index.m3u8")
    }
}
