package cn.olfact.web.doh

/** What the L2 tunnel watchdog should do for the current tunnel/bridge state. */
internal enum class TunnelWatchdogAction { IDLE, MARK_HEALTHY, NOTE_TUNNEL_DEAD, REBUILD }

/**
 * Pure retry policy for [DohManagerImpl]'s watchdog.
 *
 * A failed self-check leaves no tunnel at all, and a dead listener leaves a stored but
 * non-running tunnel. Both states must still be rebuildable; otherwise the "retry every 10s"
 * recovery only works when a tunnel object happens to survive. The elapsed check is measured
 * from the last actual attach attempt, so a failed rebuild waits the full interval before
 * being retried instead of firing on every one-second watchdog tick.
 */
internal fun tunnelWatchdogAction(
    hasTunnel: Boolean,
    tunnelRunning: Boolean,
    proxyAttached: Boolean,
    proxySupported: Boolean,
    startupActive: Boolean,
    elapsedSinceAttemptNanos: Long,
    retryIntervalNanos: Long
): TunnelWatchdogAction {
    if (hasTunnel && tunnelRunning) {
        if (proxyAttached) return TunnelWatchdogAction.MARK_HEALTHY
        if (!canRetry(proxySupported, startupActive, elapsedSinceAttemptNanos, retryIntervalNanos)) {
            return TunnelWatchdogAction.IDLE
        }
        return TunnelWatchdogAction.REBUILD
    }
    // Bridge still points at a tunnel whose listener thread is gone: let the circuit breaker
    // count it down and detach the proxy override first.
    if (proxyAttached) return TunnelWatchdogAction.NOTE_TUNNEL_DEAD
    if (!canRetry(proxySupported, startupActive, elapsedSinceAttemptNanos, retryIntervalNanos)) {
        return TunnelWatchdogAction.IDLE
    }
    return TunnelWatchdogAction.REBUILD
}

private fun canRetry(
    proxySupported: Boolean,
    startupActive: Boolean,
    elapsedSinceAttemptNanos: Long,
    retryIntervalNanos: Long
): Boolean = proxySupported && !startupActive && elapsedSinceAttemptNanos >= retryIntervalNanos
