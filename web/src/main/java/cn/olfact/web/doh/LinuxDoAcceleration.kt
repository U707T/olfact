package cn.olfact.web.doh

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * CFluxDo 风格的 Linux.do 加速范围。
 *
 * 只覆盖 Linux.do 主站及子域，不因页面来源扩大到第三方域名。
 */
object LinuxDoHosts {
    const val ROOT = "linux.do"

    fun normalize(host: String): String = host.trim().trimEnd('.').lowercase(Locale.ROOT)

    /**
     * 只认 linux.do 本身及其子域。
     *
     * 这里刻意不做「同站资源域」的扩展：加速链路要终结本地 TLS，范围越小越好；
     * ldstatic.com、challenges.cloudflare.com 之类继续走普通 DoH 分流与透明隧道。
     */
    fun matches(host: String): Boolean {
        val h = normalize(host)
        if (h == ROOT) return true
        if (!h.endsWith(".$ROOT")) return false
        val label = h.removeSuffix(".$ROOT")
        if (label.isEmpty() || label.startsWith('.') || label.endsWith('.') || ".." in label) return false
        return label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '.' }
    }
}

/** 一条 CFluxDo 路由表记录；同一主域下的边缘候选顺序保持一致，避免 WebView 的出口地址族漂移。 */
data class EdgeRoute(
    val name: String,
    val wildcard: Boolean,
    val v4: List<String>,
    val v6: List<String>,
    val ech: String?,
    val ttlSeconds: Long
) {
    fun covers(host: String): Boolean {
        val h = LinuxDoHosts.normalize(host)
        return if (wildcard) h == name || h.endsWith(".$name") else h == name
    }

    /** 只返回一个地址族：选定的边缘 IP 对同一主域的所有子域保持一致。 */
    fun addresses(preferIpv6: Boolean): List<InetAddress> {
        val primary = if (preferIpv6) v6 else v4
        val secondary = if (preferIpv6) v4 else v6
        val source = primary.takeIf { it.isNotEmpty() } ?: secondary
        return source.mapNotNull(EdgeRouteTable::parseIpLiteral).distinctBy { it.hostAddress }
    }
}

/**
 * CFluxDo 公共加速服务下发的路由表。
 *
 * 只解析匹配与候选地址，不执行 ECH/TLS 指纹：当前 olfact 的 WebView/OkHttp 栈没有 ECH 入口。
 * 但这仍能避免对 linux.do 的系统 DNS 明文查询与污染答案，并把 linux.do / 子域
 * 固定到同一 Cloudflare 边缘 IP 与同一地址族。
 */
