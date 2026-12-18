package cn.olfact.app.ui.cast

/**
 * UPnP AVTransport 的 SOAP 报文构造（纯 JVM，单测直接断言报文内容）。
 *
 * 投屏最小动作是两步：`SetAVTransportURI`（告诉电视播哪个地址）+ `Play`
 * （让电视真的开始放）。`Stop` 用于「停止投屏」。
 */
object SoapEnvelope {

    const val ACTION_SET_AV_TRANSPORT_URI: String = "SetAVTransportURI"
    const val ACTION_PLAY: String = "Play"
    const val ACTION_STOP: String = "Stop"
    const val ACTION_GET_TRANSPORT_INFO: String = "GetTransportInfo"

    /** SOAPACTION 头的值：带引号的 `"serviceType#Action"`（部分设备严格校验引号）。 */
    fun actionHeader(serviceType: String, action: String): String = "\"$serviceType#$action\""

    /**
     * `SetAVTransportURI`。
     *
     * [title] 为空时 `CurrentURIMetaData` 留空（兼容性最好）；给了标题就带一份
     * DIDL-Lite 元数据（部分电视没有它会拒绝播放或显示"未知媒体"）。
     */
    fun setAvTransportUri(
        serviceType: String,
        mediaUrl: String,
        title: String? = null,
        mimeType: String? = null,
    ): String {
        // 元数据本身是 XML，作为文本节点要塞进 CurrentURIMetaData，所以整体再转义一次。
        val metadata = if (title.isNullOrBlank()) "" else escapeXml(buildDidl(title, mediaUrl, mimeType))
        val body = buildString {
            append("<u:SetAVTransportURI xmlns:u=\"").append(serviceType).append("\">")
            append("<InstanceID>0</InstanceID>")
            append("<CurrentURI>").append(escapeXml(mediaUrl)).append("</CurrentURI>")
            append("<CurrentURIMetaData>").append(metadata).append("</CurrentURIMetaData>")
            append("</u:SetAVTransportURI>")
        }
        return envelope(body)
    }

    fun play(serviceType: String): String = envelope(
        "<u:Play xmlns:u=\"$serviceType\">" +
            "<InstanceID>0</InstanceID><Speed>1</Speed></u:Play>"
    )

    fun stop(serviceType: String): String = envelope(
        "<u:Stop xmlns:u=\"$serviceType\"><InstanceID>0</InstanceID></u:Stop>"
    )

    fun getTransportInfo(serviceType: String): String = envelope(
        "<u:GetTransportInfo xmlns:u=\"$serviceType\"><InstanceID>0</InstanceID></u:GetTransportInfo>"
    )

    private fun envelope(body: String): String =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
            "<s:Body>" + body + "</s:Body></s:Envelope>"

    private fun buildDidl(title: String, mediaUrl: String, mimeType: String?): String {
        val mime = mimeType?.trim()?.takeIf { it.isNotEmpty() }
            ?: CastMedia.mimeFromUrl(mediaUrl)
            ?: "video/mp4"
        return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
            "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
            "<item id=\"0\" parentID=\"-1\" restricted=\"1\">" +
            "<dc:title>" + escapeXml(title) + "</dc:title>" +
            "<upnp:class>object.item.videoItem</upnp:class>" +
            "<res protocolInfo=\"http-get:*:" + mime + ":*\">" + escapeXml(mediaUrl) + "</res>" +
            "</item></DIDL-Lite>"
    }

    /** XML 文本/属性转义：`&` 必须最先替换。 */
    fun escapeXml(value: String): String = buildString {
        for (ch in value) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }
}
