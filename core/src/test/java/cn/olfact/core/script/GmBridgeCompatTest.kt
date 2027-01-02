package cn.olfact.core.script

import cn.olfact.core.testutil.MiniHttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * UserScript 兼容性增强的回归测试：
 * - GM_xmlhttpRequest：onloadstart/onprogress/onloadend/onabort/onerror/ontimeout、abort()、arraybuffer/blob；
 * - GM_openInTab 原生 openTab 钩子与协议校验；
 * - 正则 @include/@exclude（含 flags、非法正则忽略）与 @grant none；
 * - 版本比较；
 * - ScriptStore 脚本体内存缓存与失效。
 */
class GmBridgeCompatTest {

    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("olfact-gm-compat").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun args(vararg items: JsonElement): String = JsonArray(items.toList()).toString()

    private fun waitFor(timeoutMs: Long = 6000, hit: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (hit()) return true
            Thread.sleep(20)
        }
        return hit()
    }

    /** 从 `window.__olfactGmResolve("call","{...}")` 形式的事件里取出 callId 和 payload JSON。 */
    private fun event(js: String): Pair<String, String>? {
        val marker = if (js.contains("__olfactGmEvent")) "__olfactGmEvent(" else "__olfactGmResolve("
        val at = js.indexOf(marker)
        if (at < 0) return null
        val inner = js.substring(at + marker.length).trimEnd(';', ')')
        return runCatching {
            val arr = Json.parseToJsonElement("[$inner]").jsonArray
            arr[0].jsonPrimitive.content to arr[1].jsonPrimitive.content
        }.getOrNull()
    }

    private fun payload(js: String): String? = event(js)?.second

    private fun newBridge(
        emitted: CopyOnWriteArrayList<String>,
        http: OkHttpClient = OkHttpClient()
    ) = GmBridge(values = GmValueStore(dir), http = http, emit = { emitted += it })

    private val script = UserScript(id = "compat", name = "compat", version = "1.0")

    // ------------------------------------------------------------ XHR 事件 / 取消

    @Test
    fun `XHR 事件顺序为 onloadstart onprogress onloadend 且带进度字段`() {
        val body = ByteArray(100 * 1024) { ('a'.code + it % 26).toByte() }
        val server = MiniHttpServer { MiniHttpServer.Response(200, body) }.start()
        val emitted = CopyOnWriteArrayList<String>()
        val bridge = newBridge(emitted)
        try {
            val details = """{"url":"${server.baseUrl}/big","onloadstart":true,"onprogress":true,"onload":true,"onloadend":true}"""
            bridge.dispatch(script.id, "c1", "xhr", args(Json.parseToJsonElement(details)))
            assertTrue("应收到 onprogress 事件", waitFor { emitted.any { it.contains("__olfactGmEvent") && payload(it)?.contains("\"readyState\":3") == true } })
            assertTrue("应收到最终响应", waitFor { emitted.any { it.contains("__olfactGmResolve") && payload(it)?.contains("\"status\":200") == true } })
            val events = emitted.mapNotNull { payload(it) }.map { Json.parseToJsonElement(it).jsonObject }
            val startIdx = events.indexOfFirst { it["readyState"]?.jsonPrimitive?.content == "1" }
            val progressIdx = events.indexOfFirst { it["readyState"]?.jsonPrimitive?.content == "3" }
            val finalIdx = events.indexOfFirst { it["status"]?.jsonPrimitive?.content == "200" && it["responseText"] != null }
            assertTrue("onloadstart 应最先到达", startIdx >= 0 && startIdx < progressIdx)
            assertTrue("onprogress 应在最终响应之前", progressIdx < finalIdx)
            // 大响应分多次 onprogress：取最后一次，应为完整大小；且 loaded 单调不减。
            val progresses = events.filter { it["readyState"]?.jsonPrimitive?.content == "3" }
            val loadedValues = progresses.map { it["loaded"]!!.jsonPrimitive.content.toLong() }
            assertEquals(loadedValues.sorted(), loadedValues)
            assertTrue("进度应至少回调一次且最后一次为完整大小", loadedValues.size >= 1 && loadedValues.last() == 102400L)
            val progress = progresses.last()
            assertEquals("102400", progress["loaded"]!!.jsonPrimitive.content)
            assertEquals("102400", progress["total"]!!.jsonPrimitive.content)
            assertEquals("true", progress["lengthComputable"]!!.jsonPrimitive.content)
            assertEquals("3", progress["readyState"]!!.jsonPrimitive.content)
            val start = events[startIdx]
            assertEquals("1", start["readyState"]!!.jsonPrimitive.content)
            // 文本响应仍保留 responseText，且没有被二进制编码破坏。
            val final = events[finalIdx]
            assertTrue(final["responseText"]!!.jsonPrimitive.content.startsWith("abcdefghij"))
            assertNull(final["responseBase64"])
        } finally {
            bridge.shutdown()
            server.close()
        }
    }

    @Test
    fun `未声明 onprogress 时不会发送进度事件`() {
        val server = MiniHttpServer { MiniHttpServer.Response(200, ByteArray(64 * 1024) { 1 }) }.start()
        val emitted = CopyOnWriteArrayList<String>()
        val bridge = newBridge(emitted)
        try {
            bridge.dispatch(script.id, "c2", "xhr", args(Json.parseToJsonElement("""{"url":"${server.baseUrl}/x"}""")))
            assertTrue(waitFor { emitted.any { it.contains("__olfactGmResolve") && payload(it)?.contains("\"status\":200") == true } })
            assertTrue("未要求 onprogress 不应发事件", emitted.none { it.contains("__olfactGmEvent") })
        } finally {
            bridge.shutdown()
            server.close()
        }
    }

    @Test
    fun `abort 会取消进行中的请求并回传 onabort 与 onloadend 载荷`() {
        val server = MiniHttpServer {
            Thread.sleep(1200)
            MiniHttpServer.Response(200, "late".toByteArray())
        }.start()
        val emitted = CopyOnWriteArrayList<String>()
        val bridge = newBridge(emitted)
        try {
            bridge.dispatch(script.id, "c3", "xhr", args(Json.parseToJsonElement("""{"url":"${server.baseUrl}/slow","onabort":true,"onloadend":true}""")))
            assertTrue("请求应已进入进行中", waitFor { bridge.pendingCount() == 1 })
            assertEquals("", bridge.dispatch(script.id, "", "xhrAbort", args(JsonPrimitive("c3"))))
            assertTrue("应收到 onabort 事件", waitFor { emitted.any { it.contains("__olfactGmEvent") && payload(it)?.contains("\"aborted\":true") == true } })
            val abortPayload = emitted.mapNotNull { payload(it) }.first { it.contains("\"aborted\":true") }
            val obj = Json.parseToJsonElement(abortPayload).jsonObject
            assertEquals("aborted", obj["error"]!!.jsonPrimitive.content)
            assertEquals("true", obj["aborted"]!!.jsonPrimitive.content)
            assertEquals("4", obj["readyState"]!!.jsonPrimitive.content)
            // 取消后迟到的响应/错误都不能再回传。
            Thread.sleep(1500)
            assertTrue("取消后不应再有 onload 回包", emitted.none { it.contains("__olfactGmResolve") })
            assertEquals(0, bridge.pendingCount())
            // 重复 abort 是空操作。
            bridge.dispatch(script.id, "", "xhrAbort", args(JsonPrimitive("c3")))
            Thread.sleep(100)
            assertEquals(1, emitted.mapNotNull { payload(it) }.count { it.contains("\"aborted\":true") })
        } finally {
            bridge.shutdown()
            server.close()
        }
    }

    @Test
    fun `请求尚未开始时 abort 也会回传 onabort 且不发请求`() {
        val hits = java.util.concurrent.atomic.AtomicInteger(0)
        val server = MiniHttpServer {
            hits.incrementAndGet()
            Thread.sleep(600)
            MiniHttpServer.Response(200, "should-not-run".toByteArray())
        }.start()
        val emitted = CopyOnWriteArrayList<String>()
        val bridge = newBridge(emitted)
        try {
            // 同一个 bridge 只有 2 个执行线程：先占满再排队，第三个一定处于「尚未开始」。
            for (i in 0 until 2) {
                bridge.dispatch(script.id, "block-$i", "xhr", args(Json.parseToJsonElement("""{"url":"${server.baseUrl}/block","timeout":10000}""")))
            }
            assertTrue(waitFor { bridge.pendingCount() == 2 })
            bridge.dispatch(script.id, "queued", "xhr", args(Json.parseToJsonElement("""{"url":"${server.baseUrl}/never"}""")))
            bridge.dispatch(script.id, "", "xhrAbort", args(JsonPrimitive("queued")))
            assertTrue("排队中的请求被 abort 也要回 onabort", waitFor { emitted.any { it.contains("__olfactGmEvent") && payload(it)?.contains("\"aborted\":true") == true } })
            Thread.sleep(300)
            assertTrue("被提前取消的请求不应真的发出", hits.get() <= 2)
        } finally {
            bridge.shutdown()
            server.close()
        }
    }

    @Test
    fun `超时错误带 timeout 标记并作为最终响应`() {
        val server = MiniHttpServer {
            Thread.sleep(700)
            MiniHttpServer.Response(200, "late".toByteArray())
        }.start()
        val emitted = CopyOnWriteArrayList<String>()
        val bridge = newBridge(emitted)
        try {
            bridge.dispatch(script.id, "c-timeout", "xhr", args(Json.parseToJsonElement("""{"url":"${server.baseUrl}/slow","timeout":80}""")))
            assertTrue(waitFor { emitted.any { it.contains("__olfactGmResolve") && payload(it)?.contains("\"timeout\":true") == true } })
            val p = emitted.first { it.contains("__olfactGmResolve") }
            assertFalse(p.contains("late"))
        } finally {
            bridge.shutdown()
            server.close()
        }
    }

    // ------------------------------------------------------------ 二进制响应

    @Test
    fun `responseType arraybuffer 通过 base64 回传原始字节不丢字节`() {
        // 含 NUL、0xFF 等非法 UTF-8 字节；若走 String 解码会被替换成 U+FFFD。
        val raw = byteArrayOf(0x00, 0x01, 0x7F, 0x80.toByte(), 0xFE.toByte(), 0xFF.toByte(), 0x41, 0x42, 0x00, 0xC3.toByte(), 0x28)
        val server = MiniHttpServer {
            MiniHttpServer.Response(200, raw, mapOf("Content-Type" to "application/octet-stream"))
        }.start()
        val emitted = CopyOnWriteArrayList<String>()
        val bridge = newBridge(emitted)
        try {
            bridge.dispatch(script.id, "c-bin", "xhr", args(Json.parseToJsonElement("""{"url":"${server.baseUrl}/bin","responseType":"arraybuffer"}""")))
            assertTrue(waitFor { emitted.any { it.contains("__olfactGmResolve") } })
            val payload = emitted.mapNotNull { payload(it) }.first { it.contains("responseBase64") }
            val obj = Json.parseToJsonElement(payload).jsonObject
            val encoded = obj["responseBase64"]!!.jsonPrimitive.content
            assertTrue("原始字节必须无损", raw.contentEquals(Base64.getDecoder().decode(encoded)))
            assertEquals("application/octet-stream", obj["responseMime"]!!.jsonPrimitive.content)
            assertEquals("", obj["responseText"]!!.jsonPrimitive.content)
            assertNull("二进制响应不由原生侧给 response，交由页面侧解码", obj["response"])
            // prelude 必须包含页面侧把 base64 转成 ArrayBuffer/Blob 的解码逻辑。
            val js = bridge.wrap(script, "void 0;")
            assertTrue(js.contains("__gmDecodeBinary"))
            assertTrue(js.contains("atob(String(p.responseBase64))"))
            assertTrue(js.contains("new Blob([bytes]"))
            assertTrue(js.contains("p.response = bytes.buffer"))
        } finally {
            bridge.shutdown()
            server.close()
        }
    }

    @Test
    fun `responseType blob 也走 base64 回传`() {
        val raw = "PNG\u0000\u0089binary".toByteArray(Charsets.ISO_8859_1)
        val server = MiniHttpServer {
            MiniHttpServer.Response(200, raw, mapOf("Content-Type" to "image/png"))
        }.start()
        val emitted = CopyOnWriteArrayList<String>()
        val bridge = newBridge(emitted)
        try {
            bridge.dispatch(script.id, "c-blob", "xhr", args(Json.parseToJsonElement("""{"url":"${server.baseUrl}/img","responseType":"blob"}""")))
            assertTrue(waitFor { emitted.any { it.contains("__olfactGmResolve") } })
            val payload = emitted.mapNotNull { payload(it) }.first { it.contains("responseBase64") }
            val obj = Json.parseToJsonElement(payload).jsonObject
            assertTrue(raw.contentEquals(Base64.getDecoder().decode(obj["responseBase64"]!!.jsonPrimitive.content)))
            assertEquals("image/png", obj["responseMime"]!!.jsonPrimitive.content)
        } finally {
            bridge.shutdown()
            server.close()
        }
    }

    @Test
    fun `json 响应仍解析为对象且保留 responseText`() {
        val server = MiniHttpServer {
            MiniHttpServer.Response(200, "{\"ok\":true}".toByteArray(), mapOf("Content-Type" to "application/json"))
        }.start()
        val emitted = CopyOnWriteArrayList<String>()
        val bridge = newBridge(emitted)
        try {
            bridge.dispatch(script.id, "c-json", "xhr", args(Json.parseToJsonElement("""{"url":"${server.baseUrl}/j","responseType":"json"}""")))
            assertTrue(waitFor { emitted.any { it.contains("__olfactGmResolve") } })
            val payload = emitted.mapNotNull { payload(it) }.first { it.contains("responseText") }
            val obj = Json.parseToJsonElement(payload).jsonObject
            assertEquals("true", obj["response"]!!.jsonObject["ok"]!!.jsonPrimitive.content)
            assertEquals("{\"ok\":true}", obj["responseText"]!!.jsonPrimitive.content)
            assertNull(obj["responseBase64"])
        } finally {
            bridge.shutdown()
            server.close()
        }
    }

    // ------------------------------------------------------------ GM_openInTab

    @Test
    fun `openTab 钩子校验协议 未接线返回非空错误 成功返回空串`() {
        val bridge = GmBridge(values = GmValueStore(dir), http = OkHttpClient(), emit = {})
        try {
            val opened = ArrayList<String>()
            // 未设置钩子：返回非空错误，且不会调用任何东西。
            val missing = bridge.dispatch(script.id, "", "openTab", args(JsonPrimitive("https://example.com/a")))
            assertTrue("未接线必须返回非空错误", missing.isNotEmpty())
            bridge.openTab = { url ->
                opened.add(url)
                !url.contains("reject")
            }
            assertEquals("", bridge.dispatch(script.id, "", "openTab", args(JsonPrimitive("https://example.com/a?x=1"))))
            assertEquals(listOf("https://example.com/a?x=1"), opened)
            assertTrue("钩子返回 false 时必须有错误", bridge.dispatch(script.id, "", "openTab", args(JsonPrimitive("https://example.com/reject"))).isNotEmpty())
            // 非 http/https 一律拒绝，且不调用钩子。
            val before = opened.size
            assertTrue(bridge.dispatch(script.id, "", "openTab", args(JsonPrimitive("javascript:alert(1)"))).isNotEmpty())
            assertTrue(bridge.dispatch(script.id, "", "openTab", args(JsonPrimitive("file:///sdcard/x"))).isNotEmpty())
            assertTrue(bridge.dispatch(script.id, "", "openTab", args(JsonPrimitive("data:text/html,hi"))).isNotEmpty())
            assertTrue(bridge.dispatch(script.id, "", "openTab", args(JsonPrimitive(""))).isNotEmpty())
            assertEquals(before, opened.size)
            // 钩子抛异常也要转成错误字符串，不能把异常抛给 WebView。
            bridge.openTab = { throw IllegalStateException("boom") }
            assertTrue(bridge.dispatch(script.id, "", "openTab", args(JsonPrimitive("https://example.com/a"))).isNotEmpty())
        } finally {
            bridge.shutdown()
        }
    }

    @Test
    fun `per-dispatch openTab 优先于共享钩子，避免多标签串页`() {
        val bridge = GmBridge(values = GmValueStore(dir), http = OkHttpClient(), emit = {})
        try {
            val shared = ArrayList<String>()
            val own = ArrayList<String>()
            bridge.openTab = { url -> shared.add(url); true }
            val result = bridge.dispatch(
                script.id, "", "openTab", args(JsonPrimitive("https://example.com/own")),
                openTab = { url -> own.add(url); true },
            )
            assertEquals("", result)
            assertEquals(listOf("https://example.com/own"), own)
            assertTrue("当前 WebView 的动作存在时不能落到共享钩子", shared.isEmpty())
            assertTrue(
                "没有当前 WebView 钩子时保留共享兼容路径",
                bridge.dispatch(script.id, "", "openTab", args(JsonPrimitive("https://example.com/shared"))).isEmpty()
            )
            assertEquals(listOf("https://example.com/shared"), shared)
        } finally {
            bridge.shutdown()
        }
    }

    @Test
    fun `prelude 的 legacy 与 GM 都暴露 XHR 新能力且保持既有文本断言`() {
        val bridge = GmBridge(values = GmValueStore(dir), http = OkHttpClient(), emit = {})
        try {
            val js = bridge.wrap(script, "void 0;", capability = "cap-secret")
            assertTrue(js.contains("var GM = {};"))
            assertTrue(js.contains("var GM_legacy = {"))
            assertTrue(js.contains("window.__olfactGmEvent = function"))
            assertTrue(js.contains("GM_xmlhttpRequest: GM_xmlhttpRequest,"))
            assertTrue(js.contains("GM.xmlHttpRequest = function"))
            assertTrue(js.contains("handle.abort = function"))
            assertTrue(js.contains("promise.abort = function"))
            assertTrue(js.contains("GM_openInTab: GM_openInTab,"))
            assertTrue(js.contains("openInTab: GM_openInTab,"))
            assertTrue(js.contains("var GM_openInTab = function(url, options)"))
            assertTrue(js.contains("__call(\"xhrAbort\", [callId])"))
            assertTrue(js.contains("__call(\"openTab\", [target])"))
            assertTrue(js.contains("Promise.resolve"))
            assertFalse(js.contains("window.GM_"))
            assertFalse(js.contains("window.GM ="))
            assertEquals(1, Regex(Regex.escape("cap-secret")).findAll(js).count())
            assertEquals("openTab 与 xhrAbort 属于原生 dispatch 方法", "", bridge.dispatch(script.id, "", "xhrAbort", args(JsonPrimitive("nope"))))
        } finally {
            bridge.shutdown()
        }
    }

    // ------------------------------------------------------------ 正则 include/exclude

    private fun meta(vararg lines: String): UserScript {
        val text = buildString {
            append("// ==UserScript==\n")
            lines.forEach { append("// ").append(it).append('\n') }
            append("// ==/UserScript==\nconsole.log(1);")
        }
        return UserScriptParser.parse(text)!!.meta
    }

    @Test
    fun `include 正则与 flags i 生效 exclude 正则一票否决`() {
        val s = meta(
            "@name re",
            "@include /^https:\\/\\/(www\\.)?example\\.com\\/articles\\//",
            "@include /^https:\\/\\/case\\.test\\/Path/i",
            "@exclude /\\/private\\//",
            "@exclude /^https:\\/\\/case\\.test\\/Path\\/secret/i"
        )
        assertTrue(s.matches("https://example.com/articles/1"))
        assertTrue(s.matches("https://www.example.com/articles/2"))
        assertFalse(s.matches("https://example.com/other"))
        assertTrue(s.matches("https://case.test/path/x"))
        assertFalse("exclude 正则带 i 标志应忽略大小写", s.matches("https://case.test/path/secret/1"))
        assertFalse("exclude 正则应一票否决 include", s.matches("https://example.com/articles/private/1"))
    }

    @Test
    fun `include 仅正则且 exclude 仅正则时语义正确`() {
        val s = meta("@name only-regex", "@include /^https:\\/\\/only\\.test\\//", "@exclude /skip$/")
        assertTrue(s.matches("https://only.test/a"))
        assertFalse(s.matches("https://only.test/skip"))
        assertFalse(s.matches("https://other.test/a"))
        assertTrue(UrlPatterns.matchesGlob("/^https:\\/\\/only\\.test\\//", "https://only.test/a"))
        assertTrue(UrlPatterns.matchesGlob("/^https:\\/\\/case\\.test\\//i", "https://CASE.test/a"))
        assertFalse(UrlPatterns.matchesGlob("/^https:\\/\\/case\\.test\\//", "https://CASE.test/a"))
    }

    @Test
    fun `非法正则被忽略不崩溃并给出警告`() {
        val bad = meta("@name bad", "@include /[unclosed/", "@exclude /(also-bad/", "@include https://ok.test/*")
        assertTrue("合法 include 仍应生效", bad.matches("https://ok.test/a"))
        assertFalse("非法 include 不能当成通配命中所有页面", bad.matches("https://other.test/a"))
        assertTrue("非法 exclude 应被忽略", bad.matches("https://ok.test/anything"))
        // 直接调用也不抛异常。
        assertFalse(UrlPatterns.matchesGlob("/[unclosed/", "https://x.test/"))
        assertFalse(UrlPatterns.matchesGlob("/(also-bad/", "https://x.test/"))
        // 解析器在 keys 之外给出警告。
        val parsed = UserScriptParser.parse(
            "// ==UserScript==\n// @name b\n// @include /[unclosed/\n// ==/UserScript==\nvoid 0;"
        )!!
        assertTrue(parsed.warnings.any { it.contains("@include") })
    }

    @Test
    fun `超长正则与超长 URL 不参与匹配`() {
        val longPattern = "/" + "a".repeat(600) + "/"
        assertFalse(UrlPatterns.matchesGlob(longPattern, "https://x.test/"))
        val s = meta("@name long", "@include $longPattern")
        assertFalse(s.matches("https://x.test/"))
        val normal = meta("@name normal", "@include /x/")
        assertFalse("超长 URL 不匹配", normal.matches("https://x.test/" + "a".repeat(9000)))
        assertTrue(normal.matches("https://x.test/a"))
    }

    @Test
    fun `路径通配与普通通配仍按原语义工作`() {
        val s = meta("@name glob", "@include https://g.test/*", "@exclude *://g.test/private/*")
        assertTrue(s.matches("https://g.test/a/b"))
        assertFalse(s.matches("https://g.test/private/a"))
        assertFalse(s.matches("https://other.test/a"))
        assertTrue(UrlPatterns.matchesMatchPattern("*://*/*", "https://x.test/a"))
        assertTrue(UrlPatterns.matchesMatchPattern("<all_urls>", "http://x.test/a"))
    }

    // ------------------------------------------------------------ @grant none

    @Test
    fun `grant none 时 hasGmApi 为 false 且优先于其它 grant`() {
        val none = meta("@name n", "@grant none")
        assertEquals(listOf("none"), none.grants)
        assertFalse(none.hasGmApi)
        val mixed = meta("@name m", "@grant GM_setValue", "@grant none")
        assertFalse("grant none 优先级最高", mixed.hasGmApi)
        val normal = meta("@name g", "@grant GM_setValue", "@grant GM.xmlHttpRequest")
        assertTrue(normal.hasGmApi)
        val noneUpper = UserScript(id = "u", name = "u", grants = listOf("NONE", "GM_setValue"))
        assertFalse(noneUpper.hasGmApi)
        // prelude 元数据里也如实标记。
        val bridge = GmBridge(values = GmValueStore(dir), http = OkHttpClient(), emit = {})
        try {
            val noneJs = bridge.wrap(none, "void 0;", "must-not-be-exposed")
            assertFalse("@grant none 不能注入 GM XMLHTTPRequest", noneJs.contains("var GM_xmlhttpRequest"))
            assertFalse("@grant none 不能注入 GM 存储", noneJs.contains("var GM_setValue"))
            assertFalse("@grant none 不能携带原生 capability", noneJs.contains("must-not-be-exposed"))
            assertTrue(bridge.prelude(none).contains("\"hasGmApi\":false"))
            assertTrue(bridge.wrap(normal, "void 0;").contains("\"hasGmApi\":true"))
            assertTrue(bridge.wrap(normal, "void 0;").contains("var GM_xmlhttpRequest"))
        } finally {
            bridge.shutdown()
        }
    }

    // ------------------------------------------------------------ 版本比较

    @Test
    fun `版本比较按数值段 semver 语义`() {
        assertTrue(ScriptVersion.isNewer("1.10", "1.9"))
        assertTrue(ScriptVersion.isNewer("2.0.0", "1.99.99"))
        assertTrue(ScriptVersion.isNewer("1.0.1", "1.0"))
        assertTrue(ScriptVersion.isNewer("v1.2.0", "1.1.9"))
        assertTrue(ScriptVersion.isNewer("1.0.0", "1.0.0-beta.2"))
        assertTrue(ScriptVersion.isNewer("1.0.0-beta.10", "1.0.0-beta.2"))
        assertTrue(ScriptVersion.isNewer("1.0.0-rc.1", "1.0.0-beta.11"))
        assertTrue(ScriptVersion.isNewer("1.0.0-alpha.beta", "1.0.0-alpha.1"))
        assertTrue(ScriptVersion.isNewer("2.0.0", "1.9.9+20260101"))
        assertFalse(ScriptVersion.isNewer("1.9", "1.10"))
        assertFalse(ScriptVersion.isNewer("1.0.0", "1.0.0"))
        assertFalse(ScriptVersion.isNewer("1.0.0", "1.0"))
        assertFalse(ScriptVersion.isNewer("1.0.0-beta.1", "1.0.0"))
        assertEquals(0, ScriptVersion.compare("1.0", "1.0.0"))
        assertEquals(0, ScriptVersion.compare("v1.2.3+build5", "1.2.3"))
        assertEquals(0, ScriptVersion.compare("", ""))
        assertEquals(0, ScriptVersion.compare(" 1.0 ", "1.0"))
        assertTrue(ScriptVersion.isNewer("1.0", ""))
        assertFalse(ScriptVersion.isNewer("", "1.0"))
        assertTrue(ScriptVersion.isNewer("2026.12.20", "2026.12.2"))
    }

    // ------------------------------------------------------------ ScriptStore 缓存

    @Test
    fun `body 内存缓存命中且 install save delete restoreOne restore 后失效`() {
        val store = ScriptStore(File(dir, "userscripts"))
        val a = UserScript(id = "cache-a", name = "A", matches = listOf("https://cache.test/*"))
        store.save(a, "first-body()")
        assertEquals("first-body()", store.body(a.id))
        assertEquals("first-body()", store.body(a.id))
        assertEquals(1, store.enabledFor("https://cache.test/1", RunAt.DOCUMENT_END).size)

        // save 覆盖正文：不能读到缓存里的旧正文。
        store.save(a, "second-body()")
        assertEquals("second-body()", store.body(a.id))
        assertEquals("second-body()", ScriptStore(File(dir, "userscripts")).body(a.id))

        // 外部直接改文件（绕过仓库写操作）：按 mtime/size 失效重读。
        Thread.sleep(20)
        store.bodyFile(a.id).writeText("external-body-longer()")
        assertEquals("external-body-longer()", store.body(a.id))

        // restoreOne 覆盖正文（缓存必须失效重读）。
        store.restoreOne(a, "restored-one()")
        assertEquals("restored-one()", store.body(a.id))
        assertEquals("restored-one()", ScriptStore(File(dir, "userscripts")).body(a.id))

        // restore 整表后匹配结果缓存失效。
        store.restore(listOf(a.copy(enabled = true)))
        assertEquals("restored-one()", store.body(a.id))
        assertEquals(1, store.enabledFor("https://cache.test/1", RunAt.DOCUMENT_END).size)

        // install 新脚本的正文也能读到（首次读取进缓存）。
            val parsed = store.install(
                "// ==UserScript==\n// @name Installed\n// @namespace x\n// @match https://cache.test/*\n// @version 2.0\n// ==/UserScript==\ninstalled-body();"
            )!!
            assertTrue(store.body(parsed.meta.id)!!.contains("installed-body();"))
            assertEquals(store.body(parsed.meta.id), store.body(parsed.meta.id))

        // delete 后 body 为 null 且匹配为空（另一个脚本仍命中，随后也删掉）。
        assertTrue(store.delete(a.id))
        assertNull(store.body(a.id))
        assertEquals(1, store.enabledFor("https://cache.test/1", RunAt.DOCUMENT_END).size)
        assertTrue(store.delete(parsed.meta.id))
        assertNull(store.body(parsed.meta.id))
        assertEquals(0, store.enabledFor("https://cache.test/1", RunAt.DOCUMENT_END).size)
    }

    @Test
    fun `enabledFor 结果按 URL 缓存且元数据变化后失效`() {
        val store = ScriptStore(File(dir, "userscripts"))
        val id = store.install(
            "// ==UserScript==\n// @name Cached\n// @include /^https:\\/\\/cache\\.test\\//\n// @run-at document-start\n// ==/UserScript==\nbody();"
        )!!.meta.id
        assertEquals(1, store.enabledFor("https://cache.test/a", RunAt.DOCUMENT_START).size)
        assertEquals(0, store.enabledFor("https://other.test/a", RunAt.DOCUMENT_START).size)
        // 停用后同一 URL 不能再命中缓存里的旧结果。
        assertTrue(store.setEnabled(id, false))
        assertEquals(0, store.enabledFor("https://cache.test/a", RunAt.DOCUMENT_START).size)
        assertTrue(store.setEnabled(id, true))
        assertEquals(1, store.enabledFor("https://cache.test/a", RunAt.DOCUMENT_START).size)
        // 保存新规则后旧 URL 失效、新 URL 命中。
        store.save(store.find(id)!!, "// ==UserScript==\n// @name Cached\n// @include /^https:\\/\\/new\\.test\\//\n// @run-at document-start\n// ==/UserScript==\nbody2();")
        assertEquals(0, store.enabledFor("https://cache.test/a", RunAt.DOCUMENT_START).size)
        assertEquals(1, store.enabledFor("https://new.test/a", RunAt.DOCUMENT_START).size)
        assertTrue(store.body(id)!!.trimEnd().endsWith("body2();"))
        // 大量不同 URL 不会无限增长缓存（有界 LRU）。
        for (i in 0 until 200) store.enabledFor("https://new.test/$i", RunAt.DOCUMENT_START)
        assertEquals(1, store.enabledFor("https://new.test/a", RunAt.DOCUMENT_START).size)
    }

    // ------------------------------------------------------------ 检查更新（ScriptStore）

    @Test
    fun `检查更新 有新版才安装并保留启用状态`() {
        val store = ScriptStore(File(dir, "userscripts"))
        val v1 = "// ==UserScript==\n// @name Upd\n// @namespace ns\n// @version 1.0.0\n// @match https://upd.test/*\n// @updateURL %URL%\n// ==/UserScript==\nv1();"
        val v2 = "// ==UserScript==\n// @name Upd\n// @namespace ns\n// @version 1.10.0\n// @match https://upd.test/*\n// @updateURL %URL%\n// ==/UserScript==\nv2();"
        var updateUrl = ""
        val server = MiniHttpServer { req ->
            when {
                req.path == "/update.user.js" -> MiniHttpServer.Response(200, v2.replace("%URL%", updateUrl).toByteArray())
                else -> MiniHttpServer.Response(404)
            }
        }.start()
        try {
            updateUrl = "${server.baseUrl}/update.user.js"
            val installed = store.install(v1.replace("%URL%", updateUrl))!!
            store.setEnabled(installed.meta.id, false)
            val current = store.find(installed.meta.id)!!
            val result = kotlinx.coroutines.runBlocking { store.checkAndInstallUpdate(current, OkHttpClient()) }
            assertEquals(ScriptStore.UpdateStatus.UPDATED, result.status)
            val after = store.find(installed.meta.id)!!
            assertEquals("1.10.0", after.version)
            assertFalse("更新不能把用户停用的脚本打开", after.enabled)
            assertTrue(store.body(installed.meta.id)!!.contains("v2()"))
            // 再检查一次：版本相同 → 已是最新，不重复安装。
            val again = kotlinx.coroutines.runBlocking { store.checkAndInstallUpdate(store.find(installed.meta.id)!!, OkHttpClient()) }
            assertEquals(ScriptStore.UpdateStatus.UP_TO_DATE, again.status)
            // 没有更新地址。
            val plain = store.save(UserScript(id = "no-update", name = "NoUpd"), "void 0;")
            val none = kotlinx.coroutines.runBlocking { store.checkAndInstallUpdate(plain, OkHttpClient()) }
            assertEquals(ScriptStore.UpdateStatus.NO_URL, none.status)
            // 404 → FAILED 且本地版本不变。
            val bad = current.copy(id = "bad-update", updateUrl = "${server.baseUrl}/missing.user.js", downloadUrl = null)
            val failed = kotlinx.coroutines.runBlocking { store.checkAndInstallUpdate(bad, OkHttpClient()) }
            assertEquals(ScriptStore.UpdateStatus.FAILED, failed.status)
            assertTrue(failed.message.contains("404"))
        } finally {
            server.close()
        }
    }
}
