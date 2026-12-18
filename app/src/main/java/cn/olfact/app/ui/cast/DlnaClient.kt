package cn.olfact.app.ui.cast

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 投屏期间用的 OkHttp 客户端：超时必须短，别让一台离线的电视把弹层卡住。
 * 发现阶段（[SsdpDiscovery]）用的超时更短，会显式传更小的值。
 */
internal fun castHttpClient(
    connectMillis: Long = 3_000L,
    readMillis: Long = 5_000L,
): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(connectMillis, TimeUnit.MILLISECONDS)
    .readTimeout(readMillis, TimeUnit.MILLISECONDS)
    .writeTimeout(readMillis, TimeUnit.MILLISECONDS)
    .followRedirects(true)
    .build()

/**
 * DLNA 投屏的最小客户端：`AVTransport:1#SetAVTransportURI` + `Play`（+ `Stop`）。
 *
 * 只投「http/https 直链」：电视自己去拉这个地址，手机端的 Cookie/Referer 带不过去；
 * 防盗链地址即使投上去电视也没画面，这一点在 [CastDialog] 里明确说明，不伪造"万能投屏"。
 * 所有失败都转成 [CastError]，调用方拿到的永远是可读文案而不是异常。
 */
class DlnaClient(private val client: OkHttpClient = castHttpClient()) {

    /** 完整投屏动作：先设置 URI，成功后再 Play（两步都 2xx 才算成功）。 */
    fun cast(
        device: CastDevice,
        mediaUrl: String,
        title: String? = null,
        mimeType: String? = null,
    ): CastResult {
        if (!CastMedia.isSupportedUrl(mediaUrl)) {
            return CastResult.Failure(CastError.InvalidMedia("媒体地址必须是 http/https 直链"))
        }
        val setResult = setAvTransportUri(device, mediaUrl, title, mimeType)
        if (setResult is CastResult.Failure) return setResult
        return play(device)
    }

    fun setAvTransportUri(
        device: CastDevice,
        mediaUrl: String,
        title: String?,
        mimeType: String?,
    ): CastResult = call(
        device = device,
        action = SoapEnvelope.ACTION_SET_AV_TRANSPORT_URI,
        body = SoapEnvelope.setAvTransportUri(device.serviceType, mediaUrl, title, mimeType),
    )

    fun play(device: CastDevice): CastResult =
        call(device, SoapEnvelope.ACTION_PLAY, SoapEnvelope.play(device.serviceType))

    fun stop(device: CastDevice): CastResult =
        call(device, SoapEnvelope.ACTION_STOP, SoapEnvelope.stop(device.serviceType))

    private fun call(device: CastDevice, action: String, body: String): CastResult {
        val request = try {
            Request.Builder()
                .url(device.controlUrl)
                .header("SOAPACTION", SoapEnvelope.actionHeader(device.serviceType, action))
                .header("Content-Type", SOAP_CONTENT_TYPE)
                .header("User-Agent", USER_AGENT)
                .post(body.toRequestBody(SOAP_MEDIA_TYPE))
                .build()
        } catch (_: IllegalArgumentException) {
            return CastResult.Failure(CastError.InvalidMedia("投屏设备的控制地址无效"))
        }
        return try {
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    CastResult.Success
                } else {
                    CastResult.Failure(CastErrors.fromHttp(response.code, readBody(response.body.string())))
                }
            }
        } catch (e: IOException) {
            CastResult.Failure(CastErrors.fromException(e))
        } catch (e: Exception) {
            // 不把任何异常抛给 UI：投屏失败必须是可读文案。
            CastResult.Failure(CastErrors.fromException(e))
        }
    }

    private fun readBody(body: String): String? =
        body.take(CastErrors.MAX_BODY_CHARS).takeIf { it.isNotBlank() }

    private companion object {
        const val SOAP_CONTENT_TYPE: String = "text/xml; charset=\"utf-8\""
        const val USER_AGENT: String = "Android/olfact UPnP/1.1 DLNADOC/1.50"
        val SOAP_MEDIA_TYPE = "text/xml; charset=\"utf-8\"".toMediaType()
    }
}
