package cn.olfact.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 控制条「更多 → 下载」（M-P1）：播放源 → 下载入队参数的映射，以及提前拒绝的三种情况。
 *
 * 重点是请求头口径：嗅探到的 Cookie/Referer/UA 必须原样透传给下载队列，
 * 否则防盗链媒体在网页里能播、加入下载后 403（审计 M-S1 的同一个坑）。
 */
class PlaybackDownloadTest {

    @Test
    fun `请求头与来源页完整透传`() {
        val source = PlaybackSource(
            url = "https://cdn.example.com/video.m3u8?token=1",
            kind = MediaKind.HLS,
            title = "第 3 集",
            pageUrl = "https://example.com/play/3",
            pageTitle = "页面标题",
            headers = mapOf("Cookie" to "sid=1", "User-Agent" to "UA-from-header"),
            userAgent = "UA-from-source",
        )
        val request = source.toDownloadRequest()
        assertEquals("https://cdn.example.com/video.m3u8?token=1", request.url)
        assertEquals("第 3 集", request.name)
        assertEquals("https://example.com/play/3", request.pageUrl)
        assertEquals("https://example.com/play/3", request.referer)
        assertEquals("UA-from-source", request.userAgent)
        assertEquals("sid=1", request.headers["Cookie"])
        // HLS 的 MIME 由 kind 决定，下载器据此走 m3u8 流程。
        assertEquals(MediaKind.HLS.mimeType, request.mimeType)
    }

    @Test
    fun `显式 referer 优先于来源页`() {
        val request = PlaybackSource(
            url = "https://cdn.example.com/a.mp4",
            pageUrl = "https://example.com/page",
            referer = "https://ref.example.com/from",
        ).toDownloadRequest()
        assertEquals("https://ref.example.com/from", request.referer)
    }

    @Test
    fun `头部里的 Referer 与 UA 作为兜底`() {
        val request = PlaybackSource(
            url = "https://cdn.example.com/a.mp4",
            headers = mapOf("referer" to "https://ref.example.com/x", "user-agent" to "UA-header"),
        ).toDownloadRequest()
        assertEquals("https://ref.example.com/x", request.referer)
        assertEquals("UA-header", request.userAgent)
    }

    @Test
    fun `没有标题时用页面标题，再退回 null`() {
        assertEquals(
            "页面标题",
            PlaybackSource(url = "https://x/a.mp4", pageTitle = "页面标题").toDownloadRequest().name
        )
        assertNull(PlaybackSource(url = "https://x/a.mp4").toDownloadRequest().name)
    }

    @Test
    fun `渐进式媒体保留嗅探到的 MIME`() {
        val request = PlaybackSource(
            url = "https://cdn.example.com/no-ext",
            kind = MediaKind.PROGRESSIVE,
            mimeType = "video/mp4",
        ).toDownloadRequest()
        assertEquals("video/mp4", request.mimeType)
    }

    @Test
    fun `空地址提前拒绝`() {
        assertEquals(PlaybackDownloadBlock.NO_URL, PlaybackSource(url = "  ").downloadBlock())
    }

    @Test
    fun `直播流提前拒绝`() {
        val live = PlaybackSource(url = "https://cdn.example.com/live.m3u8", kind = MediaKind.HLS, live = true)
        assertEquals(PlaybackDownloadBlock.LIVE, live.downloadBlock())
        assertEquals(PlaybackDownloadBlock.LIVE, live.copy(live = false).downloadBlock(detectedLive = true))
    }

    @Test
    fun `DASH 按 kind MIME 和扩展名三种方式识别`() {
        assertEquals(
            PlaybackDownloadBlock.DASH,
            PlaybackSource(url = "https://cdn.example.com/a.mpd", kind = MediaKind.DASH).downloadBlock()
        )
        assertEquals(
            PlaybackDownloadBlock.DASH,
            PlaybackSource(url = "https://cdn.example.com/manifest", mimeType = "application/dash+xml")
                .downloadBlock()
        )
        assertEquals(
            PlaybackDownloadBlock.DASH,
            PlaybackSource(url = "https://cdn.example.com/x.mpd?token=2", kind = MediaKind.PROGRESSIVE)
                .downloadBlock()
        )
    }

    @Test
    fun `普通可下载媒体不拦`() {
        assertNull(PlaybackSource(url = "https://cdn.example.com/a.mp4").downloadBlock())
        assertNull(
            PlaybackSource(url = "https://cdn.example.com/a.m3u8", kind = MediaKind.HLS).downloadBlock()
        )
    }

    @Test
    fun `DASH 的推断 MIME 不会把普通文件误判成 DASH`() {
        // .mpd 但 kind 明确是渐进式：downloadBlock 仍按扩展名拒绝，MIME 判断不能反过来放过它。
        val blocked = PlaybackSource(url = "https://x/a.mpd", kind = MediaKind.PROGRESSIVE)
        assertEquals(PlaybackDownloadBlock.DASH, blocked.downloadBlock())
    }
}
