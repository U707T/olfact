package cn.olfact.app.ui.auditui

import cn.olfact.core.api.DownloadState
import cn.olfact.core.api.DownloadTask
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 下载进度口径（审计 2026-12-22）：字节优先、分段兜底，两者都没有才是 0。
 *
 * HLS 任务没有稳定总字节数，只靠 bytes 会让列表/详情永远 0%，而通知用的是分段百分比。
 */
class DownloadTaskProgressTest {

    private fun task(
        totalBytes: Long = 0L,
        doneBytes: Long = 0L,
        segmentsDone: Int = 0,
        segmentsTotal: Int = 0,
        state: DownloadState = DownloadState.RUNNING
    ) = DownloadTask(
        id = "t",
        name = "x.m3u8",
        url = "https://example.com/x.m3u8",
        state = state,
        totalBytes = totalBytes,
        doneBytes = doneBytes,
        segmentsDone = segmentsDone,
        segmentsTotal = segmentsTotal
    )

    @Test
    fun `bytes win when total is known`() {
        assertEquals(50, task(totalBytes = 10_000_000, doneBytes = 5_000_000).progress)
        assertEquals(100, task(totalBytes = 10, doneBytes = 99).progress)
    }

    @Test
    fun `segments are used when total bytes are unknown`() {
        assertEquals(42, task(segmentsDone = 12, segmentsTotal = 28).progress)
        assertEquals(100, task(segmentsDone = 28, segmentsTotal = 28).progress)
    }

    @Test
    fun `unknown size and segments stay at zero`() {
        assertEquals(0, task().progress)
        // 与既有契约一致：完成但大小未知、也没有分段信息时不显示假进度。
        assertEquals(0, task(state = DownloadState.DONE, doneBytes = 123).progress)
    }

    @Test
    fun `bytes take precedence over stale segment counters`() {
        assertEquals(80, task(totalBytes = 100, doneBytes = 80, segmentsDone = 0, segmentsTotal = 10).progress)
    }
}
