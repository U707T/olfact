package cn.olfact.app.ui.ai

import cn.olfact.ai.AiProvider
import cn.olfact.ai.summarize.Article
import cn.olfact.ai.summarize.SummarizeParams
import cn.olfact.ai.summarize.SummaryEvent
import cn.olfact.ai.summarize.SummaryResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 审计 M-A3：`WebSummarizer` 此前全仓零调用，「AI 总结本页」长文只取前 6000 字。
 *
 * 这里用 fake `Flow` 覆盖接入层的纯逻辑，不联网、不依赖 Android/WebView：
 * 长/短阈值判定、Progress 文案、Delta 流式拼接、Done/truncated 处理、
 * Failed 可重试状态、缺 Done/空成稿、取消传播。
 */
class LongSummaryControllerTest {

    private val provider = AiProvider("test", "Test", "http://127.0.0.1/v1", "model")
    private val article = Article("长文标题", "正文".repeat(4000))

    private class RecordingHost : LongSummaryHost {
        val statuses = mutableListOf<String>()
        val deltas = mutableListOf<String>()

        override fun onProgress(status: String) {
            statuses += status
        }

        override fun onDelta(delta: String) {
            deltas += delta
        }

        /** 卡片正文最终拼出来的文字（真实 UI 里就是 TextView 的内容）。 */
        val streamed: String get() = deltas.joinToString("")
    }

    private fun result(
        markdown: String,
        truncated: Boolean = false,
        chunkCount: Int = 2,
        inputTruncated: Boolean = false
    ) =
        SummaryResult(
            title = article.title,
            markdown = markdown,
            chunkCount = chunkCount,
            inputTruncated = inputTruncated,
            truncated = truncated,
        )

    private fun controllerOf(
        events: List<SummaryEvent>,
        onParams: (SummarizeParams) -> Unit = {},
    ): LongSummaryController = LongSummaryController(
        summarize = { _, _, _, params ->
            onParams(params)
            events.asFlow()
        },
    )

    // ------------------------------------------------------------------ 阈值

    @Test
    fun `只有 AI 总结本页且正文超过 6000 字才走分块路径`() {
        val controller = LongSummaryController()
        val long = "字".repeat(6001)
        val exact = "字".repeat(6000)

        assertTrue(controller.needsChunkedSummary(AiMode.SUMMARY, long))
        assertFalse("正好 6000 字仍走原来的单轮会话", controller.needsChunkedSummary(AiMode.SUMMARY, exact))
        assertFalse(controller.needsChunkedSummary(AiMode.SUMMARY, "短正文"))
        assertFalse(controller.needsChunkedSummary(AiMode.SUMMARY, null))
        assertFalse(controller.needsChunkedSummary(AiMode.SUMMARY, "   "))
        // 首尾空白不算正文长度：补空白不会把 6000 字挤进分块路径。
        assertFalse(controller.needsChunkedSummary(AiMode.SUMMARY, "  " + exact + " \n"))
        assertTrue(controller.needsChunkedSummary(AiMode.SUMMARY, " " + long + " "))
        // 翻译/追问不受影响，长正文也仍是原来的单轮流式请求。
        assertFalse(controller.needsChunkedSummary(AiMode.CHAT, long))
        assertFalse(controller.needsChunkedSummary(AiMode.TRANSLATE_PAGE, long))
        assertFalse(controller.needsChunkedSummary(AiMode.TRANSLATE_SELECTION, long))
    }

    @Test
    fun `分块大小默认与 6000 字上下文上限一致`() = runBlocking {
        var seen: SummarizeParams? = null
        val outcome = controllerOf(emptyList()) { seen = it }
            .run(provider, null, article, RecordingHost())
        assertEquals(6000, seen?.chunkChars)
        // 与短文本路径「总结本页」的输出格式对齐：中文、最多 8 条要点。
        assertEquals("中文", seen?.language)
        assertEquals(8, seen?.maxBullets)
        assertTrue("空流没有 Done → 失败态", outcome is LongSummaryOutcome.Failed)
    }

    @Test
    fun `自定义分块大小会透传给 WebSummarizer`() = runBlocking {
        var seen: SummarizeParams? = null
        LongSummaryController(chunkChars = 1234, summarize = { _, _, _, params ->
            seen = params
            emptyFlow()
        }).run(provider, null, article, RecordingHost())
        assertEquals(1234, seen?.chunkChars)
    }

    // ------------------------------------------------------------------ Progress

    @Test
    fun `分段进度显示为「分段摘要 2-5」`() {
        assertEquals(
            "分段摘要 2/5",
            LongSummaryController.progressText(SummaryEvent.Progress("分段摘要", 2, 5)),
        )
        assertEquals(
            "分段摘要 1/5",
            LongSummaryController.progressText(SummaryEvent.Progress("分段摘要", 1, 5)),
        )
        // 合并阶段/单块阶段的 index/total 是块数，显示成 5/5 会被误读，只给阶段名。
        assertEquals(
            "合并成稿…",
            LongSummaryController.progressText(SummaryEvent.Progress("合并成稿", 5, 5)),
        )
        assertEquals(
            "总结中…",
            LongSummaryController.progressText(SummaryEvent.Progress("总结中", 1, 1)),
        )
    }

    @Test
    fun `Progress 事件按顺序写到状态行`() = runBlocking {
        val host = RecordingHost()
        controllerOf(
            listOf(
                SummaryEvent.Progress("分段摘要", 1, 2),
                SummaryEvent.Progress("分段摘要", 2, 2),
                SummaryEvent.Progress("合并成稿", 2, 2),
                SummaryEvent.Done(result("- 要点")),
            ),
        ).run(provider, null, article, host)

        assertEquals(
            listOf("分段摘要 1/2", "分段摘要 2/2", "合并成稿…"),
            host.statuses,
        )
    }

