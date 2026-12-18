package cn.olfact.app.ui.cast

import java.util.Locale

/** 一条 SSDP 搜索响应里我们需要的字段。 */
data class SsdpResponse(
    val location: String,
    val st: String? = null,
    val usn: String? = null,
    val server: String? = null,
    val cacheMaxAgeSeconds: Long? = null,
)

/**
 * SSDP（UPnP 发现）报文构造与解析。
 *
 * 只做 **M-SEARCH 控制点**：发 `MediaRenderer:1` 搜索、解析 200 响应里的 LOCATION。
 * 不监听 NOTIFY 多播（那需要常驻组播和额外权限），每次投屏现搜现用。
 */
object SsdpMessages {

    const val MULTICAST_ADDRESS: String = "239.255.255.250"
    const val MULTICAST_PORT: Int = 1900
    const val MEDIA_RENDERER_DEVICE_TYPE: String = "urn:schemas-upnp-org:device:MediaRenderer:1"

    /** MX = 允许设备延迟回复的最大秒数；3 秒是控制点常见值。 */
    const val DEFAULT_MX_SECONDS: Int = 3

    private val STATUS_OK = Regex("^HTTP/\\d\\.\\d\\s+200\\b")
    private val MAX_AGE = Regex("max-age\\s*=\\s*(\\d+)", RegexOption.IGNORE_CASE)

    /** 构造 M-SEARCH 请求（CRLF 结尾，最后一个空行不能省）。 */
    fun buildMsearch(
        mx: Int = DEFAULT_MX_SECONDS,
        searchTarget: String = MEDIA_RENDERER_DEVICE_TYPE
    ): String {
        val boundedMx = mx.coerceIn(1, 5)
        val target = searchTarget.ifBlank { MEDIA_RENDERER_DEVICE_TYPE }
        return buildString {
            append("M-SEARCH * HTTP/1.1\r\n")
            append("HOST: ").append(MULTICAST_ADDRESS).append(':').append(MULTICAST_PORT).append("\r\n")
            append("MAN: \"ssdp:discover\"\r\n")
            append("MX: ").append(boundedMx).append("\r\n")
            append("ST: ").append(target).append("\r\n")
            append("\r\n")
        }
    }

    /**
     * 解析一个 UDP 包。返回 null 表示不是「200 的 SSDP 响应」或缺少可用 LOCATION
     * （例如截断包、NOTIFY 包）。
     */
    fun parseResponse(raw: String): SsdpResponse? {
        if (raw.isBlank()) return null
        val lines = raw.replace("\r\n", "\n").split('\n')
        val statusLine = lines.firstOrNull()?.trim().orEmpty()
        if (!statusLine.startsWith("HTTP/", ignoreCase = true)) return null
        if (!STATUS_OK.containsMatchIn(statusLine)) return null
        val headers = HashMap<String, String>(8)
        for (line in lines.drop(1)) {
            val separator = line.indexOf(':')
            if (separator <= 0) continue
            val name = line.substring(0, separator).trim().lowercase(Locale.ROOT)
            val value = line.substring(separator + 1).trim()
            // 个别设备会重复发同一头（例如两个 ST），保留第一个即可。
            if (name.isNotEmpty() && value.isNotEmpty() && !headers.containsKey(name)) {
                headers[name] = value
            }
        }
        val location = headers["location"]?.let(::normalizeLocation) ?: return null
        return SsdpResponse(
            location = location,
            st = headers["st"],
            usn = headers["usn"],
            server = headers["server"],
            cacheMaxAgeSeconds = cacheMaxAge(headers["cache-control"]),
        )
    }

    /** 一个 UDP 包里可能被合并了多条响应；按 `HTTP/` 行切开逐条解析。 */
    fun parseAll(raw: String): List<SsdpResponse> {
        if (raw.isBlank()) return emptyList()
        val blocks = ArrayList<String>(2)
        val current = StringBuilder()
        for (line in raw.replace("\r\n", "\n").split('\n')) {
            if (line.startsWith("HTTP/", ignoreCase = true) && current.isNotEmpty()) {
                blocks += current.toString()
                current.setLength(0)
            }
            current.append(line).append('\n')
        }
        if (current.isNotBlank()) blocks += current.toString()
        return blocks.mapNotNull(::parseResponse)
    }

    /**
     * 响应是否可能来自 MediaRenderer。
     *
     * 严格按 ST 匹配就够了；但少数设备对 `ST: MediaRenderer` 回 `ST: upnp:rootdevice`，
     * 只在 USN 里保留设备类型，所以额外按 USN 兜底。MediaServer 的 USN 不带这个词，不会误判。
     */
    fun isMediaRenderer(st: String?, usn: String?): Boolean {
        if (st?.trim()?.equals(MEDIA_RENDERER_DEVICE_TYPE, ignoreCase = true) == true) return true
        if (st?.contains("mediarenderer", ignoreCase = true) == true) return true
        return usn?.contains("mediarenderer", ignoreCase = true) == true
    }

    /** 去重键：优先 USN 的 UUID 部分（同设备不同 ST 只算一台），否则退回 LOCATION。 */
    fun dedupeKey(response: SsdpResponse): String {
        val udn = response.usn?.substringBefore("::")?.trim()
        if (!udn.isNullOrEmpty()) return udn.lowercase(Locale.ROOT)
        return response.location.lowercase(Locale.ROOT)
    }

    private fun normalizeLocation(value: String): String? {
        val location = value.trim()
        if (location.isEmpty()) return null
        if (!location.startsWith("http://", ignoreCase = true) &&
            !location.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }
        return location
    }

    private fun cacheMaxAge(cacheControl: String?): Long? {
        val raw = cacheControl ?: return null
        return MAX_AGE.find(raw)?.groupValues?.getOrNull(1)?.toLongOrNull()
    }
}
