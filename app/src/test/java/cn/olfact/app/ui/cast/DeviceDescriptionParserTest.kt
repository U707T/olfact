package cn.olfact.app.ui.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** UPnP 设备描述 XML 解析 / controlURL 解析（纯 JVM）。 */
class DeviceDescriptionParserTest {

    private val rendererXml = """
        <?xml version="1.0"?>
        <root xmlns="urn:schemas-upnp-org:device-1-0">
          <specVersion><major>1</major><minor>0</minor></specVersion>
          <device>
            <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
            <friendlyName>客厅电视</friendlyName>
            <manufacturer>Example</manufacturer>
            <modelName>TV-X1</modelName>
            <UDN>uuid:renderer-1</UDN>
            <serviceList>
              <service>
                <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                <serviceId>urn:upnp-org:serviceId:AVTransport</serviceId>
                <controlURL>/AVTransport/control</controlURL>
                <eventSubURL>/AVTransport/event</eventSubURL>
                <SCPDURL>/AVTransport/scpd.xml</SCPDURL>
              </service>
            </serviceList>
          </device>
        </root>
    """.trimIndent()

    @Test
    fun parsesRendererAndAvTransportControlUrl() {
        val description = DeviceDescriptionParser.parse(
            rendererXml,
            "http://192.168.1.20:49152/description.xml"
        )
        assertNotNull(description)
        description!!
        assertEquals("客厅电视", description.friendlyName)
        assertEquals("Example", description.manufacturer)
        assertEquals("TV-X1", description.modelName)
        assertEquals("uuid:renderer-1", description.udn)
        assertTrue(description.isMediaRenderer)
        val avTransport = description.avTransport
        assertNotNull(avTransport)
        assertEquals(
            "urn:schemas-upnp-org:service:AVTransport:1",
            avTransport!!.serviceType
        )
        assertEquals(
            "http://192.168.1.20:49152/AVTransport/control",
            avTransport.controlUrl
        )
    }

    @Test
    fun resolvesRelativeAndAbsoluteControlUrls() {
        val base = "http://192.168.1.20:49152/description.xml"
        assertEquals(
            "http://192.168.1.20:49152/AVTransport/control",
            DeviceDescriptionParser.resolveUrl(base, "/AVTransport/control")
        )
        assertEquals(
            "http://192.168.1.20:49152/sub/control",
            DeviceDescriptionParser.resolveUrl(base, "sub/control")
        )
        assertEquals(
            "http://192.168.1.20:8080/c",
            DeviceDescriptionParser.resolveUrl(base, "http://192.168.1.20:8080/c")
        )
        assertEquals(
            base,
            DeviceDescriptionParser.resolveUrl(base, "   ")
        )
    }

    @Test
    fun mediaServerIsParsedButHasNoAvTransport() {
        val serverXml = """
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <device>
                <deviceType>urn:schemas-upnp-org:device:MediaServer:1</deviceType>
                <friendlyName>NAS</friendlyName>
              </device>
            </root>
        """.trimIndent()
        val description = DeviceDescriptionParser.parse(serverXml, "http://192.168.1.9/desc.xml")
        assertNotNull(description)
        description!!
        assertNull(description.avTransport)
        assertFalse(description.isMediaRenderer)
        assertEquals("NAS", description.friendlyName)
    }

    @Test
    fun friendlyNameFallsBackToModelOrUdn() {
        val xml = """
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <device>
                <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
                <modelName>Box-2</modelName>
                <UDN>uuid:xyz</UDN>
              </device>
            </root>
        """.trimIndent()
        val description = DeviceDescriptionParser.parse(xml, "http://192.168.1.9/desc.xml")
        assertEquals("Box-2", description!!.friendlyName)
    }

    @Test
    fun rejectsDoctypeAndBrokenXml() {
        assertNull(
            DeviceDescriptionParser.parse(
                "<!DOCTYPE root [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><root>&x;</root>",
                "http://192.168.1.2/desc.xml"
            )
        )
        assertNull(DeviceDescriptionParser.parse("<root><device>", "http://192.168.1.2/desc.xml"))
        assertNull(DeviceDescriptionParser.parse("", "http://192.168.1.2/desc.xml"))
        assertNull(
            DeviceDescriptionParser.parse(
                "<root xmlns=\"urn:schemas-upnp-org:device-1-0\"></root>",
                "http://192.168.1.2/desc.xml"
            )
        )
    }

    @Test
    fun acceptsPrefixedNamespace() {
        val prefixed = """
            <d:root xmlns:d="urn:schemas-upnp-org:device-1-0">
              <d:device>
                <d:deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</d:deviceType>
                <d:friendlyName>书房盒子</d:friendlyName>
                <d:serviceList>
                  <d:service>
                    <d:serviceType>urn:schemas-upnp-org:service:AVTransport:1</d:serviceType>
                    <d:controlURL>http://192.168.1.30:1234/ctl</d:controlURL>
                  </d:service>
                </d:serviceList>
              </d:device>
            </d:root>
        """.trimIndent()
        val description = DeviceDescriptionParser.parse(prefixed, "http://192.168.1.30:1234/d.xml")
        assertNotNull(description)
        description!!
        assertEquals("书房盒子", description.friendlyName)
        assertEquals("http://192.168.1.30:1234/ctl", description.avTransport!!.controlUrl)
    }
}
