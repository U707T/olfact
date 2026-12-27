package cn.olfact.download

import cn.olfact.download.dash.MpdParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MpdParserTest {

    @Test
    fun `SegmentTemplate Number selects highest video and audio and expands init and media`() {
        val manifest = MpdParser.parse(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <MPD type="static" mediaPresentationDuration="PT4S">
              <BaseURL>https://cdn.example.com/vod/</BaseURL>
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <Representation id="v-low" bandwidth="500000" width="640" height="360">
                    <SegmentTemplate timescale="1" duration="2" startNumber="1" initialization="${'$'}RepresentationID${'$'}-init.mp4" media="${'$'}RepresentationID${'$'}-${'$'}Number${'$'}.m4s"/>
                  </Representation>
                  <Representation id="v-high" bandwidth="2000000" width="1280" height="720">
                    <SegmentTemplate timescale="1" duration="2" startNumber="5" initialization="${'$'}RepresentationID${'$'}/init.mp4" media="${'$'}RepresentationID${'$'}/seg-${'$'}Number%03d${'$'}.m4s"/>
                  </Representation>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4">
                  <Representation id="a-low" bandwidth="64000">
                    <SegmentTemplate timescale="1" duration="2" startNumber="1" initialization="a/init.mp4" media="a/${'$'}Number${'$'}.m4s"/>
                  </Representation>
                  <Representation id="a-high" bandwidth="128000">
                    <SegmentTemplate timescale="1" duration="2" startNumber="1" initialization="a/init.mp4" media="a/${'$'}Number${'$'}.m4s"/>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
            """.trimIndent(),
            "https://origin.example.com/manifest.mpd",
        )
        assertEquals("v-high", manifest.video?.id)
        assertEquals("a-high", manifest.audio?.id)
        assertEquals("https://cdn.example.com/vod/v-high/init.mp4", manifest.video?.initializationUrl)
        assertEquals(
            listOf(
                "https://cdn.example.com/vod/v-high/seg-005.m4s",
                "https://cdn.example.com/vod/v-high/seg-006.m4s",
            ),
            manifest.video?.segments?.map { it.url },
        )
        assertEquals(
            listOf(
                "https://cdn.example.com/vod/a/1.m4s",
                "https://cdn.example.com/vod/a/2.m4s",
            ),
            manifest.audio?.segments?.map { it.url },
        )
        assertEquals(listOf(0L, 1L), manifest.video?.segments?.map { it.sequence })
    }

    @Test
    fun `SegmentTemplate Time uses SegmentTimeline repeats and escaped dollar`() {
        val manifest = MpdParser.parse(
            """
            <MPD type="static" mediaPresentationDuration="PT6S">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <SegmentTemplate timescale="1000" initialization="init-${'$'}RepresentationID${'$'}.mp4"
                                   media="chunk-${'$'}Time${'$'}-${'$'}RepresentationID${'$'}-${'$'}${'$'}.m4s">
                    <SegmentTimeline>
                      <S t="0" d="2000" r="1"/>
                      <S t="4000" d="1000" r="1"/>
                    </SegmentTimeline>
                  </SegmentTemplate>
                  <Representation id="v" bandwidth="1000"/>
                </AdaptationSet>
              </Period>
            </MPD>
            """.trimIndent(),
            "https://cdn.example.com/x/manifest.mpd",
        )
        val video = manifest.video
        assertNotNull(video)
        assertEquals("https://cdn.example.com/x/init-v.mp4", video!!.initializationUrl)
        assertEquals(
            listOf(
                "https://cdn.example.com/x/chunk-0-v-$.m4s",
                "https://cdn.example.com/x/chunk-2000-v-$.m4s",
                "https://cdn.example.com/x/chunk-4000-v-$.m4s",
                "https://cdn.example.com/x/chunk-5000-v-$.m4s",
            ),
            video.segments.map { it.url },
        )
        assertNull(manifest.audio)
    }

    @Test
    fun `SegmentList expands initialization and segment urls with base url levels`() {
        val manifest = MpdParser.parse(
            """
            <MPD type="static" mediaPresentationDuration="PT2S">
              <Period>
                <BaseURL>https://media.example.com/asset/</BaseURL>
                <AdaptationSet mimeType="audio/mp4">
                  <Representation id="a1" bandwidth="128000">
                    <BaseURL>audio/</BaseURL>
                    <SegmentList timescale="1" duration="1">
                      <Initialization sourceURL="init.mp4"/>
                      <SegmentURL media="s1.m4s"/>
                      <SegmentURL media="s2.m4s"/>
                    </SegmentList>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
            """.trimIndent(),
            "https://origin.example.com/path/manifest.mpd",
        )
        val audio = manifest.audio
        assertNotNull(audio)
        assertEquals("https://media.example.com/asset/audio/init.mp4", audio!!.initializationUrl)
        assertEquals(
            listOf(
                "https://media.example.com/asset/audio/s1.m4s",
                "https://media.example.com/asset/audio/s2.m4s",
            ),
            audio.segments.map { it.url },
        )
        assertNull(manifest.video)
    }

    @Test
    fun `inherited adaptation template accepts overriding representation template`() {
        val manifest = MpdParser.parse(
            """
            <MPD type="static" mediaPresentationDuration="PT3S">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <SegmentTemplate timescale="1" duration="1" startNumber="1" initialization="common-${'$'}RepresentationID${'$'}.mp4" media="common-${'$'}Number${'$'}.m4s"/>
                  <Representation id="one" bandwidth="1000"/>
                  <Representation id="two" bandwidth="2000">
                    <SegmentTemplate media="special-${'$'}Number${'$'}.m4s" startNumber="9"/>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
            """.trimIndent(),
            "https://cdn.example.com/manifest.mpd",
        )
        val video = manifest.video
        assertNotNull(video)
        assertEquals("two", video!!.id)
        assertEquals("https://cdn.example.com/common-two.mp4", video.initializationUrl)
        assertEquals(
            listOf("special-9.m4s", "special-10.m4s", "special-11.m4s"),
            video.segments.map { it.url.substringAfterLast('/') },
        )
    }

    @Test
    fun `dynamic MPD is rejected`() {
        assertRejected(
            """<MPD type="dynamic" mediaPresentationDuration="PT5S"><Period><AdaptationSet mimeType="video/mp4">""" +
                """<Representation id="v" bandwidth="1"><SegmentTemplate duration="1" media="v-${'$'}Number${'$'}.m4s"/></Representation>""" +
                """</AdaptationSet></Period></MPD>""",
            "动态",
        )
    }

    @Test
    fun `DRM content protection is rejected`() {
        assertRejected(
            """<MPD type="static" mediaPresentationDuration="PT5S"><Period><AdaptationSet mimeType="video/mp4">""" +
                """<ContentProtection schemeIdUri="urn:mpeg:dash:mp4protection:2011" value="cenc"/>""" +
                """<Representation id="v" bandwidth="1"><SegmentTemplate duration="1" media="v-${'$'}Number${'$'}.m4s"/></Representation>""" +
                """</AdaptationSet></Period></MPD>""",
            "DRM",
        )
    }

    @Test
    fun `multiple periods and SegmentBase are rejected`() {
        assertRejected(
            """<MPD type="static" mediaPresentationDuration="PT5S">""" +
                """<Period duration="PT2S"><AdaptationSet mimeType="video/mp4"><Representation id="v" bandwidth="1">""" +
                """<SegmentTemplate duration="1" media="v-${'$'}Number${'$'}.m4s"/></Representation></AdaptationSet></Period>""" +
                """<Period duration="PT3S"><AdaptationSet mimeType="video/mp4"><Representation id="v2" bandwidth="1">""" +
                """<SegmentTemplate duration="1" media="v2-${'$'}Number${'$'}.m4s"/></Representation></AdaptationSet></Period>""" +
                """</MPD>""",
            "多 Period",
        )
        assertRejected(
            """<MPD type="static" mediaPresentationDuration="PT5S"><Period><AdaptationSet mimeType="video/mp4">""" +
                """<Representation id="v" bandwidth="1"><BaseURL>video.mp4</BaseURL><SegmentBase indexRange="100-200"/></Representation>""" +
                """</AdaptationSet></Period></MPD>""",
            "SegmentBase",
        )
    }

    @Test
    fun `unsupported container and missing segment duration are rejected`() {
        assertRejected(
            """<MPD type="static" mediaPresentationDuration="PT5S"><Period><AdaptationSet mimeType="video/webm">""" +
                """<Representation id="v" bandwidth="1"><SegmentTemplate duration="1" media="v-${'$'}Number${'$'}.m4s"/></Representation>""" +
                """</AdaptationSet></Period></MPD>""",
            "webm",
        )
        assertRejected(
            """<MPD type="static"><Period><AdaptationSet mimeType="video/mp4">""" +
                """<Representation id="v" bandwidth="1"><SegmentTemplate media="v-${'$'}Number${'$'}.m4s"/></Representation>""" +
                """</AdaptationSet></Period></MPD>""",
            "SegmentTemplate",
        )
    }

    @Test
    fun `timeline with r minus one repeats until the next S`() {
        val manifest = MpdParser.parse(
            """<MPD type="static" mediaPresentationDuration="PT4S"><Period><AdaptationSet mimeType="audio/mp4">""" +
                """<SegmentTemplate timescale="1" media="s-${'$'}Time${'$'}.m4s">""" +
                """<SegmentTimeline><S t="0" d="1" r="-1"/><S t="3" d="1"/></SegmentTimeline></SegmentTemplate>""" +
                """<Representation id="a" bandwidth="1"/></AdaptationSet></Period></MPD>""",
            "https://cdn.example.com/manifest.mpd",
        )
        assertEquals(
            listOf("s-0.m4s", "s-1.m4s", "s-2.m4s", "s-3.m4s"),
            manifest.audio?.segments?.map { it.url.substringAfterLast('/') },
        )
    }

    @Test
    fun `non media adaptation sets are ignored and no media at all is rejected`() {
        val manifest = MpdParser.parse(
            """<MPD type="static" mediaPresentationDuration="PT2S"><Period>""" +
                """<AdaptationSet mimeType="text/vtt"><Representation id="sub" bandwidth="1"><SegmentList><SegmentURL media="s.vtt"/></SegmentList></Representation></AdaptationSet>""" +
                """<AdaptationSet mimeType="video/mp4"><Representation id="v" bandwidth="1"><SegmentList><SegmentURL media="v1.m4s"/></SegmentList></Representation></AdaptationSet>""" +
                """</Period></MPD>""",
            "https://cdn.example.com/manifest.mpd",
        )
        assertEquals("v", manifest.video?.id)
        assertNull(manifest.audio)
        assertRejected(
            """<MPD type="static" mediaPresentationDuration="PT2S"><Period>""" +
                """<AdaptationSet mimeType="text/vtt"><Representation id="sub" bandwidth="1"/></AdaptationSet>""" +
                """</Period></MPD>""",
            "没有可下载",
        )
    }

    private fun assertRejected(xml: String, expected: String) {
        val error = runCatching { MpdParser.parse(xml, "https://cdn.example.com/manifest.mpd") }.exceptionOrNull()
        assertNotNull("expected rejection for $expected", error)
        assertTrue("message was: ${error!!.message}", error.message.orEmpty().contains(expected))
    }
}
