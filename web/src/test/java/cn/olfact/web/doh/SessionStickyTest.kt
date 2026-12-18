package cn.olfact.web.doh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class SessionStickyTest {

    @Test
    fun `主域命中后子域与第三方资源都走 DoH`() {
        val sticky = SessionSticky()
        sticky.onMainFrame("tab1", "https://example.com/a", useDoh = true)

        assertTrue(sticky.isStickyHost("example.com"))
        assertTrue(sticky.isStickyHost("www.example.com"))
        assertTrue(sticky.isStickyHost("cdn.example.com"))

        sticky.touch("tab1", "third-party.cn")
        assertTrue(sticky.isStickyHost("third-party.cn"))
    }

    @Test
    fun `未命中的标签页不会污染粘性表`() {
        val sticky = SessionSticky()
        sticky.onMainFrame("tab1", "www.example.com", useDoh = true)
        sticky.onMainFrame("tab2", "www.baidu.com", useDoh = false)
        sticky.touch("tab2", "cdn.baidu.com")

        assertFalse(sticky.isStickyHost("www.baidu.com"))
        assertFalse(sticky.isStickyHost("cdn.baidu.com"))
    }

    @Test
    fun `条目按 TTL 过期`() {
        var now = 0L
        val sticky = SessionSticky(ttlMs = 1_000, clock = { now })
        sticky.onMainFrame("tab1", "example.com", useDoh = true)
        assertTrue(sticky.isStickyHost("example.com"))

        now = 1_500
        assertFalse(sticky.isStickyHost("example.com"))
    }

    @Test
    fun `关闭标签后不再记录新 host`() {
        val sticky = SessionSticky()
        sticky.onMainFrame("tab1", "example.com", useDoh = true)
        sticky.closeTab("tab1")
        sticky.touch("tab1", "late.com")
        assertFalse(sticky.isStickyHost("late.com"))
    }

    @Test
    fun `导航到非 DoH 页面后停止登记第三方主机`() {
        val sticky = SessionSticky()
        sticky.onMainFrame("tab1", "example.com", true)
        sticky.onMainFrame("tab1", "baidu.com", false)
        sticky.touch("tab1", "cdn.baidu.com")
        assertFalse(sticky.isStickyHost("cdn.baidu.com"))
    }

    @Test
    fun `主域与子域互相不误判`() {
        val sticky = SessionSticky()
        sticky.onMainFrame("tab1", "example.com", useDoh = true)
        assertFalse(sticky.isStickyHost("notexample.com"))
        assertTrue(sticky.isStickyHost("a.example.com"))
        assertEquals(1, sticky.hostCount())
    }

    @Test
    fun `关闭标签会移除主域和它登记过的第三方主机`() {
        val sticky = SessionSticky()
        sticky.onMainFrame("tab1", "example.com", useDoh = true)
        sticky.touch("tab1", "cdn.thirdparty.test")
        assertTrue(sticky.isStickyHost("example.com"))
        assertTrue(sticky.isStickyHost("cdn.thirdparty.test"))

        sticky.closeTab("tab1")

        assertFalse(sticky.isStickyHost("example.com"))
        assertFalse(sticky.isStickyHost("www.example.com"))
        assertFalse(sticky.isStickyHost("cdn.thirdparty.test"))
        assertEquals(0, sticky.hostCount())
    }

    @Test
    fun `tab2 不受已关闭 tab1 的历史粘连影响`() {
        val sticky = SessionSticky()
        sticky.onMainFrame("tab1", "history.example", useDoh = true)
        sticky.touch("tab1", "old-cdn.example")
        sticky.closeTab("tab1")

        sticky.onMainFrame("tab2", "fresh.example", useDoh = true)

        assertTrue(sticky.isStickyHost("fresh.example"))
        assertFalse(sticky.isStickyHost("history.example"))
        assertFalse(sticky.isStickyHost("old-cdn.example"))
        sticky.touch("tab2", "fresh-cdn.example")
        assertTrue(sticky.isStickyHost("fresh-cdn.example"))
        assertFalse(sticky.isStickyHost("old-cdn.example"))
        assertEquals(2, sticky.hostCount())
    }

    @Test
    fun `主框架导航会清掉旧文档的主域与第三方登记保留新文档粘性`() {
        val sticky = SessionSticky()
        sticky.onMainFrame("tab1", "old.example", useDoh = true)
        sticky.touch("tab1", "old-cdn.example")

        sticky.onMainFrame("tab1", "new.example", useDoh = true)

        assertFalse(sticky.isStickyHost("old.example"))
        assertFalse(sticky.isStickyHost("old-cdn.example"))
        assertTrue(sticky.isStickyHost("new.example"))
        assertTrue(sticky.isStickyHost("img.new.example"))
        sticky.touch("tab1", "new-cdn.example")
        assertTrue(sticky.isStickyHost("new-cdn.example"))
        assertEquals(2, sticky.hostCount())
    }

    @Test
    fun `标签之间互不继承历史粘连且共享主域按引用保留`() {
        val sticky = SessionSticky()
        sticky.onMainFrame("tab1", "shared.example", useDoh = true)
        sticky.touch("tab1", "tab1-only.example")
        sticky.onMainFrame("tab2", "shared.example", useDoh = true)
        sticky.touch("tab2", "tab2-cdn.example")

        sticky.closeTab("tab1")

        assertTrue("tab2 仍持有的 shared 主域不能被 tab1 关闭带走", sticky.isStickyHost("shared.example"))
        assertFalse(sticky.isStickyHost("tab1-only.example"))
        assertTrue(sticky.isStickyHost("tab2-cdn.example"))

        // 新标签不会受到已关闭标签的历史 host 影响。
        sticky.onMainFrame("tab3", "fresh.example", useDoh = true)
        assertFalse(sticky.isStickyHost("tab1-only.example"))
        assertTrue(sticky.isStickyHost("fresh.example"))

        sticky.closeTab("tab2")
        assertFalse(sticky.isStickyHost("shared.example"))
        assertFalse(sticky.isStickyHost("tab2-cdn.example"))
        assertTrue(sticky.isStickyHost("fresh.example"))
    }

    @Test
    fun `规则切换清空 sticky 后旧 host 立即失效且新文档可重新登记`() {
        val sticky = SessionSticky()
        sticky.onMainFrame("tab1", "example.com", useDoh = true)
        sticky.touch("tab1", "thirdparty.test")
        assertTrue(sticky.isStickyHost("example.com"))
        assertTrue(sticky.isStickyHost("thirdparty.test"))

        // DohManagerImpl.updateRules / enableForHost 在发布新规则前调用同一个清空入口。
        sticky.reset()
        assertFalse(sticky.isStickyHost("example.com"))
        assertFalse(sticky.isStickyHost("thirdparty.test"))
        sticky.touch("tab1", "late-thirdparty.test")
        assertFalse(sticky.isStickyHost("late-thirdparty.test"))

        sticky.onMainFrame("tab1", "example.com", useDoh = true)
        assertTrue(sticky.isStickyHost("example.com"))
    }

    @Test
    fun `过期条目不阻止同文档后续登记新第三方 host`() {
        var now = 0L
        val sticky = SessionSticky(ttlMs = 1_000, clock = { now })
        sticky.onMainFrame("tab1", "example.com", useDoh = true)
        now = 1_500
        assertFalse(sticky.isStickyHost("example.com"))

        sticky.touch("tab1", "late-cdn.example")

        assertTrue(sticky.isStickyHost("late-cdn.example"))
        assertFalse("过期的主域不应被顺带复活", sticky.isStickyHost("example.com"))
    }

    @Test(timeout = 5_000)
    fun `并发导航关闭与查询不会破坏归属状态`() {
        val sticky = SessionSticky()
        val start = CountDownLatch(1)
        val finished = CountDownLatch(4)
        val failure = AtomicReference<Throwable?>(null)
        val workers = (0 until 4).map { worker ->
            thread(isDaemon = true, name = "sticky-test-$worker") {
                try {
                    start.await()
                    repeat(400) { iteration ->
                        val tab = "tab${(worker + iteration) % 4}"
                        when (iteration % 5) {
                            0 -> sticky.onMainFrame(tab, "main$worker.example", true)
                            1 -> sticky.touch(tab, "cdn$worker.example")
                            2 -> sticky.isStickyHost("cdn$worker.example")
                            3 -> sticky.hostCount()
                            else -> sticky.closeTab(tab)
                        }
                    }
                } catch (error: Throwable) {
                    failure.compareAndSet(null, error)
                } finally {
                    finished.countDown()
                }
            }
        }
        start.countDown()
        assertTrue(finished.await(4, TimeUnit.SECONDS))
        workers.forEach { it.join(1_000) }
        assertNull(failure.get())
        sticky.reset()
        assertEquals(0, sticky.hostCount())
    }
}
