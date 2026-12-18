package cn.olfact.app.ui.browser

import cn.olfact.app.data.Tab
import cn.olfact.app.data.tabSnapshotForSave
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 主框架实际 URL 到标签/地址条/会话/缓存复用决策的纯逻辑回归。 */
class BrowserUrlSyncTest {

    @Test
    fun `redirect and pushState final url replace the stale address and saved session`() {
        var tabUrl = "https://site.example/start"
        var addressText = tabUrl
        var addressVisible = false

        // 模拟 onPageStarted -> 重定向落定(onUrl/onPageFinished) -> SPA pushState(onUrl) 的地址通知。
        listOf(
            "https://site.example/redirected",
            "https://site.example/app/page",
            "https://site.example/app/details"
        ).forEach { reported ->
            tabUrl = applyVisitedUrl(tabUrl, reported)
            addressTextAfterUrlEvent(addressText, addressVisible, reported)?.let { addressText = it }
        }

        val finalUrl = "https://site.example/app/details"
        assertEquals(finalUrl, tabUrl)
        assertEquals(finalUrl, addressText)
        val saved = tabSnapshotForSave("manual", listOf(Tab(7, tabUrl, "Details")), closedSinceLaunch = false)
        assertEquals(finalUrl, saved?.single()?.url)
    }

    @Test
    fun `same document history update reaches the tab but not the text being edited`() {
        var tabUrl = "https://site.example/page"
        var addressText = "https://site.example/page#old"
        val addressVisible = true

        val finalUrl = "https://site.example/page#new"
        tabUrl = applyVisitedUrl(tabUrl, finalUrl)
        assertNull(addressTextAfterUrlEvent(addressText, addressVisible, finalUrl))
        assertEquals(finalUrl, tabUrl)
        assertEquals("https://site.example/page#old", addressText)
    }

    @Test
    fun `blank url notification cannot erase the last valid tab address`() {
        val previous = "https://site.example/keep"
        assertEquals(previous, applyVisitedUrl(previous, " "))
        assertEquals(previous, applyVisitedUrl(previous, null))
        assertNull(addressTextAfterUrlEvent("typing", false, " "))
    }

    @Test
    fun `background pushState advances the cached tab address`() {
        val old = "https://site.example/app/one"
        val next = "https://site.example/app/two"
        assertEquals(next, backgroundTabUrlAfterVisit(tabUrl = old, previousReportedUrl = old, reportedUrl = next))
        // 下一次后台重定向用刚同步的地址继续推进。
        val final = "https://site.example/app/three"
        assertEquals(final, backgroundTabUrlAfterVisit(tabUrl = next, previousReportedUrl = next, reportedUrl = final))
        // 回到该标签时 tab 与 Surface 已是同一最终地址，复用缓存而不是重载旧页。
        assertEquals(SurfaceBindDecision(final, false), decideSurfaceBind(final, final, true))
    }

    @Test
    fun `late event from an old cached surface cannot overwrite an explicit new target`() {
        val explicitTarget = "https://search.example/?q=home"
        val oldReported = "https://old.example/"
        assertEquals(
            explicitTarget,
            backgroundTabUrlAfterVisit(
                tabUrl = explicitTarget,
                previousReportedUrl = oldReported,
                reportedUrl = "https://old.example/late"
            )
        )
        assertEquals(explicitTarget, backgroundTabUrlAfterVisit(explicitTarget, oldReported, " "))
    }

    @Test
    fun `reused surface already at the final url is not reloaded`() {
        val finalUrl = "https://site.example/app/details"
        assertEquals(SurfaceBindDecision(finalUrl, false), decideSurfaceBind(finalUrl, finalUrl, true))
    }

    @Test
    fun `reused surface actual url wins when there is no new navigation target`() {
        val finalUrl = "https://site.example/app/details"
        assertEquals(SurfaceBindDecision(finalUrl, false), decideSurfaceBind("", finalUrl, true))
        assertEquals(SurfaceBindDecision("", false), decideSurfaceBind("", "", true))
    }

    @Test
    fun `first bind of a new tab loads the requested url`() {
        val finalUrl = "https://site.example/app/details"
        val decision = decideSurfaceBind(finalUrl, null, false)
        assertEquals(SurfaceBindDecision(finalUrl, true), decision)
        assertTrue(decision.load)
        assertFalse(decideSurfaceBind("", null, false).load)
    }

    @Test
    fun `a different nonblank tab url is a new navigation target even with a cached surface`() {
        val decision = decideSurfaceBind(
            requestedUrl = "https://search.example/?q=next",
            actualSurfaceUrl = "https://old.example/",
            surfaceReused = true
        )
        // 首页搜索通过 openInCurrent 修改了当前 tab.url 后重新进入浏览器，不能展示旧缓存页。
        assertEquals(SurfaceBindDecision("https://search.example/?q=next", true), decision)
        assertTrue(decision.load)
    }
}
