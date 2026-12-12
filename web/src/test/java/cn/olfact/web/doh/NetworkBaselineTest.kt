package cn.olfact.web.doh

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 审计 🟡-2：注册默认网络回调的初始回调不能触发第二轮 DoH 竞速/隧道重建。 */
class NetworkBaselineTest {

    private var now = 0L
    private val baseline = NetworkBaseline(windowMs = 1_500L, clock = { now })

    @Test
    fun `启动窗口内的初始回调按基线忽略`() {
        baseline.start()
        assertTrue("注册后立即到达的 onAvailable 属于基线", baseline.isBaseline())
        now += 300
        assertTrue("慢 ROM 的初始回调也在窗口内", baseline.isBaseline())
        now += 1_201
        assertFalse("窗口外才是真实网络变化", baseline.isBaseline())
    }

    @Test
    fun `窗口边界按闭区间判断`() {
        baseline.start()
        now = 1_500
        assertTrue(baseline.isBaseline())
        now = 1_501
        assertFalse(baseline.isBaseline())
    }

    @Test
    fun `stop 之后不再吞掉网络变化`() {
        baseline.start()
        baseline.stop()
        assertFalse(baseline.isBaseline())
    }

    @Test
    fun `stop 后重新 start 会重置窗口`() {
        baseline.start()
        now = 5_000
        assertFalse(baseline.isBaseline())
        baseline.start()
        assertTrue("重新 start 后首个回调仍按基线处理", baseline.isBaseline())
        now += 2_000
        assertFalse(baseline.isBaseline())
    }
}
