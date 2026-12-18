package cn.olfact.app.ui.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SSDP M-SEARCH 报文构造 / 响应解析 / 去重（纯 JVM）。 */
class SsdpMessagesTest {

    @Test
    fun msearchContainsUpnpRequirements() {
        val request = SsdpMessages.buildMsearch()
        val lines = request.split("\r\n")
        assertEquals("M-SEARCH * HTTP/1.1", lines[0])
        assertTrue(lines.contains("HOST: 239.255.255.250:1900"))
        assertTrue(lines.contains("MAN: \"ssdp:discover\""))
        assertTrue(lines.contains("MX: 3"))
        assertTrue(lines.contains("ST: urn:schemas-upnp-org:device:MediaRenderer:1"))
        assertTrue(request.endsWith("\r\n\r\n"))
    }

    @Test
    fun msearchMxIsClampedToSafeRange() {
        assertEquals(
            "MX: 1",
            SsdpMessages.buildMsearch(mx = -3).split("\r\n").first { it.startsWith("MX:") }
        )
        assertEquals(
            "MX: 5",
            SsdpMessages.buildMsearch(mx = 99).split("\r\n").first { it.startsWith("MX:") }
        )
    }

    @Test
    fun parsesMediaRendererResponse() {
        val raw = "HTTP/1.1 200 OK\r\n" +
            "CACHE-CONTROL: max-age=1800\r\n" +
            "EXT:\r\n" +
            "LOCATION: http://192.168.1.20:49152/description.xml\r\n" +
            "SERVER: Linux/3.14 UPnP/1.0 FooRenderer/1.0\r\n" +
            "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n" +
            "USN: uuid:1234::urn:schemas-upnp-org:device:MediaRenderer:1\r\n" +
            "\r\n"
        val parsed = SsdpMessages.parseResponse(raw)
        assertNotNull(parsed)
        parsed!!
        assertEquals("http://192.168.1.20:49152/description.xml", parsed.location)
        assertEquals("urn:schemas-upnp-org:device:MediaRenderer:1", parsed.st)
        assertEquals("uuid:1234::urn:schemas-upnp-org:device:MediaRenderer:1", parsed.usn)
        assertEquals(1800L, parsed.cacheMaxAgeSeconds ?: -1L)
        assertTrue(SsdpMessages.isMediaRenderer(parsed.st, parsed.usn))
    }

    @Test
    fun rejectsNon200AndMissingOrNonHttpLocation() {
        assertNull(
            SsdpMessages.parseResponse(
                "NOTIFY * HTTP/1.1\r\nLOCATION: http://x/y\r\n\r\n"
            )
        )
        assertNull(
            SsdpMessages.parseResponse(
                "HTTP/1.1 404 Not Found\r\nLOCATION: http://x/y\r\n\r\n"
            )
        )
        assertNull(SsdpMessages.parseResponse("HTTP/1.1 200 OK\r\nST: x\r\n\r\n"))
        assertNull(
            SsdpMessages.parseResponse(
                "HTTP/1.1 200 OK\r\nLOCATION: ftp://192.168.1.2/desc.xml\r\n\r\n"
            )
        )
        assertNull(SsdpMessages.parseResponse(""))
    }

    @Test
    fun acceptsRootDeviceStWhenUsnSaysRenderer() {
        val raw = "HTTP/1.1 200 OK\r\nLOCATION: http://192.168.1.20/dmr.xml\r\n" +
            "ST: upnp:rootdevice\r\n" +
            "USN: uuid:abc::urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n"
        val parsed = SsdpMessages.parseResponse(raw)
        assertNotNull(parsed)
        assertTrue(SsdpMessages.isMediaRenderer(parsed!!.st, parsed.usn))
        // MediaServer（媒体服务器）不是投屏设备。
        assertFalse(
            SsdpMessages.isMediaRenderer(
                "urn:schemas-upnp-org:device:MediaServer:1",
                "uuid:abc::urn:schemas-upnp-org:device:MediaServer:1"
            )
        )
    }

    @Test
    fun dedupeKeyUsesUdnAcrossSearchTargets() {
        val rootDevice = SsdpResponse(
            location = "http://192.168.1.20/a.xml",
            st = "upnp:rootdevice",
            usn = "uuid:dev1::upnp:rootdevice"
        )
        val renderer = SsdpResponse(
            location = "http://192.168.1.20/b.xml",
            st = SsdpMessages.MEDIA_RENDERER_DEVICE_TYPE,
            usn = "uuid:dev1::urn:schemas-upnp-org:device:MediaRenderer:1"
        )
        assertEquals(SsdpMessages.dedupeKey(rootDevice), SsdpMessages.dedupeKey(renderer))
        assertEquals("uuid:dev1", SsdpMessages.dedupeKey(rootDevice))
        // 没有 USN 时退回 LOCATION。
        assertEquals(
            "http://192.168.1.20/c.xml",
            SsdpMessages.dedupeKey(SsdpResponse(location = "http://192.168.1.20/c.xml"))
        )
    }

    @Test
    fun parseAllHandlesMergedDatagrams() {
        val merged = "HTTP/1.1 200 OK\r\nLOCATION: http://192.168.1.20/a.xml\r\n\r\n" +
            "HTTP/1.1 200 OK\r\nLOCATION: http://192.168.1.20/b.xml\r\n\r\n"
        val all = SsdpMessages.parseAll(merged)
        assertEquals(2, all.size)
        assertEquals("http://192.168.1.20/a.xml", all[0].location)
        assertEquals("http://192.168.1.20/b.xml", all[1].location)
        assertTrue(SsdpMessages.parseAll("").isEmpty())
    }
}
