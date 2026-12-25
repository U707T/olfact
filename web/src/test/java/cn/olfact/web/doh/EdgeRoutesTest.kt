package cn.olfact.web.doh

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class EdgeRoutesTest {

    private val sample = """
        {
          "generated": 1000, "serial": 7, "ttl": 600, "max_stale": 3600,
          "routes": [
            {"name":"linux.do","wildcard":true,
             "v4":["172.67.207.26","172.64.229.195","not-an-ip"],
             "v6":["2606:4700:4403::d2e8:b9c2","2a06:98c1:3100::a531:16c7"],
             "ech":"AEX+test","ttl":600},
            {"name":"cdn.linux.do","wildcard":false,"v4":["104.21.0.5"],"ttl":600},
            {"name":"ldstatic.com","wildcard":true,"v4":["188.114.96.1"],"ttl":600},
            {"name":"notlinux.do","wildcard":false,"v4":["104.21.0.9"]},
            {"name":"bad.example","wildcard":true,"v4":["999.1.1.1","hostname.example"]}
          ]
        }
    """.trimIndent()

    @Test
    fun `Linux host coverage is exact and does not cover lookalikes`() {
        assertTrue(LinuxDoHosts.matches("linux.do"))
        assertTrue(LinuxDoHosts.matches("CDN.Linux.Do."))
        assertTrue(LinuxDoHosts.matches("a.b.linux.do"))
        // 加速只覆盖 linux.do 主域与子域：静态资源域/挑战域仍走普通 DoH 分流。
        assertFalse(LinuxDoHosts.matches("ldstatic.com"))
        assertFalse(LinuxDoHosts.matches("cdn.ldstatic.com"))
        assertFalse(LinuxDoHosts.matches("challenges.cloudflare.com"))
        assertFalse(LinuxDoHosts.matches("notlinux.do"))
        assertFalse(LinuxDoHosts.matches("linux.do.evil"))
        assertFalse(LinuxDoHosts.matches(".linux.do"))
        assertFalse(LinuxDoHosts.matches("a..linux.do"))
        assertFalse(LinuxDoHosts.matches("example.com"))
    }

    @Test
    fun `route table picks exact and wildcard routes with longest suffix`() {
        val table = EdgeRouteTable.parse(sample)!!
        assertEquals("linux.do", table.routeFor("linux.do")?.name)
        assertEquals("linux.do", table.routeFor("connect.linux.do")?.name)
        assertEquals("cdn.linux.do", table.routeFor("cdn.linux.do")?.name)
        assertEquals("ldstatic.com", table.routeFor("cdn.ldstatic.com")?.name)
        assertNull(table.routeFor("notlinux.do.evil"))
        assertTrue(table.routes.first { it.name == "linux.do" }.v4.all { it != "not-an-ip" })
    }

    @Test
    fun `route addresses stay in one family and preserve table order`() {
        val table = EdgeRouteTable.parse(sample)!!
        val v4 = table.addressesFor("connect.linux.do", preferIpv6 = false)!!
        assertEquals(listOf("172.67.207.26", "172.64.229.195"), v4.map { it.hostAddress })
        val v6 = table.addressesFor("connect.linux.do", preferIpv6 = true)!!
        assertEquals(2, v6.size)
        assertTrue(v6.all { it.address.size == 16 })
        val onlyV4 = table.addressesFor("cdn.linux.do", preferIpv6 = true)!!
        assertEquals(listOf("104.21.0.5"), onlyV4.map { it.hostAddress })
        assertNull(table.addressesFor("example.com", preferIpv6 = true))
    }

    @Test
    fun `table freshness honors ttl and max stale`() {
        val table = EdgeRouteTable.parse(sample)!!
        assertTrue(table.isFresh(1599))
        assertFalse(table.isFresh(1601))
        assertTrue(table.isUsable(5200))
        assertFalse(table.isUsable(5201))
    }

    @Test
    fun `malformed or empty route tables are rejected`() {
        assertNull(EdgeRouteTable.parse("not json"))
        assertNull(EdgeRouteTable.parse("{}"))
        assertNull(EdgeRouteTable.parse("""{"generated":1,"routes":[{"name":"x","v4":["hostname"]}]}"""))
    }

    @Test
    fun `route IP literals reject out-of-range IPv4 without name resolution`() {
        assertNull(EdgeRouteTable.parseIpLiteral("256.1.2.3"))
        assertNull(EdgeRouteTable.parseIpLiteral("999.1.1.1"))
        assertNull(EdgeRouteTable.parseIpLiteral("1.2.3"))
        assertNull(EdgeRouteTable.parseIpLiteral("1.2.3.256"))
        assertNull(EdgeRouteTable.parseIpLiteral("1.2.3.-4"))
        assertNull(EdgeRouteTable.parseIpLiteral("01.2.3.4"))
        assertNotNull(EdgeRouteTable.parseIpLiteral("1.2.3.4"))
        assertNotNull(EdgeRouteTable.parseIpLiteral("2606:4700:4403::d2e8:b9c2"))
    }

    @Test
    fun `route client fetches and parses a table from plain http test server`() {
        val server = ServerSocket(0)
        val body = sample.toByteArray()
        val done = CountDownLatch(1)
        val worker = Thread {
            try {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val headers = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                        "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().apply {
                        write(headers.toByteArray())
                        write(body)
                        flush()
                    }
                }
            } finally {
                done.countDown()
            }
        }.apply { isDaemon = true; start() }
        try {
            val table = CfluxRouteClient(bootstrapIps = emptyList(), timeoutMs = 2_000).fetch(
                "http://127.0.0.1:${server.localPort}/v1/routes"
            )
            assertNotNull(table)
            assertEquals(7L, table.serial)
            assertTrue(done.await(2, TimeUnit.SECONDS))
        } finally {
            server.close()
            worker.join(2_000)
        }
    }

    @Test
    fun `default rules prefer DoH for linux hosts but explicit exclusion still wins`() {
        val builtin = DnsRules.builtin(DohMode.SMART)
        assertTrue(builtin.useDoh("linux.do"))
        assertTrue(builtin.useDoh("cdn.ldstatic.com"))
        val excluded = DnsRules.of(DohMode.EXCLUDE_LISTED).plus("linux.do")
        assertFalse(linuxAccelerationAllowed(excluded, "cdn.linux.do"))
        assertTrue(linuxAccelerationAllowed(excluded, "example.com"))
        assertTrue(linuxAccelerationAllowed(DnsRules.of(DohMode.SMART), "linux.do"))
    }
}

