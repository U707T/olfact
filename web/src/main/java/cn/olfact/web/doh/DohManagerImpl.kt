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
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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
    private val linuxBridge: LinuxDoNativeBridge = LinuxDoNativeBridge(),
    /** 定向测试可禁用真实上游竞速，并只探测本地替身；生产默认值保持原行为。 */
    private val upstreamRaceStarter: (UpstreamPool) -> Unit = { it.reraceAsync() },
    private val tunnelSelfCheck: ((Int, DohConfig) -> Boolean)? = null,
    private val nanoTime: () -> Long = System::nanoTime
) : DohManager {

    @Volatile
    private var siteDohOverride: (String) -> Boolean? = { null }

    /** 由 app 的共享站点配置入口安装；后续 RoutingDns 读取最新值。 */
    fun setSiteDohOverride(provider: (String) -> Boolean?) {
        siteDohOverride = provider
    }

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
    /** 原生选择器已选出可用边缘（只有 ready 时才把 linux.do 交给它）。 */
    @Volatile private var linuxNativeReady = false
    @Volatile private var linuxNativeError: String? = null
    @Volatile private var nativeUpstream: DohUpstream? = null
    /** 上一次成功监听的端口：重建时优先沿用，避免 ProxyController 指向已关闭的端口。 */
    @Volatile private var lastTunnelPort = 0
    private var linuxPersistJob: Job? = null
    private val linuxStateStore: LinuxDoStateStore? by lazy {
        runCatching {
            LinuxDoStateStore(java.io.File(context.filesDir, "linuxdo-native-state.json"))
        }.getOrNull()
    }
    @Volatile
    private var routing: RoutingDns? = null
    @Volatile
    private var tunnel: TunnelProxy? = null
    private var watcher: NetworkWatcher? = null
    private var watchdog: Job? = null
    private var startup: Job? = null
    @Volatile private var lastAttachAttemptNanos = 0L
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
            sticky = sticky::isStickyHost,
            siteOverride = { host -> siteDohOverride(host) }
        )

        linuxNativeEnabled = cfg.linuxAcceleration
        linuxNativeError = null
        running = true
        upstreamRaceStarter(newPool)
        if (cfg.useProxy) {
            rebuildTunnel()
            startWatchdog()
            if (cfg.linuxAcceleration) startLinuxStatePersistence(runId)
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
        linuxPersistJob?.cancel()
        linuxPersistJob = null
        bridge.detach()
        tunnel?.stop()
        tunnel = null
        lastAttachAttemptNanos = nanoTime()
        watcher?.stop()
        watcher = null
        linuxBridge.stopAll()
        linuxNativePort = 0
        linuxNativeReady = false
        linuxNativeEnabled = false
        linuxNativeError = null
        nativeUpstream = null
        lastTunnelPort = 0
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

    /**
     * 当前 host 是否真的由 CFluxDo 原生链路接管。
     *
     * 必须等选择器选出并验证过边缘（[linuxNativeReady]）才算数：竞速完成前把 CONNECT
     * 交给它只会 502，页面拿到的就是 ERR_TUNNEL_CONNECTION_FAILED。
     */
    fun linuxAccelerationActive(host: String): Boolean =
        running && linuxNativeEnabled && linuxNativeReady && linuxNativePort > 0 &&
            linuxBridge.isRunning(linuxNativePort) &&
            LinuxDoNativeHosts.shouldDelegate(host) &&
            linuxAccelerationAllowed(currentRules, host)

    /**
     * WebView 证书错误回调：只放行「本机原生代理 + 本主机」的那张叶子证书。
     *
     * rc40 撤掉的是随仓库分发的共享 CA 私钥（等同公开值）。现在 CA 每次进程启动现场生成，
     * 私钥只在本进程内存；放行前逐项核对：
     * 1. 加速真的启用、原生选择器已就绪（否则它根本没接管这次握手）；
     * 2. host 在 linux.do 范围内且未被规则排除；
     * 3. 实际握手 DER 与原生代理给该主机签发的精确 DER 相同；
     * 4. WebView 代理确实已挂载且隧道仍在运行。
     *
     * 这里不动 `network_security_config`，也不把任何 CA 写进系统/应用信任库；其它域名、
     * 其它证书、缺失 DER 或仅有相同 CN 一律 cancel。
     */
    fun trustLinuxDoCertificate(host: String, observedDer: ByteArray?): Boolean {
        if (!isProxying() || !linuxAccelerationActive(host)) return false
        val port = linuxNativePort
        if (port <= 0) return false
        val expectedDer = runCatching { linuxBridge.leafFor(host, port) }.getOrNull()
        return exactCertificateDer(observedDer, expectedDer)
    }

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

    /**
     * 调用方持有 lifecycleLock。
     *
     * 关键约束：**只要监听还在跑就不停它**。切网、规则变化、原生代理重启都只是在原地换
     * 解析/委派函数；只有监听真的没起来时才新建。旧实现每次都 `detach + stop + bind(0)`，
     * 每换一次端口，WebView 就有一整段时间对着已关闭的端口发 CONNECT，页面显示
     * ERR_TUNNEL_CONNECTION_FAILED——这是「频繁隧道错误」的主因。
     */
    private fun rebuildTunnel(reuseNative: Boolean = false) {
        val revision = ++tunnelRevision
        // 从真正发起尝试时计时：隧道连启动都失败时看门狗也要等满重试间隔。
        lastAttachAttemptNanos = nanoTime()
        val cfg = config
        val resolver = routing ?: return
        // 重建时清掉「当前错误」，但保留「上次失败」：失败信息要能在面板里回看。
        lastError = null

        val existing = tunnel
        if (existing != null && existing.isRunning() &&
            (cfg.proxyPort <= 0 || cfg.proxyPort == existing.port)
        ) {
            existing.updateRoutes(
                resolver = resolver::lookup,
                delegatePort = linuxDelegate(),
                fallbackResolver = systemFallback()
            )
            startup?.cancel()
            if (bridge.isAttached()) {
                startup = scope.launch { startLinuxNative(revision, cfg, reuseNative) }
            } else {
                // 监听健康不等于 ProxyController 已挂载。保留同一端口，但必须重新
                // 自检 + attach；否则每次 watchdog/切网都在这里早退，永远恢复不了。
                startup = scope.launch {
                    startLinuxNative(revision, cfg, reuseNative)
                    synchronized(lifecycleLock) {
                        if (!running || revision != tunnelRevision || tunnel !== existing) return@launch
                    }
                    val checked = tunnelSelfCheck?.invoke(existing.port, cfg) ?: selfCheck(existing.port, cfg)
                    synchronized(lifecycleLock) {
                        if (!running || revision != tunnelRevision || tunnel !== existing) return@launch
                        if (!bridge.isAttached()) {
                            val attached = bridge.attach(existing.port) { checked }
                            if (!attached) {
                                existing.stop()
                                tunnel = null
                            }
                        }
                        lastAttachAttemptNanos = nanoTime()
                        publish()
                    }
                }
            }
            publish()
            return
        }

        startup?.cancel()
        bridge.detach()
        tunnel?.stop()
        tunnel = null
        if (!reuseNative || !cfg.linuxAcceleration) {
            linuxBridge.stopAll()
            linuxNativePort = 0
            linuxNativeReady = false
            linuxNativeError = null
        }
        startup = scope.launch {
            startLinuxNative(revision, cfg, reuseNative)
            synchronized(lifecycleLock) {
                if (!running || revision != tunnelRevision) return@launch
            }
            val newTunnel = TunnelProxy(
                resolver = resolver::lookup,
                onEvent = { message -> onLog?.invoke(message) },
                fallbackResolver = systemFallback(),
                rejectLocalTargets = true,
                delegatePort = linuxDelegate()
            )
            // 重建成同一端口：ProxyController 指向的地址不变，切换窗口内也不会撞到「端口变了」。
            val preferredPort = cfg.proxyPort.takeIf { it > 0 } ?: lastTunnelPort
            val port = try {
                newTunnel.start(preferredPort)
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
                lastTunnelPort = port
            }
            val checked = tunnelSelfCheck?.invoke(port, cfg) ?: selfCheck(port, cfg)
            synchronized(lifecycleLock) {
                if (!running || revision != tunnelRevision) {
                    newTunnel.stop()
                    return@launch
                }
                val attached = bridge.attach(port) { checked }
                // 自检可能耗时数秒；下一次重试从这次挂载尝试结束时算起。
                lastAttachAttemptNanos = nanoTime()
                if (!attached) {
                    newTunnel.stop()
                    tunnel = null
                    // 保留 ProxyBridge 给出的具体原因：不支持、自检失败或挂载失败。
                }
                publish()
            }
        }
    }

    /** 只有 linux.do 主域/子域、且命中加速范围时才把 CONNECT 交给回环原生代理。 */
    private fun linuxDelegate(): (String, Int) -> Int = { host, port ->
        val nativePort = if (port == 443 && linuxNativeReady && linuxNativePort > 0 &&
            LinuxDoNativeHosts.shouldDelegate(host) &&
            linuxAccelerationAllowed(currentRules, host)
        ) linuxNativePort else 0
        // 在隧道工作线程上预热叶证书：WebView 的证书错误回调随后只做一次内存查找。
        if (nativePort > 0) runCatching { linuxBridge.leafFor(host, nativePort) }
        nativePort
    }

    /** 隧道侧兜底解析：DoH 候选全失败时再用系统 DNS 试一次。 */
    private fun systemFallback(): (String) -> List<InetAddress>? =
        { host -> runCatching { Dns.SYSTEM.lookup(host) }.getOrNull() }

    /**
     * 启动/复用 fluxdo_doh 本地代理。失败只影响 linux.do，不动已经可用的主隧道。
     */
    private suspend fun startLinuxNative(revision: Long, cfg: DohConfig, reuseNative: Boolean) {
        if (!cfg.linuxAcceleration) {
            synchronized(lifecycleLock) {
                if (running && revision == tunnelRevision) {
                    linuxBridge.stopAll()
                    linuxNativePort = 0
                    linuxNativeReady = false
                    linuxNativeError = null
                }
            }
            return
        }
        if (reuseNative && linuxBridge.isRunning(linuxNativePort)) {
            linuxNativeReady = refreshLinuxReadiness()
            return
        }
        var failure: String? = null
        val port = try {
            val upstream = nativeUpstream ?: DohUpstream.ALI
            val seeds = linuxStateStore?.load() ?: LinuxDoNativeSeeds()
            val networkSig = currentNetworkSignature(context)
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
                webViewUserAgent = userAgent,
                seeds = seeds,
                networkSignature = networkSig
            )
            withContext(Dispatchers.IO) { linuxBridge.start(configJson) }
        } catch (t: Throwable) {
            failure = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
            0
        }
        synchronized(lifecycleLock) {
            if (!running || revision != tunnelRevision) {
                if (port > 0) linuxBridge.stopPort(port)
                return
            }
            if (failure != null || port <= 0) {
                linuxNativePort = 0
                linuxNativeReady = false
                linuxNativeError = failure ?: "原生代理未返回有效端口"
            } else {
                linuxNativePort = port
                linuxNativeError = null
                // 冷启动选择器要跑一轮竞速，这里先按实际状态判断，不假装已就绪。
                linuxNativeReady = refreshLinuxReadiness()
            }
            publish()
        }
    }

    /** 读原生选择器状态：只有 phase=ready 且已有赢家才算能接管 linux.do。 */
    private fun refreshLinuxReadiness(): Boolean {
        val port = linuxNativePort
        if (port <= 0 || !linuxBridge.isRunning(port)) return false
        val raw = runCatching { linuxBridge.selectStatus() }.getOrNull() ?: return false
        val parsed = parseLinuxDoNativeStatus(raw)
        parsed.lastError?.takeIf { it.isNotBlank() }?.let { linuxNativeError = it }
        return parsed.ready
    }

    /**
     * fluxdo_doh 用 pull 更新队列交出新赢家/ECH 钥匙/路由表；这里以很低频率取走并原子落盘。
     * 下一轮冷启动可立即复用赢家（同一网络签名下进入 verifying 仍先钉住），不必重新竞速。
     */
    private fun startLinuxStatePersistence(runId: Long) {
        linuxPersistJob?.cancel()
        linuxPersistJob = scope.launch {
            var tick = 0
            while (isActive && running && runId == lifecycleGeneration) {
                val port = linuxNativePort
                if (port > 0 && linuxBridge.isRunning(port)) {
                    val update = runCatching { linuxBridge.takeAccelUpdate() }.getOrNull()
                    if (update != null) runCatching { linuxStateStore?.applyUpdate(update) }
                    // 冷启动竞速完成后要能自动把 linux.do 切到原生链路，不能只在面板里更新文案。
                    if (tick % READINESS_POLL_TICKS == 0) {
                        val ready = refreshLinuxReadiness()
                        if (ready != linuxNativeReady) {
                            linuxNativeReady = ready
                            publish()
                        }
                    }
                }
                tick++
                delay(LINUX_STATE_POLL_MS)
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
                    val active = tunnel
                    when (tunnelWatchdogAction(
                        hasTunnel = active != null,
                        tunnelRunning = active?.isRunning() == true,
                        proxyAttached = bridge.isAttached(),
                        proxySupported = bridge.isSupported(),
                        startupActive = startup?.isActive == true,
                        elapsedSinceAttemptNanos = nanoTime() - lastAttachAttemptNanos,
                        retryIntervalNanos = TimeUnit.MILLISECONDS.toNanos(ATTACH_RETRY_MS)
                    )) {
                        TunnelWatchdogAction.NOTE_TUNNEL_DEAD -> {
                            bridge.noteFailure("隧道监听线程已退出")
                            publish()
                        }
                        TunnelWatchdogAction.REBUILD -> {
                            onLog?.invoke("代理自检未通过或通道已断开，重新检查")
                            rebuildTunnel(reuseNative = true)
                        }
                        TunnelWatchdogAction.MARK_HEALTHY -> bridge.noteSuccess()
                        TunnelWatchdogAction.IDLE -> Unit
                    }
                }
            }
        }
    }

    /**
     * L2 代理自检：CONNECT 一个探测目标，拿到 200 才算隧道能出网。
     *
     * 旧实现固定只打 `cfg.probeHost`（默认 www.gstatic.com）：该网络对 gstatic 的 TCP
     * 黑洞/超时时整层 L2 静默不挂载。现在并发尝试配置的 probeHost、当前上游 host
     * 和两个通用可达性目标，任一成功即通过。
     */
    private fun selfCheck(port: Int, cfg: DohConfig): Boolean {
        val targets = probeTargets(cfg)
        val workers = Executors.newFixedThreadPool(targets.size.coerceAtLeast(1)) { runnable ->
            Thread(runnable, "olfact-proxy-check").apply { isDaemon = true }
        }
        val completion = ExecutorCompletionService<Boolean>(workers)
        try {
            targets.forEach { target ->
                completion.submit(Callable { probeTunnel(port, target, cfg) })
            }
            // 并发测全部目标：任一个在整体期限内返回 200 即可挂载；不再串行让五个
            // 各 1.8s 的短探测把慢但可用的网络误判为失败。底层 DNS 预算为 timeout+800ms。
            val deadline = nanoTime() + TimeUnit.MILLISECONDS.toNanos(cfg.timeoutMs.coerceAtLeast(1_000) + SELF_CHECK_GRACE_MS)
            repeat(targets.size) {
                val remaining = deadline - nanoTime()
                if (remaining <= 0) return@repeat
                val future = completion.poll(remaining, TimeUnit.NANOSECONDS) ?: return@repeat
                if (runCatching { future.get() }.getOrDefault(false)) {
                    selfCheckDetail = null
                    return true
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            workers.shutdownNow()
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
            socket.soTimeout = (cfg.timeoutMs + 1_500L).toInt().coerceIn(1_500, 6_000)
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
        // 换网后旧赢家不再可信：先停掉委派，等原生重测出新的 ready 再接管。
        linuxNativeReady = false
        if (linuxNativePort > 0) {
            val signature = currentNetworkSignature(context)
            runCatching {
                if (signature != null) linuxBridge.networkChanged(signature) else linuxBridge.rerace()
            }
        }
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
        private const val LINUX_STATE_POLL_MS = 750L
        /** 每 4 次状态轮询（约 3 秒）核对一次原生选择器是否已就绪。 */
        private const val READINESS_POLL_TICKS = 4
        private const val SELF_CHECK_GRACE_MS = 2_000L
        private const val ATTACH_RETRY_MS = 10_000L
    }
}

/**
 * Linux.do 默认加速是分流规则之外的显式例外；但「仅排除」模式下被用户排除的站点
 * （例如长按菜单「本站直连」）必须立即回普通系统 DNS，不能被加速层重新接管。
 */
internal fun linuxAccelerationAllowed(rules: DnsRules, host: String): Boolean =
    rules.mode != DohMode.EXCLUDE_LISTED || !rules.contains(host)

/** DER 为空、缺失或不同均拒绝；ContentEquals 不参与任何 CN/“曾签发”兜底。 */
internal fun exactCertificateDer(observed: ByteArray?, nativeLeaf: ByteArray?): Boolean =
    observed != null && observed.isNotEmpty() && nativeLeaf != null && nativeLeaf.isNotEmpty() &&
        java.security.MessageDigest.isEqual(observed, nativeLeaf)
