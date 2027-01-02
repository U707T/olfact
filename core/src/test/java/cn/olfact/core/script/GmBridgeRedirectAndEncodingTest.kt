package cn.olfact.core.script

import cn.olfact.core.testutil.MiniHttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** 实际 loopback 请求：跨 origin 凭据、逐跳 Cookie、匿名、相对跳转、总超时与字符集。 */
class GmBridgeRedirectAndEncodingTest {
    private val roots = ArrayList<java.io.File>()

    @After
    fun cleanup() { roots.forEach { it.deleteRecursively() } }

    private fun <T> withBridge(
        http: OkHttpClient = OkHttpClient(),
        cookies: (String) -> String? = { null },
        body: (GmBridge, CopyOnWriteArrayList<String>) -> T,
    ): T {
        val dir = Files.createTempDirectory("olfact-gm-redirect").toFile().also(roots::add)
        val events = CopyOnWriteArrayList<String>()
        val bridge = GmBridge(GmValueStore(dir), http, emit = { events += it }, cookies = cookies)
        return try { body(bridge, events) } finally { bridge.shutdown() }
    }

    private fun payload(event: String): String {
        val marker = if ("__olfactGmEvent" in event) "__olfactGmEvent(" else "__olfactGmResolve("
        val inner = event.substringAfter(marker).trimEnd(';', ')')
        return Json.parseToJsonElement("[$inner]").jsonArray[1].jsonPrimitive.content
    }

    private fun response(events: CopyOnWriteArrayList<String>, marker: String = "responseText"): String {
        val deadline = System.nanoTime() + 6_000_000_000L
        while (System.nanoTime() < deadline) {
            events.firstOrNull {
                ("__olfactGmResolve" in it || "__olfactGmEvent" in it) && marker in payload(it)
            }
                ?.let { return payload(it) }
            Thread.sleep(20)
        }
        throw AssertionError("No GM response containing $marker: $events")
    }

    @Test
    fun `跨 origin 剥离敏感头并按目标 URL 重取 Cookie`() {
        val targetRequest = AtomicReference<MiniHttpServer.Request>()
        val target = MiniHttpServer { request ->
            targetRequest.set(request)
            MiniHttpServer.Response(200, "ok".toByteArray())
        }.start()
        val origin = MiniHttpServer {
            MiniHttpServer.Response(302, ByteArray(0), mapOf("Location" to target.baseUrl.replace("127.0.0.1", "localhost") + "/target?x=1"))
        }.start()
        val cookieUrls = CopyOnWriteArrayList<String>()
        try {
            withBridge(cookies = { url -> cookieUrls += url; if (":${origin.port}/" in url) "source-cookie" else "target-cookie" }) { bridge, events ->
                val details = """[{"url":"${origin.baseUrl}/start","headers":{"Authorization":"Bearer source","Proxy-Authorization":"proxy-secret"}}]"""
                bridge.dispatch("s", "cross", "xhr", details)
                assertTrue("\"status\":200" in response(events))
            }
            assertEquals("target-cookie", targetRequest.get().headers["cookie"])
            assertNull(targetRequest.get().headers["authorization"])
            assertNull(targetRequest.get().headers["proxy-authorization"])
            assertTrue(cookieUrls.any { it.startsWith("http://127.0.0.1:${origin.port}/") })
            assertTrue(cookieUrls.any { it.startsWith("http://localhost:${target.port}/") })
        } finally { origin.close(); target.close() }
    }

    @Test
    fun `跨 origin 不重发脚本显式 Cookie`() {
        val targetRequest = AtomicReference<MiniHttpServer.Request>()
        val target = MiniHttpServer { request -> targetRequest.set(request); MiniHttpServer.Response(200) }.start()
        val origin = MiniHttpServer { MiniHttpServer.Response(302, ByteArray(0), mapOf("Location" to target.baseUrl.replace("127.0.0.1", "localhost"))) }.start()
        val cookieCalls = AtomicInteger()
        try {
            withBridge(cookies = { cookieCalls.incrementAndGet(); "automatic" }) { bridge, events ->
                bridge.dispatch("s", "explicit", "xhr", """[{"url":"${origin.baseUrl}","headers":{"Cookie":"explicit"}}]""")
                response(events)
            }
            assertNull(targetRequest.get().headers["cookie"])
            assertEquals(0, cookieCalls.get())
        } finally { origin.close(); target.close() }
    }

    @Test
    fun `anonymous 首跳与重定向都不带 Cookie`() {
        val targetRequest = AtomicReference<MiniHttpServer.Request>()
        val target = MiniHttpServer { request -> targetRequest.set(request); MiniHttpServer.Response(200) }.start()
        val origin = MiniHttpServer { MiniHttpServer.Response(307, ByteArray(0), mapOf("Location" to target.baseUrl.replace("127.0.0.1", "localhost"))) }.start()
        val cookieCalls = AtomicInteger()
        try {
            withBridge(cookies = { cookieCalls.incrementAndGet(); "automatic" }) { bridge, events ->
                bridge.dispatch("s", "anonymous", "xhr", """[{"url":"${origin.baseUrl}","anonymous":true,"headers":{"Cookie":"manual"}}]""")
                response(events)
            }
            assertNull(targetRequest.get().headers["cookie"])
            assertEquals(0, cookieCalls.get())
        } finally { origin.close(); target.close() }
    }

