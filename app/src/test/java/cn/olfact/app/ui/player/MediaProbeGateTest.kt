package cn.olfact.app.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 嗅探 HLS 时长探测的并发门闩：
 * 同 URL 并发只放行一个、TTL 边界、取消不写完成标记、invalidate 清代次、完成缓存有界。
 */
class MediaProbeGateTest {

    @Test fun concurrentStartForSameUrlYieldsExactlyOneClaim() {
        val gate = MediaProbeGate(ttlMs = 60_000L, now = { 1_000L })
        val pool = Executors.newFixedThreadPool(8)
        try {
            val ready = CountDownLatch(8)
            val go = CountDownLatch(1)
            val done = CountDownLatch(8)
            val claims = ConcurrentLinkedQueue<MediaProbeGate.Claim>()
            repeat(8) {
                pool.execute {
                    ready.countDown()
                    go.await()
                    gate.start("https://cdn.example/live.m3u8")?.let { claims += it }
                    done.countDown()
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertEquals("同一 URL 只能有一个进行中的探测", 1, claims.size)
            assertNull("进行中的同 URL 不得再次入队", gate.start("https://cdn.example/live.m3u8"))
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun differentUrlsProceedConcurrently() {
        val gate = MediaProbeGate(now = { 1_000L })
        val first = gate.start("https://cdn.example/a.m3u8")
        val second = gate.start("https://cdn.example/b.m3u8")
        assertNotNull(first)
        assertNotNull(second)
        assertTrue(gate.finish(first!!))
        assertTrue("另一个 URL 的 claim 不应被误完成或清除", gate.isCurrent(second!!))
    }

    @Test fun completedProbeDeduplicatesUntilTtlAndRetriesExactlyAtTtl() {
        var now = 1_000L
        val gate = MediaProbeGate(ttlMs = 500L, now = { now })
        assertTrue(gate.finish(gate.start("k")!!))
        now = 1_499L
        assertNull("TTL 内（499ms）应去重", gate.start("k"))
        now = 1_500L
        val retried = gate.start("k")
        assertNotNull("恰好到 TTL（500ms）应允许重试", retried)
        assertEquals("重试应属于当前代次", 0L, retried!!.generation)
        // 探测失败（无时长）也会由 MediaInfoProbe 调 finish，同样受 TTL 去重。
        assertTrue(gate.finish(retried))
        assertNull(gate.start("k"))
    }

    @Test fun clockRollbackDoesNotPermanentlyBlockRetry() {
        var now = 1_000L
        val gate = MediaProbeGate(ttlMs = 500L, now = { now })
        assertTrue(gate.finish(gate.start("k")!!))
        now = 900L
        assertNotNull("时钟回拨导致的负 elapsed 不应把 URL 永久锁住", gate.start("k"))
    }

    @Test fun invalidateDropsRunningAndQueuedClaimsAndClearsCompletedTtl() {
        val gate = MediaProbeGate(ttlMs = 60_000L, now = { 100L })
        val running = gate.start("running")!!
        val queued = gate.start("queued")!!
        assertTrue(gate.finish(running))

        gate.invalidate()

        assertFalse(gate.isCurrent(running))
        assertFalse(gate.isCurrent(queued))
        assertFalse(gate.isCurrentGeneration(running.generation))
        assertFalse("旧代次任务不得再 finish", gate.finish(running))
        assertFalse("被丢弃的排队任务不得再 finish", gate.finish(queued))
        assertTrue(gate.isCurrentGeneration(running.generation + 1))

        val fresh = gate.start("running")
        assertNotNull("invalidate 同时清掉完成 TTL，可立即重新探测", fresh)
        assertEquals(running.generation + 1, fresh!!.generation)

        // 旧任务迟到的 cancel/finish 不能影响新代次的同 URL。
        gate.cancel(running)
        assertFalse(gate.finish(running))
        assertTrue(gate.isCurrent(fresh))
        assertTrue(gate.finish(fresh))
        assertFalse("重复 finish 不得再成功", gate.finish(fresh))
    }

    @Test fun cancelReleasesInFlightWithoutWritingCompletionTtl() {
        val gate = MediaProbeGate(ttlMs = 10_000L, now = { 100L })
        val first = gate.start("k")!!
        gate.cancel(first)
        assertFalse(gate.isCurrent(first))
        assertFalse(gate.finish(first))
        val second = gate.start("k")
        assertNotNull("提交被拒/被取消不算完成，应立即允许重试", second)
        assertTrue(gate.isCurrent(second!!))
    }

    @Test fun completedCacheIsBoundedAndEvictsLeastRecentlyUsed() {
        val gate = MediaProbeGate(ttlMs = 60_000L, capacity = 2, now = { 100L })
        assertTrue(gate.finish(gate.start("a")!!))
        assertTrue(gate.finish(gate.start("b")!!))
        // 命中 a 的完成记录会把它提升为最近使用，b 成为最旧。
        assertNull(gate.start("a"))
        assertTrue(gate.finish(gate.start("c")!!))
        assertNull("最近完成的 c 仍在 TTL 内", gate.start("c"))
        assertNull("刚访问过的 a 仍在缓存里", gate.start("a"))
        assertNotNull("最久未用的 b 被容量淘汰，可立即重试", gate.start("b"))
    }

    @Test fun blankKeysAndInvalidConfigurationAreRejected() {
        val gate = MediaProbeGate(now = { 0L })
        assertNull(gate.start(""))
        assertNull(gate.start("   "))
        assertNull(gate.start("\t\n"))
        assertThrows(IllegalArgumentException::class.java) { MediaProbeGate(ttlMs = 0L) }
        assertThrows(IllegalArgumentException::class.java) { MediaProbeGate(ttlMs = -1L) }
        assertThrows(IllegalArgumentException::class.java) { MediaProbeGate(capacity = 0) }
        assertThrows(IllegalArgumentException::class.java) { MediaProbeGate(capacity = -2) }
        assertNull("空白 key 不能污染进行中集合", gate.start("   "))
    }
}