    // ------------------------------------------------------------------ Delta / Done

    @Test
    fun `Delta 直接拼接进正文且 Done markdown 就是首轮答案`() = runBlocking {
        val host = RecordingHost()
        val markdown = "- 要点一\n- 要点二"
        val outcome = controllerOf(
            listOf(
                SummaryEvent.Progress("分段摘要", 1, 2),
                SummaryEvent.Delta("- 要点一\n"),
                // 空增量不应产出空事件，也不影响拼接。
                SummaryEvent.Delta(""),
                SummaryEvent.Delta("- 要点二"),
                SummaryEvent.Progress("合并成稿", 2, 2),
                SummaryEvent.Done(result(markdown)),
            ),
        ).run(provider, null, article, host)

        assertEquals(markdown, host.streamed)
        assertEquals(listOf("- 要点一\n", "- 要点二"), host.deltas)
        val completed = outcome as LongSummaryOutcome.Completed
        assertEquals(markdown, completed.answer)
        assertFalse(completed.truncated)
        assertFalse("成功路径不给重试", LongSummaryController.retryable(outcome))
    }

    @Test
    fun `Done 被输出上限截断时末尾追加提示`() = runBlocking {
        val host = RecordingHost()
        val outcome = controllerOf(
            listOf(SummaryEvent.Done(result("- 要点A\n- 要点B", truncated = true))),
        ).run(provider, null, article, host)

        val completed = outcome as LongSummaryOutcome.Completed
        assertTrue(completed.truncated)
        assertEquals("- 要点A\n- 要点B\n\n（输出被模型上限截断）", completed.answer)
        assertEquals("", host.streamed)
        // 纯函数边界：空成稿 + 截断也要留下可读提示。
        assertEquals("（输出被模型上限截断）", LongSummaryController.composeAnswer("  ", truncated = true))
        assertEquals("正文", LongSummaryController.composeAnswer(" 正文 ", truncated = false))
    }

    @Test
    fun `输入分块超上限时答案追加截断提示`() = runBlocking {
        val host = RecordingHost()
        val outcome = controllerOf(
            listOf(SummaryEvent.Done(result("- 要点", chunkCount = 12, inputTruncated = true))),
        ).run(provider, null, article, host)

        val completed = outcome as LongSummaryOutcome.Completed
        assertEquals("- 要点\n\n（原文过长，仅总结前 12 个分块）", completed.answer)
        assertFalse(completed.truncated)
        assertEquals(
            "- 要点\n\n（原文过长，仅总结前 3 个分块）\n\n（输出被模型上限截断）",
            LongSummaryController.composeAnswer("- 要点", truncated = true, inputTruncated = true, chunkCount = 3)
        )
    }

    // ------------------------------------------------------------------ Failed / 重试

    @Test
    fun `Failed 显示原因并给出可重试状态`() = runBlocking {
        val host = RecordingHost()
        val outcome = controllerOf(
            listOf(
                SummaryEvent.Delta("- 半截要点"),
                SummaryEvent.Failed(IllegalStateException("连接超时")),
            ),
        ).run(provider, null, article, host)

        assertTrue(outcome is LongSummaryOutcome.Failed)
        assertEquals("失败：连接超时", (outcome as LongSummaryOutcome.Failed).status)
        assertTrue("失败态才给「重试」", LongSummaryController.retryable(outcome))
        assertEquals("已流出的部分正文保留，可复制", "- 半截要点", host.streamed)
        assertEquals("失败：网络错误", LongSummaryController.failureStatus(null))
        assertEquals("失败：网络错误", LongSummaryController.failureStatus(IllegalStateException("  ")))
    }

    @Test
    fun `流抛错时收敛为失败态而不是崩溃`() = runBlocking {
        val outcome = LongSummaryController(summarize = { _, _, _, _ ->
            flow { throw IllegalStateException("上游断开") }
        }).run(provider, null, article, RecordingHost())

        assertEquals("失败：上游断开", (outcome as LongSummaryOutcome.Failed).status)
        assertTrue(LongSummaryController.retryable(outcome))
    }

    @Test
    fun `没有 Done 或成稿为空按失败处理`() = runBlocking {
        val noDone = controllerOf(listOf(SummaryEvent.Progress("分段摘要", 1, 2)))
            .run(provider, null, article, RecordingHost())
        assertEquals(LongSummaryController.MISSING_RESULT_STATUS, (noDone as LongSummaryOutcome.Failed).status)
        assertTrue(LongSummaryController.retryable(noDone))

        val blank = controllerOf(listOf(SummaryEvent.Done(result("   "))))
            .run(provider, null, article, RecordingHost())
        assertEquals(LongSummaryController.MISSING_RESULT_STATUS, (blank as LongSummaryOutcome.Failed).status)
        assertTrue(LongSummaryController.retryable(blank))
    }

    // ------------------------------------------------------------------ 取消

    @Test
    fun `取消原样传播且不产生失败态`() = runBlocking {
        val host = RecordingHost()
        val streaming = CompletableDeferred<Unit>()
        val controller = LongSummaryController(summarize = { _, _, _, _ ->
            flow {
                emit(SummaryEvent.Progress("分段摘要", 1, 3))
                streaming.complete(Unit)
                awaitCancellation()
            }
        })
        val job = async { controller.run(provider, null, article, host) }
        withTimeout(5_000) { streaming.await() }
        job.cancelAndJoin()

        assertTrue("用户返回/切页必须能停掉收集", job.isCancelled)
        assertEquals(listOf("分段摘要 1/3"), host.statuses)
        assertTrue("取消不是失败，不弹重试", host.deltas.isEmpty())
    }
}
