package cn.olfact.core.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class BackupPipelineSlotTest {

    @Test
    fun `只在原先缺失的依赖恢复时重建`() {
        val slot = BackupPipelineSlot<String>()
        val builds = AtomicInteger()

        val first = slot.getOrBuild(setOf("脚本", "拦截")) {
            builds.incrementAndGet()
            "degraded-both"
        }
        assertTrue(first.rebuilt)
        assertFalse(slot.getOrBuild(setOf("脚本", "拦截")) { error("相同缺失集不应重建") }.rebuilt)

        val scriptsOnly = slot.getOrBuild(setOf("脚本")) {
            builds.incrementAndGet()
            "scripts-missing"
        }
        assertTrue("拦截就绪后应重建", scriptsOnly.rebuilt)
        assertEquals("scripts-missing", scriptsOnly.value)
        assertFalse(slot.getOrBuild(setOf("脚本")) { error("没有新依赖不应重建") }.rebuilt)

        val complete = slot.getOrBuild(emptySet()) {
            builds.incrementAndGet()
            "complete"
        }
        assertTrue("最后缺失的脚本就绪后应重建为完整流水线", complete.rebuilt)
        assertEquals("complete", slot.current())
        assertFalse(slot.getOrBuild(emptySet()) { error("完整流水线不应反复重建") }.rebuilt)
        assertEquals(3, builds.get())
    }

    @Test
    fun `并发首次安装和重复调用只构建一次`() {
        val slot = BackupPipelineSlot<Int>()
        val builds = AtomicInteger()
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(8)
        try {
            val futures = (1..24).map {
                pool.submit<BackupPipelineSlot.Installed<Int>> {
                    start.await()
                    slot.getOrBuild(setOf("脚本")) {
                        builds.incrementAndGet()
                        Thread.sleep(25)
                        42
                    }
                }
            }
            start.countDown()
            val results = futures.map { it.get(3, TimeUnit.SECONDS) }
            assertEquals(1, builds.get())
            assertEquals(1, results.count { it.rebuilt })
            assertTrue(results.all { it.value == 42 })
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `构建抛错不留下坏实例下一次可重试`() {
        val slot = BackupPipelineSlot<String>()
        val failure = runCatching {
            slot.getOrBuild(setOf("脚本")) { throw IllegalStateException("首次装配失败") }
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(null, slot.current())

        val retry = slot.getOrBuild(setOf("脚本")) { "recovered" }
        assertTrue(retry.rebuilt)
        assertEquals("recovered", retry.value)
        assertEquals("recovered", slot.current())
    }
}
