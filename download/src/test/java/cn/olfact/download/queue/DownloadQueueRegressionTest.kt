package cn.olfact.download.queue

import android.content.ContextWrapper
import cn.olfact.download.*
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

    @Test fun `completed HLS removes cache after persisted state while refused HLS keeps its cache`() = runBlocking {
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
                client = OkHttpClient())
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

    @Test fun `DASH manifest is rejected for every engine instead of completing with XML`() {
        val store = InMemoryDownloadStore()
        val queue = DownloadQueue(
            context(), store,
            { DownloadConfig(notifyProgress = true, preferSystemDownloader = true) }
        )
        val spec = DownloadSpec("https://example.com/manifest.mpd", fileName = "video")
        assertEquals(DownloadKind.DASH, spec.kind)

        listOf(null, DownloadEngine.SYSTEM, DownloadEngine.CHUNKED).forEach { engine ->
            val error = runCatching { queue.enqueue(spec, engine) }.exceptionOrNull()
            assertTrue("DASH must be rejected before scheduling: $engine", error is IllegalArgumentException)
            assertTrue(error!!.message.orEmpty().contains("DASH"))
            assertTrue(error.message.orEmpty().contains("不支持"))
        }
        assertTrue("a rejected DASH manifest must not leave a queue record", store.all().isEmpty())
    }

    @Test fun `legacy queued or retried DASH records cannot reach the chunked engine`() = runBlocking {
        val spec = DownloadSpec("https://example.com/manifest.mpd", fileName = "video")
        val queued = DownloadRecord("legacy-queued", spec, DownloadEngine.CHUNKED, DownloadStatus.QUEUED)
        val failed = DownloadRecord("legacy-failed", spec, DownloadEngine.CHUNKED, DownloadStatus.FAILED)
        val store = InMemoryDownloadStore(listOf(queued, failed))
        val queue = DownloadQueue(
            context(), store,
            { DownloadConfig(notifyProgress = false, preferSystemDownloader = false) }
        )

        val resumeError = runCatching { queue.resume(failed.id) }.exceptionOrNull()
        assertTrue(resumeError is IllegalArgumentException)
        assertTrue(resumeError!!.message.orEmpty().contains("DASH"))
        assertEquals(DownloadStatus.FAILED, store.get(failed.id)!!.status)

        withTimeout(5_000) { queue.processQueue() }
        assertEquals(DownloadStatus.FAILED, store.get(queued.id)!!.status)
        assertTrue(store.get(queued.id)!!.error.orEmpty().contains("DASH"))
        assertNull("rejected DASH records must not produce a file", store.get(queued.id)!!.filePath)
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
}
