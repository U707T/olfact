package cn.olfact.web.doh

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 宿主对 Linux.do 原生加速代理的最小 JNI 接口。
 *
 * 真正的 ECH/HPKE、TLS/HTTP2 浏览器指纹和本地边缘竞速都在固定的 fluxdo_doh
 * Rust 源码里（native/doh-proxy）；Kotlin 只负责生命周期与状态展示。
 */
object LinuxDoNativeHosts {
    fun shouldDelegate(host: String) = LinuxDoHosts.matches(host)
}

data class LinuxDoNativeStatus(
    val enabled: Boolean,
    val phase: String,
    val winnerIp: String? = null,
    val latencyMs: Int? = null,
    val source: String? = null,
    val echSource: String? = null,
    val echKeys: Int = 0,
    val lastError: String? = null,
    val failStreak: Int = 0,
    val busy: Boolean = false,
    val fingerprintSource: String? = null,
    val fingerprintPreset: String? = null,
    val h2Fingerprint: Boolean = false,
    val fingerprintProbePending: Int = 0,
    val echAccepted: Long = 0,
    val echRejected: Long = 0,
    val echRetried: Long = 0,
    val upstreamRequests: Long = 0
) {
    val ready: Boolean get() = phase.equals("ready", ignoreCase = true) && !winnerIp.isNullOrBlank()
}

data class LinuxDoNativeSeeds(
    val routeTableJson: String? = null,
    val nodeListJson: String? = null,
    val selectStateJson: String? = null
)

/**
 * 原生选择器的热状态（赢家 / ECH 钥匙 / atlas 缓存）与已验签节点列表的本地缓存。
 *
 * fluxdo_doh 会通过 `doh_proxy_take_accel_update` 交出可回灌状态；不保存就会在每次冷启动
 * 重新收集 30+ 候选并等一轮 1–4 秒的竞速。写入用临时文件替换，坏档只当 cache miss。
 */
class LinuxDoStateStore(private val file: File) {
    @Synchronized
    fun load(): LinuxDoNativeSeeds {
        return runCatching {
            if (!file.isFile || file.length() > MAX_BYTES) return LinuxDoNativeSeeds()
            val root = JSONObject(file.readText())
            fun text(name: String): String? = root.opt(name)
                ?.takeIf { it is String }
                ?.toString()
                ?.takeIf { it.isNotBlank() }
            LinuxDoNativeSeeds(text("routeTable"), text("nodeList"), text("selectState"))
        }.getOrDefault(LinuxDoNativeSeeds())
    }

    /** 吃掉一次 native 更新；返回状态是否有变化（有变化才重写文件）。 */
    @Synchronized
    fun applyUpdate(raw: String?): Boolean {
        if (raw.isNullOrBlank() || raw.length > MAX_BYTES) return false
        return runCatching {
            val root = JSONObject(raw)
            if (!root.optBoolean("ok", false)) return false
            val old = load()
            fun outputText(name: String): String? {
                if (!root.has(name) || root.isNull(name)) return null
                val value = root.opt(name)
                return when (value) {
                    is String -> value.takeIf { it.isNotBlank() }
                    is JSONObject -> value.toString().takeIf { it.length <= MAX_BYTES }
                    else -> null
                }
            }
            val next = old.copy(
                routeTableJson = outputText("route_table") ?: old.routeTableJson,
                nodeListJson = outputText("nodes_envelope") ?: old.nodeListJson,
                selectStateJson = outputText("select_state") ?: old.selectStateJson
            )
            if (next == old) return false
            val encoded = JSONObject().apply {
                put("routeTable", next.routeTableJson ?: JSONObject.NULL)
                put("nodeList", next.nodeListJson ?: JSONObject.NULL)
                put("selectState", next.selectStateJson ?: JSONObject.NULL)
            }.toString()
            if (encoded.length > MAX_BYTES) return false
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(encoded)
            if (!tmp.renameTo(file)) {
                // Windows 本地测试/个别文件系统不允许 rename 覆盖已有目标。
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
            true
        }.getOrDefault(false)
    }

    private companion object {
        const val MAX_BYTES = 2 * 1024 * 1024
    }
}

/** 当前默认网络的稳定签名；和 NetworkWatcher 的传输类型命名一致，才能复用原生赢家。 */
fun currentNetworkSignature(context: Context): String? = runCatching {
    val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        ?: return null
    val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return null) ?: return null
    when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
        else -> "other"
    }
}.getOrNull()

private fun JSONObject.optionalText(name: String): String? =
    if (isNull(name)) null else optString(name).trim().takeIf { it.isNotEmpty() && it != "null" }

/**
 * 生成 fluxdo_doh 的 ProxyConfig。这里只给原生代理 Linux 相关目标：
 * gateway_mode 同时启用本地动态优选；其余域名由 olfact 的 TunnelProxy 自行处理。
 */
