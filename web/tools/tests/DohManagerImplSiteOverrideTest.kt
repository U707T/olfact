package cn.olfact.web.doh

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * 站点级 DoH 覆盖在 [DohManagerImpl] 真实 RoutingDns/DohDns 上的生效回归。
 *
 * 用本机 HTTP DoH 替身（真实 `DohDns` + `DohTransport` + `UpstreamPool` 全链路）返回
 * `192.0.2.7`；系统 DNS 路径只用 `localhost`（稳定解析到回环地址），两者结果可区分，
 * 不依赖外网。“本站直连”（override=false）必须走系统 DNS 且不产生 DoH 查询；
 * “本站加密”（override=true）必须走 DoH；null 时跟随全局模式与粘性。
 *
 * 需要 `android.content.Context` 替身，因此放在 `web/tools/tests/`，只由 test-web.ps1 运行。
 */
class DohManagerImplSiteOverrideTest {

    private lateinit var server: ServerSocket
    private lateinit var acceptThread: Thread
    private lateinit var upstream: DohUpstream
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var manager: DohManagerImpl? = null
    private val dohQueries = AtomicInteger()
    private val dohIp = InetAddress.getByAddress(byteArrayOf(192.toByte(), 0, 2, 7))

    @Before
    fun setUp() {
        // 不用 com.sun.net.httpserver：本测试只由 test-web.ps1 运行，但 ServerSocket 在任何
        // JVM / Android 单测类路径都可用，和仓库其它轻量 HTTP 替身保持一致。
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        acceptThread = thread(isDaemon = true, name = "doh-manager-test-server") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                runCatching { serve(socket) }
            }
        }
        upstream = DohUpstream(
            id = "local-test",
            label = "本地测试 DoH",
            url = "http://127.0.0.1:${server.localPort}/dns-query",
            region = DohUpstream.Region.DOMESTIC,
            supportsEcs = false,
            bootstrap = listOf("127.0.0.1")
        )
    }

    @After
    fun tearDown() {
        manager?.stop()
        manager = null
        scope.cancel()
        runCatching { server.close() }
        acceptThread.join(1_000)
    }

    /** 极简 HTTP/1.1 DoH 服务：读取一个 POST 请求体，返回 A=192.0.2.7 的 DNS 报文。 */
    private fun serve(socket: Socket) {
        socket.use { client ->
            client.soTimeout = 10_000
            val input = BufferedInputStream(client.getInputStream())
            val head = readHeaders(input) ?: return
            val lines = String(head, Charsets.ISO_8859_1).split("\r\n").filter { it.isNotEmpty() }
            val length = lines.drop(1)
                .firstOrNull { it.startsWith("content-length:", ignoreCase = true) }
                ?.substringAfter(':')
                ?.trim()
                ?.toIntOrNull() ?: 0
            val query = if (length > 0) input.readNBytes(length) else ByteArray(0)
            if (query.size < 4) return
            val type = ((query[query.size - 4].toInt() and 0xFF) shl 8) or
                (query[query.size - 3].toInt() and 0xFF)
            dohQueries.incrementAndGet()
            val body = answer(query, type)
            val header = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: application/dns-message\r\n" +
                "Content-Length: ${body.size}\r\n" +
                "Connection: close\r\n\r\n"
            client.getOutputStream().apply {
                write(header.toByteArray(Charsets.ISO_8859_1))
                write(body)
                flush()
            }
        }
    }

    private fun readHeaders(input: InputStream): ByteArray? {
        val buffer = ByteArrayOutputStream(512)
        val tail = IntArray(4) { -1 }
        while (true) {
            val byte = input.read()
            if (byte < 0) return if (buffer.size() == 0) null else buffer.toByteArray()
            buffer.write(byte)
            tail[0] = tail[1]
            tail[1] = tail[2]
            tail[2] = tail[3]
            tail[3] = byte
            if (tail[0] == '\r'.code && tail[1] == '\n'.code &&
                tail[2] == '\r'.code && tail[3] == '\n'.code
            ) {
                return buffer.toByteArray()
            }
            if (buffer.size() > 64 * 1024) return null
        }
    }

    /** 构造一个只返回 A=192.0.2.7 的 DNS 响应；测试只查询 A（enableIpv6=false）。 */
    private fun answer(query: ByteArray, type: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val writer = DataOutputStream(output)
        writer.write(query.copyOfRange(0, 2))
        writer.writeShort(0x8180)
        writer.writeShort(1)
        writer.writeShort(if (type == DnsMessage.TYPE_A) 1 else 0)
        writer.writeInt(0)
        writer.write(query.copyOfRange(12, query.size))
        if (type == DnsMessage.TYPE_A) {
            writer.writeShort(0xC00C)
            writer.writeShort(DnsMessage.TYPE_A)
            writer.writeShort(1)
            writer.writeInt(300)
            writer.writeShort(dohIp.address.size)
            writer.write(dohIp.address)
        }
        return output.toByteArray()
    }

    private fun startManager(
        mode: DohMode,
        rules: DnsRules,
        sticky: SessionSticky = SessionSticky(),
        override: (String) -> Boolean? = { null }
    ): DohManagerImpl {
        val created = DohManagerImpl(
            Context(),
            scope = scope,
            sticky = sticky,
            upstreamRaceStarter = {},
            tunnelSelfCheck = { _, _ -> false },
            nanoTime = { 0L }
        )
        created.setSiteDohOverride(override)
        created.start(
            DohConfig(
                enabled = true,
                mode = mode,
                rules = rules,
                useProxy = false,
                customOnly = true,
                customUpstreams = listOf(upstream),
                enableIpv6 = false,
                timeoutMs = 2_000L
            )
        )
        manager = created
        return created
    }

    private fun routing(manager: DohManagerImpl): okhttp3.Dns =
        requireNotNull(manager.appDns()) { "manager 启动后必须提供 appDns" }

    private fun assertDoh(manager: DohManagerImpl, host: String) {
        val addresses = routing(manager).lookup(host)
        assertEquals("$host 应走本地 DoH", listOf(dohIp), addresses)
    }

    private fun assertSystem(manager: DohManagerImpl, host: String) {
        val addresses = routing(manager).lookup(host)
        assertTrue("$host 应走系统 DNS：$addresses", addresses.isNotEmpty() && addresses.all { it.isLoopbackAddress })
        assertFalse("$host 不应返回 DoH 地址：$addresses", addresses.any { it == dohIp })
    }

    @Test
    fun `SMART mode honors site override true false and null on the real routing dns`() {
        var override: Boolean? = false
        val manager = startManager(DohMode.SMART, DnsRules.parse("", DohMode.SMART)) { host ->
            if (host == "localhost") override else null
        }

        // false：即使 SMART 默认把 localhost 判给 DoH，也必须直连系统 DNS。
        assertSystem(manager, "localhost")
        assertEquals("显式直连不应发出 DoH 查询", 0, dohQueries.get())

        // null：跟随全局规则，SMART 下非国内域名走 DoH。
        override = null
        assertDoh(manager, "localhost")
        assertEquals(1, dohQueries.get())

        // true：强制 DoH（命中缓存，不重复查询）。
        override = true
        assertDoh(manager, "localhost")
        assertEquals(1, dohQueries.get())
    }

    @Test
    fun `ONLY_LISTED mode honors site override on the real routing dns`() {
        var override: Boolean? = null
        val manager = startManager(
            DohMode.ONLY_LISTED,
            DnsRules.parse("+.localhost", DohMode.ONLY_LISTED)
        ) { host -> if (host == "localhost") override else null }

        // null + 规则命中 → DoH。
        assertDoh(manager, "localhost")
        assertEquals(1, dohQueries.get())

        // false 优先于“仅指定”规则。
        override = false
        assertSystem(manager, "localhost")
        assertEquals("直接模式不得新增 DoH 查询", 1, dohQueries.get())

        // true 强制加密。
        override = true
        assertDoh(manager, "localhost")
    }

    @Test
    fun `EXCLUDE_LISTED mode honors site override on the real routing dns`() {
        var override: Boolean? = null
        val manager = startManager(
            DohMode.EXCLUDE_LISTED,
            DnsRules.parse("localhost", DohMode.EXCLUDE_LISTED)
        ) { host -> if (host == "localhost") override else null }

        // null + 被排除 → 系统 DNS；未被排除的域名仍走 DoH。
        assertSystem(manager, "localhost")
        assertEquals(0, dohQueries.get())
        assertDoh(manager, "resolver.example")
        assertEquals(1, dohQueries.get())

        // true 覆盖“仅排除”规则。
        override = true
        assertDoh(manager, "localhost")

        // false 再次回到系统 DNS。
        override = false
        assertSystem(manager, "localhost")
    }

    @Test
    fun `override installed after start applies to the same routing instance`() {
        val manager = startManager(DohMode.ONLY_LISTED, DnsRules.parse("", DohMode.ONLY_LISTED))

        // 未安装覆盖：ONLY_LISTED 未命中 → 系统 DNS。
        assertSystem(manager, "localhost")
        assertEquals(0, dohQueries.get())

        manager.setSiteDohOverride { host -> if (host == "localhost") true else null }
        assertDoh(manager, "localhost")
        assertEquals(1, dohQueries.get())

        manager.setSiteDohOverride { host -> if (host == "localhost") false else null }
        assertSystem(manager, "localhost")
        assertEquals("切回直连不应再触发 DoH 查询", 1, dohQueries.get())
    }

    @Test
    fun `ONLY_LISTED sticky forces doh but site override false still wins`() {
        val sticky = SessionSticky()
        var override: Boolean? = null
        val manager = startManager(
            DohMode.ONLY_LISTED,
            DnsRules.parse("", DohMode.ONLY_LISTED),
            sticky = sticky
        ) { host -> if (host == "localhost") override else null }

        // start() 会清空粘性，按真实流程在启动后登记当前文档。
        sticky.onMainFrame("tab-1", "localhost", useDoh = true)
        assertTrue(sticky.isStickyHost("localhost"))

        // null：粘性强制走 DoH（ONLY_LISTED 下未命中规则）。
        assertDoh(manager, "localhost")
        assertEquals(1, dohQueries.get())

        // false：站点显式直连优先于粘性；即使系统缓存已有也不得回退到 DoH 缓存。
        override = false
        assertSystem(manager, "localhost")
        assertEquals(1, dohQueries.get())

        // true：显式加密再次走 DoH。
        override = true
        assertDoh(manager, "localhost")
    }

    @Test
    fun `EXCLUDE_LISTED sticky cannot revive an excluded host and site override true wins`() {
        val sticky = SessionSticky()
        var override: Boolean? = null
        val manager = startManager(
            DohMode.EXCLUDE_LISTED,
            DnsRules.parse("localhost", DohMode.EXCLUDE_LISTED),
            sticky = sticky
        ) { host -> if (host == "localhost") override else null }

        sticky.onMainFrame("tab-1", "localhost", useDoh = true)
        assertTrue(sticky.isStickyHost("localhost"))

        // null：粘性不能越过“仅排除”的排除规则。
        assertSystem(manager, "localhost")
        assertEquals(0, dohQueries.get())

        // true：站点显式加密覆盖排除与粘性。
        override = true
        assertDoh(manager, "localhost")

        // false：直连。
        override = false
        assertSystem(manager, "localhost")
    }

    @Test
    fun `default startup routes linux do hb unsnow and hb lafi doh under every mode`() {
        val priorityHosts = listOf(
            "linux.do", "cdn.linux.do", "a.b.linux.do",
            "hb.unsnow.org", "sub.hb.unsnow.org",
            "hb.lafi.sh", "sub.hb.lafi.sh"
        )
        for (mode in listOf(DohMode.SMART, DohMode.ONLY_LISTED, DohMode.EXCLUDE_LISTED)) {
            manager?.stop()
            manager = null
            val current = startManager(mode, DnsRules.builtin(mode))
            assertEquals(mode, current.rules().mode)
            assertTrue(current.status().running)
            for (host in priorityHosts) {
                assertDoh(current, host)
            }
            assertTrue(
                "默认保障应体现在 explain：${current.explain("cdn.linux.do")}",
                current.explain("cdn.linux.do").contains("默认保障")
            )
        }
    }

    @Test
    fun `plain default config starts in smart mode with priority hosts on doh`() {
        val created = DohManagerImpl(
            Context(),
            scope = scope,
            upstreamRaceStarter = {},
            tunnelSelfCheck = { _, _ -> false },
            nanoTime = { 0L }
        )
        manager = created
        created.start(
            DohConfig(
                useProxy = false,
                customOnly = true,
                customUpstreams = listOf(upstream),
                enableIpv6 = false
            )
        )

        assertEquals("默认模式应保持 SMART", DohMode.SMART, created.rules().mode)
        assertTrue(created.status().running)
        assertTrue(created.rules().contains("hb.unsnow.org"))
        assertTrue(created.rules().contains("hb.lafi.sh"))
        assertTrue(created.rules().contains("linux.do"))

        assertDoh(created, "linux.do")
        assertDoh(created, "cdn.linux.do")
        assertDoh(created, "hb.unsnow.org")
        assertDoh(created, "hb.lafi.sh")
        assertTrue(created.explain("sub.hb.lafi.sh").contains("默认保障"))
    }
}
