package cn.olfact.web.doh

import android.content.Context
import androidx.webkit.ProxyController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * DohManagerImpl 的 L2 挂载恢复回归。
 *
 * WebView 的 `ProxyController.setProxyOverride` 是异步回调：调用返回 true 只代表命令已发出，
 * 必须等回调真正执行后 `ProxyBridge.isAttached()` 才为 true。若首次回调一直挂起，隧道监听
 * 虽然活着但代理没有挂载；watchdog 到点后必须重新自检、重新 `attach`，而不能因为
 * “隧道还在跑”就早退。这里用真实 [DohManagerImpl] + 测试替身 `ProxyController`（收集回调，
 * 由测试决定何时完成）和虚拟时间/假 `nanoTime` 验证这一点，不需要真实网络与原生库。
 *
 * 需要 `android.content.Context` / `androidx.webkit.ProxyController` 替身与 coroutines-test，
 * 因此放在 `web/tools/tests/`，由 test-web.ps1 的轻量回归运行，不进 Android Gradle 源码集。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DohManagerImplAttachRecoveryTest {

    private val scheduler = TestCoroutineScheduler()
    private val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
    private val controller get() = ProxyController.getInstance()
    private val clock = AtomicLong(0L)
    private var manager: DohManagerImpl? = null

    @Before
    fun resetProxyController() = controller.reset()

    @After
    fun tearDown() {
        manager?.stop()
        manager = null
        scope.cancel()
        controller.reset()
    }

    /**
     * 启动一个真正监听本地隧道的 manager：上游竞速空操作、自检由 [selfCheck] 控制
     * （`attempt` 从 1 开始）、`nanoTime` 走假时钟。`ProxyController` 替身只记录回调，
     * 不自动执行，正好模拟“回调挂起/迟到”。
     */
    private fun startManager(selfCheck: (Int) -> Boolean): AtomicInteger {
        val checks = AtomicInteger()
        val created = DohManagerImpl(
            Context(),
            scope = scope,
            upstreamRaceStarter = {},
            tunnelSelfCheck = { _, _ ->
                checks.incrementAndGet()
                selfCheck(checks.get())
            },
            nanoTime = { clock.get() }
        )
        manager = created
        created.start(DohConfig(useProxy = true, linuxAcceleration = false))
        // rebuildTunnel + watchdog 都是 scope.launch；两次 runCurrent 确保启动任务先于
        // watchdog 的第一次 delay 完成（虚拟时间不动）。
        scheduler.runCurrent()
        scheduler.runCurrent()
        return checks
    }

    /** 走满一个 watchdog 周期（虚拟时间 +1s），并运行该时刻排队的重建任务。 */
    private fun watchdogTick() {
        scheduler.advanceTimeBy(WATCHDOG_INTERVAL_MS)
        scheduler.runCurrent()
        scheduler.runCurrent()
    }

    @Test(timeout = 15_000)
    fun `hung first attach callback is retried by watchdog and the proxy becomes active`() {
        val checks = startManager { true }
        assertEquals("首次挂载只做一次自检", 1, checks.get())
        assertEquals("首次挂载只应发出一次 setProxyOverride", 1, controller.setCalls)
        assertFalse("回调未完成前不能算已挂载", manager!!.isProxying())
        assertFalse(manager!!.status().proxying)

        val firstAttachCallback = controller.callbacks.last()
        // 回调一直没来；等满 ATTACH_RETRY_MS 后 watchdog 必须重建并再次 attach。
        clock.set(ATTACH_RETRY_NANOS)
        watchdogTick()

        assertEquals("watchdog 必须重新自检，不能因隧道在跑就早退", 2, checks.get())
        assertEquals("watchdog 必须真正再次调用 setProxyOverride", 2, controller.setCalls)
        assertFalse("第二次回调仍挂起时不能假装已挂载", manager!!.isProxying())
        assertNotNull("隧道监听应仍存活，等待第二次挂载", manager!!.tunnelStats())

        val secondAttachCallback = controller.callbacks.last()
        assertNotSame("第二次 attach 必须登记新的回调", firstAttachCallback, secondAttachCallback)
        secondAttachCallback.run()

        assertTrue("第二次回调完成后代理才算真正挂载", manager!!.isProxying())
        assertTrue(manager!!.status().proxying)

        // 旧回调迟到不能改变后来一次挂载。
        firstAttachCallback.run()
        assertTrue(manager!!.isProxying())
    }

    @Test(timeout = 15_000)
    fun `failed watchdog re-attach drops the tunnel and a later retry recovers from scratch`() {
        // 第 2 次自检故意失败：attach 返回 false，旧监听必须停掉，不能留下“健康隧道”假象。
        val checks = startManager { attempt -> attempt != 2 }
        assertEquals(1, checks.get())
        assertEquals(1, controller.setCalls)
        val firstAttachCallback = controller.callbacks.last()

        clock.set(ATTACH_RETRY_NANOS)
        watchdogTick()

        assertEquals(2, checks.get())
        // 自检在 setProxyOverride 之前执行：自检失败时不应发出新的代理挂载命令。
        assertEquals("自检失败不得再次调用 setProxyOverride", 1, controller.setCalls)
        assertFalse(manager!!.isProxying())
        assertNull("attach 失败后必须清掉已停止的隧道", manager!!.tunnelStats())
        assertTrue(
            "应保留自检失败原因，实际：${manager!!.status().lastError}",
            manager!!.status().lastError.orEmpty().contains("代理自检失败")
        )

        // 旧回调此时到达也不能把失败后的桥接状态翻成已挂载。
        firstAttachCallback.run()
        assertFalse(manager!!.isProxying())

        // 下一个重试间隔：watchdog 从“没有隧道”重新建隧道、自检并 attach。
        clock.set(ATTACH_RETRY_NANOS * 2)
        watchdogTick()

        assertEquals(3, checks.get())
        assertEquals("恢复的一轮自检通过后才重新挂载", 2, controller.setCalls)
        assertFalse(manager!!.isProxying())
        controller.callbacks.last().run()
        assertTrue(manager!!.isProxying())
        assertTrue(manager!!.status().proxying)
    }

    @Test(timeout = 15_000)
    fun `watchdog waits the full retry interval before re-attaching a hung callback`() {
        val checks = startManager { true }
        assertEquals(1, controller.setCalls)
        val firstAttachCallback = controller.callbacks.last()

        // 距上次尝试只过了 9s：watchdog 每秒都会醒，但不能每秒都重建。
        clock.set(ATTACH_RETRY_NANOS - 1_000_000_000L)
        watchdogTick()
        assertEquals("未到重试间隔不应再次 attach", 1, controller.setCalls)
        assertEquals(1, checks.get())
        assertFalse(manager!!.isProxying())

        // 到点后才允许重建；完成后旧回调迟到仍不影响结果。
        clock.set(ATTACH_RETRY_NANOS)
        watchdogTick()
        assertEquals(2, controller.setCalls)
        controller.callbacks.last().run()
        assertTrue(manager!!.isProxying())
        firstAttachCallback.run()
        assertTrue(manager!!.isProxying())
    }

    @Test(timeout = 15_000)
    fun `completed attach callback keeps the healthy watchdog from rebuilding`() {
        val checks = startManager { true }
        assertEquals(1, controller.setCalls)
        controller.callbacks.last().run()
        assertTrue(manager!!.isProxying())

        // 即使远超重试间隔，只要隧道在跑且代理已挂载，watchdog 只标记健康、不重建。
        clock.set(60_000_000_000L)
        repeat(3) { watchdogTick() }
        assertEquals("健康隧道不应被重建", 1, checks.get())
        assertEquals(1, controller.setCalls)
        assertTrue(manager!!.isProxying())
    }

    private companion object {
        const val WATCHDOG_INTERVAL_MS = 1_000L
        const val ATTACH_RETRY_NANOS = 10_000_000_000L
    }
}
