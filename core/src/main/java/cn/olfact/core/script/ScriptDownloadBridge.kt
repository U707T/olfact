package cn.olfact.core.script

import cn.olfact.core.api.DownloadCenter
import cn.olfact.core.b4.B4Log
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * `GM_download` 的参数校验与入队。
 *
 * 与 [GmBridge] 分开是为了纯 JVM 可测：桥只负责把页面来的 JSON 交给这里，
 * 真实下载中心由 [ScriptPlatform] 在运行时取，单测直接传一个假实现。
 *
 * 约定：返回 **null 表示已入队**，否则返回给 `onerror` 的中文错误文案——
 * 页面侧永远拿到字符串而不是异常（GM_download 是脚本调用的，抛异常会打断脚本）。
 */
object ScriptDownloadBridge {

    data class Request(
        val url: String,
        val name: String?,
        val pageUrl: String,
        val referer: String,
        val headers: Map<String, String>
    )

    sealed interface ParseResult {
        data class Ok(val request: Request) : ParseResult
        data class Error(val message: String) : ParseResult
    }

    private val json = Json { ignoreUnknownKeys = true }
    private const val MAX_NAME_LENGTH = 120
    private const val MAX_HEADERS = 40
    private const val TAG = "GmDownload"

    /**
     * 解析页面传来的 details。
     *
     * 支持 `url` / `name` / `pageUrl` / `referer` / `headers`；只接受 http(s) 直链：
     * blob/data 地址在 WebView 之外取不到内容，交给下载中心只会得到一条永远失败的队列项。
     */
    fun parse(detailsJson: String, fallbackPageUrl: String = ""): ParseResult {
        val element = runCatching { json.parseToJsonElement(detailsJson) }.getOrNull()
            ?: return ParseResult.Error("GM_download 参数不是合法的 JSON")
        val details = element as? JsonObject
            ?: return ParseResult.Error("GM_download 参数必须是对象")

        val url = details["url"]?.stringValue()?.trim().orEmpty()
        if (url.isEmpty()) return ParseResult.Error("GM_download 缺少 url")
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return ParseResult.Error("GM_download 只支持 http/https 直链")
        }
        val name = sanitizeName(details["name"]?.stringValue())
        val pageUrl = validUrlOrEmpty(details["pageUrl"]?.stringValue())
        val referer = validUrlOrEmpty(details["referer"]?.stringValue())
            ?: pageUrl
            ?: fallbackPageUrl
        return ParseResult.Ok(
            Request(
                url = url,
                name = name,
                pageUrl = pageUrl ?: fallbackPageUrl,
                referer = referer,
                headers = parseHeaders(details["headers"])
            )
        )
    }

    /**
     * 解析并入队。返回 null = 成功；否则是错误文案（页面侧 `onerror({error})`）。
     * [center] 为 null 表示下载服务未接入 → 返回错误字符串，不抛异常。
     */
    fun enqueueFromJson(detailsJson: String, center: DownloadCenter?, fallbackPageUrl: String = ""): String? {
        val parsed = parse(detailsJson, fallbackPageUrl)
        if (parsed is ParseResult.Error) return parsed.message
        return enqueue((parsed as ParseResult.Ok).request, center)
    }

    /** 已解析的请求直接入队；返回 null = 成功，否则是错误文案。不抛异常。 */
    fun enqueue(request: Request, center: DownloadCenter?): String? {
        if (center == null) return "下载服务未接入：当前版本无法保存文件"
        return try {
            center.enqueue(
                url = request.url,
                name = request.name,
                pageUrl = request.pageUrl,
                referer = request.referer,
                headers = request.headers
            )
            B4Log.d(TAG, "GM_download 已入队：${request.url}")
            null
        } catch (t: Throwable) {
            B4Log.w(TAG, "GM_download 入队失败：${request.url}", t)
            "下载入队失败：${t.message ?: t.javaClass.simpleName}"
        }
    }

    /** 文件名只保留最后一段，去掉路径与控制字符，防止当成目录写到下载目录外面。 */
    fun sanitizeName(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        val last = text.substringAfterLast('/').substringAfterLast('\\')
        val cleaned = last.filterNot { it < ' ' || it == '\u007f' }.trim()
        if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") return null
        return cleaned.take(MAX_NAME_LENGTH)
    }

    private fun parseHeaders(element: JsonElement?): Map<String, String> {
        val obj = element as? JsonObject ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for ((key, value) in obj) {
            if (out.size >= MAX_HEADERS) break
            if (key.isBlank()) continue
            if (value is JsonNull) continue
            val primitive = value as? JsonPrimitive ?: continue
            if (!primitive.isString) continue
            val text = primitive.contentOrNull ?: continue
            if (text.length > 2048) continue
            out[key] = text
        }
        return out
    }

    private fun validUrlOrEmpty(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text.any { it.isWhitespace() }) return null
        val lower = text.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        return text
    }

    private fun JsonElement?.stringValue(): String? = (this as? JsonPrimitive)?.contentOrNull
}
