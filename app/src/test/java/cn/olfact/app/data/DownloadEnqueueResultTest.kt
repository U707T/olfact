package cn.olfact.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DownloadAdapter 的真实入队回调契约：只有 enqueue 本身失败才算失败；
 * 回调/提示自身抛错不能被外层 catch 成入队失败再回调一次。
 */
class DownloadEnqueueResultTest {

    @Test fun reportsSuccessOnlyAfterEnqueueReturns() = runBlocking {
        val events = ArrayList<String>()
        var reported: Result<String>? = null
        enqueueWithResult(
            enqueue = {
                events += "enqueue"
                "queued"
            },
            report = { result ->
                events += "report"
                reported = result
            },
        )
        assertEquals(listOf("enqueue", "report"), events)
        val actual = requireNotNull(reported)
        assertTrue(actual.isSuccess)
        assertEquals("queued", actual.getOrThrow())
    }

    @Test fun enqueueFailureBecomesFailureResultInsteadOfThrowing() = runBlocking {
        var reported: Result<Unit>? = null
        enqueueWithResult(
            enqueue = { throw IllegalStateException("磁盘已满") },
            report = { result -> reported = result },
        )
        val actual = requireNotNull(reported)
        assertTrue(actual.isFailure)
        assertEquals("磁盘已满", actual.exceptionOrNull()?.message)
    }

    @Test fun cancellationIsNotTurnedIntoFailureCallback() {
        var reported = false
        assertThrows(CancellationException::class.java) {
            runBlocking {
                enqueueWithResult(
                    enqueue = { throw CancellationException("cancelled") },
                    report = { reported = true },
                )
            }
        }
        assertFalse("取消不得回调成入队失败", reported)
    }

    @Test fun throwingReportIsNotConvertedIntoSecondFailureCallback() {
        val reported = ArrayList<Boolean>()
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                enqueueWithResult(
                    enqueue = { "queued" },
                    report = { result ->
                        reported += result.isSuccess
                        throw IllegalStateException("toast 失败")
                    },
                )
            }
        }
        assertEquals("一次入队只应回调一次；回调抛错不得再回调失败", listOf(true), reported)
    }
}