class EdgeRouteTable private constructor(
    val generatedAt: Long,
    val serial: Long,
    val ttlSeconds: Long,
    val maxStaleSeconds: Long,
    val routes: List<EdgeRoute>
) {
    fun isFresh(nowSeconds: Long): Boolean = nowSeconds <= generatedAt + ttlSeconds

    fun isUsable(nowSeconds: Long): Boolean = nowSeconds <= generatedAt + ttlSeconds + maxStaleSeconds

    /** 最长匹配优先：精确路由优先于通配；同名通配只匹配自身及其子域。 */
    fun routeFor(host: String): EdgeRoute? {
        val h = LinuxDoHosts.normalize(host)
        if (h.isEmpty()) return null
        return routes.asSequence()
            .filter { it.covers(h) }
            .sortedWith(compareByDescending<EdgeRoute> { !it.wildcard }.thenByDescending { it.name.length })
            .firstOrNull()
    }

    fun addressesFor(host: String, preferIpv6: Boolean): List<InetAddress>? {
        if (!LinuxDoHosts.matches(host)) return null
        val route = routeFor(host) ?: return null
        return route.addresses(preferIpv6).takeIf { it.isNotEmpty() }
    }

    companion object {
        fun parse(raw: String): EdgeRouteTable? = runCatching {
            val root = JSONObject(raw)
            val array = root.optJSONArray("routes") ?: return null
            val routes = ArrayList<EdgeRoute>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val name = LinuxDoHosts.normalize(obj.optString("name"))
                if (name.isEmpty() || name.startsWith(".") || name.contains("..")) continue
                val wildcard = obj.optBoolean("wildcard", false)
                val v4 = parseIps(obj.optJSONArray("v4"))
                val v6 = parseIps(obj.optJSONArray("v6"))
                if (v4.isEmpty() && v6.isEmpty()) continue
                routes += EdgeRoute(
                    name = name,
                    wildcard = wildcard,
                    v4 = v4,
                    v6 = v6,
                    ech = obj.optString("ech").takeIf { it.isNotBlank() },
                    ttlSeconds = obj.optLong("ttl", root.optLong("ttl", 600L))
                )
            }
            if (routes.isEmpty()) return null
            EdgeRouteTable(
                generatedAt = root.optLong("generated", 0L),
                serial = root.optLong("serial", 0L),
                ttlSeconds = root.optLong("ttl", 600L).coerceAtLeast(1L),
                maxStaleSeconds = root.optLong("max_stale", 86_400L).coerceAtLeast(0L),
                routes = routes
            )
        }.getOrNull()

        private fun parseIps(array: org.json.JSONArray?): List<String> {
            if (array == null) return emptyList()
            val out = ArrayList<String>(array.length())
            for (i in 0 until array.length()) {
                val raw = array.optString(i).trim()
                if (parseIpLiteral(raw) != null && raw !in out) out += raw
            }
            return out
        }

        internal fun parseIpLiteral(raw: String): InetAddress? {
            val text = raw.trim()
            if (text.isEmpty()) return null
            val looksV4 = text.split('.').let { parts ->
                parts.size == 4 && parts.all { p ->
                    p.isNotEmpty() && p.length <= 3 && p.all { it in '0'..'9' } &&
                        (p.length == 1 || p[0] != '0') && p.toInt() in 0..255
                }
            }
            val looksV6 = text.contains(':') && text.all { it.isDigit() || it in "abcdefABCDEF:." }
            if (!looksV4 && !looksV6) return null
            return runCatching { InetAddress.getByName(text) }.getOrNull()
        }
    }
}

/** 从 CFluxDo 公共加速服务拉取路由表；bootstrap 只用于路由表域名本身，不查询 linux.do。 */
class CfluxRouteClient(
    private val bootstrapIps: List<String> = DEFAULT_BOOTSTRAP_IPS,
    private val baseClient: OkHttpClient = OkHttpClient(),
    private val timeoutMs: Long = 3_000L
) {
    fun fetch(url: String = DEFAULT_ROUTES_URL): EdgeRouteTable {
        val uri = runCatching { URI(url) }.getOrNull() ?: throw IOException("CFluxDo 路由表地址无效")
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "https" && scheme != "http") throw IOException("CFluxDo 路由表只支持 HTTP(S)")
        val host = uri.host ?: throw IOException("CFluxDo 路由表缺少主机名")
        val bootstrap = if (scheme == "https" && bootstrapIps.isNotEmpty()) {
            mapOf(host.lowercase(Locale.ROOT) to bootstrapIps)
        } else emptyMap()
        val client = baseClient.newBuilder()
            .dns(BootstrapDns(bootstrap))
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .connectTimeout(timeoutMs.coerceAtMost(2_000L), TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "olfact/1.0 (CFluxDo route table)")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("CFluxDo 路由表 HTTP ${response.code}")
            val source = response.body.source()
            if (source.request(MAX_TABLE_BYTES + 1L)) throw IOException("CFluxDo 路由表过大")
            return EdgeRouteTable.parse(source.readUtf8()) ?: throw IOException("CFluxDo 路由表格式无效")
        }
    }

    companion object {
        const val DEFAULT_ROUTES_URL = "https://edge.1molchuan.top/v1/routes"
        val DEFAULT_BOOTSTRAP_IPS = listOf("156.239.232.8", "156.239.232.72", "203.168.131.145", "103.199.103.204")
        private const val MAX_TABLE_BYTES = 256L * 1024L
    }
}

data class LinuxDoAccelStatus(
    val enabled: Boolean,
    val ready: Boolean,
    val stale: Boolean,
    val routeCount: Int,
    val preferIpv6: Boolean,
    val lastError: String?,
    val updatedAt: Long
)

