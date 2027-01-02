package cn.olfact.app.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SniffedDownloadSupportTest {
    @Test fun recentItemHeadersLayerOverLiveHeadersWithoutMutatingEither() {
        val live = linkedMapOf("Authorization" to "Bearer live", "User-Agent" to "live", "Cookie" to "sid=1")
        val recent = linkedMapOf("Authorization" to "Bearer item")
        val merged = mergeReplayHeaders(live, recent)
        assertEquals("Bearer item", merged["Authorization"])
        assertEquals("live", merged["User-Agent"])
        assertEquals("sid=1", merged["Cookie"])
        assertEquals("Bearer live", live["Authorization"])
    }

    @Test fun batchTallyCompletesOnlyAfterEveryActualResult() {
        val tally = SniffedDownloadTally(3)
        tally.finished(true)
        assertFalse(tally.isComplete())
        tally.rejected()
        assertFalse(tally.isComplete())
        tally.finished(false)
        assertTrue(tally.isComplete())
        assertEquals(1, tally.succeeded)
        assertEquals(2, tally.failed)
    }

    @Test fun headerMergeReplacesEarlierCaseVariantsSoLatestRefererAndUaWin() {
        val live = linkedMapOf(
            "Referer" to "https://old.example/watch",
            "User-Agent" to "old-ua",
            "Cookie" to "sid=1",
            "Authorization" to "Bearer live",
        )
        val recent = linkedMapOf(
            "referer" to "https://new.example/watch",
            "user-agent" to "new-ua",
            "authorization" to "Bearer item",
        )

        val merged = mergeReplayHeaders(live, recent)

        assertEquals("同一头名只应保留一条：$merged", 1, merged.keys.count { it.equals("Referer", true) })
        assertEquals("同一头名只应保留一条：$merged", 1, merged.keys.count { it.equals("User-Agent", true) })
        assertEquals("同一头名只应保留一条：$merged", 1, merged.keys.count { it.equals("Authorization", true) })
        assertEquals("https://new.example/watch", merged.entries.first { it.key.equals("Referer", true) }.value)
        assertEquals("new-ua", merged.entries.first { it.key.equals("User-Agent", true) }.value)
        assertEquals("Bearer item", merged.entries.first { it.key.equals("Authorization", true) }.value)
        assertEquals("sid=1", merged["Cookie"])
        // 输入 Map 不被修改。
        assertEquals("https://old.example/watch", live["Referer"])
        assertEquals("new-ua", recent["user-agent"])

        // 后层大小写不同也要真正覆盖，否则 mediaDownloadContext 会先命中旧 Referer/UA。
        val context = mediaDownloadContext("https://new.example/watch", "", merged, "application/vnd.apple.mpegurl")
        assertEquals("https://new.example/watch", context.referer)
        assertEquals("new-ua", context.userAgent)
        assertEquals("application/vnd.apple.mpegurl", context.mimeType)
    }

    @Test fun headerMergeDropsBlankNamesButKeepsLaterValuesOverEarlierOnes() {
        val merged = mergeReplayHeaders(
            mapOf(" " to "ignored", "X-Token" to "one", "Range" to "bytes=0-1"),
            mapOf("X-Token" to "two"),
        )
        assertFalse(merged.containsKey(" "))
        assertEquals("two", merged["X-Token"])
        assertEquals("bytes=0-1", merged["Range"])
        assertTrue(mergeReplayHeaders().isEmpty())
    }

    @Test fun failedSingleDownloadNeverUsesQueuedWording() {
        assertEquals("已加入下载队列", sniffedDownloadResultMessage(true, null))
        assertEquals("添加下载失败：HTTP 403", sniffedDownloadResultMessage(false, "HTTP 403"))
        assertEquals("添加下载失败：未知错误", sniffedDownloadResultMessage(false, null))
        assertEquals("添加下载失败：未知错误", sniffedDownloadResultMessage(false, "   "))
        assertFalse(sniffedDownloadResultMessage(false, "403").contains("已加入下载队列"))
    }

    @Test fun failedBatchReportsFailureCountWithoutClaimingQueued() {
        val allFailed = sniffedDownloadBatchMessage(successes = 0, failures = 2)
        assertEquals("2 个加入失败", allFailed)
        assertFalse(allFailed.contains("已加入下载队列"))

        val partial = sniffedDownloadBatchMessage(successes = 1, failures = 2, blobSkipped = 1)
        assertTrue(partial.contains("已加入下载队列 1 个"))
        assertTrue(partial.contains("跳过 blob 流 1 个"))
        assertTrue(partial.contains("2 个加入失败"))
        assertEquals("没有可下载的资源", sniffedDownloadBatchMessage(0, 0))
    }

    @Test fun batchCoordinatorWaitsForRealCallbacksAndReportsExactlyOnce() {
        val batch = SniffedDownloadBatch(expected = 3, blobSkipped = 1, actual = true)
        assertNull("只提交了 1/3，不得提前提示", batch.onResult(true))
        assertNull("被拒 1 个仍是 2/3，不得提前提示", batch.onRejected())
        val message = batch.onResult(false)
        assertEquals(
            "已加入下载队列 1 个；跳过 blob 流 1 个（无法直接下载，请使用播放器/录屏）；2 个加入失败",
            message,
        )
        // 重复/迟到回调不再产出提示，也不改写已结算的计数。
        assertNull(batch.onResult(true))
        assertNull(batch.onRejected())
        assertNull(batch.summaryIfComplete())
    }

    @Test fun batchWithoutRealCallbacksOnlyClaimsSubmission() {
        val batch = SniffedDownloadBatch(expected = 2, actual = false)
        assertNull(batch.onResult(true))
        assertEquals("已提交下载请求 2 个", batch.onResult(true))
        val skippedOnly = SniffedDownloadBatch(expected = 0, blobSkipped = 2, actual = true)
        assertEquals("跳过 blob 流 2 个（无法直接下载，请使用播放器/录屏）", skippedOnly.summaryIfComplete())
        val nothing = SniffedDownloadBatch(expected = 0, actual = true)
        assertEquals("没有可下载的资源", nothing.summaryIfComplete())
    }

    @Test fun tallyIgnoresLateExtraResultsAndRejectsNegativeExpectation() {
        val zero = SniffedDownloadTally(0)
        assertTrue(zero.isComplete())
        zero.finished(true)
        zero.rejected()
        assertEquals(0, zero.succeeded)
        assertEquals(0, zero.failed)

        val tally = SniffedDownloadTally(2)
        tally.finished(true)
        assertFalse(tally.isComplete())
        tally.finished(true)
        assertTrue(tally.isComplete())
        tally.finished(false)
        tally.rejected()
        assertEquals("结算后的重复回调不得改写结果", 2, tally.succeeded)
        assertEquals(0, tally.failed)
        assertTrue(tally.isComplete())

        assertThrows(IllegalArgumentException::class.java) { SniffedDownloadTally(-1) }
    }
}
