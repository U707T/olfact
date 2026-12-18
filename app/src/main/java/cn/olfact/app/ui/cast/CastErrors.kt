package cn.olfact.app.ui.cast

import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * 投屏失败原因 + 面向用户的中文提示。
 *
 * 投屏失败有很多种（没设备 / 设备不是 MediaRenderer / 网络不通 / HTTP 4xx5xx /
 * UPnP SOAP Fault），弹层必须说清楚是哪一种，用户才知道该换设备还是换网络。
 * 这里把「错误 → 中文文案」做成纯函数，单测直接断言文案，避免判断散落在 UI 里。
 */
sealed class CastError(val userMessage: String) {

    /** 同一 Wi-Fi 下没有收到任何 MediaRenderer 的 SSDP 响应。 */
    object NoDevice : CastError("同一 Wi-Fi 下未发现投屏设备")

    /** 收到了 SSDP 响应，但拉取设备描述失败（设备离线 / 端口被防火墙拦）。 */
    object DeviceUnreachable : CastError("发现了投屏设备，但读取设备信息失败（网络不可达）")

    /** 设备描述里没有 AVTransport 服务，无法作为 DLNA 渲染器投屏。 */
    class NotSupported(val name: String) :
        CastError("「$name」不支持 DLNA 投屏（未提供 AVTransport 控制服务）")

    /** 连接 / 超时等网络错误。 */
    class Network(val detail: String) : CastError("无法连接投屏设备：$detail")

    /** 设备返回了非 2xx，但响应体不是可解析的 SOAP Fault。 */
    class Http(val status: Int, val detail: String? = null) : CastError(
        buildString {
            append("投屏设备返回 HTTP ").append(status)
            if (!detail.isNullOrBlank()) append("：").append(detail)
        }
    )

    /** 设备返回 SOAP Fault（UPnP 错误码），见 [CastErrors.soapReason]。 */
    class Soap(val code: Int?, val detail: String?) : CastError(
        buildString {
            append("设备拒绝了投屏请求")
            if (code != null) append("（错误码 ").append(code).append("）")
            val reason = CastErrors.soapReason(code) ?: detail?.takeIf { it.isNotBlank() }
            if (reason != null) append("：").append(reason)
        }
    )

    /** 媒体地址本身不能投（非 http/https / 空地址）。 */
    class InvalidMedia(val detail: String) : CastError("无法投屏：$detail")

    /** 兜底。 */
    class Unknown(val detail: String) : CastError("投屏失败：$detail")
}

object CastErrors {

    /** SOAP 响应体最多读 64KB，避免异常设备拖住线程。 */
    const val MAX_BODY_CHARS: Int = 64 * 1024

    /** UPnP AVTransport 常见错误码 → 中文解释（原版投屏失败也只给一句原因）。 */
    private val SOAP_REASONS: Map<Int, String> = mapOf(
        401 to "设备不支持该操作",
        402 to "投屏参数不被设备接受",
        501 to "设备执行投屏操作失败",
        701 to "设备当前状态不允许播放",
        702 to "媒体内容为空",
        704 to "设备不支持该媒体格式",
        705 to "设备已被其它操作锁定",
        714 to "设备不支持该媒体格式（MIME 类型被拒绝）",
        715 to "设备正忙",
        716 to "设备找不到媒体资源",
        718 to "媒体地址无效",
        720 to "设备无法处理该请求",
    )

    fun soapReason(code: Int?): String? = code?.let { SOAP_REASONS[it] }

    /** 网络/IO 异常 → 可读文案。 */
    fun fromException(e: Throwable): CastError = when (e) {
        is SocketTimeoutException -> CastError.Network("连接超时，设备可能已关机或不在同一 Wi-Fi")
        is ConnectException -> CastError.Network("设备拒绝连接（端口未开放）")
        is NoRouteToHostException -> CastError.Network("网络不可达")
        is UnknownHostException -> CastError.Network("无法解析设备地址")
        is IOException -> CastError.Network(e.message?.takeIf { it.isNotBlank() } ?: "网络错误")
        else -> CastError.Unknown(e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName)
    }

    /** HTTP 非 2xx → 优先解析 SOAP Fault，其次给 HTTP 状态码。 */
    fun fromHttp(status: Int, body: String?): CastError {
        val fault = parseFault(body)
        if (fault != null) return CastError.Soap(fault.code, fault.description)
        return CastError.Http(status, errorDetail(body))
    }

    data class SoapFault(val code: Int?, val description: String?)

    /**
     * 解析 SOAP Fault：`<errorCode>714</errorCode>` + `<faultstring>`。
     * 只认同时出现 Fault 字样的响应体；否则返回 null（交给 HTTP 状态码兜底）。
     */
    fun parseFault(body: String?): SoapFault? {
        if (body.isNullOrBlank() || !body.contains("fault", ignoreCase = true)) return null
        val code = ERROR_CODE.find(body)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val description = FAULT_STRING.find(body)?.groupValues?.getOrNull(1)?.trim()
            ?.takeIf { it.isNotEmpty() }
        if (code == null && description == null) return null
        return SoapFault(code, description)
    }

    private fun errorDetail(body: String?): String? = body
        ?.take(MAX_BODY_CHARS)
        ?.replace(HTML_TAG, " ")
        ?.trim()
        ?.take(160)
        ?.takeIf { it.isNotEmpty() }

    private val ERROR_CODE = Regex("<errorCode>\\s*(\\d+)\\s*</errorCode>", RegexOption.IGNORE_CASE)
    private val FAULT_STRING = Regex(
        "<faultstring>(.*?)</faultstring>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val HTML_TAG = Regex("<[^>]*>")
}