fun buildLinuxDoNativeConfig(
    cfg: DohConfig,
    upstreamUrl: String,
    upstreamBootstrap: List<String>,
    fingerprintCachePath: String?,
    webViewUserAgent: String?,
    seeds: LinuxDoNativeSeeds = LinuxDoNativeSeeds(),
    networkSignature: String? = null
): String {
    val json = JSONObject()
        .put("bind_addr", "127.0.0.1")
        .put("bind_port", 0)
        .put("enable_doh", true)
        .put("doh_server", upstreamUrl)
        .put("doh_server_ech", upstreamUrl)
        .put("doh_bootstrap_ips", JSONArray(upstreamBootstrap))
        .put("doh_ech_bootstrap_ips", JSONArray(upstreamBootstrap))
        .put("prefer_ipv6", false)
        // olfact 的 enableIpv6 默认开启：native 用 Auto 只在 IPv6 确实可用且不过慢时选它。
        .put("ipv6_auto", cfg.enableIpv6)
        .put("timeout_secs", 12)
        .put("gateway_mode", true)
        .put("mitm_connect", true)
        .put("h2_mitm", true)
        .put("mitm_hosts", JSONArray(listOf(LinuxDoHosts.ROOT)))
        .put("doh_routes_url", cfg.linuxRouteUrl)
        .put("select_mode", "local_atlas")
        .put("atlas_routes_url", "https://atlas.1molchuan.top/v1/routes")
        .put("public_doh", JSONArray().apply {
            put(JSONObject()
                .put("url", "https://doh.pub/dns-query")
                .put("bootstrap_ips", JSONArray(listOf("1.12.12.12", "120.53.53.53"))))
            put(JSONObject()
                .put("url", "https://dns.alidns.com/dns-query")
                .put("bootstrap_ips", JSONArray(listOf("223.5.5.5", "223.6.6.6"))))
        })
        .put("extra_covered_hosts", JSONArray())
        .put("preconnect_hosts", JSONArray(listOf("linux.do")))
        .put("browser_tls", true)
        .put("share_measurements", false)
    (seeds.routeTableJson ?: cfg.linuxRouteSeedJson)?.takeIf { it.isNotBlank() }
        ?.let { json.put("doh_route_table_json", it) }
    seeds.nodeListJson?.takeIf { it.isNotBlank() }?.let { json.put("doh_node_list_json", it) }
    seeds.selectStateJson?.takeIf { it.isNotBlank() }?.let { json.put("select_state_json", it) }
    networkSignature?.takeIf { it.isNotBlank() }?.let { json.put("network_sig", it) }
    fingerprintCachePath?.takeIf { it.isNotBlank() }?.let { json.put("fingerprint_cache_path", it) }
    webViewUserAgent?.takeIf { it.isNotBlank() }?.let { json.put("webview_user_agent", it) }
    return json.toString()
}

/** Android 侧由 libdoh_proxy.so 提供的 native 方法；不要在纯 JVM 单测里主动加载。 */
internal object NativeDohProxy {
    @Volatile private var loaded = false

    @Synchronized
    private fun load() {
        if (!loaded) {
            System.loadLibrary("doh_proxy")
            loaded = true
        }
    }

    fun start(configJson: String): Int { load(); return nativeStart(configJson) }
    fun stop() { load(); nativeStop() }
    fun isRunning(): Boolean { load(); return nativeIsRunning() != 0 }
    fun selectStatus(): String { load(); return nativeSelectStatus() }
    fun rerace(): Boolean { load(); return nativeSelectRerace() != 0 }
    fun networkChanged(signature: String): Int { load(); return nativeNetworkChanged(signature) }
    fun clearDnsCache(): Boolean { load(); return nativeClearDnsCache() != 0 }
    fun netStats(): String { load(); return nativeNetStats() }
    fun takeAccelUpdate(): String { load(); return nativeTakeAccelUpdate() }
    /** 本实例给 `host` 签发的叶子证书 PEM（JSON 包装）；不信任、不落盘。 */
    fun leaf(host: String): String { load(); return nativeLeaf(host) }
    private external fun nativeLeaf(host: String): String
    private external fun nativeStart(configJson: String): Int
    private external fun nativeStop()
    private external fun nativeIsRunning(): Int
    private external fun nativeSelectStatus(): String
    private external fun nativeSelectRerace(): Int
    private external fun nativeNetworkChanged(signature: String): Int
    private external fun nativeClearDnsCache(): Int
    private external fun nativeNetStats(): String
    private external fun nativeTakeAccelUpdate(): String
}

/**
 * 进程内只有一个 fluxdo_doh server。除启动/停止外的 FFI 都是只读或投递任务，
 * 因此只对会改变全局 server 状态的调用串行化。
 */
class LinuxDoNativeBridge {
    @Volatile var activePort: Int = 0
        private set

    /**
     * 本实例为各主机签发的叶子证书（DER）。只在内存里，进程结束即失效。
     *
     * rc40 撤掉的是「随仓库分发的共享 CA 私钥」：那是公开值，不能当信任锚。这里改成
     * 每次进程启动由 fluxdo_doh 现场生成配对 CA（私钥只在本进程内存），WebView 只对
     * 精确匹配这张叶子证书的请求放行，既不写入 network_security_config，也不信任任何
     * 外部 CA。
     */
    private val leaves = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()

