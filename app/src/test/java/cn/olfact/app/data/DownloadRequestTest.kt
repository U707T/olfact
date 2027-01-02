package cn.olfact.app.data

import cn.olfact.download.DownloadKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadRequestTest {
    @Test fun extensionlessPlaylistUsesDeclaredMime() {
        val headers = mutableMapOf("Cookie" to "test")
        val spec = downloadSpecForRequest("https://cdn.example/play?id=8", null, "https://page.example/8",
            "https://page.example/", "browser", "application/vnd.apple.mpegurl", headers)
        headers.clear()
        assertEquals(DownloadKind.HLS, spec.kind)
        assertEquals("play", spec.fileName)
        assertEquals("https://page.example/", spec.referer)
        assertEquals(mapOf("Cookie" to "test"), spec.headers)
    }

    @Test fun blankNameFallsBackToUrlTailAndBlankPageStaysNull() {
        val headers = linkedMapOf("Referer" to "https://page.example/watch", "Cookie" to "c=1")
        val spec = downloadSpecForRequest(
            "https://cdn.example/watch/episode-2.m3u8?token=x#t=1",
            "  ",
            "  ",
            "",
            null,
            null,
            headers,
        )
        assertEquals(DownloadKind.HLS, spec.kind)
        assertEquals("episode-2.m3u8", spec.fileName)
        assertEquals("https://cdn.example/watch/episode-2.m3u8?token=x#t=1", spec.url)
        assertNull("空白 pageUrl 不得落成字符串", spec.pageUrl)
        assertNull("空 referer 与 pageUrl 都不应留下空字符串", spec.referer)
        assertEquals(headers, spec.headers)
    }

    @Test fun directoryUrlWithoutNameGetsGeneratedDownloadName() {
        val spec = downloadSpecForRequest("https://cdn.example/", null, "", "", null, null, emptyMap())
        assertTrue("URL 没有末段时必须有兜底文件名：${spec.fileName}", spec.fileName.startsWith("download-"))
        assertNull(spec.pageUrl)
        assertNull(spec.referer)
        assertTrue(spec.headers.isEmpty())
    }
}
