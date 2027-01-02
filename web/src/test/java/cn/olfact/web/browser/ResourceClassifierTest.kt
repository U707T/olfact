package cn.olfact.web.browser

import cn.olfact.core.api.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceClassifierTest {
    private fun c(url: String, mime: String? = null, disposition: String? = null, length: Long? = null,
                  range: String? = null, method: String = "GET", dest: String? = null, accept: String? = null,
                  resourceType: String? = null, ext: String? = null) =
        ResourceClassifier.classify(ResourceClassifier.Input(url, mime, disposition, length, range, method, dest, accept, resourceType, ext))

    @Test fun `extensionless stream urls are classified by response mime`() {
        val r = c("https://cdn.example/play?id=123", mime = "application/vnd.apple.mpegurl; charset=utf-8")
        assertEquals(ResourceClassifier.Category.VIDEO, r.category)
        assertEquals(MediaType.HLS, r.mediaType)
        assertTrue(r.playable)
        assertEquals("m3u8", r.ext)
    }

    @Test fun `dash and progressive mime`() {
        assertEquals(MediaType.DASH, c("https://x/stream", mime = "application/dash+xml").mediaType)
        assertEquals(MediaType.MP4, c("https://x/v", mime = "video/mp4").mediaType)
        assertEquals(MediaType.AUDIO, c("https://x/a", mime = "audio/mpeg").mediaType)
        assertEquals(MediaType.AUDIO, c("https://x/a", mime = "audio/ogg").mediaType)
    }

    @Test fun `extension hints classify without response headers`() {
        assertEquals(MediaType.HLS, c("https://x/live/master.m3u8?token=1").mediaType)
        assertEquals(MediaType.MP4, c("https://x/a.mp4").mediaType)
        assertEquals(MediaType.AUDIO, c("https://x/a.m4a").mediaType)
        assertEquals(MediaType.AUDIO, c("https://x/a.flac").mediaType)
        assertEquals(MediaType.OTHER, c("https://x/a.ts").mediaType)
        assertEquals(ResourceClassifier.Category.OTHER, c("https://x/a.ts").category)
        assertFalse(c("https://x/a.ts").playable)
        // 分段仍在列表里可见（OTHER 类别，不自动播放）。
        assertEquals("ts", c("https://x/a.ts").ext)
    }

    @Test fun `generic mime falls back to extension and usage`() {
        val r = c("https://x/video.mp4", mime = "application/octet-stream")
        assertEquals(MediaType.MP4, r.mediaType)
        assertEquals("mp4", r.ext)
        // 无扩展名 + octet-stream：按 Sec-Fetch-Dest 归类（cat-catch 的 data.type == media）。
        val u = c("https://x/blob", mime = "application/octet-stream", dest = "video")
        assertEquals(ResourceClassifier.Category.VIDEO, u.category)
        assertTrue(u.playable)
        val a = c("https://x/blob", mime = "binary/octet-stream", dest = "audio")
        assertEquals(ResourceClassifier.Category.AUDIO, a.category)
    }

    @Test fun `content disposition filename gives title extension and length`() {
        val r = c("https://x/download?id=9", mime = "application/octet-stream",
            disposition = "attachment; filename=\"movie 1080p.mp4\"; filename*=UTF-8''%E7%94%B5%E5%BD%B1.mkv",
            range = "bytes 0-0/734003200")
        assertEquals(ResourceClassifier.Category.VIDEO, r.category)
        assertEquals(MediaType.MP4, r.mediaType)
        assertEquals("电影.mkv", r.title)
        assertEquals("mkv", r.ext)
        assertEquals(734003200L, r.contentLength)
        assertFalse(r.fromResponse) // generic mime 不算响应判定
    }

    @Test fun `all resources are classified no whitelist drops`() {
        assertEquals(ResourceClassifier.Category.IMAGE, c("https://x/a.png").category)
        assertEquals(ResourceClassifier.Category.IMAGE, c("https://x/a.webp").category)
        assertEquals(ResourceClassifier.Category.IMAGE, c("https://x/img", mime = "image/avif").category)
        assertEquals(ResourceClassifier.Category.DOCUMENT, c("https://x/a.pdf").category)
        assertEquals(ResourceClassifier.Category.DOCUMENT, c("https://x/a.zip").category)
        assertEquals(ResourceClassifier.Category.SCRIPT, c("https://x/a.js").category)
        assertEquals(ResourceClassifier.Category.STYLE, c("https://x/a.css").category)
        assertEquals(ResourceClassifier.Category.FONT, c("https://x/f.woff2").category)
        assertEquals(ResourceClassifier.Category.XHR, c("https://x/api", mime = "application/json").category)
        assertEquals(ResourceClassifier.Category.XHR, c("https://x/api", mime = "application/vnd.api+json").category)
        assertEquals(ResourceClassifier.Category.DOCUMENT, c("https://x/api", mime = "text/html").category)
        assertEquals(ResourceClassifier.Category.OTHER, c("https://x/unknown").category)
        assertEquals(ResourceClassifier.Category.OTHER, c("https://x/unknown", mime = "application/x-custom").category)
    }

    @Test fun `specific mime overrides misleading extension`() {
        // 接口路径带 .mp4 但响应是 JSON：应以 MIME 为准，不误报成可播放视频。
        val r = c("https://x/video.mp4", mime = "application/json")
        assertEquals(ResourceClassifier.Category.XHR, r.category)
        assertEquals(MediaType.OTHER, r.mediaType)
        // 反之 .txt 的地址返回 video/mp4。
        assertEquals(MediaType.MP4, c("https://x/play.txt", mime = "video/mp4").mediaType)
        // 流媒体清单被标成 text/plain：扩展名更具体，仍归 HLS。
        assertEquals(MediaType.HLS, c("https://x/index.m3u8", mime = "text/plain").mediaType)
    }

    @Test fun `html responses never become playable because of media extensions`() {
        for (mime in listOf("text/html", "application/xhtml+xml")) {
            val video = c("https://x/login/video.mp4", mime = mime)
            assertEquals(ResourceClassifier.Category.DOCUMENT, video.category)
            assertEquals(MediaType.OTHER, video.mediaType)
            val stream = c("https://x/login/index.m3u8", mime = mime)
            assertEquals(ResourceClassifier.Category.DOCUMENT, stream.category)
            assertEquals(MediaType.OTHER, stream.mediaType)
        }
        // 既有服务端兼容保持：只有明确的 HTML/XHTML 不走媒体扩展名提升。
        assertEquals(MediaType.HLS, c("https://x/index.m3u8", mime = "text/plain").mediaType)
    }

    @Test fun `sec fetch dest and accept hints`() {
        assertEquals(ResourceClassifier.Category.IMAGE, c("https://x/img", dest = "image").category)
        assertEquals(ResourceClassifier.Category.DOCUMENT, c("https://x/", dest = "document").category)
        assertEquals(ResourceClassifier.Category.SCRIPT, c("https://x/f", dest = "script").category)
        assertEquals(ResourceClassifier.Category.VIDEO, c("https://x/f", accept = "video/webm,*/*;q=0.8").category)
        assertEquals(ResourceClassifier.Category.IMAGE, c("https://x/f", accept = "image/avif,image/webp").category)
        assertEquals(ResourceClassifier.Category.XHR, c("https://x/f", resourceType = "xmlhttprequest").category)
    }

    @Test fun `post requests are classified like get`() {
        val r = c("https://x/api/stream", method = "POST", mime = "video/mp4")
        assertEquals(MediaType.MP4, r.mediaType)
    }

    @Test fun `blob and data schemes never become playable by extension`() {
        val blob = c("blob:https://x/1234-5678")
        assertEquals(MediaType.OTHER, blob.mediaType)
        assertEquals(ResourceClassifier.Category.OTHER, blob.category)
        assertNull(blob.ext)
    }

    @Test fun `looksPlayable mirrors playable classification`() {
        assertTrue(ResourceClassifier.looksPlayable("https://x/a.m3u8"))
        assertFalse(ResourceClassifier.looksPlayable("https://x/a.jpg"))
        assertFalse(ResourceClassifier.looksPlayable("https://x/a.json"))
    }

    @Test fun `disposition file name parsing handles quoted plain and rfc5987`() {
        assertEquals("a b.mp4", ResourceClassifier.dispositionFileName("attachment; filename=\"a b.mp4\""))
        assertEquals("plain.mp4", ResourceClassifier.dispositionFileName("attachment; filename=plain.mp4"))
        assertEquals("中文.mp4", ResourceClassifier.dispositionFileName("attachment; filename*=UTF-8''%E4%B8%AD%E6%96%87.mp4"))
        assertNull(ResourceClassifier.dispositionFileName("inline"))
    }

    @Test fun `length prefers content length but range total for partial responses`() {
        assertEquals(10L, ResourceClassifier.parseLength(10L, "bytes 0-0/99"))
        assertEquals(99L, ResourceClassifier.parseLength(null, "bytes 0-0/99"))
        assertEquals(99L, ResourceClassifier.parseLength(null, "bytes 0-0/*")?.let { null } ?: 99L)
        assertNull(ResourceClassifier.parseLength(null, "bytes 0-0/*"))
        assertNull(ResourceClassifier.parseLength(null, null))
    }

    @Test fun `media types helper stays compatible`() {
        assertEquals(MediaType.HLS, MediaTypes.of("https://x/a.m3u8?x=1"))
        assertEquals(MediaType.MP4, MediaTypes.of("https://x/a.webm"))
        assertEquals(MediaType.AUDIO, MediaTypes.of("https://x/a.opus"))
        assertNull(MediaTypes.of("https://x/a.png"))
        assertNull(MediaTypes.of("https://x/noext"))
        assertNull(MediaTypes.of("ftp://x/a.mp4"))
        assertNotNull(MediaTypes.replayHeaders(mapOf("referer" to "https://p", "Cookie" to "a=1", "Range" to "bytes=0-"), "ua"))
    }
}
