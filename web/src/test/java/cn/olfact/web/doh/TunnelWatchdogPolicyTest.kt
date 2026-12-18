package cn.olfact.web.doh

import org.junit.Assert.assertEquals
import org.junit.Test

class TunnelWatchdogPolicyTest {
    private val retry = 10_000_000_000L

    private fun action(
        hasTunnel: Boolean = true,
        running: Boolean = true,
        attached: Boolean = false,
        supported: Boolean = true,
        startupActive: Boolean = false,
        elapsed: Long = retry
    ) = tunnelWatchdogAction(
        hasTunnel = hasTunnel,
        tunnelRunning = running,
        proxyAttached = attached,
        proxySupported = supported,
        startupActive = startupActive,
        elapsedSinceAttemptNanos = elapsed,
        retryIntervalNanos = retry
    )

    @Test
    fun `failed self-check with no tunnel is retried after the interval`() {
        assertEquals(TunnelWatchdogAction.IDLE, action(hasTunnel = false, running = false, elapsed = retry - 1))
        assertEquals(TunnelWatchdogAction.REBUILD, action(hasTunnel = false, running = false, elapsed = retry))
    }

    @Test
    fun `dead tunnel still attached is reported to the breaker before rebuilding`() {
        assertEquals(
            TunnelWatchdogAction.NOTE_TUNNEL_DEAD,
            action(running = false, attached = true, elapsed = retry)
        )
        assertEquals(
            TunnelWatchdogAction.REBUILD,
            action(running = false, attached = false, elapsed = retry)
        )
    }

    @Test
    fun `dead tunnel before the retry interval only notes the failure when attached`() {
        assertEquals(
            TunnelWatchdogAction.NOTE_TUNNEL_DEAD,
            action(running = false, attached = true, elapsed = 1)
        )
        assertEquals(
            TunnelWatchdogAction.IDLE,
            action(running = false, attached = false, elapsed = 1)
        )
    }

    @Test
    fun `running attached tunnel is marked healthy`() {
        assertEquals(TunnelWatchdogAction.MARK_HEALTHY, action(attached = true, elapsed = 1))
    }

    @Test
    fun `running tunnel whose attach callback is missing is rebuilt only after the interval`() {
        assertEquals(TunnelWatchdogAction.IDLE, action(attached = false, elapsed = retry - 1))
        assertEquals(TunnelWatchdogAction.REBUILD, action(attached = false, elapsed = retry))
    }

    @Test
    fun `no rebuild while startup is active or proxy override is unsupported`() {
        assertEquals(TunnelWatchdogAction.IDLE, action(hasTunnel = false, running = false, startupActive = true))
        assertEquals(TunnelWatchdogAction.IDLE, action(hasTunnel = false, running = false, supported = false))
        assertEquals(TunnelWatchdogAction.IDLE, action(attached = false, startupActive = true))
        assertEquals(TunnelWatchdogAction.IDLE, action(attached = false, supported = false))
    }
}