/**
 * 路由表生命周期：启动/切网/手动重选时刷新；首次页面查询最多等一小段时间。
 * 过期表在 maxStale 内仍可用于兜底，刷新失败不清空旧表。
 */
class LinuxDoAccelerator(
    private val enabled: Boolean,
    private val preferIpv6: Boolean,
    private val routeUrl: String = CfluxRouteClient.DEFAULT_ROUTES_URL,
    private val bootstrapIps: List<String> = CfluxRouteClient.DEFAULT_BOOTSTRAP_IPS,
    seedJson: String? = null,
    private val scope: CoroutineScope,
    private val waitMs: Long = 1_500L,
    private val now: () -> Long = { System.currentTimeMillis() / 1000L },
    private val fetcher: (String, List<String>, Long) -> EdgeRouteTable? = { url, ips, _ ->
        CfluxRouteClient(ips).fetch(url)
    },
    private val onChanged: () -> Unit = {}
) {
    private val monitor = Object()

    @Volatile private var table: EdgeRouteTable? = seedJson?.let(EdgeRouteTable::parse)
        ?.takeIf { it.isUsable(now()) }

    @Volatile private var loading = false
    @Volatile private var lastError: String? = null
    @Volatile private var lastAttemptAt = 0L
    @Volatile private var lastSuccessAt = 0L
    private var job: Job? = null

    fun start() {
        if (enabled) refresh(force = true)
    }

    fun lookup(host: String): List<InetAddress>? {
        if (!enabled || !LinuxDoHosts.matches(host)) return null
        val current = table
        if (current == null) {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMs.coerceAtLeast(0L))
            refresh(force = false)
            synchronized(monitor) {
                while (table == null && loading) {
                    val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                    if (remainingMs <= 0L) break
                    runCatching { monitor.wait(remainingMs.coerceAtMost(250L)) }
                }
            }
        } else if (!current.isFresh(now())) {
            refresh(force = false)
        }
        val usable = table?.takeIf { it.isUsable(now()) } ?: return null
        return usable.addressesFor(host, preferIpv6)?.takeIf { it.isNotEmpty() }
    }

    /** @return 实际发起的刷新任务；正在刷新或未到自动刷新间隔时返回 null。 */
    fun refresh(force: Boolean): Job? {
        if (!enabled) return null
        synchronized(monitor) {
            if (job?.isActive == true) return null
            val currentTime = now()
            val minInterval = if (table == null) MIN_RETRY_SECONDS else MIN_AUTO_REFRESH_SECONDS
            if (!force && currentTime - lastAttemptAt < minInterval) return null
            lastAttemptAt = currentTime
            loading = true
            val started = scope.launch {
                val outcome = runCatching { withContext(Dispatchers.IO) { fetcher(routeUrl, bootstrapIps, currentTime) } }
                synchronized(monitor) {
                    val fresh = outcome.getOrNull()
                    if (fresh != null && fresh.isUsable(now())) {
                        table = fresh
                        lastError = null
                        lastSuccessAt = now()
                    } else {
                        val failure = outcome.exceptionOrNull()
                        lastError = failure?.message ?: "路由表不可用"
                    }
                    loading = false
                    monitor.notifyAll()
                }
                onChanged()
            }
            job = started
            return started
        }
    }

    fun activeFor(host: String): Boolean {
        if (!enabled || !LinuxDoHosts.matches(host)) return false
        val current = table?.takeIf { it.isUsable(now()) } ?: return false
        return current.routeFor(host) != null
    }

    fun status(): LinuxDoAccelStatus {
        val current = table
        val usable = current?.isUsable(now()) == true
        return LinuxDoAccelStatus(
            enabled = enabled,
            ready = usable,
            stale = usable && current?.isFresh(now()) == false,
            routeCount = if (usable) current?.routes?.size ?: 0 else 0,
            preferIpv6 = preferIpv6,
            lastError = lastError,
            updatedAt = lastSuccessAt
        )
    }

    fun stop() {
        synchronized(monitor) {
            job?.cancel()
            job = null
            loading = false
            monitor.notifyAll()
        }
    }

    private companion object {
        const val MIN_AUTO_REFRESH_SECONDS = 60L
        const val MIN_RETRY_SECONDS = 15L
    }
}
