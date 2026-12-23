package cn.olfact.web.doh

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Application interceptor supplies DNS wire responses; no network or system DNS is used. */
class DohDnsTest {
    private val resolvers = ArrayList<DohDns>()
    private val requests = AtomicInteger()
    private val fallbackCalls = AtomicInteger()
    private val upstream = DohUpstream("test", "test", "https://resolver.test/dns-query", DohUpstream.Region.FOREIGN, false, emptyList())
    private val ipv4 = byteArrayOf(192.toByte(), 0, 2, 8)
    private val ipv6 = ByteArray(16).apply { this[0] = 0x20; this[1] = 1; this[15] = 8 }

    @After fun close() = resolvers.forEach { it.shutdown() }

    private fun transport(answer: (ByteArray, Int) -> ByteArray): DohTransport {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val query = Buffer().also { chain.request().body!!.writeTo(it) }.readByteArray()
            val type = ((query[query.size - 4].toInt() and 255) shl 8) or (query[query.size - 3].toInt() and 255)
            requests.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(answer(query, type).toResponseBody()).build()
        }.build()
        return DohTransport(client, 5_000)
    }

    private fun dns(
        transport: DohTransport,
        config: DohConfig = DohConfig(),
        cache: DnsCache = DnsCache(),
        workerPool: ExecutorService? = null,
        pool: UpstreamPool = UpstreamPool(transport, listOf(upstream))
    ): DohDns = DohDns(pool, transport, cache, DohStats(), { config },
        object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                fallbackCalls.incrementAndGet()
                return listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 9)))
            }
        }, workerPool).also { resolvers += it }

    /** DNS 查询报文头后是 QNAME；测试用它区分正在阻塞的 host。 */
    private fun qname(query: ByteArray): String {
        val labels = ArrayList<String>()
        var index = 12
        while (index < query.size) {
            val length = query[index].toInt() and 255
            if (length == 0) break
            if (index + 1 + length > query.size) break
            labels += String(query, index + 1, length, Charsets.US_ASCII)
            index += 1 + length
        }
        return labels.joinToString(".").lowercase()
    }

    private fun response(query: ByteArray, type: Int, data: ByteArray?, cname: Boolean = false, flags: Int = 0x8180): ByteArray {
        val output = ByteArrayOutputStream()
        val writer = DataOutputStream(output)
        writer.write(query.copyOfRange(0, 2))
        writer.writeShort(flags)
        writer.writeShort(1)
        writer.writeShort((if (data != null) 1 else 0) + (if (cname) 1 else 0))
        writer.writeInt(0)
        writer.write(query.copyOfRange(12, query.size))
        if (cname) {
            writer.writeShort(0xc00c); writer.writeShort(5); writer.writeShort(1)
            writer.writeInt(60); writer.writeShort(2); writer.writeShort(0xc00c)
        }
        if (data != null) {
            writer.writeShort(0xc00c); writer.writeShort(type); writer.writeShort(1)
            writer.writeInt(300); writer.writeShort(data.size); writer.write(data)
        }
        return output.toByteArray()
    }

    @Test fun `CNAME before addresses preserves both families on cold and warm lookup`() {
        val dns = dns(transport { query, type -> response(query, type, if (type == 1) ipv4 else ipv6, cname = true) })
        val expected = setOf(InetAddress.getByAddress(ipv4), InetAddress.getByAddress(ipv6))
        assertEquals(expected, dns.lookup("cdn.example").toSet())
        assertEquals(expected, dns.lookup("cdn.example").toSet())
        assertEquals(2, requests.get())
        assertEquals(0, fallbackCalls.get())
    }

    @Test fun `IPv6 only answer is cached together with A NODATA`() {
        val dns = dns(transport { query, type -> response(query, type, if (type == 28) ipv6 else null) })
        assertEquals(listOf(InetAddress.getByAddress(ipv6)), dns.lookup("ipv6.example"))
        assertEquals(listOf(InetAddress.getByAddress(ipv6)), dns.lookup("ipv6.example"))
        assertEquals(2, requests.get())
    }

    @Test fun `CNAME TTL limits the address cache lifetime`() {
        var now = 0L
        val cache = DnsCache(clock = { now }, minTtlMs = 0)
        val dns = dns(transport { query, type -> response(query, type, ipv4, cname = true) }, DohConfig(enableIpv6 = false), cache)
        dns.lookup("cdn.example")
        now = 60_001
        dns.lookup("cdn.example")
        assertEquals(2, requests.get())
    }

    @Test fun `failed AAAA does not discard successful A`() {
        val dns = dns(transport { query, type ->
            if (type == 28) throw IOException("v6 unavailable")
            response(query, type, ipv4)
        })
        assertEquals(listOf(InetAddress.getByAddress(ipv4)), dns.lookup("ipv4.example"))
        assertEquals(0, fallbackCalls.get())
    }

    @Test fun `NODATA fallback remains usable on later lookups`() {
        val dns = dns(transport { query, type -> response(query, type, null) })
        dns.lookup("split.example")
        dns.lookup("split.example")
        assertEquals(2, fallbackCalls.get())
    }

    @Test fun `NXDOMAIN is negatively cached without system fallback`() {
        val dns = dns(transport { query, type -> response(query, type, null, flags = 0x8183) })
        repeat(2) { assertThrows(UnknownHostException::class.java) { dns.lookup("missing.example") } }
        assertEquals(2, requests.get())
        assertEquals(0, fallbackCalls.get())
    }

    @Test fun `domain errors fall back without degrading the upstream for unrelated hosts`() {
        val transport = transport { query, type ->
            when (qname(query)) {
                "nodata.example" -> response(query, type, null)
                "servfail.example" -> response(query, type, null, flags = 0x8182)
                "offline.example" -> throw IOException("offline")
                else -> response(query, type, ipv4)
            }
        }
        val pool = UpstreamPool(transport, listOf(upstream))
        val dns = dns(transport, DohConfig(enableIpv6 = false), pool = pool)
        for (host in listOf("nodata.example", "servfail.example", "a".repeat(64) + ".example")) {
            repeat(3) {
                assertEquals("127.0.0.9", dns.lookup(host).single().hostAddress)
                assertEquals(0, pool.consecutiveFailures(upstream))
            }
        }
        assertEquals(9, fallbackCalls.get())
        dns.lookup("offline.example")
        assertEquals(1, pool.consecutiveFailures(upstream))
        assertEquals(listOf(InetAddress.getByAddress(ipv4)), dns.lookup("healthy.example"))
        assertEquals(0, pool.consecutiveFailures(upstream))
    }

    @Test fun `old clients fall back after shutdown`() {
        val dns = dns(transport { _, _ -> fail("closed resolver must not query"); byteArrayOf() })
        dns.shutdown()
        assertEquals("127.0.0.9", dns.lookup("after.example").single().hostAddress)
    }

    @Test fun `shutdown closes the worker executor`() {
        val workerPool = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "doh-test-owned-pool").apply { isDaemon = true }
        }
        val dns = dns(
            transport { _, _ -> fail("shutdown resolver must not query"); byteArrayOf() },
            workerPool = workerPool
        )
        dns.shutdown()
        assertTrue(workerPool.isShutdown)
        assertTrue(workerPool.awaitTermination(1, TimeUnit.SECONDS))
    }

    @Test(timeout = 5_000) fun `both address families share one deadline and unfinished tasks are interrupted`() {
        val finished = CountDownLatch(2)
        val dns = dns(transport { _, _ ->
            try { CountDownLatch(1).await(); byteArrayOf() } finally { finished.countDown() }
        }, DohConfig(timeoutMs = 300))
        val start = System.nanoTime()
        dns.lookup("slow.example")
        val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
        assertTrue("lookup took ${elapsed}ms", elapsed < 1_900)
        assertTrue("query tasks not cancelled", finished.await(500, TimeUnit.MILLISECONDS))
        assertEquals(1, fallbackCalls.get())
    }

    @Test(timeout = 5_000)
    fun `fast IPv4 suppresses repeated slow AAAA briefly then retries without a negative answer`() {
        var now = 0L
        val cache = DnsCache(clock = { now })
        val release = CountDownLatch(1)
        val v6Started = CountDownLatch(1)
        val dns = dns(transport { query, type ->
            if (type == 28) {
                v6Started.countDown()
                release.await(5, TimeUnit.SECONDS)
                response(query, type, ipv6)
            } else {
                response(query, type, ipv4)
            }
        }, DohConfig(timeoutMs = 2_500), cache)
        val start = System.nanoTime()
        assertEquals(listOf(InetAddress.getByAddress(ipv4)), dns.lookup("fast-v4.example"))
        val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
        assertTrue("fast A waited for hung AAAA: ${elapsed}ms", elapsed < 1_000)
        assertTrue(v6Started.await(1, TimeUnit.SECONDS))
        assertEquals(DnsCache.Lookup.Miss, cache.lookup(DnsCache.PREFIX_DOH, "fast-v4.example", DnsMessage.TYPE_AAAA))
        now = 1_999L
        repeat(10) { assertEquals(listOf(InetAddress.getByAddress(ipv4)), dns.lookup("fast-v4.example")) }
        assertEquals(2, requests.get())
        release.countDown()
        now = 2_000L
        assertEquals(listOf(InetAddress.getByAddress(ipv4), InetAddress.getByAddress(ipv6)), dns.lookup("fast-v4.example"))
        assertEquals(3, requests.get())
    }

    @Test(timeout = 5_000)
    fun `cached A returns immediately even when missing AAAA is queued or slow`() {
        val release = CountDownLatch(1)
        val cache = DnsCache(clock = { 1_000L })
        cache.put(DnsCache.PREFIX_DOH, "cached-a.example", DnsMessage.TYPE_A, listOf(InetAddress.getByAddress(ipv4)), 300)
        val dns = dns(transport { query, type ->
            if (type == 28) {
                release.await(5, TimeUnit.SECONDS)
                response(query, type, ipv6)
            } else {
                fail("A should be served from cache")
                byteArrayOf()
            }
        }, DohConfig(timeoutMs = 2_500), cache)
        val start = System.nanoTime()
        try {
            assertEquals(listOf(InetAddress.getByAddress(ipv4)), dns.lookup("cached-a.example"))
            val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            assertTrue("cached address waited for fresh AAAA: ${elapsed}ms", elapsed < 500)
            assertEquals(1, requests.get())
        } finally {
            release.countDown()
        }
    }

    @Test(timeout = 15_000)
    fun `blocked lookups for two hosts do not starve a third host`() {
        val blockedHosts = setOf("first.example", "second.example")
        val blockedStarted = CountDownLatch(4)
        val release = CountDownLatch(1)
        val dns = dns(transport { query, type ->
            if (qname(query) in blockedHosts) {
                blockedStarted.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
            response(query, type, if (type == 1) ipv4 else ipv6)
        }, DohConfig(timeoutMs = 1_500))

        val results = ConcurrentHashMap<String, List<InetAddress>>()
        val workers = listOf("first.example", "second.example").map { host ->
            thread(isDaemon = true, name = "doh-test-blocked-$host") {
                results[host] = dns.lookup(host)
            }
        }
        try {
            assertTrue("first two hosts did not occupy worker threads", blockedStarted.await(3, TimeUnit.SECONDS))
            // 前两个 host 的 4 个查询仍阻塞；线程池若只有 4 个线程，这个 host 会先排队到期限耗尽。
            val third = dns.lookup("third.example")
            assertEquals(
                setOf(InetAddress.getByAddress(ipv4), InetAddress.getByAddress(ipv6)),
                third.toSet()
            )
            assertEquals("third host fell back to system DNS", 0, fallbackCalls.get())
        } finally {
            release.countDown()
            workers.forEach { it.join(3_000) }
        }
        assertTrue(workers.none { it.isAlive })
        assertEquals(setOf("first.example", "second.example"), results.keys)
        assertEquals(0, fallbackCalls.get())
    }

    @Test(timeout = 15_000)
    fun `queued host gets a full deadline once its query actually starts`() {
        // 只有两个工作线程：第二个 host 的 A/AAAA 必须等第一个 host 的查询超时释放线程。
        val tinyPool = Executors.newFixedThreadPool(2) { runnable ->
            Thread(runnable, "doh-test-tiny-pool").apply { isDaemon = true }
        }
        val blockedStarted = CountDownLatch(2)
        val dns = dns(transport { query, type ->
            if (qname(query) == "blocked.example") {
                blockedStarted.countDown()
                CountDownLatch(1).await()
            }
            response(query, type, if (type == 1) ipv4 else ipv6)
        }, DohConfig(timeoutMs = 200), workerPool = tinyPool)

        val blocked = thread(isDaemon = true, name = "doh-test-blocked") {
            dns.lookup("blocked.example")
        }
        try {
            assertTrue(blockedStarted.await(3, TimeUnit.SECONDS))
            // 在队列里等待第一个 host 的整个期限；如果期限从提交时算，这里会被误判超时。
            val queued = dns.lookup("queued.example")
            assertEquals(
                setOf(InetAddress.getByAddress(ipv4), InetAddress.getByAddress(ipv6)),
                queued.toSet()
            )
        } finally {
            blocked.join(3_000)
        }
        assertFalse(blocked.isAlive)
        assertEquals("only the genuinely blocked lookup may fall back", 1, fallbackCalls.get())
    }

    @Test fun `cache clear during lookup discards the late DoH result`() {
        val cache = DnsCache()
        val dns = dns(transport { query, type ->
            cache.clear()
            response(query, type, ipv4)
        }, DohConfig(enableIpv6 = false), cache)
        dns.lookup("late.example")
        assertEquals(0, cache.size())
        dns.lookup("late.example")
        assertEquals(2, requests.get())
    }

    @Test fun `transport rejects truncated messages even when they contain addresses`() {
        val transport = transport { query, type -> response(query, type, ipv4, flags = 0x8380) }
        assertThrows(IOException::class.java) { transport.query(upstream, "a.example", 1) }
    }

    @Test fun `transport bounds DNS response size`() {
        val transport = transport { _, _ -> ByteArray(65_536) }
        assertThrows(IOException::class.java) { transport.query(upstream, "a.example", 1) }
    }
}