    @Test
    fun `相对 Location 303 改 GET 且同源 Authorization 保留`() {
        val finalRequest = AtomicReference<MiniHttpServer.Request>()
        val server = MiniHttpServer { request ->
            if (request.path == "/post") {
                MiniHttpServer.Response(303, ByteArray(0), mapOf("Location" to "/final"))
            } else {
                finalRequest.set(request)
                MiniHttpServer.Response(200)
            }
        }.start()
        try {
            withBridge { bridge, events ->
                bridge.dispatch("s", "relative", "xhr", """[{"url":"${server.baseUrl}/post","method":"POST","data":"value","headers":{"Authorization":"same-origin"}}]""")
                response(events)
            }
            assertEquals("GET", finalRequest.get().method)
            assertEquals("/final", finalRequest.get().path)
            assertEquals(0, finalRequest.get().body.size)
            assertEquals("same-origin", finalRequest.get().headers["authorization"])
        } finally { server.close() }
    }

    @Test
    fun `重定向环有界并回传错误`() {
        val hits = AtomicInteger()
        val server = MiniHttpServer {
            val next = hits.incrementAndGet()
            MiniHttpServer.Response(302, ByteArray(0), mapOf("Location" to "/next-$next"))
        }.start()
        try {
            withBridge { bridge, events ->
                bridge.dispatch("s", "loop", "xhr", """[{"url":"${server.baseUrl}/start"}]""")
                assertTrue("重定向次数过多" in response(events, "error"))
                assertEquals(GmHttpPolicy.MAX_REDIRECTS + 1, hits.get())
            }
        } finally { server.close() }
    }

    @Test
    fun `timeout 覆盖整个跳转链`() {
        val target = MiniHttpServer { Thread.sleep(100); MiniHttpServer.Response(200) }.start()
        val origin = MiniHttpServer { Thread.sleep(100); MiniHttpServer.Response(302, ByteArray(0), mapOf("Location" to target.baseUrl.replace("127.0.0.1", "localhost"))) }.start()
        try {
            withBridge { bridge, events ->
                bridge.dispatch("s", "whole-timeout", "xhr", """[{"url":"${origin.baseUrl}","timeout":150}]""")
                assertTrue("\"timeout\":true" in response(events, "\"timeout\":true"))
                assertEquals(0, bridge.pendingCount())
            }
        } finally { origin.close(); target.close() }
    }

    @Test
    fun `第二跳进行中 abort 取消当前请求且不发送迟到响应`() {
        val requestSeen = CountDownLatch(1)
        val target = MiniHttpServer {
            requestSeen.countDown()
            Thread.sleep(500)
            MiniHttpServer.Response(200, "late-response".toByteArray())
        }.start()
        val origin = MiniHttpServer {
            MiniHttpServer.Response(302, ByteArray(0), mapOf("Location" to target.baseUrl.replace("127.0.0.1", "localhost")))
        }.start()
        try {
            withBridge { bridge, events ->
                bridge.dispatch("s", "redirect-abort", "xhr", """[{"url":"${origin.baseUrl}"}]""")
                assertTrue(requestSeen.await(3, TimeUnit.SECONDS))
                bridge.dispatch("s", "", "xhrAbort", "[\"redirect-abort\"]")
                assertTrue("\"aborted\":true" in response(events, "aborted"))
                Thread.sleep(700)
                assertTrue(events.none { "__olfactGmResolve" in it && "late-response" in it })
                assertEquals(0, bridge.pendingCount())
            }
        } finally { origin.close(); target.close() }
    }

    @Test
    fun `响应按 GB18030 UTF8 BOM 和 JSON 解码且二进制保持原字节`() {
        val raw = byteArrayOf(0, 0x80.toByte(), 0xFF.toByte())
        val server = MiniHttpServer { request ->
            when (request.path) {
                "/gb" -> MiniHttpServer.Response(200, "中文".toByteArray(charset("GB18030")), mapOf("Content-Type" to "text/plain;charset=GB18030"))
                "/bom" -> MiniHttpServer.Response(200, byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "plain".toByteArray())
                "/json" -> MiniHttpServer.Response(200, byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "{\"ok\":true}".toByteArray(), mapOf("Content-Type" to "application/json"))
                else -> MiniHttpServer.Response(200, raw, mapOf("Content-Type" to "application/octet-stream"))
            }
        }.start()
        try {
            withBridge { bridge, events ->
                bridge.dispatch("s", "gb", "xhr", """[{"url":"${server.baseUrl}/gb"}]""")
                assertTrue("中文" in response(events))
                bridge.dispatch("s", "bom", "xhr", """[{"url":"${server.baseUrl}/bom"}]""")
                assertTrue("\"responseText\":\"plain" in response(events, "\"responseText\":\"plain"))
                bridge.dispatch("s", "json", "xhr", """[{"url":"${server.baseUrl}/json","responseType":"json"}]""")
                assertTrue("\"response\":{\"ok\":true}" in response(events, "\"response\":{\"ok\":true"))
                bridge.dispatch("s", "binary", "xhr", """[{"url":"${server.baseUrl}/binary","responseType":"arraybuffer"}]""")
                val encoded = Json.parseToJsonElement(response(events, "responseBase64"))
                    .jsonObject["responseBase64"]!!.jsonPrimitive.content
                assertTrue(raw.contentEquals(Base64.getDecoder().decode(encoded)))
            }
        } finally { server.close() }
    }
}
