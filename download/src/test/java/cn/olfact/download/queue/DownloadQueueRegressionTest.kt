package cn.olfact.download.queue

import android.content.ContextWrapper
import cn.olfact.download.*
import cn.olfact.download.m3u8.MergeOutcome
import cn.olfact.download.m3u8.TrackMerger
import cn.olfact.download.notify.DownloadNotificationSink
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class DownloadQueueRegressionTest {
    @get:Rule val temp = TemporaryFolder()

    private fun context() = object : ContextWrapper(null) {
        override fun getFilesDir(): File = File(temp.root, "files").also { it.mkdirs() }
        override fun getCacheDir(): File = File(temp.root, "cache").also { it.mkdirs() }
        override fun getExternalFilesDir(type: String?): File = File(temp.root, "external").also { it.mkdirs() }
    }
    private fun record(id: String, status: DownloadStatus, engine: DownloadEngine = DownloadEngine.SYSTEM) =
        DownloadRecord(id, DownloadSpec("https://example.com/$id", fileName = id), engine, status,
            systemDownloadId = if (engine == DownloadEngine.SYSTEM) 42 else null)

    @Test fun `case sensitive media paths do not collapse into the same active download`() {
        val queue = DownloadQueue(context(), InMemoryDownloadStore(), { DownloadConfig(notifyProgress = false) })
        val upper = queue.enqueue(DownloadSpec("https://example.com/A.mp4", fileName = "video"))
        val lower = queue.enqueue(DownloadSpec("https://example.com/a.mp4", fileName = "video"))
        assertNotEquals(upper.id, lower.id)
        assertEquals(upper.id, queue.enqueue(upper.spec).id)
    }

    @Test fun `enqueuing a paused url resumes that record instead of duplicating it`() {
        // 复现「命中已暂停的同地址任务」：以前直接 return 已存在记录，界面提示已入队，
        // 但任务永远停在 0%（rc38 修复）。这里锁住不变量：返回同一个 id、不产生第二条记录。
        val spec = DownloadSpec("https://example.com/paused.mp4", fileName = "paused")
        val paused = DownloadRecord("paused-id", spec, DownloadEngine.CHUNKED, DownloadStatus.PAUSED)
        val store = InMemoryDownloadStore(listOf(paused))
        val queue = DownloadQueue(context(), store, { DownloadConfig(notifyProgress = false) })
        val result = queue.enqueue(spec)
        assertEquals("paused-id", result.id)
        assertEquals(1, store.all().count { it.spec.url == spec.url })
    }

    @Test fun `completed system downloads are retained when only removing records`() {
        val completed = record("done", DownloadStatus.COMPLETED)
        assertFalse(shouldRemoveSystemDownload(completed, deleteFile = false))
        assertTrue(shouldRemoveSystemDownload(completed, deleteFile = true))
        assertTrue(shouldRemoveSystemDownload(record("running", DownloadStatus.RUNNING), deleteFile = false))
    }

    @Test fun `retry resets a failed system download id instead of tracking its failure forever`() {
        val store = InMemoryDownloadStore(listOf(record("failed", DownloadStatus.FAILED)))
        val queue = DownloadQueue(context(), store, { DownloadConfig(notifyProgress = false) })
        queue.retry("failed")
        assertEquals(DownloadStatus.QUEUED, store.get("failed")!!.status)
        assertNull(store.get("failed")!!.systemDownloadId)
    }

    @Test fun `pausing a running task cancels its ongoing progress notification`() {
        val store = InMemoryDownloadStore(listOf(record("active", DownloadStatus.RUNNING, DownloadEngine.CHUNKED)))
        val notifier = object : DownloadNotificationSink {
            val cancelled = ArrayList<String>()
            override fun notifyProgress(record: DownloadRecord, force: Boolean) = Unit
            override fun notifyCompleted(record: DownloadRecord, strong: Boolean) = Unit
            override fun notifyFailed(record: DownloadRecord) = Unit
            override fun cancel(recordId: String) { cancelled += recordId }
        }
        val queue = DownloadQueue(
            context(),
            store,
            { DownloadConfig(notifyProgress = true, preferSystemDownloader = false) },
            notifierProvider = { notifier }
        )
        queue.pause("active")
        assertEquals(DownloadStatus.PAUSED, store.get("active")!!.status)
        assertEquals(listOf("active"), notifier.cancelled)
    }

    @Test fun `retry requeues a canceled task instead of silently doing nothing`() {
        val store = InMemoryDownloadStore(listOf(record("canceled", DownloadStatus.CANCELED)))
        val queue = DownloadQueue(context(), store, { DownloadConfig(notifyProgress = false) })
        queue.retry("canceled")
        assertEquals(DownloadStatus.QUEUED, store.get("canceled")!!.status)
        assertNull(store.get("canceled")!!.systemDownloadId)
    }

    @Test fun `completed HLS removes cache after persisted state while failed external audio merge keeps its cache`() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                    "/success.m3u8" -> MockResponse().setBody("#EXTM3U\n#EXTINF:1,\nsegment.ts\n#EXT-X-ENDLIST")
                    "/segment.ts" -> MockResponse().setBody("SEGMENT")
                    "/external.m3u8" -> MockResponse().setBody("""
                        #EXTM3U
                        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",URI="audio.m3u8"
                        #EXT-X-STREAM-INF:BANDWIDTH=1000,AUDIO="audio"
                        video.m3u8
                    """.trimIndent())
                    else -> MockResponse().setBody("#EXTM3U\n#EXTINF:1,\nvideo.ts\n#EXT-X-ENDLIST")
                }
            }
            server.start()
            val ctx = context()
            val store = InMemoryDownloadStore()
            val queue = DownloadQueue(ctx, store,
                { DownloadConfig(notifyProgress = false, preferSystemDownloader = false, threadsPerTask = 1) },
                client = OkHttpClient(),
                trackMergerProvider = { TrackMerger { _, _ -> throw IOException("模拟合并失败") } },
            )
            val success = queue.enqueue(DownloadSpec(server.url("/success.m3u8").toString(),
                kind = DownloadKind.HLS, fileName = "success"))
            val successfulWork = DownloadPaths.workDir(ctx, success.id)
            withTimeout(10_000) { queue.processQueue() }
            assertEquals(DownloadStatus.COMPLETED, store.get(success.id)?.status)
            assertNotNull(store.get(success.id)?.filePath)
            assertTrue(File(store.get(success.id)!!.filePath!!).isFile)
            assertTrue("completion must persist before temporary cache removal", !successfulWork.exists())

            val refused = queue.enqueue(DownloadSpec(server.url("/external.m3u8").toString(),
                kind = DownloadKind.HLS, fileName = "external"))
            val failedWork = DownloadPaths.workDir(ctx, refused.id)
            withTimeout(10_000) { queue.processQueue() }
            assertEquals(DownloadStatus.FAILED, store.get(refused.id)?.status)
            assertTrue(store.get(refused.id)?.error.orEmpty().contains("模拟合并失败"))
            assertTrue("failed task cache must remain available", failedWork.exists())
        }
    }

    @Test fun `pausing an HLS download preserves its work cache`() = runBlocking {
        MockWebServer().use { server ->
            val segmentStarted = CountDownLatch(1)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                    "/index.m3u8" -> MockResponse().setBody("#EXTM3U\n#EXTINF:1,\nslow.ts\n#EXT-X-ENDLIST")
                    "/slow.ts" -> {
                        segmentStarted.countDown()
                        MockResponse().setBody("SLOW").setBodyDelay(5, TimeUnit.SECONDS)
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
            server.start()
            val ctx = context()
            val store = InMemoryDownloadStore()
            val queue = DownloadQueue(ctx, store,
                { DownloadConfig(notifyProgress = false, preferSystemDownloader = false, threadsPerTask = 1) },
                client = OkHttpClient())
            val item = queue.enqueue(DownloadSpec(server.url("/index.m3u8").toString(),
                kind = DownloadKind.HLS, fileName = "paused"))
            val work = DownloadPaths.workDir(ctx, item.id)
            val processing = launch(Dispatchers.IO) { queue.processQueue() }
            assertTrue(segmentStarted.await(5, TimeUnit.SECONDS))
            queue.pause(item.id)
            withTimeout(5_000) { processing.join() }
            assertEquals(DownloadStatus.PAUSED, store.get(item.id)?.status)
            assertTrue("paused task cache must remain resumable", work.exists())
        }
    }

    @Test fun `pausing one download does not cancel the rest of the queue`() = runBlocking {
        MockWebServer().use { server ->
            val started = CountDownLatch(2)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.method == "HEAD") return MockResponse().setResponseCode(405)
                    if (request.getHeader("Range") != null) return MockResponse().setResponseCode(416)
                    started.countDown()
                    return MockResponse().setBody("payload").setBodyDelay(400, TimeUnit.MILLISECONDS)
                }
            }
            server.start()
            val store = InMemoryDownloadStore()
            val queue = DownloadQueue(context(), store,
                { DownloadConfig(maxConcurrentTasks = 2, notifyProgress = false, preferSystemDownloader = false) },
                client = OkHttpClient())
            val first = queue.enqueue(DownloadSpec(server.url("/first.bin").toString(), fileName = "same"))
            val second = queue.enqueue(DownloadSpec(server.url("/second.bin").toString(), fileName = "same"))
            val processing = launch(Dispatchers.IO) { queue.processQueue() }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            queue.pause(first.id)
            withTimeout(5_000) { processing.join() }
            assertEquals(DownloadStatus.PAUSED, store.get(first.id)!!.status)
            assertEquals(DownloadStatus.COMPLETED, store.get(second.id)!!.status)
            assertEquals("payload", File(store.get(second.id)!!.filePath!!).readText())
        }
    }

    @Test fun `new downloads use spare concurrency while an earlier task is running`() = runBlocking {
        MockWebServer().use { server ->
            val firstStarted = CountDownLatch(1)
            val secondStarted = CountDownLatch(1)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.method == "HEAD") return MockResponse().setResponseCode(405)
                    if (request.getHeader("Range") != null) return MockResponse().setResponseCode(416)
                    if (request.path == "/first.bin") {
                        firstStarted.countDown()
                        return MockResponse().setBody("first").setBodyDelay(5, TimeUnit.SECONDS)
                    }
                    secondStarted.countDown()
                    return MockResponse().setBody("second")
                }
            }
            server.start()
            val store = InMemoryDownloadStore()
            val queue = DownloadQueue(context(), store,
                { DownloadConfig(maxConcurrentTasks = 2, notifyProgress = false, preferSystemDownloader = false) },
                client = OkHttpClient())
            val first = queue.enqueue(DownloadSpec(server.url("/first.bin").toString(), fileName = "first"))
            val processing = launch(Dispatchers.IO) { queue.processQueue() }
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS))
            val second = queue.enqueue(DownloadSpec(server.url("/second.bin").toString(), fileName = "second"))
            try {
                assertTrue("a newly queued task should start before the first one finishes", secondStarted.await(2, TimeUnit.SECONDS))
            } finally { queue.pause(first.id) }
            withTimeout(5_000) { processing.join() }
            assertEquals(DownloadStatus.COMPLETED, store.get(second.id)!!.status)
        }
    }

    @Test fun `removing a paused task waits for its body reader before deleting temporary files`() = runBlocking {
        val reading = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val bodySource = object : okio.Source {
            override fun read(sink: okio.Buffer, byteCount: Long): Long {
                reading.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS))
                return -1
            }
            override fun timeout() = okio.Timeout.NONE
            override fun close() = Unit
        }.buffer()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val code = when {
                request.method == "HEAD" -> 405
                request.header("Range") != null -> 416
                else -> 200
            }
            okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(code).message("test").body(object : okhttp3.ResponseBody() {
                    override fun contentType(): okhttp3.MediaType? = null
                    override fun contentLength() = -1L
                    override fun source() = if (code == 200) bodySource else okio.Buffer()
                }).build()
        }.build()
        val context = context()
        val store = InMemoryDownloadStore()
        val queue = DownloadQueue(context, store,
            { DownloadConfig(notifyProgress = false, preferSystemDownloader = false) }, client = client)
        val item = queue.enqueue(DownloadSpec("https://example.com/file", fileName = "file"))
        val workDir = DownloadPaths.workDir(context, item.id)
        val processing = launch(Dispatchers.IO) { queue.processQueue() }
        try {
            withTimeout(2_000) { reading.await() }
            assertTrue(workDir.exists())
            queue.pause(item.id)
            queue.remove(item.id, deleteFile = false)
            assertNull("paused jobs must remain joinable until the body reader exits", withTimeoutOrNull(200) {
                while (workDir.exists()) delay(10)
            })
        } finally {
            release.countDown()
            withTimeout(2_000) { processing.join() }
        }
        withTimeout(2_000) { while (workDir.exists()) delay(10) }
        assertNull(store.get(item.id))
    }

    @Test fun `worker cancellation keeps interrupted jobs queued for rescheduling`() = runBlocking {
        MockWebServer().use { server ->
            val started = CountDownLatch(1)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.method == "HEAD") return MockResponse().setResponseCode(405)
                    if (request.getHeader("Range") != null) return MockResponse().setResponseCode(416)
                    started.countDown()
                    return MockResponse().setBody("payload").setBodyDelay(5, TimeUnit.SECONDS)
                }
            }
            server.start()
            val store = InMemoryDownloadStore()
            val queue = DownloadQueue(context(), store,
                { DownloadConfig(notifyProgress = false, preferSystemDownloader = false) }, client = OkHttpClient())
            val item = queue.enqueue(DownloadSpec(server.url("/file.bin").toString(), fileName = "file"))
            val processing = launch(Dispatchers.IO) { queue.processQueue() }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            withTimeout(2_000) { processing.cancelAndJoin() }
            assertEquals(DownloadStatus.QUEUED, store.get(item.id)!!.status)
        }
    }

    @Test fun `含敏感头的任务不会被交给系统下载器`() {
        val queue = DownloadQueue(
            context(), InMemoryDownloadStore(),
            { DownloadConfig(notifyProgress = true, preferSystemDownloader = true) }
        )
        val credentialed = queue.enqueue(
            DownloadSpec(
                "https://example.com/private.mp4",
                kind = DownloadKind.PROGRESSIVE,
                fileName = "private",
                headers = mapOf("Cookie" to "sid=1", "Referer" to "https://example.com/watch"),
            )
        )
        assertEquals("含 Cookie 的普通文件必须改走分块引擎", DownloadEngine.CHUNKED, credentialed.engine)
        val plain = queue.enqueue(
            DownloadSpec(
                "https://example.com/public.mp4",
                kind = DownloadKind.PROGRESSIVE,
                fileName = "public",
                headers = mapOf("Referer" to "https://example.com/watch"),
            )
        )
        assertEquals("无敏感头仍可用系统下载器", DownloadEngine.SYSTEM, plain.engine)
    }

    @Test fun `DASH manifest is routed to the DASH engine and never to system or chunked`() {
        val store = InMemoryDownloadStore()
        val queue = DownloadQueue(
            context(), store,
            { DownloadConfig(notifyProgress = true, preferSystemDownloader = true) }
        )
        val spec = DownloadSpec("https://example.com/manifest.mpd", fileName = "video")
        assertEquals(DownloadKind.DASH, spec.kind)

        assertEquals(DownloadEngine.DASH, queue.enqueue(spec).engine)
        listOf(DownloadEngine.SYSTEM, DownloadEngine.CHUNKED, DownloadEngine.M3U8).forEach { engine ->
            val forced = queue.enqueue(spec.copy(allowDuplicate = true), engine)
            assertEquals("explicit $engine must still use the DASH engine", DownloadEngine.DASH, forced.engine)
        }
    }

    private val dashManifest = """
        <MPD type="static" mediaPresentationDuration="PT2S"><Period>
          <AdaptationSet mimeType="video/mp4">
            <SegmentTemplate timescale="1" duration="1" initialization="v-init.mp4" media="v-${'$'}Number${'$'}.m4s"/>
            <Representation id="v" bandwidth="1000"/>
          </AdaptationSet>
          <AdaptationSet mimeType="audio/mp4">
            <SegmentTemplate timescale="1" duration="1" initialization="a-init.mp4" media="a-${'$'}Number${'$'}.m4s"/>
            <Representation id="a" bandwidth="100"/>
          </AdaptationSet>
        </Period></MPD>
    """.trimIndent()

    private fun dashDispatcher() = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
            "/manifest.mpd" -> MockResponse().setBody(dashManifest)
            "/v-init.mp4" -> MockResponse().setBody("VINIT")
            "/a-init.mp4" -> MockResponse().setBody("AINIT")
            else -> MockResponse().setBody(request.path.orEmpty())
        }
    }

    private fun testTrackMerger(): TrackMerger = TrackMerger { tracks, outputBase ->
        val out = File(outputBase.parentFile, outputBase.nameWithoutExtension + ".mp4")
        out.writeText(tracks.joinToString("||") { track ->
            (listOfNotNull(track.init) + track.segments).joinToString("") { it.readText() }
        })
        MergeOutcome(out, remuxed = true)
    }

    @Test fun `queued DASH manifest downloads init and segments through the DASH engine`() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = dashDispatcher()
            server.start()
            val ctx = context()
            val store = InMemoryDownloadStore()
            val queue = DownloadQueue(
                ctx, store,
                { DownloadConfig(notifyProgress = false, preferSystemDownloader = false) },
                client = OkHttpClient(),
                trackMergerProvider = { testTrackMerger() },
            )
            val item = queue.enqueue(DownloadSpec(server.url("/manifest.mpd").toString(), fileName = "dash"))
            assertEquals(DownloadKind.DASH, store.get(item.id)!!.spec.kind)
            withTimeout(10_000) { queue.processQueue() }
            val done = store.get(item.id)!!
            assertEquals(DownloadStatus.COMPLETED, done.status)
            assertEquals(DownloadEngine.DASH, done.engine)
            assertNotNull(done.filePath)
            assertEquals(
                "VINIT/v-1.m4s/v-2.m4s||AINIT/a-1.m4s/a-2.m4s",
                File(done.filePath!!).readText(),
            )
            assertTrue("DASH temporary cache must be cleaned after completion",
                !DownloadPaths.workDir(ctx, item.id).exists())
        }
    }

    @Test fun `legacy queued or retried DASH records are migrated to the DASH engine`() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = dashDispatcher()
            server.start()
            val spec = DownloadSpec(server.url("/manifest.mpd").toString(), fileName = "legacy")
            val queued = DownloadRecord("legacy-queued", spec, DownloadEngine.CHUNKED, DownloadStatus.QUEUED)
            val failed = DownloadRecord("legacy-failed", spec, DownloadEngine.CHUNKED, DownloadStatus.FAILED)
            val store = InMemoryDownloadStore(listOf(queued, failed))
            val queue = DownloadQueue(
                context(), store,
                { DownloadConfig(notifyProgress = false, preferSystemDownloader = false) },
                client = OkHttpClient(),
                trackMergerProvider = { testTrackMerger() },
            )

            queue.resume(failed.id)
            assertEquals(DownloadStatus.QUEUED, store.get(failed.id)!!.status)
            assertEquals(DownloadEngine.DASH, store.get(failed.id)!!.engine)

            withTimeout(10_000) { queue.processQueue() }
            listOf(queued.id, failed.id).forEach { id ->
                assertEquals("$id should complete via the DASH engine", DownloadStatus.COMPLETED, store.get(id)!!.status)
                assertEquals(DownloadEngine.DASH, store.get(id)!!.engine)
                assertNotNull(store.get(id)!!.filePath)
            }
        }
    }

    @Test fun `显式指定系统引擎也拦不住含敏感头的任务`() {
        val queue = DownloadQueue(
            context(), InMemoryDownloadStore(),
            { DownloadConfig(notifyProgress = true, preferSystemDownloader = true) }
        )
        val record = queue.enqueue(
            DownloadSpec(
                "https://example.com/private.mp4",
                kind = DownloadKind.PROGRESSIVE,
                fileName = "private",
                headers = mapOf("Authorization" to "Bearer x"),
            ),
            engine = DownloadEngine.SYSTEM,
        )
        assertEquals(DownloadEngine.CHUNKED, record.engine)
    }

    @Test fun `从队列恢复的任务执行前按 URL 现取 Cookie`() = runBlocking {
        MockWebServer().use { server ->
            val cookies = mutableListOf<String?>()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    cookies += request.getHeader("Cookie")
                    return when (request.path) {
                        "/live.m3u8" -> MockResponse().setBody(
                            "#EXTM3U\n#EXTINF:1,\nsegment.ts\n#EXT-X-ENDLIST"
                        )
                        else -> MockResponse().setBody("SEGMENT")
                    }
                }
            }
            server.start()
            val ctx = context()
            val store = InMemoryDownloadStore()
            val queue = DownloadQueue(
                ctx, store,
                { DownloadConfig(notifyProgress = false, preferSystemDownloader = false, threadsPerTask = 1) },
                client = OkHttpClient(),
                cookieProvider = { url -> if (url.startsWith(server.url("/").toString())) "sid=revived" else null },
            )
            val item = queue.enqueue(
                DownloadSpec(server.url("/live.m3u8").toString(), kind = DownloadKind.HLS, fileName = "live")
            )
            withTimeout(10_000) { queue.processQueue() }
            assertEquals(DownloadStatus.COMPLETED, store.get(item.id)?.status)
            assertTrue("至少要发过一次请求：$cookies", cookies.isNotEmpty())
            assertTrue("每个请求都应按 URL 现取 Cookie：$cookies", cookies.all { it == "sid=revived" })
        }
    }

    @Test fun `out of order progress and other task publications retain each live high water mark`() {
        val first = record("hls", DownloadStatus.RUNNING, DownloadEngine.M3U8)
        val second = record("chunk", DownloadStatus.RUNNING, DownloadEngine.CHUNKED)
        val store = InMemoryDownloadStore(listOf(first, second))
        val queue = DownloadQueue(context(), store, { DownloadConfig(notifyProgress = false) })
        queue.pushProgress(first.copy(segmentsDone = 1, segmentsTotal = 8, bytesDownloaded = 10))
        queue.pushProgress(first.copy(segmentsDone = 4, segmentsTotal = 8, bytesDownloaded = 40))
        queue.pushProgress(first.copy(segmentsDone = 3, segmentsTotal = 8, bytesDownloaded = 50))
        queue.pushProgress(second.copy(bytesDownloaded = 80, totalBytes = 100))
        queue.pushProgress(second.copy(bytesDownloaded = 60, totalBytes = 100))
        queue.refresh()
        val live = queue.items.value.associateBy { it.id }
        assertEquals(4, live.getValue(first.id).segmentsDone)
        assertEquals(50L, live.getValue(first.id).bytesDownloaded)
        assertEquals(80L, live.getValue(second.id).bytesDownloaded)
        queue.pause(first.id)
        assertEquals(4, store.get(first.id)!!.segmentsDone)
        assertEquals(DownloadStatus.PAUSED, queue.items.value.single { it.id == first.id }.status)
    }

    @Test fun `删除未合并的 HLS 任务会连同分片目录一起清掉`() = runBlocking {
        val ctx = context()
        val root = DownloadPaths.downloadsRoot(ctx).also { it.mkdirs() }
        val playlist = File(root, "video.m3u8").apply {
            writeText("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n#EXTINF:1.000,\nvideo.segments/0000.ts\n#EXT-X-ENDLIST\n")
        }
        val segments = File(root, "video.segments").apply {
            mkdirs()
            File(this, "0000.ts").writeText("SEG")
        }
        val record = DownloadRecord(
            id = "unmerged",
            spec = DownloadSpec("https://example.com/v.m3u8", fileName = "video"),
            engine = DownloadEngine.M3U8,
            status = DownloadStatus.COMPLETED,
            filePath = "olfact/video.m3u8",
        )
        val queue = DownloadQueue(ctx, InMemoryDownloadStore(listOf(record)), { DownloadConfig() })
        queue.remove("unmerged", deleteFile = true)
        withTimeout(5_000) { while (playlist.exists() || segments.exists()) delay(10) }
        assertFalse("播放列表应被删除", playlist.exists())
        assertFalse("同名分片目录不应残留", segments.exists())
    }

    @Test fun `removing a normal file or an unmerged HLS preserves unrelated siblings`() = runBlocking {
        val ctx = context()
        val root = DownloadPaths.downloadsRoot(ctx).also { it.mkdirs() }
        val normal = File(root, "film.mp4").apply { writeText("ordinary") }
        val unrelated = File(root, "film.segments/0000.ts").apply { parentFile!!.mkdirs(); writeText("keep") }
        val playlist = File(root, "video.m3u8").apply {
            writeText("#EXTM3U\n#EXT-X-VERSION:6\n#EXT-X-TARGETDURATION:2\n" +
                "#EXT-X-MAP:URI=\"video.segments/init.mp4\"\n#EXTINF:2.000,\nvideo.segments/0000.m4s\n#EXT-X-ENDLIST\n")
        }
        val folder = File(root, "video.segments").apply { mkdirs() }
        val init = File(folder, "init.mp4").apply { writeText("init") }
        val media = File(folder, "0000.m4s").apply { writeText("media") }
        val extra = File(folder, "0001.m4s").apply { writeText("extra") }
        val nested = File(folder, "other/notes").apply { parentFile!!.mkdirs(); writeText("notes") }
        val records = listOf(
            record("normal", DownloadStatus.COMPLETED, DownloadEngine.CHUNKED).copy(filePath = normal.absolutePath),
            record("video", DownloadStatus.COMPLETED, DownloadEngine.M3U8).copy(filePath = playlist.absolutePath),
        )
        val work = DownloadPaths.workDir(ctx, "video").apply { mkdirs() }
        val queue = DownloadQueue(ctx, InMemoryDownloadStore(records), { DownloadConfig() })
        queue.removeAll(records.map { it.id }, deleteFile = true)
        withTimeout(5_000) { while (work.exists()) delay(10) }
        assertFalse(normal.exists() || playlist.exists() || init.exists() || media.exists())
        assertEquals("keep", unrelated.readText())
        assertEquals("extra", extra.readText())
        assertEquals("notes", nested.readText())
    }

    @Test fun `对账发现系统下载完成时补做一次后处理与完成通知`() = runBlocking {
        // 复现审计问题：应用进程被杀期间 DownloadManager 在进程外把任务下完；
        // 重新进入后 reconcile 不能只把状态改成 COMPLETED，还必须补做原本只在
        // runOne 里执行的收尾（转存/安装包登记 + 完成通知），且同一条记录只补一次。
        val fake = object : SystemDownloader(context()) {
            override fun progressOf(systemId: Long): SystemProgress = SystemProgress(
                status = 8, // android.app.DownloadManager.STATUS_SUCCESSFUL
                downloadedBytes = 100,
                totalBytes = 100,
            )

            override fun localUri(systemId: Long): String = "content://downloads/42"
        }
        val store = InMemoryDownloadStore(listOf(record("finished", DownloadStatus.RUNNING)))
        val processed = ArrayList<DownloadRecord>()
        val notifications = ArrayList<Pair<DownloadRecord, Boolean>>()
        val notifier = object : DownloadNotificationSink {
            override fun notifyProgress(record: DownloadRecord, force: Boolean) = Unit
            override fun notifyCompleted(record: DownloadRecord, strong: Boolean) {
                notifications += record to strong
            }
            override fun notifyFailed(record: DownloadRecord) = Unit
            override fun cancel(recordId: String) = Unit
        }
        val queue = DownloadQueue(
            context(),
            store,
            { DownloadConfig(notifyProgress = true, strongTip = true, preferSystemDownloader = true) },
            notifierProvider = { notifier },
            postProcessor = { record, _ -> processed += record },
            systemDownloaderProvider = { fake },
        )

        assertEquals(1, queue.reconcile())
        assertEquals("再次对账不应重复收尾", 0, queue.reconcile())

        assertEquals(DownloadStatus.COMPLETED, store.get("finished")?.status)
        assertEquals("content://downloads/42", store.get("finished")?.filePath)
        assertEquals(listOf("finished"), processed.map { it.id })
        assertEquals("完成通知应只发一次", 1, notifications.size)
        assertTrue("strongTip 开启时应发强提示", notifications.single().second)
    }
}
