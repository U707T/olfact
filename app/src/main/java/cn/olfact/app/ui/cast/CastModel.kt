package cn.olfact.app.ui.cast

import java.util.Locale

/**
 * DLNA 投屏（最小可用）的数据模型。
 *
 * 本文件与 [SsdpMessages] / [DeviceDescriptionParser] / [SoapEnvelope] / [CastErrors]
 * 刻意**不引用 android.***：SSDP 报文、设备描述 XML、SOAP 报文、错误映射都做成纯 JVM
 * 逻辑，单测直接跑（`app/src/test/java/cn/olfact/app/ui/cast/`）。Android 侧只负责
 * UDP 收发（[SsdpDiscovery]）、HTTP 调用（[DlnaClient]）和弹层（[CastDialog]）。
 */

/** 一台已解析出 AVTransport 控制地址的 DLNA MediaRenderer。 */
data class CastDevice(
    val friendlyName: String,
    val location: String,
    val controlUrl: String,
    val serviceType: String,
    val udn: String? = null,
    val modelName: String? = null,
    val manufacturer: String? = null,
    /** 设备描述里 LOCATION 的 IP；解析失败时为空串（只影响副标题显示）。 */
    val host: String = "",
    /** LOCATION 的端口；-1 表示默认端口。 */
    val port: Int = -1,
) {
    /** 弹层副标题里的地址：`IP[:端口]`。 */
    val addressLabel: String
        get() = when {
            host.isBlank() -> location.substringAfter("://").substringBefore('/')
            port > 0 -> "$host:$port"
            else -> host
        }

    val typeLabel: String get() = "DLNA 投屏"
}

/** 一次搜索的结果：成功时 [error] 为 null；没有设备时 [devices] 为空且 [error] 说明原因。 */
data class CastDiscoveryResult(
    val devices: List<CastDevice>,
    val error: CastError? = null,
)

/** 一次投屏 / 停止投屏调用的结果。 */
sealed class CastResult {
    object Success : CastResult()

    data class Failure(val error: CastError) : CastResult()
}

/**
 * 媒体直链小工具。
 *
 * MIME 只用于 DIDL-Lite 元数据，猜错不影响「能不能投」；不引 android 的 MimeTypeMap，
 * 便于纯 JVM 单测。
 */
object CastMedia {

    fun isSupportedUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true)

    /** 按 URL 后缀猜 MIME；未知返回 null（调用方会用 `video/mp4` 兜底）。 */
    fun mimeFromUrl(url: String): String? {
        val path = url.substringBefore('#').substringBefore('?')
        val name = path.substringAfterLast('/')
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (extension) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "avi" -> "video/x-msvideo"
            "mov" -> "video/quicktime"
            "ts", "m2ts" -> "video/mp2t"
            "m3u8" -> "application/vnd.apple.mpegurl"
            "mp3" -> "audio/mpeg"
            "m4a", "aac" -> "audio/mp4"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "ogg", "oga" -> "audio/ogg"
            else -> null
        }
    }
}