class LinuxDoAcceleratorTest {

    private val tableJson = """
        {"generated":1000,"serial":1,"ttl":600,"max_stale":3600,"routes":[
          {"name":"linux.do","wildcard":true,
           "v4":["172.67.207.26","172.64.229.195"],
           "v6":["2606:4700:4403::d2e8:b9c2"]},
          {"name":"ldstatic.com","wildcard":true,"v4":["188.114.96.1"]}
        ]}
    """.trimIndent()

    @Test
    fun `fetched table pins linux subdomains to one preferred family`() = runBlocking {
        var calls = 0
        val accelerator = LinuxDoAccelerator(
            enabled = true, preferIpv6 = true, scope = this, now = { 1000L },
            fetcher = { _, _, _ -> calls++; EdgeRouteTable.parse(tableJson) }
        )
        accelerator.refresh(force = true)?.join()
        val main = accelerator.lookup("connect.linux.do")!!
        assertEquals(1, calls)
        // IPv6 hostAddress 的压缩/展开形式随 JDK/Android 实现而异，比较地址本身而非显示文本。
        assertEquals(listOf(InetAddress.getByName("2606:4700:4403::d2e8:b9c2")), main)
        // 范围收紧到 linux.do 子域：路由表里的 ldstatic 不再被这条加速链路接管。
        assertNull(accelerator.lookup("cdn.ldstatic.com"))
        assertTrue(accelerator.activeFor("linux.do"))
        assertTrue(accelerator.status().ready)
        assertEquals(2, accelerator.status().routeCount)
        assertNull(accelerator.lookup("example.com"))
        accelerator.stop()
    }

    @Test
    fun `failed refresh leaves accelerator inactive and exposes error`() = runBlocking {
        val accelerator = LinuxDoAccelerator(
            enabled = true, preferIpv6 = false, scope = this, now = { 1000L },
            fetcher = { _, _, _ -> error("network unavailable") }
        )
        accelerator.refresh(force = true)?.join()
        assertNull(accelerator.lookup("linux.do"))
        assertFalse(accelerator.status().ready)
        assertEquals("network unavailable", accelerator.status().lastError)
        accelerator.stop()
    }

    @Test
    fun `disabled accelerator never fetches or routes`() = runBlocking {
        var calls = 0
        val accelerator = LinuxDoAccelerator(
            enabled = false, preferIpv6 = false, scope = this, now = { 1000L },
            fetcher = { _, _, _ -> calls++; EdgeRouteTable.parse(tableJson) }
        )
        assertNull(accelerator.refresh(force = true))
        assertNull(accelerator.lookup("linux.do"))
        assertEquals(0, calls)
        assertEquals("未启用", if (!accelerator.status().enabled) "未启用" else "")
    }
}
