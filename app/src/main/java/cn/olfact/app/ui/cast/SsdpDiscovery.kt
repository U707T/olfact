package cn.olfact.app.ui.cast

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.util.Locale

/**
 * 局域网 DLNA 设备发现（SSDP M-SEARCH 控制点）。
 *
 * 流程：向 `239.255.255.250:1900` 发 3 次 M-SEARCH（UDP 会丢包）→ 收集 200 响应 →
 * 对每个 LOCATION 拉取设备描述 XML（[DeviceDescriptionParser]）→ 只保留带 AVTransport
 * 控制地址的 MediaRenderer。默认搜索 5 秒（任务要求 4–6 秒），可传参覆盖。
 *
 * 只收单播回复，不做组播订阅；仍会申请 `WifiManager.MulticastLock`：部分 ROM 在
 * 没有该锁时会丢弃入站的 UDP 响应。没有 `CHANGE_WIFI_MULTICAST_STATE` 权限时
 * 申请会抛 SecurityException，这里降级为不申请（不影响主流程）。
 */
class SsdpDiscovery(
    context: Context,
    private val client: OkHttpClient = castHttpClient(connectMillis = 2_000L, readMillis = 3_000L),
) {

    private val appContext: Context = context.applicationContext

    /** 默认搜索 5 秒（任务要求 4–6 秒）。 */
    suspend fun discover(timeoutMs: Long = DEFAULT_SEARCH_TIMEOUT_MS): CastDiscoveryResult {
        val boundedTimeout = timeoutMs.coerceIn(MIN_SEARCH_TIMEOUT_MS, MAX_SEARCH_TIMEOUT_MS)
        return withContext(Dispatchers.IO) {
            val multicastLock = acquireMulticastLock()
            try {
                val responses = try {
                    search(boundedTimeout) { isActive }
                } catch (e: Exception) {
                    return@withContext CastDiscoveryResult(emptyList(), CastErrors.fromException(e))
                }
                if (responses.isEmpty()) {
                    return@withContext CastDiscoveryResult(emptyList(), CastError.NoDevice)
                }
                buildResult(fetchDescriptions(responses))
            } finally {
                releaseMulticastLock(multicastLock)
            }
        }
    }

    /**
     * 发 M-SEARCH 并收响应，直到超时或收够 [MAX_DEVICES]。
     * [shouldContinue] 让协程取消能尽快生效（阻塞 socket 以 [RECEIVE_SLICE_MS] 为粒度轮询）。
     */
    private fun search(timeoutMs: Long, shouldContinue: () -> Boolean): List<SsdpResponse> {
        val payload = SsdpMessages.buildMsearch(SsdpMessages.DEFAULT_MX_SECONDS)
            .toByteArray(Charsets.UTF_8)
        val found = LinkedHashMap<String, SsdpResponse>()
        DatagramSocket().use { socket ->
            socket.soTimeout = RECEIVE_SLICE_MS
            val address = InetAddress.getByName(SsdpMessages.MULTICAST_ADDRESS)
            val packet = DatagramPacket(payload, payload.size, address, SsdpMessages.MULTICAST_PORT)
            val startedAt = System.currentTimeMillis()
            val deadline = startedAt + timeoutMs
            var sends = 0
            var nextSendAt = startedAt
            var lastSendError: IOException? = null
            val buffer = ByteArray(MAX_DATAGRAM_BYTES)
            while (shouldContinue() && System.currentTimeMillis() < deadline && found.size < MAX_DEVICES) {
                val now = System.currentTimeMillis()
                if (sends < MAX_SENDS && now >= nextSendAt) {
                    // 发不出去通常是「没连 Wi-Fi」，要在 UI 上区分成网络错误而不是「没设备」。
                    try {
                        socket.send(packet)
                    } catch (e: IOException) {
                        lastSendError = e
                    }
                    sends += 1
                    nextSendAt = now + timeoutMs / MAX_SENDS
                }
                if (found.isEmpty() && lastSendError != null && sends >= MAX_SENDS) {
                    throw lastSendError
                }
                val raw = try {
                    val received = DatagramPacket(buffer, buffer.size)
                    socket.receive(received)
                    String(received.data, received.offset, received.length, Charsets.UTF_8)
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: IOException) {
                    break
                }
                for (response in SsdpMessages.parseAll(raw)) {
                    if (!SsdpMessages.isMediaRenderer(response.st, response.usn)) continue
                    val key = SsdpMessages.dedupeKey(response)
                    if (!found.containsKey(key)) found[key] = response
                }
            }
        }
        return found.values.toList()
    }

    /** 并发拉取设备描述；失败/超时的设备直接忽略（UI 用「读取设备信息失败」统一提示）。 */
    private suspend fun fetchDescriptions(
        responses: List<SsdpResponse>
    ): List<Pair<SsdpResponse, DeviceDescription>> {
        val candidates = responses
            .distinctBy { it.location.lowercase(Locale.ROOT) }
            .take(MAX_CANDIDATES)
        return coroutineScope {
            candidates.map { response ->
                async(Dispatchers.IO) { response to fetchDescription(response.location) }
            }.awaitAll().mapNotNull { (response, description) ->
                if (description == null) null else response to description
            }
        }
    }

    private fun fetchDescription(location: String): DeviceDescription? {
        return try {
            val request = Request.Builder()
                .url(location)
                .header("User-Agent", USER_AGENT)
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                when {
                    !response.isSuccessful -> null
                    // 正常设备都带 Content-Length：声明超限直接拒绝，连 body 都不读。
                    response.body.contentLength() > MAX_DESCRIPTION_BYTES -> null
                    else -> {
                        // chunked 响应的 contentLength 是 -1（或超限设备谎报长度）：
                        // 流式读到上限就中止，避免 body.string() 把异常设备的整串响应读进内存。
                        val body = response.body
                        val bytes = body.byteStream().use { readLimited(it, MAX_DESCRIPTION_BYTES) }
                        if (bytes == null) {
                            null
                        } else {
                            val charset = body.contentType()?.charset(Charsets.UTF_8)
                                ?: Charsets.UTF_8
                            DeviceDescriptionParser.parse(String(bytes, charset), location)
                        }
                    }
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 最多读 [limit] 字节；超过上限（或异常设备一直不结束）立即返回 null 放弃该设备。
     * 调用方用 use 关闭流，连接随之关闭，不会继续下载剩余内容。
     */
    private fun readLimited(stream: InputStream, limit: Long): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0L
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            total += read
            if (total > limit) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun buildResult(
        descriptions: List<Pair<SsdpResponse, DeviceDescription>>
    ): CastDiscoveryResult {
        val devices = descriptions.mapNotNull { (response, description) ->
            // 没有 AVTransport 的设备（例如纯 MediaServer）不能投。
            val avTransport = description.avTransport ?: return@mapNotNull null
            CastDevice(
                friendlyName = description.friendlyName,
                location = response.location,
                controlUrl = avTransport.controlUrl,
                serviceType = avTransport.serviceType,
                udn = description.udn ?: response.usn,
                modelName = description.modelName,
                manufacturer = description.manufacturer,
                host = hostOf(response.location),
                port = portOf(response.location),
            )
        }.distinctBy { it.controlUrl.lowercase(Locale.ROOT) }
            .sortedBy { it.friendlyName.lowercase(Locale.ROOT) }
        return when {
            devices.isNotEmpty() -> CastDiscoveryResult(devices)
            descriptions.isEmpty() -> CastDiscoveryResult(emptyList(), CastError.DeviceUnreachable)
            else -> CastDiscoveryResult(
                emptyList(),
                CastError.NotSupported(descriptions.first().second.friendlyName)
            )
        }
    }

    private fun hostOf(location: String): String =
        runCatching { URI(location).host.orEmpty() }.getOrDefault("")

    private fun portOf(location: String): Int =
        runCatching { URI(location).port }.getOrDefault(-1)

    /**
     * 申请 Wi-Fi 多播锁。需要 manifest 的 `CHANGE_WIFI_MULTICAST_STATE`；
     * 没有权限 / 非 Wi-Fi 网络时静默降级（SSDP 单播回复在多数 ROM 上仍能收到）。
     */
    // 权限缺失时 runCatching 会降级为不加锁，不是「权限漏声明导致的崩溃」，故显式抑制。
    @SuppressLint("MissingPermission")
    private fun acquireMulticastLock(): WifiManager.MulticastLock? = runCatching {
        val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        wifi?.createMulticastLock(MULTICAST_LOCK_TAG)?.apply {
            setReferenceCounted(false)
            acquire()
        }
    }.getOrNull()

    private fun releaseMulticastLock(lock: WifiManager.MulticastLock?) {
        runCatching { if (lock != null && lock.isHeld) lock.release() }
    }

    companion object {
        const val DEFAULT_SEARCH_TIMEOUT_MS: Long = 5_000L
        private const val MIN_SEARCH_TIMEOUT_MS = 1_000L
        private const val MAX_SEARCH_TIMEOUT_MS = 12_000L
        private const val RECEIVE_SLICE_MS = 200
        private const val MAX_SENDS = 3
        private const val MAX_DEVICES = 20
        private const val MAX_CANDIDATES = 12
        private const val MAX_DATAGRAM_BYTES = 4 * 1024
        private const val MAX_DESCRIPTION_BYTES = 512L * 1024
        private const val MULTICAST_LOCK_TAG = "olfact-dlna"
        private const val USER_AGENT = "Android/olfact UPnP/1.1 DLNADOC/1.50"
    }
}