    /** 取（并缓存）本代理给 [host] 签发的叶子证书；不匹配/未启动返回 null。 */
    fun leafFor(host: String, port: Int): ByteArray? {
        if (port <= 0 || activePort != port || !LinuxDoHosts.matches(host)) return null
        val key = LinuxDoHosts.normalize(host)
        leaves[key]?.let { return it }
        return runCatching {
            val json = JSONObject(NativeDohProxy.leaf(key))
            if (!json.optBoolean("ok", false)) return null
            val pem = json.optString("pem")
            if (pem.isBlank()) return null
            val certificate = java.security.cert.CertificateFactory.getInstance("X.509")
                .generateCertificate(pem.byteInputStream())
            certificate.encoded.also { leaves[key] = it }
        }.getOrNull()
    }

    /** 原生代理是否已为该主机签发过叶子证书：说明这次握手确实由本代理终结。 */
    fun issued(host: String, port: Int): Boolean = leafFor(host, port) != null

    @Synchronized
    fun start(configJson: String): Int {
        if (activePort > 0) stopLocked()
        val port = NativeDohProxy.start(configJson)
        if (port > 0) activePort = port
        return port
    }

    @Synchronized
    fun stopPort(port: Int) {
        if (port <= 0 || activePort != port) return
        stopLocked()
    }

    @Synchronized
    fun stopAll() {
        if (activePort > 0) stopLocked()
    }

    private fun stopLocked() {
        activePort = 0
        leaves.clear()
        runCatching { NativeDohProxy.stop() }
    }

    fun isRunning(port: Int): Boolean {
        if (port <= 0 || activePort != port) return false
        // activePort 只是上次 start 的记账；原生 server 可能已被系统/内部故障停掉。
        // 这里要问真正的 FFI，不能把“端口字符串还相等”当成服务活着。
        val alive = runCatching { NativeDohProxy.isRunning() }.getOrDefault(false)
        if (!alive) {
            synchronized(this) {
                if (activePort == port) {
                    activePort = 0
                    // 代理重启后叶子证书会换一张，旧缓存必须一起作废。
                    leaves.clear()
                }
            }
        }
        return alive
    }
    fun selectStatus(): String = NativeDohProxy.selectStatus()
    fun rerace(): Boolean = NativeDohProxy.rerace()
    fun networkChanged(signature: String): Int = NativeDohProxy.networkChanged(signature)
    fun clearDnsCache(): Boolean = NativeDohProxy.clearDnsCache()
    fun netStats(): String = NativeDohProxy.netStats()
    fun takeAccelUpdate(): String = NativeDohProxy.takeAccelUpdate()
}

fun parseLinuxDoNativeStatus(selectJson: String, statsJson: String? = null): LinuxDoNativeStatus {
    val root = runCatching { JSONObject(selectJson) }.getOrNull()
    if (root == null || !root.optBoolean("ok", false)) {
        val error = root?.optionalText("error") ?: "原生优选状态不可读"
        return LinuxDoNativeStatus(enabled = true, phase = "failed", lastError = error)
    }
    val winner = root.optJSONObject("winner")
    val statsRoot = statsJson?.let { runCatching { JSONObject(it) }.getOrNull() }
    val stats = statsRoot?.optJSONObject("stats")
    val fingerprint = statsRoot?.optJSONObject("fingerprint")
    return LinuxDoNativeStatus(
        enabled = true,
        phase = root.optionalText("phase") ?: "idle",
        winnerIp = winner?.optionalText("ip"),
        latencyMs = winner?.takeIf { it.has("latency_ms") }?.optInt("latency_ms"),
        source = winner?.optionalText("source"),
        echSource = winner?.optionalText("ech_source"),
        echKeys = root.optInt("keys", 0),
        lastError = root.optionalText("last_error"),
        failStreak = root.optInt("fail_streak", 0),
        busy = root.optBoolean("busy", false),
        fingerprintSource = fingerprint?.optionalText("source"),
        fingerprintPreset = fingerprint?.optionalText("preset"),
        h2Fingerprint = fingerprint?.optBoolean("enabled", false) == true && fingerprint.optBoolean("h2", false),
        fingerprintProbePending = fingerprint?.optInt("probe_pending", 0) ?: 0,
        echAccepted = stats?.counter("ech_accepted") ?: 0,
        echRejected = stats?.counter("ech_rejected") ?: 0,
        echRetried = stats?.counter("ech_retry_adopted") ?: 0,
        upstreamRequests = stats?.counter("gw_requests") ?: 0
    )
}

private fun JSONObject.counter(name: String): Long {
    val value = opt(name) ?: return 0
    return when (value) {
        is Number -> value.toLong()
        is JSONObject -> value.optLong("n", 0)
        else -> 0
    }
}
