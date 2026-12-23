package cn.olfact.web.doh

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * 隧道端到端：本地起一个 echo 服务，隧道只允许连它，验证
 * 1) CONNECT 握手返回 200 并双向透传；2) 明文 GET 被改写成 origin-form。
 */
class TunnelProxyTest {

    private lateinit var echo: ServerSocket
    private lateinit var tunnel: TunnelProxy

    @Before
    fun setUp() {
        echo = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            while (!echo.isClosed) {
                val client = runCatching { echo.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    client.use { socket ->
                        val input = socket.getInputStream()
                        val output = socket.getOutputStream()
                        val buffer = ByteArray(4096)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            output.flush()
                        }
                    }
                }
            }
        }
        tunnel = TunnelProxy(
            resolver = { listOf(InetAddress.getLoopbackAddress()) },
            allowedPorts = setOf(echo.localPort),
            connectTimeoutMs = 2_000,
            idleTimeoutMs = 5_000
        )
    }

    @After
    fun tearDown() {
        tunnel.stop()
        runCatching { echo.close() }
    }

    @Test(timeout = 15_000)
    fun `CONNECT 建隧道并双向透传`() {
        val port = tunnel.start(0)
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 2_000)
            socket.soTimeout = 5_000
            socket.getOutputStream().apply {
                write("CONNECT example.com:${echo.localPort} HTTP/1.1\r\nHost: example.com\r\n\r\n".toByteArray())
                flush()
            }
            val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
            val statusLine = reader.readLine()
            assertTrue("实际响应：$statusLine", statusLine.contains("200"))

            socket.getOutputStream().apply {
                write("ping".toByteArray())
                flush()
            }
            val echoed = ByteArray(4)
            var read = 0
            while (read < 4) {
                val n = socket.getInputStream().read(echoed, read, 4 - read)
                if (n < 0) break
                read += n
            }
            assertEquals("ping", String(echoed, 0, read))
        }
        assertEquals(1L, tunnel.stats().connections)
    }

    @Test(timeout = 15_000)
    fun `非白名单端口被拒绝`() {
        val port = tunnel.start(0)
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 2_000)
            socket.soTimeout = 5_000
            socket.getOutputStream().apply {
                write("CONNECT example.com:8443 HTTP/1.1\r\n\r\n".toByteArray())
                flush()
            }
            val statusLine = BufferedReader(InputStreamReader(socket.getInputStream())).readLine()
            assertTrue("实际响应：$statusLine", statusLine.contains("403"))
        }
    }

    @Test(timeout = 5_000)
    fun `stop closes clients still waiting for request headers`() {
        val port = tunnel.start()
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 2_000
            socket.getOutputStream().write("CONNECT example.com".toByteArray())
            val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(1)
            while (tunnel.stats().connections == 0L && System.nanoTime() < deadline) Thread.yield()
            assertTrue(tunnel.stats().connections > 0)
            tunnel.stop()
            assertEquals(-1, socket.getInputStream().read())
        }
    }

    @Test(timeout = 5_000)
    fun `CONNECT IPv6 literal is passed to resolver without brackets`() {
        val hosts = java.util.concurrent.LinkedBlockingQueue<String>()
        tunnel = TunnelProxy(resolver = { hosts.add(it); listOf(InetAddress.getLoopbackAddress()) }, allowedPorts = setOf(echo.localPort))
        val port = tunnel.start()
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 2_000
            socket.getOutputStream().write("CONNECT [2001:db8::1]:${echo.localPort} HTTP/1.1\r\n\r\n".toByteArray())
            assertTrue(socket.getInputStream().bufferedReader().readLine().contains("200"))
            assertEquals("2001:db8::1", hosts.poll(1, java.util.concurrent.TimeUnit.SECONDS))
        }
    }

    @Test(timeout = 5_000)
    fun `invalid CONNECT port does not silently become 443`() {
        val port = tunnel.start()
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 2_000
            socket.getOutputStream().write("CONNECT example.com:invalid HTTP/1.1\r\n\r\n".toByteArray())
            assertTrue(socket.getInputStream().bufferedReader().readLine().contains("400"))
        }
    }

    @Test(timeout = 5_000)
    fun `plain PATCH keeps method path and body`() {
        val port = tunnel.start()
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 2_000
            socket.getOutputStream().write(("PATCH http://example.com:${echo.localPort}/item?x=1 HTTP/1.1\r\n" +
                "Host: example.com\r\nContent-Length: 4\r\n\r\ndata").toByteArray())
            val reader = socket.getInputStream().bufferedReader()
            assertEquals("PATCH /item?x=1 HTTP/1.1", reader.readLine())
            while (reader.readLine().orEmpty().isNotEmpty()) { }
            val body = CharArray(4)
            var read = 0
            while (read < body.size) {
                val n = reader.read(body, read, body.size - read)
                if (n < 0) break
                read += n
            }
            assertEquals("data", String(body, 0, read))
        }
    }

    @Test(timeout = 15_000)
    fun `明文 GET 改写成 origin-form`() {
        val port = tunnel.start(0)
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 2_000)
            socket.soTimeout = 5_000
            socket.getOutputStream().apply {
                write(
                    ("GET http://example.com:${echo.localPort}/a/b?c=1 HTTP/1.1\r\n" +
                        "Host: example.com\r\n" +
                        "Proxy-Connection: keep-alive\r\n\r\n").toByteArray()
                )
                flush()
            }
            val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
            val requestLine = reader.readLine()
            assertEquals("GET /a/b?c=1 HTTP/1.1", requestLine)
        }
    }

    @Test(timeout = 15_000)
    fun `upload activity keeps tunnel alive while origin waits for full request body`() {
        val origin = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val expectedUpload = 12
        val received = java.util.concurrent.CountDownLatch(1)
        thread(isDaemon = true) {
            origin.accept().use { socket ->
                val buffer = ByteArray(expectedUpload)
                var count = 0
                while (count < expectedUpload) {
                    val n = socket.getInputStream().read(buffer, count, expectedUpload - count)
                    if (n < 0) break
                    count += n
                }
                if (count == expectedUpload) {
                    socket.getOutputStream().write("UPLOAD_OK".toByteArray())
                    socket.getOutputStream().flush()
                    received.countDown()
                }
            }
        }
        tunnel = TunnelProxy(
            resolver = { listOf(InetAddress.getLoopbackAddress()) },
            connectTimeoutMs = 1_000,
            idleTimeoutMs = 120,
            allowedPorts = setOf(origin.localPort),
        )
        val port = tunnel.start()
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 3_000
            socket.getOutputStream().write("CONNECT upload.example:${origin.localPort} HTTP/1.1\r\n\r\n".toByteArray())
            assertTrue(socket.getInputStream().bufferedReader().readLine().contains("200"))
            repeat(expectedUpload) { index ->
                socket.getOutputStream().write(index)
                socket.getOutputStream().flush()
                Thread.sleep(30)
            }
            assertTrue("origin must respond only after receiving the full upload", received.await(2, java.util.concurrent.TimeUnit.SECONDS))
            val response = ByteArray("UPLOAD_OK".length)
            var count = 0
            while (count < response.size) {
                val n = socket.getInputStream().read(response, count, response.size - count)
                if (n < 0) break
                count += n
            }
            assertEquals("UPLOAD_OK", String(response, 0, count))
        }
        origin.close()
    }

    @Test(timeout = 10_000)
    fun `tries third address after the first two IPv4 candidates fail`() {
        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { origin ->
            val accepted = java.util.concurrent.CountDownLatch(1)
            thread(isDaemon = true) {
                origin.accept().use { accepted.countDown() }
            }
            val reachable = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
            val candidates = listOf(
                InetAddress.getByAddress(byteArrayOf(127, 0, 0, 2)),
                InetAddress.getByAddress(byteArrayOf(127, 0, 0, 3)),
                reachable,
            )
            tunnel = TunnelProxy(
                resolver = { candidates }, allowedPorts = setOf(origin.localPort), connectTimeoutMs = 2_000,
            )
            val port = tunnel.start()
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 2_000
                socket.getOutputStream().write("CONNECT multi.example:${origin.localPort} HTTP/1.1\r\n\r\n".toByteArray())
                assertTrue(socket.getInputStream().bufferedReader().readLine().contains("200"))
                assertTrue(accepted.await(2, java.util.concurrent.TimeUnit.SECONDS))
            }
        }
    }

    @Test(timeout = 5_000)
    fun `blackhole candidate gets only its share of the total connection budget`() {
        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { origin ->
            val accepted = java.util.concurrent.CountDownLatch(1)
            thread(isDaemon = true) { origin.accept().use { accepted.countDown() } }
            val blackhole = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 2))
            val reachable = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
            val firstAttemptBudget = java.util.concurrent.atomic.AtomicInteger(0)
            tunnel = TunnelProxy(
                resolver = { listOf(blackhole, reachable) },
                allowedPorts = setOf(origin.localPort),
                connectTimeoutMs = 600,
                connectAttempt = { socket, address, targetPort, timeoutMs ->
                    if (address == blackhole) {
                        firstAttemptBudget.set(timeoutMs)
                        Thread.sleep(timeoutMs.toLong())
                        throw java.net.SocketTimeoutException("simulated blackhole")
                    }
                    socket.connect(InetSocketAddress(address, targetPort), timeoutMs)
                },
            )
            val port = tunnel.start()
            val started = System.nanoTime()
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 2_000
                socket.getOutputStream().write("CONNECT bounded.example:${origin.localPort} HTTP/1.1\r\n\r\n".toByteArray())
                assertTrue(socket.getInputStream().bufferedReader().readLine().contains("200"))
                assertTrue(accepted.await(1, java.util.concurrent.TimeUnit.SECONDS))
            }
            val elapsedMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue("first address should receive only a fraction of total budget", firstAttemptBudget.get() in 1..300)
            assertTrue("connection attempts must stay within the shared deadline", elapsedMs < 1_500)
        }
    }

    @Test(timeout = 10_000)
    fun `failed IPv6 candidate falls back to reachable IPv4`() {
        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { origin ->
            val accepted = java.util.concurrent.CountDownLatch(1)
            thread(isDaemon = true) { origin.accept().use { accepted.countDown() } }
            val candidates = listOf(InetAddress.getByName("::1"), InetAddress.getLoopbackAddress())
            tunnel = TunnelProxy(
                resolver = { candidates }, allowedPorts = setOf(origin.localPort), connectTimeoutMs = 2_000,
            )
            val port = tunnel.start()
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 2_000
                socket.getOutputStream().write("CONNECT dual.example:${origin.localPort} HTTP/1.1\r\n\r\n".toByteArray())
                assertTrue(socket.getInputStream().bufferedReader().readLine().contains("200"))
                assertTrue(accepted.await(2, java.util.concurrent.TimeUnit.SECONDS))
            }
        }
    }

    @Test(timeout = 15_000)
    fun `plain upgrade request keeps Connection Upgrade so ws handshake can complete`() {
        val port = tunnel.start()
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 5_000
            socket.getOutputStream().write(
                ("GET http://example.com:${echo.localPort}/ws HTTP/1.1\r\n" +
                    "Host: example.com\r\n" +
                    "Connection: keep-alive, Upgrade\r\n" +
                    "Upgrade: websocket\r\n" +
                    "Proxy-Connection: keep-alive\r\n\r\n").toByteArray()
            )
            // echo 服务把请求原样回显，正好用来读隧道改写后的请求头。
            val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
            val lines = mutableListOf<String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                lines.add(line)
            }
            assertTrue("实际请求头：$lines", lines.any { it.equals("Connection: Upgrade", ignoreCase = true) })
            assertTrue("Upgrade 头必须保留", lines.any { it.startsWith("Upgrade:", ignoreCase = true) && it.contains("websocket", true) })
            assertTrue("升级请求不能被强制 close", lines.none { it.equals("Connection: close", ignoreCase = true) })
            assertTrue("Proxy-Connection 必须剥掉", lines.none { it.startsWith("Proxy-Connection", ignoreCase = true) })
        }
    }

    @Test(timeout = 5_000)
    fun `default port whitelist covers common alternates but still rejects arbitrary ports`() {
        val local = TunnelProxy(
            resolver = { listOf(InetAddress.getLoopbackAddress()) },
            connectTimeoutMs = 500,
        )
        val port = local.start()
        try {
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 2_000
                socket.getOutputStream().write("CONNECT example.com:8443 HTTP/1.1\r\n\r\n".toByteArray())
                val line = socket.getInputStream().bufferedReader().readLine()
                assertTrue("8443 应在默认白名单内（失败应是 502 而不是 403）：$line", line.contains("502"))
            }
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 2_000
                socket.getOutputStream().write("CONNECT example.com:12345 HTTP/1.1\r\n\r\n".toByteArray())
                val line = socket.getInputStream().bufferedReader().readLine()
                assertTrue("任意端口仍应被拒绝：$line", line.contains("403"))
            }
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 2_000
                socket.getOutputStream().write("CONNECT example.com:2053 HTTP/1.1\r\n\r\n".toByteArray())
                val line = socket.getInputStream().bufferedReader().readLine()
                assertTrue("Cloudflare 备用端口 2053 不应再被 403：$line", line.contains("502"))
            }
        } finally {
            local.stop()
        }
    }

    @Test(timeout = 5_000)
    fun `rejectLocalTargets blocks DNS rebinding to loopback through the proxy`() {
        val guarded = TunnelProxy(
            resolver = { listOf(InetAddress.getLoopbackAddress()) },
            allowedPorts = setOf(echo.localPort),
            rejectLocalTargets = true,
            connectTimeoutMs = 1_000,
        )
        val port = guarded.start()
        try {
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 2_000
                socket.getOutputStream().write("CONNECT rebinding.example:${echo.localPort} HTTP/1.1\r\n\r\n".toByteArray())
                val line = socket.getInputStream().bufferedReader().readLine()
                assertTrue("回环目标必须被拒绝：$line", line.contains("502"))
            }
        } finally {
            guarded.stop()
        }
    }

    @Test(timeout = 15_000)
    fun `linux connect is delegated to loopback native proxy without local DNS`() {
        val delegate = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val seen = java.util.concurrent.atomic.AtomicReference("")
        val worker = Thread {
            runCatching {
                delegate.accept().use { socket ->
                    socket.soTimeout = 5_000
                    val reader = socket.getInputStream().bufferedReader()
                    seen.set(reader.readLine().orEmpty())
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                        flush()
                    }
                    val input = socket.getInputStream()
                    val output = socket.getOutputStream()
                    val buffer = ByteArray(64)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        output.flush()
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        var resolved = 0
        val local = TunnelProxy(
            resolver = { resolved++; error("delegated linux host must not be resolved by olfact") },
            allowedPorts = setOf(443),
            connectTimeoutMs = 2_000,
            idleTimeoutMs = 5_000,
            delegatePort = { host, port ->
                if (host == "linux.do" && port == 443) delegate.localPort else 0
            }
        )
        val port = local.start()
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), 2_000)
                socket.soTimeout = 5_000
                socket.getOutputStream().apply {
                    write("CONNECT linux.do:443 HTTP/1.1\r\nHost: linux.do:443\r\n\r\n".toByteArray())
                    flush()
                }
                val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                assertTrue(reader.readLine().contains("200"))
                socket.getOutputStream().apply { write("ping".toByteArray()); flush() }
                val echoed = ByteArray(4)
                var offset = 0
                while (offset < echoed.size) {
                    val n = socket.getInputStream().read(echoed, offset, echoed.size - offset)
                    if (n < 0) break
                    offset += n
                }
                assertEquals("ping", String(echoed, 0, offset))
            }
            worker.join(3_000)
            assertEquals("CONNECT linux.do:443 HTTP/1.1", seen.get())
            assertEquals(0, resolved)
            assertTrue(seen.get().startsWith("CONNECT linux.do:443 "))
        } finally {
            local.stop()
            runCatching { delegate.close() }
        }
    }

    @Test(timeout = 15_000)
    fun `failed native delegation falls back to the transparent tunnel`() {
        val delegate = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val worker = Thread {
            runCatching {
                delegate.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n".toByteArray())
                        flush()
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        var delegated = 0
        val local = TunnelProxy(
            resolver = { listOf(InetAddress.getLoopbackAddress()) },
            allowedPorts = setOf(443),
            connectTimeoutMs = 2_000,
            idleTimeoutMs = 5_000,
            connectAttempt = { socket, address, _, timeoutMs ->
                socket.connect(InetSocketAddress(address, echo.localPort), timeoutMs)
            },
            delegatePort = { _, _ -> delegated++; delegate.localPort }
        )
        val port = local.start()
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), 2_000)
                socket.soTimeout = 5_000
                socket.getOutputStream().apply {
                    write("CONNECT linux.do:443 HTTP/1.1\r\nHost: linux.do:443\r\n\r\n".toByteArray())
                    flush()
                }
                val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                assertTrue(reader.readLine().contains("200"))
                socket.getOutputStream().apply { write("ping".toByteArray()); flush() }
                val echoed = ByteArray(4)
                var offset = 0
                while (offset < echoed.size) {
                    val n = socket.getInputStream().read(echoed, offset, echoed.size - offset)
                    if (n < 0) break
                    offset += n
                }
                assertEquals("ping", String(echoed, 0, offset))
            }
            worker.join(3_000)
            assertEquals(1, delegated)
        } finally {
            local.stop()
            runCatching { delegate.close() }
        }
    }

    @Test(timeout = 10_000)
    fun `route update keeps the same listener so the proxy port never changes`() {
        val port = tunnel.start(0)
        var resolved = ""
        // 切网/换规则只替换解析函数：端口不变，WebView 的 ProxyController 始终指向活着的监听。
        tunnel.updateRoutes(resolver = { host ->
            resolved = host
            listOf(InetAddress.getLoopbackAddress())
        })
        assertEquals(port, tunnel.port)
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 2_000)
            socket.soTimeout = 5_000
            socket.getOutputStream().apply {
                write("CONNECT example.com:${echo.localPort} HTTP/1.1\r\n\r\n".toByteArray())
                flush()
            }
            val statusLine = BufferedReader(InputStreamReader(socket.getInputStream())).readLine()
            assertTrue("实际响应：$statusLine", statusLine.contains("200"))
        }
        assertEquals("example.com", resolved)
        assertEquals(port, tunnel.port)
    }

    @Test(timeout = 10_000)
    fun `fallback resolver is used when every primary candidate fails`() {
        var fallbackCalls = 0
        val local = TunnelProxy(
            resolver = { listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 2))) },
            allowedPorts = setOf(echo.localPort),
            connectTimeoutMs = 600,
            idleTimeoutMs = 5_000,
            fallbackResolver = {
                fallbackCalls++
                listOf(InetAddress.getLoopbackAddress())
            }
        )
        val port = local.start(0)
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), 2_000)
                socket.soTimeout = 5_000
                socket.getOutputStream().apply {
                    write("CONNECT example.com:${echo.localPort} HTTP/1.1\r\n\r\n".toByteArray())
                    flush()
                }
                val statusLine = BufferedReader(InputStreamReader(socket.getInputStream())).readLine()
                assertTrue("主解析候选全失败后应回退兜底解析：$statusLine", statusLine.contains("200"))
            }
            assertEquals(1, fallbackCalls)
        } finally {
            local.stop()
        }
    }
}
