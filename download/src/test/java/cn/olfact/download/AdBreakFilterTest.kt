package cn.olfact.download

import cn.olfact.download.m3u8.AdBreakFilter
import cn.olfact.download.m3u8.AdFilterConfig
import cn.olfact.download.m3u8.M3u8Parser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdBreakFilterTest {

    private fun segmentsOf(body: String): List<cn.olfact.download.m3u8.M3u8Segment> =
        M3u8Parser.parse(
            "#EXTM3U\n#EXT-X-TARGETDURATION:6\n$body",
            "https://cdn.example.com/v/index.m3u8",
        ).segments

    @Test
    fun `丢弃 cue-out 区间并保留其余分片`() {
        val segments = segmentsOf(
            """
            #EXTINF:6.0,
            a.ts
            #EXT-X-CUE-OUT:12
            #EXTINF:6.0,
            ad1.ts
            #EXTINF:6.0,
            ad2.ts
            #EXT-X-CUE-IN
            #EXTINF:6.0,
            b.ts
            """.trimIndent()
        )
        val result = AdBreakFilter.filter(segments)
        assertEquals(2, result.dropped)
        assertEquals(listOf("a.ts", "b.ts"), result.segments.map { it.uri.substringAfterLast('/') })
    }

    @Test
    fun `丢弃 URL 带广告标记的分片`() {
        val segments = segmentsOf(
            """
            #EXTINF:6.0,
            ok.ts
            #EXTINF:6.0,
            https://ads.example.com/preroll/x.ts
            #EXTINF:6.0,
            ok2.ts
            """.trimIndent()
        )
        val result = AdBreakFilter.filter(segments)
        assertEquals(1, result.dropped)
        assertEquals(2, result.segments.size)
        assertTrue(result.segments.last().discontinuity)
    }

    @Test fun `无确定终点或跨越分片边界时不截断正片`() {
        listOf(
            "#EXT-X-DATERANGE:ID=ad,END-DATE=2099-01-01T00:00:00Z",
            "#EXT-X-DATERANGE:ID=ad,START-DATE=2020-01-01T00:00:00Z,DURATION=6",
            "#EXT-X-CUE-OUT:Infinity", "#EXT-X-CUE-OUT:30", "#EXT-X-CUE-OUT:6.1", "#EXT-X-AD",
        ).forEach { marker ->
            val parts = segmentsOf("#EXTINF:6,\na.ts\n$marker\n#EXTINF:6,\nb.ts\n#EXTINF:6,\nc.ts\n#EXT-X-ENDLIST")
            assertTrue(marker, parts.none { it.adBreak })
        }
        assertTrue(segmentsOf("#EXT-X-CUE-OUT:6\na.ts\n#EXTINF:6,\nb.ts").none { it.adBreak })
    }

    @Test fun `日期区间只使用对齐的媒体时间`() {
        val parts = segmentsOf("""
            #EXT-X-DATERANGE:ID=ad,START-DATE=2020-01-01T00:00:00Z,END-DATE=2020-01-01T00:00:06Z
            #EXT-X-PROGRAM-DATE-TIME:2020-01-01T08:00:00+08:00
            #EXTINF:6,
            a.ts
            #EXTINF:6,
            b.ts
        """.trimIndent())
        assertEquals(listOf(true, false), parts.map { it.adBreak })
    }

    @Test
    fun `带与不带时长的合法 DATERANGE 元数据全部保留`() {
        val segments = segmentsOf(
            """
            #EXTINF:6.0,
            normal1.ts
            #EXT-X-DATERANGE:ID="broadcast-1",CLASS="com.example.download",DURATION=60.0
            #EXTINF:6.0,
            normal2.ts
            #EXT-X-DATERANGE:ID="download-550e8400-e29b-41d4-a716-446655440000",CLASS="com.example.broadcast"
            #EXTINF:6.0,
            normal3.ts
            #EXT-X-ENDLIST
            """.trimIndent()
        )
        val result = AdBreakFilter.filter(segments)
        assertEquals(0, result.dropped)
        assertFalse(result.fallbackToAll)
        assertEquals(listOf("normal1.ts", "normal2.ts", "normal3.ts"), result.segments.map { it.uri.substringAfterLast('/') })
    }

    @Test
    fun `全部命中时回退完整列表`() {
        val segments = segmentsOf(
            """
            #EXTINF:6.0,
            https://cdn.example.com/ads/a.ts
            #EXTINF:6.0,
            https://cdn.example.com/ads/b.ts
            """.trimIndent()
        )
        val result = AdBreakFilter.filter(segments)
        assertTrue(result.fallbackToAll)
        assertEquals(2, result.segments.size)
        assertEquals(0, result.dropped)
    }

    @Test
    fun `无时长的 CUE-OUT 不会吞掉后续分片`() {
        val segments = segmentsOf(
            """
            #EXTINF:6.0,
            normal1.ts
            #EXT-X-CUE-OUT
            #EXTINF:6.0,
            ad1.ts
            #EXTINF:6.0,
            ad2.ts
            #EXT-X-ENDLIST
            """.trimIndent()
        )
        // 没有可判定的结束时间：不开启广告过滤，宁可带着广告也不能把正片吞掉。
        val result = AdBreakFilter.filter(segments)
        assertEquals(0, result.dropped)
        assertFalse(result.fallbackToAll)
        assertEquals(
            listOf("normal1.ts", "ad1.ts", "ad2.ts"),
            result.segments.map { it.uri.substringAfterLast('/') },
        )
    }

    @Test
    fun `带 DURATION 属性的 CUE-OUT 只丢弃区间内分片`() {
        val segments = segmentsOf(
            """
            #EXTINF:6.0,
            normal1.ts
            #EXT-X-CUE-OUT:DURATION=12
            #EXTINF:6.0,
            ad1.ts
            #EXTINF:6.0,
            ad2.ts
            #EXTINF:6.0,
            normal2.ts
            #EXT-X-ENDLIST
            """.trimIndent()
        )
        val result = AdBreakFilter.filter(segments)
        assertEquals(2, result.dropped)
        assertEquals(
            listOf("normal1.ts", "normal2.ts"),
            result.segments.map { it.uri.substringAfterLast('/') },
        )
    }

    @Test
    fun `删除广告后拼接点标记 discontinuity`() {
        val segments = segmentsOf(
            """
            #EXTINF:6.0,
            a.ts
            #EXT-X-CUE-OUT:6
            #EXTINF:6.0,
            ad.ts
            #EXT-X-CUE-IN
            #EXTINF:6.0,
            b.ts
            #EXTINF:6.0,
            c.ts
            """.trimIndent()
        )
        val result = AdBreakFilter.filter(segments)
        assertTrue(result.segments[1].discontinuity)
        assertFalse(result.segments[2].discontinuity)
    }

    @Test
    fun `关闭过滤时原样返回`() {
        val segments = segmentsOf(
            """
            #EXTINF:6.0,
            https://cdn.example.com/ads/a.ts
            #EXTINF:6.0,
            b.ts
            """.trimIndent()
        )
        val result = AdBreakFilter.filter(segments, AdFilterConfig(enabled = false))
        assertEquals(2, result.segments.size)
        assertEquals(0, result.dropped)
    }
}
