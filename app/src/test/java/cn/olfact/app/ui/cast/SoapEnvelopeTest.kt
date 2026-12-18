package cn.olfact.app.ui.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** SOAP 报文构造（纯 JVM）。 */
class SoapEnvelopeTest {

    private val serviceType = "urn:schemas-upnp-org:service:AVTransport:1"

    @Test
    fun setAvTransportUriContainsEscapedLocationAndMetadata() {
        val body = SoapEnvelope.setAvTransportUri(
            serviceType = serviceType,
            mediaUrl = "http://example.com/a?x=1&y=2",
            title = "第 1 集 & \"特别版\"",
            mimeType = "video/mp4",
        )
        assertTrue(body.startsWith("<?xml version=\"1.0\" encoding=\"utf-8\"?>"))
        assertTrue(body.contains("<s:Envelope"))
        assertTrue(body.contains("xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\""))
        assertTrue(body.contains("<u:SetAVTransportURI xmlns:u=\"$serviceType\">"))
        assertTrue(body.contains("<InstanceID>0</InstanceID>"))
        assertTrue(body.contains("<CurrentURI>http://example.com/a?x=1&amp;y=2</CurrentURI>"))
        assertTrue(body.contains("<CurrentURIMetaData>"))
        // DIDL-Lite 作为文本节点必须整体转义，不能破坏外层 SOAP 结构。
        assertTrue(body.contains("&lt;DIDL-Lite"))
        // 双层转义是对的：DIDL-Lite 先转义成合法元数据 XML，再作为文本节点整体转义进 SOAP。
        assertTrue(
            body.contains(
                "&lt;dc:title&gt;第 1 集 &amp;amp; &amp;quot;特别版&amp;quot;&lt;/dc:title&gt;"
            )
        )
        assertTrue(body.contains("http-get:*:video/mp4:*"))
        assertTrue(body.endsWith("</s:Envelope>"))
    }

    @Test
    fun emptyTitleProducesEmptyMetadata() {
        val body = SoapEnvelope.setAvTransportUri(
            serviceType = serviceType,
            mediaUrl = "http://example.com/a.mp4",
        )
        assertTrue(body.contains("<CurrentURIMetaData></CurrentURIMetaData>"))
        assertFalse(body.contains("DIDL-Lite"))
    }

    @Test
    fun actionHeaderIsQuotedForStrictRenderers() {
        assertEquals(
            "\"urn:schemas-upnp-org:service:AVTransport:1#Play\"",
            SoapEnvelope.actionHeader(serviceType, "Play")
        )
    }

    @Test
    fun playAndStopUseInstanceZero() {
        val play = SoapEnvelope.play(serviceType)
        assertTrue(play.contains("<u:Play xmlns:u=\"$serviceType\">"))
        assertTrue(play.contains("<InstanceID>0</InstanceID>"))
        assertTrue(play.contains("<Speed>1</Speed>"))

        val stop = SoapEnvelope.stop(serviceType)
        assertTrue(stop.contains("<u:Stop xmlns:u=\"$serviceType\">"))
        assertTrue(stop.contains("<InstanceID>0</InstanceID>"))
        assertFalse(stop.contains("<Speed>"))
    }

    @Test
    fun escapesXmlSpecials() {
        assertEquals(
            "a&amp;b&lt;c&gt;d&quot;e&apos;f",
            SoapEnvelope.escapeXml("a&b<c>d\"e'f")
        )
    }

    @Test
    fun mimeIsInferredFromUrlWhenMissing() {
        val body = SoapEnvelope.setAvTransportUri(
            serviceType = serviceType,
            mediaUrl = "http://example.com/show/episode.m3u8",
            title = "剧集",
        )
        assertTrue(body.contains("http-get:*:application/vnd.apple.mpegurl:*"))
    }
}
