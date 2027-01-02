package cn.olfact.app.ui.player

import cn.olfact.core.api.MediaItem
import cn.olfact.core.api.MediaType
import cn.olfact.web.browser.PageSnifferBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SnifferFeedSupportTest {
    @Test fun reportedPageSurvivesCurrentTabNavigationAndIsBounded() {
        assertEquals(
            "https://site.example/old",
            SnifferFeed.resolveReportedPageUrl(" https://site.example/old ", "https://site.example/new")
        )
        assertEquals(
            "https://site.example/current",
            SnifferFeed.resolveReportedPageUrl(" ", "https://site.example/current")
        )
        assertEquals(
            "https://site.example/current",
            SnifferFeed.resolveReportedPageUrl(null, "https://site.example/current")
        )
        assertNull(SnifferFeed.resolveReportedPageUrl(null, null))
        assertNull(SnifferFeed.resolveReportedPageUrl("  ", "  "))
        assertEquals(4096, SnifferFeed.resolveReportedPageUrl("x".repeat(5000), null)?.length)
        assertEquals(
            "y".repeat(4096),
            SnifferFeed.resolveReportedPageUrl("y".repeat(4097), "https://site.example/current")
        )
    }

    @Test fun onlyMissingHlsDurationNeedsThisProbe() {
        assertTrue(needsSnifferHlsProbe(MediaItem("https://cdn.example/a", MediaType.HLS)))
        assertTrue(needsSnifferHlsProbe(MediaItem("HTTPS://CDN.EXAMPLE/A.M3U8", MediaType.HLS, durationMs = 0L)))
        assertTrue(needsSnifferHlsProbe(MediaItem("http://cdn.example/a", MediaType.HLS, durationMs = -1L)))
        assertFalse(needsSnifferHlsProbe(MediaItem("https://cdn.example/a", MediaType.HLS, durationMs = 1000)))
        assertFalse(needsSnifferHlsProbe(MediaItem("https://cdn.example/a.mp4", MediaType.MP4)))
        assertFalse(needsSnifferHlsProbe(MediaItem("blob:https://cdn.example/a", MediaType.HLS)))
        assertFalse(needsSnifferHlsProbe(MediaItem("", MediaType.HLS)))
        assertFalse(needsSnifferHlsProbe(MediaItem("   ", MediaType.HLS)))
        assertFalse(needsSnifferHlsProbe(MediaItem("//cdn.example/a.m3u8", MediaType.HLS)))
        assertFalse(needsSnifferHlsProbe(MediaItem("ftp://cdn.example/a.m3u8", MediaType.HLS)))
    }

    @Test fun mediaProbeGateDeduplicatesInFlightAndCompletedResultsUntilTtl() {
        var now = 100L
        val gate = MediaProbeGate(ttlMs = 50L, now = { now })
        val claim = gate.start("https://cdn.example/a.m3u8")
        assertNotNull(claim)
        assertNull(gate.start("https://cdn.example/a.m3u8"))
        assertTrue(gate.finish(claim!!))
        assertNull(gate.start("https://cdn.example/a.m3u8"))
        now += 51L
        assertNotNull(gate.start("https://cdn.example/a.m3u8"))
    }

    @Test fun mediaProbeGateRejectsLateFinishAfterInvalidation() {
        val gate = MediaProbeGate(now = { 100L })
        val old = gate.start("old")!!
        gate.invalidate()
        assertFalse(gate.isCurrent(old))
        assertFalse(gate.isCurrentGeneration(old.generation))
        assertFalse(gate.finish(old))
        val fresh = gate.start("old")
        assertNotNull(fresh)
        gate.cancel(fresh!!)
        assertNotNull("取消未执行任务不写完成 TTL", gate.start("old"))
    }

    @Test fun pageSnifferReportKeepsResourceUnderTheDocumentThatDiscoveredIt() {
        val tab = 84L
        val oldPage = "https://site.example/old"
        val newPage = "https://site.example/new"
        val url = "https://cdn.example/live/master.m3u8"
        try {
            val resource = PageSnifferBridge.PageResource(
                url = url,
                kind = "video",
                mime = "application/vnd.apple.mpegurl",
                detectedBy = "dom",
                pageUrl = oldPage,
            )
            // 与 SnifferSink.report 相同的归属解析：上报页优先，缺失才回退当前标签地址。
            val reportedPage = SnifferFeed.resolveReportedPageUrl(resource.pageUrl, newPage)
            val item = PageSnifferBridge.toMediaItem(resource, reportedPage, "Old Page")!!
            SnifferFeed.add(tab, item, persist = false)

            assertTrue("迟到的旧页批次不得挂到新页下", SnifferFeed.forPage(tab, newPage).isEmpty())
            val onOldPage = SnifferFeed.forPage(tab, oldPage)
            assertEquals(1, onOldPage.size)
            assertEquals(url, onOldPage.single().url)
            assertEquals(oldPage, onOldPage.single().pageUrl)
        } finally {
            SnifferFeed.clearTab(tab)
        }
    }

    @Test fun pageSnifferReportWithoutPageFallsBackToCurrentTabPage() {
        val tab = 85L
        val currentPage = "https://site.example/current"
        val url = "https://cdn.example/live/master.m3u8"
        try {
            val resource = PageSnifferBridge.PageResource(url = url, detectedBy = "dom", pageUrl = " ")
            val reportedPage = SnifferFeed.resolveReportedPageUrl(resource.pageUrl, currentPage)
            val item = PageSnifferBridge.toMediaItem(resource, reportedPage, "Current")!!
            SnifferFeed.add(tab, item, persist = false)
            assertEquals(url, SnifferFeed.forPage(tab, currentPage).single().url)
        } finally {
            SnifferFeed.clearTab(tab)
        }
    }

    @Test fun blankMediaUrlOrPageUrlNeverEntersFeed() {
        val tab = 86L
        val page = "https://site.example/page"
        try {
            SnifferFeed.add(tab, MediaItem("   ", pageUrl = page), persist = false)
            SnifferFeed.add(tab, MediaItem("https://cdn.example/a.mp4", pageUrl = " "), persist = false)
            SnifferFeed.add(tab, MediaItem("https://cdn.example/a.mp4", pageUrl = null), persist = false)
            assertTrue("空 URL 不得入列表", SnifferFeed.forPage(tab, page).isEmpty())
            assertTrue("空 pageUrl 不得入列表", SnifferFeed.forPage(tab, " ").isEmpty())
            assertTrue(SnifferFeed.forPage(tab, "").isEmpty())
        } finally {
            SnifferFeed.clearTab(tab)
        }
    }

    @Test fun appliedProbeMetadataOnlyTouchesTheOwningPage() {
        val tab = 87L
        val url = "https://cdn.example/live/master.m3u8"
        val oldPage = "https://site.example/old"
        val newPage = "https://site.example/new"
        try {
            SnifferFeed.add(tab, MediaItem(url, MediaType.HLS, pageUrl = oldPage), persist = false)
            SnifferFeed.add(tab, MediaItem(url, MediaType.HLS, pageUrl = newPage), persist = false)
            SnifferFeed.applyMetadata(url, oldPage, durationMs = 123_000L, contentLength = null)
            assertEquals(123_000L, SnifferFeed.find(tab, oldPage, url)?.durationMs)
            assertNull("不能把旧页探到的时长写到新页", SnifferFeed.find(tab, newPage, url)?.durationMs)
            // 探测结果带 pageUrl；只有 pageUrl 为空时才按 URL 全量补齐。
            SnifferFeed.applyMetadata(url, null, durationMs = 456_000L, contentLength = null)
            assertEquals(456_000L, SnifferFeed.find(tab, newPage, url)?.durationMs)
        } finally {
            SnifferFeed.clearTab(tab)
        }
    }
}
