package cn.olfact.download

import cn.olfact.download.m3u8.MergeOutcome
import cn.olfact.download.m3u8.SegmentMerger
import cn.olfact.download.m3u8.M3u8Downloader
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class M3u8DownloaderTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var server: MockWebServer

    private val master = """
        #EXTM3U
        #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
        360p/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=2400000,RESOLUTION=1280x720
        720p/index.m3u8
    """.trimIndent()

    private val media = """
        #EXTM3U
        #EXT-X-TARGETDURATION:4
        #EXTINF:4.0,
        seg0.ts
        #EXTINF:4.0,
        seg1.ts
        #EXT-X-CUE-OUT:4
        #EXTINF:4.0,
        ads/ad0.ts
        #EXT-X-CUE-IN
        #EXTINF:4.0,
        seg2.ts
        #EXT-X-ENDLIST
    """.trimIndent()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/master.m3u8") -> text(master)
                    path.startsWith("/720p/index.m3u8") -> text(media)
                    path.startsWith("/360p/index.m3u8") -> text(media.replace("seg", "low"))
                    path.contains("/ads/") -> text("AD|")
                    path.contains("seg") -> text("SEG:${path.substringAfterLast('/')}|")
                    path.contains("low") -> text("LOW:${path.substringAfterLast('/')}|")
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

    private fun text(body: String): MockResponse =
        MockResponse().addHeader("Content-Type", "application/vnd.apple.mpegurl").setBody(body)

    private val fakeMerger = SegmentMerger { segments, outputBase, init ->
        val out = File(outputBase.parentFile, outputBase.nameWithoutExtension + ".mp4")
        out.writeText((listOfNotNull(init) + segments).joinToString("") { it.readText() })
        MergeOutcome(out, remuxed = true)
    }

    @Test
    fun `master 选最高码率 中间广告剪切后保留断点而非直接拼接`() = kotlinx.coroutines.runBlocking {
        val downloader = M3u8Downloader(OkHttpClient(), temp.newFolder("work"), 2, fakeMerger)
        val target = File(temp.root, "video.mp4")
        val spec = DownloadSpec(
            url = server.url("/master.m3u8").toString(),
            kind = DownloadKind.HLS,
            fileName = "video",
        )

        val result = downloader.download(spec, target)

        assertEquals("video.m3u8", result.file.name)
        val playlist = result.file.readText()
        assertTrue(playlist.contains("#EXT-X-DISCONTINUITY\n#EXTINF:4.000,\nvideo.segments/0002.ts"))
        val parts = playlist.lines().filter { it.endsWith(".ts") }.map { File(temp.root, it) }
        assertEquals("SEG:seg0.ts|SEG:seg1.ts|SEG:seg2.ts|", parts.joinToString("") { it.readText() })
        assertEquals(result.file.length() + parts.sumOf { it.length() }, result.bytes)
        assertEquals(DownloadEngine.M3U8, result.engine)
        assertTrue(result.message.orEmpty().contains("时间戳"))
        assertTrue(result.message?.contains("过滤") == true)
    }

    @Test fun `只删片头仍合并且关闭改名也不把二进制写成列表`() = kotlinx.coroutines.runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/index.m3u8" -> text("#EXTM3U\n#EXTINF:4,\nads/a.ts\n#EXTINF:4,\nb.ts\n#EXT-X-ENDLIST")
                else -> text(request.path.orEmpty())
            }
        }
        val result = M3u8Downloader(OkHttpClient(), temp.newFolder("intro"), 1, fakeMerger)
            .download(DownloadSpec(server.url("/index.m3u8").toString(), fileName = "intro"),
                File(temp.root, "intro.m3u8"), autoRename = false)
        assertEquals("intro.mp4", result.file.name)
        assertEquals("/b.ts", result.file.readText())
    }

    private val externalAudioMaster = """
        #EXTM3U
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",NAME="English",LANGUAGE="en",DEFAULT=YES,URI="audio.m3u8"
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",NAME="Chinese",LANGUAGE="zh",URI="zh.m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=1000000,AUDIO="audio"
        video.m3u8
    """.trimIndent()

    @Test fun `master external audio rendition is downloaded and merged with the video track`() = kotlinx.coroutines.runBlocking {
        val paths = java.util.Collections.synchronizedList(mutableListOf<String>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                paths += request.path.orEmpty()
                return when (request.path) {
                    "/master.m3u8" -> text(externalAudioMaster)
                    "/video.m3u8" -> text("#EXTM3U\n#EXTINF:1,\nv0.ts\n#EXT-X-ENDLIST")
                    "/audio.m3u8" -> text("#EXTM3U\n#EXTINF:1,\na0.ts\n#EXT-X-ENDLIST")
                    "/zh.m3u8" -> text("#EXTM3U\n#EXTINF:1,\nzh0.ts\n#EXT-X-ENDLIST")
                    else -> text("DATA:${request.path}|")
                }
            }
        }
        val merged = ArrayList<List<cn.olfact.download.m3u8.TrackFiles>>()
        val trackMerger = cn.olfact.download.m3u8.TrackMerger { tracks, outputBase ->
            merged += tracks
            val out = File(outputBase.parentFile, outputBase.nameWithoutExtension + ".mp4")
            out.writeText(tracks.joinToString("|") { track ->
                (listOfNotNull(track.init) + track.segments).joinToString("") { it.readText() }
            })
            MergeOutcome(out, remuxed = true)
        }
        val result = M3u8Downloader(OkHttpClient(), temp.newFolder("external-audio"), 1, fakeMerger, trackMerger)
            .download(DownloadSpec(server.url("/master.m3u8").toString(), fileName = "audio"),
                File(temp.root, "external-audio.mp4"))

        assertEquals("external-audio.mp4", result.file.name)
        assertEquals(DownloadEngine.M3U8, result.engine)
        assertEquals(2, merged.single().size)
        assertEquals("DATA:/v0.ts||DATA:/a0.ts|", result.file.readText())
        assertTrue("message should mention the merged external audio: ${result.message}",
            result.message.orEmpty().contains("外置音轨"))
        assertTrue("DEFAULT audio rendition must be chosen: $paths", "/audio.m3u8" in paths)
        assertFalse("non-default rendition must not be downloaded: $paths", "/zh.m3u8" in paths)
    }

    @Test fun `external audio merge failure fails the download instead of completing with video only`() = kotlinx.coroutines.runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/master.m3u8" -> text(externalAudioMaster)
                "/video.m3u8" -> text("#EXTM3U\n#EXTINF:1,\nv0.ts\n#EXT-X-ENDLIST")
                "/audio.m3u8" -> text("#EXTM3U\n#EXTINF:1,\na0.ts\n#EXT-X-ENDLIST")
                else -> text("DATA:${request.path}|")
            }
        }
        val trackMerger = cn.olfact.download.m3u8.TrackMerger { _, _ -> throw java.io.IOException("模拟合并失败") }
        val target = File(temp.root, "merge-fail.mp4")
        val result = runCatching {
            M3u8Downloader(OkHttpClient(), temp.newFolder("merge-fail"), 1, fakeMerger, trackMerger)
                .download(DownloadSpec(server.url("/master.m3u8").toString(), fileName = "merge-fail"), target)
        }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("模拟合并失败"))
        assertFalse("failed merge must not publish a video-only file", target.exists())
    }

    @Test fun `external audio with merge disabled is rejected explicitly`() = kotlinx.coroutines.runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/master.m3u8" -> text(externalAudioMaster)
                "/video.m3u8" -> text("#EXTM3U\n#EXTINF:1,\nv0.ts\n#EXT-X-ENDLIST")
                "/audio.m3u8" -> text("#EXTM3U\n#EXTINF:1,\na0.ts\n#EXT-X-ENDLIST")
                else -> text("DATA:${request.path}|")
            }
        }
        val target = File(temp.root, "no-merge.mp4")
        val result = runCatching {
            M3u8Downloader(OkHttpClient(), temp.newFolder("no-merge"), 1, fakeMerger)
                .download(DownloadSpec(server.url("/master.m3u8").toString(), fileName = "no-merge"),
                    target, merge = false)
        }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("外置音轨"))
        assertFalse(target.exists())
    }

    @Test
    fun `失败分片会重试`() = kotlinx.coroutines.runBlocking {
        var failures = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path.endsWith("/seg1.ts") && failures < 2) {
                    failures++
                    return MockResponse().setResponseCode(500)
                }
                return when {
                    path.startsWith("/master.m3u8") -> text(master)
                    path.startsWith("/720p/index.m3u8") -> text(media)
                    path.contains("/ads/") -> text("AD|")
                    path.contains("seg") -> text("SEG:${path.substringAfterLast('/')}|")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val downloader = M3u8Downloader(OkHttpClient(), temp.newFolder("work2"), 2, fakeMerger)
        val target = File(temp.root, "retry.mp4")
        val spec = DownloadSpec(url = server.url("/master.m3u8").toString(), fileName = "retry")

        val result = downloader.download(spec, target)

        assertEquals(2, failures)
        assertTrue(File(result.file.parentFile, "retry.segments/0001.ts").readText().contains("SEG:seg1.ts"))
    }

    @Test fun `byteranges use explicit and implicit offsets instead of downloading whole resources`() = kotlinx.coroutines.runBlocking {
        val ranges = java.util.Collections.synchronizedList(mutableListOf<String>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/index.m3u8") return text("""
                    #EXTM3U
                    #EXT-X-BYTERANGE:3@0
                    #EXTINF:1,
                    all.ts
                    #EXT-X-BYTERANGE:3
                    #EXTINF:1,
                    all.ts
                    #EXT-X-ENDLIST
                """.trimIndent())
                val range = request.getHeader("Range").orEmpty()
                ranges += range
                val from = range.substringAfter('=').substringBefore('-').toInt()
                val end = range.substringAfter('-').toInt()
                return MockResponse().setResponseCode(206).addHeader("Content-Range", "bytes $from-$end/6")
                    .setBody("ABCDEF".substring(from, end + 1))
            }
        }
        val result = M3u8Downloader(OkHttpClient(), temp.newFolder("ranges"), 2, fakeMerger)
            .download(DownloadSpec(server.url("/index.m3u8").toString(), fileName = "ranges"), File(temp.root, "ranges.mp4"))
        assertEquals("ABCDEF", result.file.readText())
        assertEquals(setOf("bytes=0-2", "bytes=3-5"), ranges.toSet())
    }

    @Test fun `changing ad filtering cannot reuse a different segment at the same index`() = kotlinx.coroutines.runBlocking {
        val downloader = M3u8Downloader(OkHttpClient(), temp.newFolder("filtered"), 2, fakeMerger)
        val spec = DownloadSpec(server.url("/master.m3u8").toString(), fileName = "same")
        val unfiltered = downloader.download(spec, File(temp.root, "all.mp4"),
            cn.olfact.download.m3u8.AdFilterConfig(enabled = false))
        assertTrue(unfiltered.file.readText().contains("AD|"))
        val filtered = downloader.download(spec, File(temp.root, "filtered.mp4"))
        assertEquals("SEG:seg2.ts|", File(filtered.file.parentFile, "filtered.segments/0002.ts").readText())
    }

    @Test fun `未合并列表避开已有目录与列表并编码特殊字符和修正目标时长`() = kotlinx.coroutines.runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/index.m3u8" -> text("#EXTM3U\n#EXTINF:6.25,\na.ts\n#EXT-X-DISCONTINUITY\nb.ts\n#EXT-X-ENDLIST")
                else -> text("SEG")
            }
        }
        val name = "影片 #+%"
        val oldList = temp.newFile("$name.m3u8").apply { writeText("original") }
        val oldPart = File(temp.newFolder("$name(1).segments"), "0000.ts").apply { writeText("old") }
        val result = M3u8Downloader(OkHttpClient(), temp.newFolder("collision"), 1, fakeMerger)
            .download(DownloadSpec(server.url("/index.m3u8").toString(), fileName = name), File(temp.root, "$name.mp4"))
        assertEquals("$name(2).m3u8", result.file.name)
        assertEquals("original", oldList.readText())
        assertEquals("old", oldPart.readText())
        val list = result.file.readText()
        assertTrue(list.contains("#EXT-X-TARGETDURATION:7\n"))
        assertTrue(list.contains("#EXT-X-DISCONTINUITY\n#EXTINF:7.000,"))
        val paths = list.lines().filter { it.endsWith(".ts") }
        assertEquals(2, paths.size)
        paths.forEach { assertEquals("SEG", File(result.file.toURI().resolve(it)).readText()) }
    }

    @Test fun `map decryption uses its own declared key and IV and cache identity tracks that key`() = kotlinx.coroutines.runBlocking {
        val mapKeyA = "AAAAAAAAAAAAAAAA".toByteArray()
        val mapKeyB = "CCCCCCCCCCCCCCCC".toByteArray()
        val mediaKey = "BBBBBBBBBBBBBBBB".toByteArray()
        val ivA = "0x00000000000000000000000000000001"
        val ivB = "0x00000000000000000000000000000002"
        val mediaIv = "0x00000000000000000000000000000003"
        fun encrypt(text: String, key: ByteArray, ivText: String): ByteArray {
            val cipher = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"),
                javax.crypto.spec.IvParameterSpec(cn.olfact.download.m3u8.Aes128Decryptor.parseIv(ivText, 0)))
            return cipher.doFinal(text.toByteArray())
        }
        var playlistNo = 0
        var initRequests = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/index.m3u8" -> {
                    playlistNo++
                    val mapPath = if (playlistNo == 1) "map-a.key" else "map-b.key"
                    val mapIv = if (playlistNo == 1) ivA else ivB
                    text("""
                        #EXTM3U
                        #EXT-X-KEY:METHOD=AES-128,URI="$mapPath",IV=$mapIv
                        #EXT-X-MAP:URI="init.mp4"
                        #EXT-X-KEY:METHOD=AES-128,URI="media.key",IV=$mediaIv
                        #EXTINF:1,
                        media.ts
                        #EXT-X-ENDLIST
                    """.trimIndent())
                }
                "/map-a.key" -> MockResponse().setBody(Buffer().write(mapKeyA))
                "/map-b.key" -> MockResponse().setBody(Buffer().write(mapKeyB))
                "/media.key" -> MockResponse().setBody(Buffer().write(mediaKey))
                "/init.mp4" -> {
                    initRequests++
                    val first = playlistNo == 1
                    MockResponse().setBody(Buffer().write(encrypt(if (first) "INIT-A" else "INIT-B",
                        if (first) mapKeyA else mapKeyB, if (first) ivA else ivB)))
                }
                "/media.ts" -> MockResponse().setBody(Buffer().write(encrypt("MEDIA", mediaKey, mediaIv)))
                else -> MockResponse().setResponseCode(404)
            }
        }
        val downloader = M3u8Downloader(OkHttpClient(), temp.newFolder("map-identity"), 1, fakeMerger)
        val spec = DownloadSpec(server.url("/index.m3u8").toString(), fileName = "map")
        val first = downloader.download(spec, File(temp.root, "map-one.mp4"))
        val second = downloader.download(spec, File(temp.root, "map-two.mp4"))
        assertEquals("INIT-AMEDIA", first.file.readText())
        assertEquals("INIT-BMEDIA", second.file.readText())
        assertEquals(2, initRequests)
    }

    @Test fun `relative segments are resolved against the redirected playlist URL`() = kotlinx.coroutines.runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/redirect" -> MockResponse().setResponseCode(302).addHeader("Location", "/actual/index.m3u8")
                "/actual/index.m3u8" -> text("#EXTM3U\n#EXTINF:1,\nsegment.ts\n#EXT-X-ENDLIST")
                "/actual/segment.ts" -> text("CORRECT")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val result = M3u8Downloader(OkHttpClient(), temp.newFolder("redirect"), 1, fakeMerger)
            .download(DownloadSpec(server.url("/redirect").toString(), fileName = "redirect"), File(temp.root, "redirect.mp4"))
        assertEquals("CORRECT", result.file.readText())
    }

    @Test fun `unsupported encryption fails instead of reporting encrypted bytes as completed`() = kotlinx.coroutines.runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = text("""
                #EXTM3U
                #EXT-X-KEY:METHOD=SAMPLE-AES,URI="key"
                #EXTINF:1,
                segment.ts
                #EXT-X-ENDLIST
            """.trimIndent())
        }
        val result = runCatching {
            M3u8Downloader(OkHttpClient(), temp.newFolder("unsupported"), 1, fakeMerger)
                .download(DownloadSpec(server.url("/index.m3u8").toString(), fileName = "unsupported"), File(temp.root, "unsupported.mp4"))
        }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("加密"))
    }

    @Test fun `live playlist without ENDLIST is rejected instead of reported completed`() = kotlinx.coroutines.runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                // 直播窗口：没有 #EXT-X-ENDLIST。
                "/live.m3u8" -> text("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\nseg0.ts\n#EXTINF:4,\nseg1.ts")
                else -> text("SEG|")
            }
        }
        val target = File(temp.root, "live.mp4")
        val result = runCatching {
            M3u8Downloader(OkHttpClient(), temp.newFolder("live"), 1, fakeMerger)
                .download(DownloadSpec(server.url("/live.m3u8").toString(), fileName = "live"), target)
        }
        assertTrue("直播播放列表必须失败而不是报告完成", result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("直播"))
        assertTrue("失败时不应产出成品文件", !target.exists())
    }

    @Test fun `关闭自动合并时保留初始化分片 用真实时长并修正扩展名`() = kotlinx.coroutines.runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/fmp4.m3u8" -> text("""
                    #EXTM3U
                    #EXT-X-TARGETDURATION:4
                    #EXT-X-MAP:URI="init.mp4"
                    #EXTINF:1.5,
                    seg0.m4s
                    #EXTINF:2.25,
                    seg1.m4s
                    #EXT-X-ENDLIST
                """.trimIndent())
                "/init.mp4" -> text("INIT|")
                "/seg0.m4s" -> text("SEG0|")
                "/seg1.m4s" -> text("SEG1|")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val downloader = M3u8Downloader(OkHttpClient(), temp.newFolder("unmerged-work"), 1)
        val spec = DownloadSpec(server.url("/fmp4.m3u8").toString(), kind = DownloadKind.HLS, fileName = "movie")
        val result = downloader.download(spec, File(temp.root, "movie.mp4"), merge = false)

        val folder = File(temp.root, "movie.segments")
        assertEquals(File(temp.root, "movie.m3u8"), result.file)
        assertTrue(File(folder, "init.mp4").readText().contains("INIT"))
        assertTrue(File(folder, "0000.m4s").readText().contains("SEG0"))
        assertTrue(File(folder, "0001.m4s").readText().contains("SEG1"))
        val playlist = result.file.readText()
        assertTrue("初始化分片必须写进播放列表：$playlist", playlist.contains("#EXT-X-MAP:URI=\"movie.segments/init.mp4\""))
        assertTrue("EXTINF 应使用真实分片时长：$playlist", playlist.contains("#EXTINF:1.500,"))
        assertTrue("EXTINF 应使用真实分片时长：$playlist", playlist.contains("#EXTINF:2.250,"))
        assertTrue("fMP4 分片不能命名成 .ts：$playlist", playlist.contains("movie.segments/0000.m4s"))
        assertTrue("未合并播放列表也必须带 ENDLIST：$playlist", playlist.endsWith("#EXT-X-ENDLIST\n"))
    }
}
