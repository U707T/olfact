package cn.olfact.app.ui.cast

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.IOException
import java.io.StringReader
import java.net.URI
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/** 设备描述里的 AVTransport 服务（投屏只需要 controlURL + serviceType）。 */
data class AvTransportService(
    val serviceType: String,
    val controlUrl: String,
)

/** 从设备描述 XML 里抽出来的字段。 */
data class DeviceDescription(
    val friendlyName: String,
    val manufacturer: String? = null,
    val modelName: String? = null,
    val udn: String? = null,
    val deviceType: String? = null,
    val avTransport: AvTransportService? = null,
) {
    val isMediaRenderer: Boolean
        get() = deviceType?.contains("mediarenderer", ignoreCase = true) == true
}

/**
 * UPnP 设备描述（LOCATION 指向的 XML）解析。
 *
 * 纯 JVM：用 JDK 自带的 DOM 解析器（Android 内置同一套 javax.xml）。
 * 设备描述来自局域网里的任意设备，属于不可信输入：
 * - 拒绝 DOCTYPE / 外部实体（避免 XXE），限制 XML 大小；
 * - 任何解析异常都返回 null，由调用方按「设备信息不可用」处理，不把异常抛给 UI。
 */
object DeviceDescriptionParser {

    const val AV_TRANSPORT_PREFIX: String = "urn:schemas-upnp-org:service:AVTransport:"

    private const val MAX_XML_CHARS = 512 * 1024

    fun parse(xml: String, baseUrl: String): DeviceDescription? {
        val text = xml.trim()
        if (text.isEmpty() || text.length > MAX_XML_CHARS) return null
        // 正常的 UPnP 设备描述不需要 DTD；出现 DOCTYPE 一律不解析。
        if (text.contains("<!DOCTYPE", ignoreCase = true)) return null
        val document = parseDocument(text) ?: return null
        val device = firstElement(document, "device") ?: return null
        val friendlyName = childText(device, "friendlyName")
            ?: childText(device, "modelName")
            ?: childText(device, "UDN")
            ?: "未知投屏设备"
        return DeviceDescription(
            friendlyName = friendlyName,
            manufacturer = childText(device, "manufacturer"),
            modelName = childText(device, "modelName"),
            udn = childText(device, "UDN"),
            deviceType = childText(device, "deviceType"),
            avTransport = findAvTransport(document, baseUrl),
        )
    }

    /**
     * 把 controlURL 解析成绝对地址。设备可能给 `/control`、`control` 或完整 URL，
     * 标准做法是以设备描述 URL（LOCATION）为基准 resolve。
     */
    fun resolveUrl(baseUrl: String, reference: String): String {
        val ref = reference.trim()
        if (ref.isEmpty()) return baseUrl.trim()
        if (ref.startsWith("http://", ignoreCase = true) ||
            ref.startsWith("https://", ignoreCase = true)
        ) {
            return ref
        }
        return try {
            URI(baseUrl.trim()).resolve(ref).toString()
        } catch (_: Exception) {
            // 少数设备的 controlURL 带空格等非法字符，URI.resolve 会抛异常：手工拼。
            val base = baseUrl.trim()
            val host = base.substringAfter("://", "").substringBefore('/')
            if (ref.startsWith("/")) {
                val scheme = base.substringBefore("://", "http")
                if (host.isEmpty()) ref else "$scheme://$host$ref"
            } else {
                val directory = base.substringBeforeLast('/')
                if (directory.isEmpty()) ref else "$directory/${ref.trimStart('/')}"
            }
        }
    }

    private fun parseDocument(text: String): Document? = try {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching { isExpandEntityReferences = false }
        }
        val builder = factory.newDocumentBuilder()
        // 双保险：即使上面的 feature 在某个 ROM 上不支持，实体解析器也拒绝外部资源。
        builder.setEntityResolver { _, _ -> throw IOException("设备描述不允许外部实体") }
        // 默认 ErrorHandler 会往 stderr 打 "[Fatal Error]"；设备描述坏掉是常态，
        // 静默抛给下面的 catch 即可，别污染日志。
        builder.setErrorHandler(object : org.xml.sax.ErrorHandler {
            override fun warning(exception: org.xml.sax.SAXParseException) = Unit
            override fun error(exception: org.xml.sax.SAXParseException) {
                throw exception
            }

            override fun fatalError(exception: org.xml.sax.SAXParseException) {
                throw exception
            }
        })
        builder.parse(InputSource(StringReader(text)))
    } catch (_: Exception) {
        null
    }

    private fun findAvTransport(document: Document, baseUrl: String): AvTransportService? {
        val services = document.getElementsByTagNameNS("*", "service")
        for (index in 0 until services.length) {
            val service = services.item(index) as? Element ?: continue
            val serviceType = childText(service, "serviceType") ?: continue
            if (!serviceType.startsWith(AV_TRANSPORT_PREFIX, ignoreCase = true)) continue
            val controlUrl = childText(service, "controlURL") ?: continue
            return AvTransportService(serviceType, resolveUrl(baseUrl, controlUrl))
        }
        return null
    }

    private fun firstElement(document: Document, localName: String): Element? =
        document.getElementsByTagNameNS("*", localName).item(0) as? Element

    private fun childText(parent: Element, localName: String): String? {
        val children = parent.childNodes
        for (index in 0 until children.length) {
            val node = children.item(index)
            if (node.nodeType != Node.ELEMENT_NODE) continue
            val element = node as? Element ?: continue
            val name = element.localName ?: element.nodeName.substringAfter(':', element.nodeName)
            if (!name.equals(localName, ignoreCase = true)) continue
            val value = element.textContent?.trim()
            if (!value.isNullOrEmpty()) return value
        }
        return null
    }
}
