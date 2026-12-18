package cn.olfact.web.doh

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.InetSocketAddress
import java.net.Socket

/**
 * DoH 总装：L1（OkHttp Dns 分流）+ L2（本地隧道 + ProxyController）+ 竞速/缓存/熔断/切网重建。
 *
 * 生命周期建议放在 Application 或浏览器进程级单例；[start] 幂等，重复调用会先 [stop]。
 */
class DohManagerImpl(
    private val context: Context,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val sticky: SessionSticky = SessionSticky(),
    private val cache: DnsCache = DnsCache(),
    private val stats: DohStats = DohStats(),
    /** 原生 Linux.do 代理；测试可注入替身，纯 JVM 默认不会加载 native 库。 */
    private val linuxBridge: LinuxDoNativeBridge = LinuxDoNativeBridge()
) : DohManager {

    private val _status = MutableStateFlow(DohStatus.idle())
    override val statusFlow: StateFlow<DohStatus> = _status.asStateFlow()

    @Volatile
    private var config: DohConfig = DohConfig()

    @Volatile
    private var currentRules: DnsRules = config.rules

    @Volatile
    private var running: Boolean = false

    @Volatile
    private var lastError: String? = null

    /** 最近一次失败（成功后仍保留）：隧道/自检失败常是一闪而过，面板需要能回看。 */
    @Volatile
    private var lastFailure: String? = null

    @Volatile
    private var lastFailureAt: Long = 0L

    private var transport: DohTransport? = null
    @Volatile private var pool: UpstreamPool? = null
    private var poolJob: Job? = null
    private var dohDns: DohDns? = null
    @Volatile private var linuxNativeEnabled = false
    @Volatile private var linuxNativePort = 0
    @Volatile private var linuxNativeError: String? = null
    @Volatile private var nativeUpstream: DohUpstream? = null
    @Volatile
    private var routing: RoutingDns? = null
    @Volatile
    private var tunnel: TunnelProxy? = null
    private var watcher: NetworkWatcher? = null
    private var watchdog: Job? = null
    private var startup: Job? = null
    private val lifecycleLock = Any()
    @Volatile private var lifecycleGeneration = 0L
    private var tunnelRevision = 0L

    private val bridge = ProxyBridge(
        threshold = 3,
        onCircuitOpen = { reason ->
            // 自检失败时保留"试过哪些目标"的具体信息，页面摘要里能看出是网络前提还是隧道问题。
            recordFailure(if (reason.startsWith("代理自检失败")) selfCheckDetail ?: reason else reason)
            publish()
        },
        onStateChanged = { publish() }
    )

    /** 最近一次 L2 自检的失败细节（具体尝试了哪些目标）。 */
    @Volatile
    private var selfCheckDetail: String? = null

    override fun start(cfg: DohConfig) = synchronized(lifecycleLock) {
        if (!cfg.enabled) {
            stop()
            return@synchronized
        }
        stop()
        val runId = lifecycleGeneration
        cache.clear()
        sticky.reset()
        config = cfg
        currentRules = cfg.rules.withMode(cfg.mode)
        lastError = null

        val poolUpstreams = when {
            cfg.customOnly && cfg.customUpstreams.isNotEmpty() -> cfg.customUpstreams
            cfg.customUpstreams.isEmpty() -> DohUpstream.DEFAULTS
            else -> DohUpstream.DEFAULTS.filterNot { base -> cfg.customUpstreams.any { it.host == base.host } } +
                cfg.customUpstreams
        }
        val newTransport = DohTransport(
            timeoutMs = cfg.timeoutMs,
            bootstrap = DohUpstream.bootstrapTable(poolUpstreams)
        )
        transport = newTransport
        val newPoolJob = SupervisorJob(scope.coroutineContext[Job])
        poolJob = newPoolJob
        val newPool = UpstreamPool(
            transport = newTransport,
            upstreams = poolUpstreams,
            scope = CoroutineScope(scope.coroutineContext + newPoolJob),
            onEvent = { message ->
                if (runId == lifecycleGeneration && running) {
                    publish()
                    onLog?.invoke(message)
                }
            },
            preferredId = cfg.preferredUpstreamId,
            failureThreshold = cfg.circuitBreakerThreshold
        )
        pool = newPool
        val resolverDns = DohDns(newPool, newTransport, cache, stats, { config })
        dohDns = resolverDns
        nativeUpstream = cfg.preferredUpstreamId?.let { id -> poolUpstreams.firstOrNull { it.id == id } }
            ?: poolUpstreams.firstOrNull()
        routing = RoutingDns(
            rulesProvider = { currentRules },
            doh = resolverDns,
            system = Dns.SYSTEM,
            cache = cache,
            sticky = sticky::isStickyHost
        )

        linuxNativeEnabled = cfg.linuxAcceleration
        linuxNativeError = null
        running = true
        newPool.reraceAsync()
        if (cfg.useProxy) {
            rebuildTunnel()
            startWatchdog()
        }
        watcher = NetworkWatcher(context, onChanged = { reason ->
            onNetworkChanged(runId, reason)
        }).also { it.start() }
        publish()
    }

    override fun stop() = synchronized(lifecycleLock) {
        running = false
        routing = null
        lifecycleGeneration++
        tunnelRevision++
        startup?.cancel()
        startup = null
        watchdog?.cancel()
        watchdog = null
        bridge.detach()
        tunnel?.stop()
        tunnel = null
        watcher?.stop()
        watcher = null
        linuxBridge.stopAll()
        linuxNativePort = 0
        linuxNativeEnabled = false
        linuxNativeError = null
        nativeUpstream = null
        dohDns?.shutdown()
        dohDns = null
        routing = null
        poolJob?.cancel()
        poolJob = null
        pool = null
        transport = null
        running = false
        // 停用后不保留任何分流粘性；下一次 start 也会 reset，这里同时覆盖配置关闭路径。
        sticky.reset()
        publish()
    }

    override fun status(): DohStatus {
        val snapshot = stats.snapshot()
        return DohStatus(
            running = running,
            proxying = isProxying(),
            mode = currentRules.mode,
            domesticUpstream = pool?.currentDomestic()?.label,
            foreignUpstream = pool?.currentForeign()?.label,
            avgLatencyMs = snapshot.avgLatencyMs,
            cacheHitRate = snapshot.cacheHitRate,
            failures = snapshot.failures,
            todayQueries = snapshot.todayQueries,
            ruleCount = currentRules.rules.size,
            consecutiveFailures = bridge.consecutiveFailures(),
            lastError = lastError,
            lastFailure = lastFailure,
            lastFailureAt = lastFailureAt
        )
    }

    override fun clearCache() {
        cache.clear()
        if (linuxNativePort > 0) runCatching { linuxBridge.clearDnsCache() }
        publish()
    }

    override fun rerace() {
        pool?.reraceAsync()
        if (linuxNativePort > 0) runCatching { linuxBridge.rerace() }
    }

    override fun isProxying(): Boolean = running && bridge.isAttached() && tunnel?.isRunning() == true

    override fun rules(): DnsRules = currentRules

    override fun enableForHost(host: String): DnsRules {
        synchronized(lifecycleLock) {
            val updated =
                if (currentRules.mode == DohMode.EXCLUDE_LISTED) currentRules.minus(host)
                else currentRules.plus(host)
            applyRulesLocked(updated)
            return updated
        }
    }

    override fun updateRules(rules: DnsRules) = synchronized(lifecycleLock) {
        applyRulesLocked(rules)
    }

    /**
     * 调用方持有 [lifecycleLock]。
     *
     * 先丢弃旧规则下建立的会话粘性，再发布新规则：否则旧第三方 host 仍会让
     * [RoutingDns] 在规则已切回直连后继续走 DoH。当前文档的主域不走粘性也会按新规则
     * 重新判定，因此下一次请求立即符合新模式。
     */
    private fun applyRulesLocked(updated: DnsRules) {
        sticky.reset()
        currentRules = updated
        clearCache()
        publish()
    }

    override fun appDns(): Dns? = if (running) routing else null

    override fun wrap(client: OkHttpClient): OkHttpClient {
        val dns = appDns() ?: return client
        return client.newBuilder().dns(dns).build()
    }

    /** 开关面板/设置页更新统计用。 */
    fun refresh() = publish()

    /** 渲染层（B5）把地址栏图标与长按菜单接进来。 */
    fun explain(host: String): String =
        if (linuxAccelerationActive(host)) "CFluxDo 原生 ECH 加速（Linux.do）" else currentRules.explain(host)

    /** 当前 host 是否已由 CFluxDo 路由表接管（供地址栏图标、分流提示与粘性判定）。 */
    fun linuxAccelerationActive(host: String): Boolean =
        running && linuxNativeEnabled && linuxNativePort > 0 &&
            linuxBridge.isRunning(linuxNativePort) &&
            LinuxDoNativeHosts.shouldDelegate(host) &&
            linuxAccelerationAllowed(currentRules, host)

    fun linuxAccelerationStatus(): LinuxDoNativeStatus? {
        if (!linuxNativeEnabled) return null
        val port = linuxNativePort
        if (port <= 0 || !linuxBridge.isRunning(port)) {
            return LinuxDoNativeStatus(
                enabled = true,
                phase = if (linuxNativeError != null) "failed" else "starting",
                lastError = linuxNativeError
            )
        }
        val status = runCatching { linuxBridge.selectStatus() }.getOrElse {
            return LinuxDoNativeStatus(
                enabled = true,
                phase = "failed",
                lastError = it.message ?: it.javaClass.simpleName
            )
        }
        val stats = runCatching { linuxBridge.netStats() }.getOrNull()
        return parseLinuxDoNativeStatus(status, stats)
    }

    fun statsSnapshot(): DohStats.Snapshot = stats.snapshot()

    fun tunnelStats(): TunnelProxy.Stats? = tunnel?.stats()

    var onLog: ((String) -> Unit)? = null

    /** 调用方持有 lifecycleLock；联网自检在后台，提交代理配置只占短锁。 */
    private fun rebuildTunnel(reuseNative: Boolean = false) {
        val revision = ++tunnelRevision
        val cfg = config
        val resolver = routing ?: return
        // 重建时清掉「当前错误」，但保留「上次失败」：失败信息要能在面板里回看。
        lastError = null
        startup?.cancel()
        bridge.detach()
        tunnel?.stop()
        tunnel = null
        if (!reuseNative || !cfg.linuxAcceleration) {
            linuxBridge.stopAll()
            linuxNativePort = 0
            linuxNativeError = null
        }
        startup = scope.launch {
            var nativePort = if (reuseNative && linuxBridge.isRunning(linuxNativePort)) linuxNativePort else 0
            var startedNative = false
            var nativeFailure: String? = null
            if (cfg.linuxAcceleration && nativePort <= 0) {
                try {
                    val upstream = nativeUpstream ?: DohUpstream.ALI
                    val fingerprintPath = runCatching {
                        java.io.File(context.filesDir, "linuxdo-fingerprint.json").absolutePath
                    }.getOrNull()
                    val userAgent = runCatching {
                        android.webkit.WebSettings.getDefaultUserAgent(context)
                    }.getOrNull()
                    val configJson = buildLinuxDoNativeConfig(
                        cfg = cfg,
                        upstreamUrl = upstream.url,
                        upstreamBootstrap = upstream.bootstrap,
                        fingerprintCachePath = fingerprintPath,
                        webViewUserAgent = userAgent
                    )
                    nativePort = linuxBridge.start(configJson)
                    if (nativePort > 0) {
                        startedNative = true
                    } else {
                        nativeFailure = "原生代理未返回有效端口"
                        nativePort = 0
                    }
                } catch (t: Throwable) {
                    nativePort = 0
                    nativeFailure = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                }
            }
            synchronized(lifecycleLock) {
                if (!running || revision != tunnelRevision) {
                    if (startedNative) linuxBridge.stopPort(nativePort)
                    return@launch
                }
                if (cfg.linuxAcceleration) {
                    linuxNativePort = nativePort
                    if (nativeFailure != null) {
                        linuxNativeError = nativeFailure
                        recordFailure("Linux.do 原生加速启动失败：$nativeFailure")
                    } else if (nativePort > 0) {
                        linuxNativeError = null
                    }
                }
            }
            val newTunnel = TunnelProxy(
                resolver = resolver::lookup,
                onEvent = { message -> onLog?.invoke(message) },
                rejectLocalTargets = true,
                delegatePort = { host, port ->
                    if (port == 443 && linuxNativePort > 0 && linuxBridge.isRunning(linuxNativePort) &&
                        LinuxDoNativeHosts.shouldDelegate(host) &&
                        linuxAccelerationAllowed(currentRules, host)
                    ) linuxNativePort else 0
                }
            )
            val port = try {
                newTunnel.start(cfg.proxyPort)
            } catch (error: Exception) {
                newTunnel.stop()
                synchronized(lifecycleLock) {
                    if (running && revision == tunnelRevision) {
                        recordFailure("隧道启动失败：${error.message}")
                        publish()
                    }
                }
                return@launch
            }
            synchronized(lifecycleLock) {
                if (!running || revision != tunnelRevision) {
                    newTunnel.stop()
                    return@launch
                }
                // 自检尚未完成时 stop/切网也必须能关闭它。
                tunnel = newTunnel
            }
            val checked = selfCheck(port, cfg)
            synchronized(lifecycleLock) {
                if (!running || revision != tunnelRevision) {
                    newTunnel.stop()
                    return@launch
                }
                if (!bridge.attach(port) { checked }) {
                    newTunnel.stop()
                    tunnel = null
                    // 保留 ProxyBridge 给出的具体原因：不支持、自检失败或挂载失败。
                }
                publish()
            }
        }
    }

    /**
     * 隧道看门狗：每秒确认监听线程还活着。连续 3 次异常即触发 [ProxyBridge] 熔断
     * （约 3s），对应验收里“杀掉隧道后自动 clearProxyOverride，页面继续可访问”。
     */
    private fun startWatchdog() {
        watchdog?.cancel()
        watchdog = scope.launch {
            while (isActive) {
                delay(WATCHDOG_INTERVAL_MS)
                synchronized(lifecycleLock) {
                    val active = tunnel ?: return@synchronized
                    if (!active.isRunning()) {
                        bridge.noteFailure("隧道监听线程已退出")
                        publish()
                    } else {
                        bridge.noteSuccess()
                    }
                }
            }
        }
    }

    /**
     * L2 代理自检：CONNECT 一个探测目标，拿到 200 才算隧道能出网。
     *
     * 旧实现固定只打 `cfg.probeHost`（默认 www.gstatic.com）：该网络对 gstatic 的 TCP
     * 黑洞/超时时整层 L2 静默不挂载，用户以为 DoH 已覆盖浏览流量。现在按顺序尝试一组目标，
     * 任一成功即通过：配置的 probeHost → 当前上游 host（同时验证所选 DoH 服务端可达）→
     * 两个通用可达性目标。
     */
    private fun selfCheck(port: Int, cfg: DohConfig): Boolean {
        val targets = probeTargets(cfg)
        for (target in targets) {
            if (probeTunnel(port, target, cfg)) {
                selfCheckDetail = null
                return true
            }
        }
        selfCheckDetail = "代理自检失败：已尝试 ${targets.size} 个探测目标（${targets.joinToString("、")}）均未连通，保持直连"
        return false
    }

    /** 自检目标去重后的有序列表。 */
    private fun probeTargets(cfg: DohConfig): List<String> {
        val targets = LinkedHashSet<String>()
        cfg.probeHost.takeIf { it.isNotBlank() }?.let { targets.add(it) }
        runCatching { pool?.currentForeign()?.host }.getOrNull()?.takeIf { it.isNotBlank() }?.let { targets.add(it) }
        runCatching { pool?.currentDomestic()?.host }.getOrNull()?.takeIf { it.isNotBlank() }?.let { targets.add(it) }
        targets.add("connectivitycheck.gstatic.com")
        targets.add("www.bing.com")
        return targets.toList()
    }

    private fun probeTunnel(port: Int, host: String, cfg: DohConfig): Boolean = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 1_200)
            // 备用目标只是"能否出网"的探测，读超时压短，多个目标串行时不至于拖太久。
            socket.soTimeout = cfg.timeoutMs.toInt().coerceAtLeast(1_000).coerceAtMost(1_800)
            socket.getOutputStream().apply {
                write(
                    "CONNECT $host:443 HTTP/1.1\r\nHost: $host:443\r\n\r\n"
                        .toByteArray(Charsets.ISO_8859_1)
                )
                flush()
            }
            val statusLine = socket.getInputStream().bufferedReader().readLine() ?: return@use false
            statusLine.contains(" 200")
        }
    }.getOrDefault(false)

    private fun onNetworkChanged(runId: Long, reason: String) = synchronized(lifecycleLock) {
        if (!running || runId != lifecycleGeneration) return@synchronized
        onLog?.invoke("网络变化：$reason，清理缓存并重新竞速")
        clearCache()
        pool?.onNetworkChanged()
        if (linuxNativePort > 0) runCatching { linuxBridge.networkChanged(reason) }
        if (config.useProxy) rebuildTunnel(reuseNative = true)
        publish()
    }

    private fun publish() {
        _status.value = status()
    }

    /**
     * 记一次失败：`lastError` 表示「现在的错误」，成功后会被重建清空；
     * `lastFailure/lastFailureAt` 是最新一次失败的快照，成功后仍保留供面板回看。
     */
    private fun recordFailure(reason: String) {
        lastError = reason
        lastFailure = reason
        lastFailureAt = System.currentTimeMillis()
    }

    companion object {
        private const val WATCHDOG_INTERVAL_MS = 1_000L
    }
}

/**
 * Linux.do 默认加速是分流规则之外的显式例外；但「仅排除」模式下被用户排除的站点
 * （例如长按菜单「本站直连」）必须立即回普通系统 DNS，不能被加速层重新接管。
 */
internal fun linuxAccelerationAllowed(rules: DnsRules, host: String): Boolean =
    rules.mode != DohMode.EXCLUDE_LISTED || !rules.contains(host)
