package cn.olfact.download

import cn.olfact.download.dash.DashDownloader
import cn.olfact.download.m3u8.MergeOutcome
import cn.olfact.download.m3u8.TrackMerger
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DashDownloaderTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var server: MockWebServer

    private val manifest = """
        <?xml version="1.0" encoding="UTF-8"?>
        <MPD type="static" mediaPresentationDuration="PT2S">
          <Period>
            <AdaptationSet mimeType="video/mp4">
              <SegmentTemplate timescale="1" duration="1" startNumber="1" initialization="v-init.mp4" media="v-${'$'}Number${'$'}.m4s"/>
              <Representation id="v1" bandwidth="2000000" width="1280" height="720"/>
            </AdaptationSet>
            <AdaptationSet mimeType="audio/mp4">
              <SegmentTemplate timescale="1" duration="1" startNumber="1" initialization="a-init.mp4" media="a-${'$'}Number${'$'}.m4s"/>
              <Representation id="a1" bandwidth="128000"/>
            </AdaptationSet>
          </Period>
        </MPD>
    """.trimIndent()

    private val requests = java.util.Collections.synchronizedList(mutableListOf<String>())

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                requests += path
                return when (path) {
                    "/manifest.mpd" -> MockResponse().setBody(manifest)
                    "/dynamic.mpd" -> MockResponse().setBody(
                        manifest.replace("type=\"static\"", "type=\"dynamic\"")
                    )
                    "/v-init.mp4" -> MockResponse().setBody("VINIT|")
                    "/a-init.mp4" -> MockResponse().setBody("AINIT|")
                    "/v-1.m4s" -> MockResponse().setBody("V1|")
                    "/v-2.m4s" -> MockResponse().setBody("V2|")
                    "/a-1.m4s" -> MockResponse().setBody("A1|")
                    "/a-2.m4s" -> MockResponse().setBody("A2|")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private val fakeMerger = TrackMerger { tracks, outputBase ->
        val out = File(outputBase.parentFile, outputBase.nameWithoutExtension + ".mp4")
        out.writeText(tracks.joinToString("||") { track ->
            (listOfNotNull(track.init) + track.segments).joinToString("") { it.readText() }
        })
        MergeOutcome(out, remuxed = true)
    }

    @Test
    fun `downloads init and segments for video and audio then merges both tracks`() = kotlinx.coroutines.runBlocking {
        val downloader = DashDownloader(OkHttpClient(), temp.newFolder("dash-work"), 2, fakeMerger)
        val result = downloader.download(
            DownloadSpec(server.url("/manifest.mpd").toString(), fileName = "dash-video"),
            File(temp.root, "dash-video.mpd"),
        )
        assertEquals("dash-video.mp4", result.file.name)
        assertEquals(DownloadEngine.DASH, result.engine)
        assertEquals("VINIT|V1|V2|||AINIT|A1|A2|", result.file.readText())
        assertTrue(result.message.orEmpty().contains("video+audio"))
        assertEquals(
            setOf("/manifest.mpd", "/v-init.mp4", "/a-init.mp4", "/v-1.m4s", "/v-2.m4s", "/a-1.m4s", "/a-2.m4s"),
            requests.toSet(),
        )
    }

    @Test
    fun `merge failure fails the download instead of publishing partial output`() = kotlinx.coroutines.runBlocking {
        val failing = TrackMerger { _, _ -> throw java.io.IOException("模拟合轨失败") }
        val target = File(temp.root, "dash-fail.mpd")
        val result = runCatching {
            DashDownloader(OkHttpClient(), temp.newFolder("dash-fail"), 2, failing)
                .download(DownloadSpec(server.url("/manifest.mpd").toString(), fileName = "dash-fail"), target)
        }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("模拟合轨失败"))
        assertFalse("failed merge must not publish an output file", File(temp.root, "dash-fail.mp4").exists())
    }

    @Test
    fun `dynamic MPD is rejected before any segment is downloaded`() = kotlinx.coroutines.runBlocking {
        val target = File(temp.root, "dash-live.mpd")
        val result = runCatching {
            DashDownloader(OkHttpClient(), temp.newFolder("dash-live"), 2, fakeMerger)
                .download(DownloadSpec(server.url("/dynamic.mpd").toString(), fileName = "dash-live"), target)
        }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("动态"))
        assertEquals(listOf("/dynamic.mpd"), requests.toList())
        assertFalse(File(temp.root, "dash-live.mp4").exists())
    }

    @Test
    fun `a failing segment is retried then reported instead of completing`() = kotlinx.coroutines.runBlocking {
        var failures = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path == "/v-2.m4s" && failures < 1) {
                    failures++
                    return MockResponse().setResponseCode(500)
                }
                return when (path) {
                    "/manifest.mpd" -> MockResponse().setBody(manifest)
                    "/v-init.mp4" -> MockResponse().setBody("VINIT|")
                    "/a-init.mp4" -> MockResponse().setBody("AINIT|")
                    "/v-1.m4s" -> MockResponse().setBody("V1|")
                    "/v-2.m4s" -> MockResponse().setBody("V2|")
                    "/a-1.m4s" -> MockResponse().setBody("A1|")
                    "/a-2.m4s" -> MockResponse().setBody("A2|")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val downloader = DashDownloader(OkHttpClient(), temp.newFolder("dash-retry"), 2, fakeMerger)
        val result = downloader.download(
            DownloadSpec(server.url("/manifest.mpd").toString(), fileName = "dash-retry"),
            File(temp.root, "dash-retry.mpd"),
        )
        assertEquals(1, failures)
        assertEquals("VINIT|V1|V2|||AINIT|A1|A2|", result.file.readText())
    }
}
