package cn.olfact.web.browser

import cn.olfact.core.api.MediaItem
import cn.olfact.core.api.MediaSniffer
import cn.olfact.core.api.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ResponseProbeTest {

    private class FakeFetcher(val handler: (ResponseProbe.ProbeRequest) -> ResponseProbe.ProbeResponse?) {
        val requests = ArrayList<ResponseProbe.ProbeRequest>()
        @Synchronized fun fetch(r: ResponseProbe.ProbeRequest): ResponseProbe.ProbeResponse? {
            requests += r
            return handler(r)
        }
    }

    @Test fun `merge enriches extensionless media from response headers`() {
        val probe = ResponseProbe(fetcher = { null })
        val item = MediaItem(url = "https://cdn.example/play?id=1", pageUrl = "https://page.example/",
            extras = mapOf("category" to "other", "ext" to "", "detectedBy" to "network"))
        val merged = probe.merge(item, ResponseProbe.ProbeResponse(200, mapOf(
            "Content-Type" to "application/vnd.apple.mpegurl",
            "Content-Length" to "1234",
            "Content-Disposition" to "inline; filename=\"index.m3u8\""
        )))
        assertNotNull(merged)
        assertEquals(MediaType.HLS, merged!!.type)
        assertEquals("video", merged.extras["category"])
        assertEquals("m3u8", merged.extras["ext"])
        assertEquals("1", merged.extras["probed"])
        assertEquals("application/vnd.apple.mpegurl", merged.mimeType)
        assertEquals(1234L, merged.contentLength)
        assertEquals("index.m3u8", merged.title)
        assertEquals("index.m3u8", merged.extras["probeTitle"])
        assertEquals("network", merged.extras["detectedBy"]) // 保留来源标记
    }

    @Test fun `merge replaces title that is only the url file name with probed file name`() {
        val probe = ResponseProbe(fetcher = { null })
        // BrowserClient 在请求侧先用 URL 末段（play）填 title；响应头给出真实文件名时应替换。
        val item = MediaItem(url = "https://cdn.example/play?id=1", title = "play",
            pageUrl = "https://p", extras = mapOf("category" to "other", "ext" to ""))
        val merged = probe.merge(item, ResponseProbe.ProbeResponse(200, mapOf(
            "Content-Type" to "application/vnd.apple.mpegurl",
            "Content-Disposition" to "attachment; filename=\"index.m3u8\""
        )))
        assertNotNull(merged)
        assertEquals("index.m3u8", merged!!.title)
        assertEquals("index.m3u8", merged.extras["probeTitle"])
    }

    @Test fun `merge keeps non-url title and does not flag probeTitle`() {
        val probe = ResponseProbe(fetcher = { null })
        val item = MediaItem(url = "https://cdn.example/play.mp4", title = "My Video",
            pageUrl = "https://p", extras = mapOf("category" to "video", "ext" to "mp4"))
        val merged = probe.merge(item, ResponseProbe.ProbeResponse(200, mapOf(
            "Content-Type" to "video/mp4",
            "Content-Disposition" to "inline; filename=\"other.mp4\""
        )))
        assertNotNull(merged)
        assertEquals("My Video", merged!!.title)
        assertNull(merged.extras["probeTitle"])
    }

    @Test fun `merge leaves url-derived title alone when response has no better name`() {
        val probe = ResponseProbe(fetcher = { null })
        val item = MediaItem(url = "https://cdn.example/a.mp4", title = "a.mp4",
            pageUrl = "https://p", extras = mapOf("category" to "video", "ext" to "mp4"))
        // 无 Content-Disposition：响应分类给出的 title 仍是 URL 末段（a.mp4），不视为补全。
        val merged = probe.merge(item, ResponseProbe.ProbeResponse(200, mapOf("Content-Type" to "video/mp4")))
        assertEquals("a.mp4", merged?.title)
        assertNull(merged?.extras?.get("probeTitle"))
    }

    @Test fun `merge keeps existing title and headers and returns null when nothing changed`() {
        val probe = ResponseProbe(fetcher = { null })
        val item = MediaItem(url = "https://x/a.mp4", type = MediaType.MP4, title = "My Video",
            pageUrl = "https://p", headers = mapOf("Cookie" to "s=1"), extras = mapOf("category" to "video", "ext" to "mp4", "detectedBy" to "network"))
        // 仅补到 MIME（原来没有）也算补全；已带 mime 时结果保持语义不变（仅补 probed 标记）。
        val firstMime = probe.merge(item, ResponseProbe.ProbeResponse(200, mapOf("Content-Type" to "video/mp4")))
        assertNotNull(firstMime)
        assertEquals("video/mp4", firstMime!!.mimeType)
        val typed = firstMime.copy(extras = firstMime.extras - "probed")
        val again = probe.merge(typed, ResponseProbe.ProbeResponse(200, mapOf("Content-Type" to "video/mp4")))
        assertEquals(MediaType.MP4, again?.type)
        assertEquals("My Video", again?.title)
        assertEquals(typed.headers, again?.headers)
        val merged = probe.merge(item, ResponseProbe.ProbeResponse(200, mapOf("Content-Type" to "video/webm", "Content-Length" to "55")))
        assertNotNull(merged)
        assertEquals("My Video", merged!!.title)
        assertEquals(mapOf("Cookie" to "s=1"), merged.headers)
        assertEquals(MediaType.MP4, merged.type) // 类型不变，仅补 mime/size
        assertEquals(55L, merged.contentLength)
        assertEquals("mp4", merged.extras["ext"]) // URL 自带的 .mp4 仍是扩展名提示
        assertEquals("video/webm", merged.mimeType)
    }

    @Test fun `generic response does not downgrade a known media type`() {
        val probe = ResponseProbe(fetcher = { null })
        val item = MediaItem(url = "https://x/stream", type = MediaType.HLS, pageUrl = "https://p",
            extras = mapOf("category" to "video", "ext" to "m3u8"))
        val merged = probe.merge(item, ResponseProbe.ProbeResponse(200, mapOf("Content-Type" to "application/octet-stream")))
        // MIME 变为 generic，ext 提示仍在，分类器仍能给出 HLS；类型不降级。
        assertNotNull(merged)
        assertEquals(MediaType.HLS, merged!!.type)
        assertEquals("video", merged.extras["category"])
    }

    @Test fun `explicit json and html responses downgrade the request side media guess`() {
        val probe = ResponseProbe(fetcher = { null })
        val item = MediaItem(
            url = "https://x/api/video.mp4", type = MediaType.MP4, pageUrl = "https://p",
            extras = mapOf("category" to "video", "ext" to "mp4")
        )
        val json = probe.merge(item, ResponseProbe.ProbeResponse(200, mapOf("Content-Type" to "application/json")))
        assertNotNull(json)
        assertEquals(MediaType.OTHER, json!!.type)
        assertEquals("xhr", json.extras["category"])

        for (mime in listOf("text/html", "application/xhtml+xml")) {
            val html = probe.merge(item, ResponseProbe.ProbeResponse(200, mapOf("Content-Type" to mime)))
            assertNotNull(html)
            assertEquals(MediaType.OTHER, html!!.type)
            assertEquals("document", html.extras["category"])
        }
        val generic = probe.merge(
            item.copy(type = MediaType.HLS, extras = mapOf("category" to "video", "ext" to "m3u8")),
            ResponseProbe.ProbeResponse(200, mapOf("Content-Type" to "application/octet-stream"))
        )
        assertEquals(MediaType.HLS, generic?.type)
    }

    @Test fun `probe runs off thread dedupes and delivers enriched item`() {
        val latch = CountDownLatch(1)
        val fake = FakeFetcher { ResponseProbe.ProbeResponse(200, mapOf("Content-Type" to "video/mp4", "Content-Length" to "999")) }
        val probe = ResponseProbe(fetcher = fake::fetch)
        try {
            val item = MediaItem(url = "https://cdn.example/v", pageUrl = "https://p", headers = mapOf("Referer" to "https://p"))
            var got: MediaItem? = null
            assertTrue(probe.probe(item) { got = it; latch.countDown() })
            assertTrue(latch.await(5, TimeUnit.SECONDS))
            assertEquals(MediaType.MP4, got!!.type)
            assertEquals(999L, got!!.contentLength)
            assertEquals("https://p", fake.requests.single().headers["Referer"])
            // 同一 URL 第二次不重复探测。
            assertFalse(probe.probe(item) {})
            assertEquals(1, fake.requests.size)
        } finally { probe.close() }
    }

    @Test fun `failed or non-http probes do not call back`() {
        val calls = AtomicInteger()
        val probe = ResponseProbe(fetcher = { ResponseProbe.ProbeResponse(404, mapOf("Content-Type" to "text/html")) })
        try {
            assertFalse(probe.probe(MediaItem(url = "blob:https://x/1")) { calls.incrementAndGet() })
            assertFalse(probe.probe(MediaItem(url = "data:video/mp4;base64,AAAA")) { calls.incrementAndGet() })
            probe.probe(MediaItem(url = "https://x/missing")) { calls.incrementAndGet() }
            Thread.sleep(300)
            assertEquals(0, calls.get())
        } finally { probe.close() }
    }

    @Test fun `network failure does not blacklist the url for the session`() {
        val attempts = AtomicInteger()
        val probe = ResponseProbe(fetcher = { request ->
            // 第一次超时（返回 null），之后正常返回视频头。
            if (attempts.incrementAndGet() == 1) {
                null
            } else {
                ResponseProbe.ProbeResponse(
                    200,
                    mapOf("Content-Type" to "video/mp4", "Content-Length" to "42"),
                    request.url
                )
            }
        })
        val latch = CountDownLatch(1)
        try {
            val item = MediaItem(url = "https://cdn.example/retry.mp4", pageUrl = "https://p")
            var got: MediaItem? = null
            assertTrue(probe.probe(item) {})
            // 等第一次失败从 probed 里摘掉，再探一次应被接受并回传结果。
            Thread.sleep(300)
            assertTrue(probe.probe(item) { got = it; latch.countDown() })
            assertTrue(latch.await(5, TimeUnit.SECONDS))
            assertEquals(42L, got!!.contentLength)
        } finally { probe.close() }
    }

    @Test fun `syncEnabled false drops queued probes and late results`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        // 单并发：第一个探测占住线程（阻塞在 release），其余探测留在队列里。
        val probe = ResponseProbe(maxConcurrency = 1, fetcher = { request ->
            if (request.url.endsWith("/running")) {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
            ResponseProbe.ProbeResponse(200, mapOf("Content-Type" to "video/mp4", "Content-Length" to "999"))
        })
        try {
            val running = MediaItem(url = "https://cdn.example/running", pageUrl = "https://p")
            val queued = MediaItem(url = "https://cdn.example/queued", pageUrl = "https://p")
            assertTrue(probe.probe(running) { calls.incrementAndGet() })
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertTrue(probe.probe(queued) { calls.incrementAndGet() })
            // 关闭总开关：排队项被清掉、运行中的结果返回时被丢弃、新探测被拒绝。
            probe.syncEnabled(false)
            assertFalse(probe.probe(MediaItem(url = "https://cdn.example/new", pageUrl = "https://p")) { calls.incrementAndGet() })
            release.countDown()
            Thread.sleep(400)
            assertEquals("关闭后不得回调（排队项取消、运行中结果丢弃）", 0, calls.get())

            // 重新开启后同一 URL 可再次探测（关闭时已清去重表）。
            probe.syncEnabled(true)
            val ok = CountDownLatch(1)
            assertTrue(probe.probe(queued) { calls.incrementAndGet(); ok.countDown() })
            assertTrue(ok.await(5, TimeUnit.SECONDS))
            assertEquals(1, calls.get())
        } finally { probe.close() }
    }

    @Test fun `shouldProbe skips already typed responses and non http`() {
        for (category in listOf("script", "style", "font", "video", "xhr")) {
            val item = MediaItem(url = "https://x/resource", extras = mapOf("category" to category))
            assertEquals(category, category == "video" || category == "xhr", ResponseProbe.shouldProbe(item, emptyMap()))
        }
        assertTrue(ResponseProbe.shouldProbe(MediaItem(url = "https://x/play"), emptyMap()))
        assertFalse(ResponseProbe.shouldProbe(MediaItem(url = "https://x/a.mp4", mimeType = "video/mp4"), emptyMap()))
        assertTrue(ResponseProbe.shouldProbe(MediaItem(url = "https://x/a.mp4", mimeType = "application/octet-stream"), emptyMap()))
        assertFalse(ResponseProbe.shouldProbe(MediaItem(url = "blob:https://x/1"), emptyMap()))
        assertFalse(ResponseProbe.shouldProbe(MediaItem(url = "data:video/mp4;base64,AA"), emptyMap()))
    }

    @Test fun `bridge parse filters bad entries and toMediaItem maps categories`() {
        val payload = """
            [
              {"url":"https://cdn.example/a.jpg","pageUrl":"https://site.example/old","by":"dom","kind":"image","size":12,"title":"a.jpg"},
              {"url":"javascript:alert(1)"},
              {"url":"blob:https://site.example/abc","by":"mse","kind":"mse","title":"MediaSource 流"},
              {"url":"https://cdn.example/api","by":"fetch","mime":"application/json","status":200}
            ]
        """.trimIndent()
        val list = PageSnifferBridge.parse(payload)
        assertEquals(3, list.size)
        assertEquals("image", list[0].kind)
        assertEquals("https://site.example/old", list[0].pageUrl)
        val image = PageSnifferBridge.toMediaItem(list[0], "https://site.example/page", "Page")!!
        assertEquals(ResourceClassifier.Category.IMAGE, ResourceClassifier.Category.fromWire(image.extras["category"]))
        assertEquals(MediaType.OTHER, image.type)
        assertEquals("dom", image.extras["detectedBy"])
        val blob = PageSnifferBridge.toMediaItem(list[1], "https://site.example/page", "Page")!!
        assertEquals("1", blob.extras["mse"])
        assertEquals("mse", blob.extras["detectedBy"])
        assertEquals(MediaType.OTHER, blob.type)
        val api = PageSnifferBridge.toMediaItem(list[2], "https://site.example/page", "Page")!!
        assertEquals("xhr", api.extras["category"])
        assertEquals("json", api.extras["ext"])
    }

    @Test fun `bridge rejects wrong capability and malformed payload`() {
        val received = ArrayList<List<PageSnifferBridge.PageResource>>()
        val bridge = PageSnifferBridge("cap-1") { received += it }
        bridge.report("wrong", """[{"url":"https://x/a.jpg"}]""")
        bridge.report("cap-1", "not json")
        bridge.report("cap-1", null)
        bridge.report("cap-1", "[]")
        // 两批都是合法 JSON，仅相差一个空格，避免错误地测成了 JSON 解析失败。
        val atLimit = """[{"url":"https://x/a.jpg"}]""".padEnd(PageSnifferBridge.MAX_PAYLOAD_CHARS)
        bridge.report("cap-1", "$atLimit ")
        assertTrue(received.isEmpty())
        bridge.report("cap-1", atLimit)
        assertEquals(1, received.size)
        assertEquals("https://x/a.jpg", received[0][0].url)
    }

    @Test fun `page script builds with randomized interface and capability`() {
        val js = PageSnifferScript.build("__olfactSniffer_abc", "cap\"quote")
        assertTrue(js.contains("__olfactSniffer_abc"))
        assertFalse(js.contains("__IFACE__"))
        assertFalse(js.contains("__CAP__"))
        assertFalse(js.contains("__VIDEO_EXTS__"))
        assertTrue(js.contains("XMLHttpRequest.prototype.send"))
        assertTrue(js.contains("performance.getEntriesByType"))
        assertTrue(js.contains("createObjectURL"))
        assertTrue(js.contains("MutationObserver"))
        // DOM 扫描路径按 URL 去重：每 4 秒重扫不会把同一批资源重复上报。
        assertTrue(js.contains("seenDom"))
        assertTrue(js.contains("addDom"))
        assertTrue(PageSnifferScript.interfaceName().startsWith(PageSnifferScript.INTERFACE_PREFIX))
        assertFalse(PageSnifferScript.interfaceName() == PageSnifferScript.interfaceName())
    }
}
