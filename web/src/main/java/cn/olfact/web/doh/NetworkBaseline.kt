package cn.olfact.web.doh

/**
 * 启动基线去抖窗口。
 *
 * `ConnectivityManager.registerDefaultNetworkCallback` 注册后会对当前默认网络立刻回调
 * `onAvailable` / `onCapabilitiesChanged`；而 `DohManagerImpl.start()` 已经自己
 * rerace + 重建隧道。这个"注册时的初始回调"如果再触发一轮清缓存/重新竞速/隧道
 * stop→start，就会出现开 DoH 头几秒的抖动（审计 🟡-2：自检被打断、隧道 detach→attach）。
 *
 * 处理：`NetworkWatcher.start()` 记录一个短窗口（默认 1.5s），窗口内的
 * `onAvailable` / `onCapabilitiesChanged` 视为"注册时的初始状态"——只更新
 * lastTransport 用于后续去重，不派发重建；窗口外的才是真实网络变化。
 * 启动时本来就没网也不会有初始回调，窗口过期后的首个 `onAvailable` 仍会正常派发。
 *
 * 纯逻辑 + 注入时钟，便于 JVM 单测。
 */
internal class NetworkBaseline(
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    private val clock: () -> Long,
) {

    private var startedAt = NOT_STARTED

    fun start() {
        startedAt = clock()
    }

    fun stop() {
        startedAt = NOT_STARTED
    }

    /** true = 回调发生在启动基线窗口内，应视为注册时的初始状态而不是网络变化。 */
    fun isBaseline(): Boolean {
        if (startedAt == NOT_STARTED) return false
        val elapsed = clock() - startedAt
        return elapsed in 0..windowMs
    }

    companion object {
        /** 初始回调通常在注册后几十毫秒内到达；1.5s 足够覆盖慢 ROM。 */
        const val DEFAULT_WINDOW_MS = 1_500L
        private const val NOT_STARTED = Long.MIN_VALUE
    }
}
