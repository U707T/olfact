package cn.olfact.core.script

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class GmBridgeTest {

    private lateinit var dir: File
    private lateinit var bridge: GmBridge
    private val emitted = mutableListOf<String>()

    private val script = UserScript(id = "abcdef123456", name = "test", version = "1.0")

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("olfact-gm").toFile()
        bridge = GmBridge(
            values = GmValueStore(dir),
            http = OkHttpClient(),
            emit = { synchronized(emitted) { emitted.add(it) } }
        )
    }

    @After
    fun tearDown() {
        bridge.shutdown()
        dir.deleteRecursively()
    }

    private fun args(vararg items: JsonElement): String = JsonArray(items.toList()).toString()

    @Test
    fun `get set delete keys 走 JSON 值`() {
        val id = script.id
        val value = JsonPrimitive("你好")
        assertEquals("", bridge.dispatch(id, "", "set", args(JsonPrimitive("k"), value)))
        assertEquals(value.toString(), bridge.dispatch(id, "", "get", args(JsonPrimitive("k"))))
        assertEquals(
            GmValueStore.MISSING,
            bridge.dispatch(id, "", "get", args(JsonPrimitive("missing")))
        )
        assertEquals("[\"k\"]", bridge.dispatch(id, "", "keys", "[]"))

        bridge.dispatch(id, "", "delete", args(JsonPrimitive("k")))
        assertEquals(GmValueStore.MISSING, bridge.dispatch(id, "", "get", args(JsonPrimitive("k"))))
    }

    @Test
    fun `存了 null 时 get 返回 null 文本而不是缺失哨兵`() {
        val id = script.id
        bridge.dispatch(id, "", "set", args(JsonPrimitive("null-key"), JsonNull))
        assertEquals("null", bridge.dispatch(id, "", "get", args(JsonPrimitive("null-key"))))
        assertEquals(
            "缺失键必须用独立哨兵，不能和存了 null 混淆",
            GmValueStore.MISSING,
            bridge.dispatch(id, "", "get", args(JsonPrimitive("never-set")))
        )
        val js = bridge.wrap(script, "void 0;")
        assertTrue(js.contains("raw === \"__OLFACT_GM_VALUE_MISSING__\""))
        assertFalse(js.contains("raw === \"null\""))
    }

    @Test
    fun `值会跨实例持久化`() {
        bridge.dispatch(script.id, "", "set", args(JsonPrimitive("n"), JsonPrimitive(42)))
        val reopened = GmValueStore(dir)
        assertEquals("42", reopened.get(script.id, "n"))
    }

    @Test
    fun `prelude 暴露 GM API 且 IIFE 闭合`() {
        val js = bridge.wrap(script, "GM_log('hi');")
        assertTrue(js.contains("GM_getValue"))
        assertTrue(js.contains("GM_setValue"))
        assertTrue(js.contains("GM_xmlhttpRequest"))
        assertTrue(js.contains("GM_addStyle"))
        assertTrue(js.contains("GM_info"))
        assertTrue(js.contains("\"abcdef123456\""))
        assertTrue(js.contains("GM_log('hi');"))
        assertTrue(js.trimEnd().endsWith("})();"))
    }

    @Test
    fun `capability 校验拒绝空值和错误值`() {
        assertFalse(GmBridge.capabilityMatches("", ""))
        assertFalse(GmBridge.capabilityMatches("", "anything"))
        assertTrue(GmBridge.capabilityMatches("cap-secret", "cap-secret"))
        assertFalse(GmBridge.capabilityMatches("cap-secret", "cap-secret2"))
    }

    @Test
    fun `prelude 使用每文档能力并增强 GM 兼容面但不污染 window`() {
        val rich = script.copy(
            namespace = "ns",
            version = "2.0",
            description = "desc",
            author = "author",
            includes = listOf("https://include.test/*"),
            excludes = listOf("https://exclude.test/*"),
            grants = listOf("GM_setValue"),
            runAt = RunAt.DOCUMENT_IDLE,
            noFrames = true
        )
        val js = bridge.wrap(rich, "GM_log('hi');", capability = "cap-secret")
        assertTrue(js.startsWith("(function(){\nif (window.top !== window) return;\n"))
        assertTrue(js.indexOf("window.top !== window") < js.indexOf("var __id"))
        assertTrue(js.contains("var __cap = \"cap-secret\";"))
        assertTrue(js.contains("dispatch(__cap, __id,"))
        assertTrue(js.contains("__docNonce"))
        assertTrue(js.contains("\"includes\":[\"https://include.test/*\"]"))
        assertTrue(js.contains("\"run-at\":\"document-idle\""))
        assertTrue(js.contains("GM_addElement"))
        assertTrue(js.contains("var GM = {};"))
        assertTrue(js.contains("var GM_legacy = {"))
        assertTrue(js.contains("GM_getValue: GM_getValue,"))
        assertTrue(js.contains("GM.xmlHttpRequest = function"))
        assertTrue(js.contains("GM.getValue = function"))
        assertTrue(js.contains("GM.addElement = function"))
        assertTrue(js.contains("GM.setClipboard = function"))
        assertTrue(js.contains("GM.notification = function"))
        assertTrue(js.contains("Promise.resolve"))
        assertFalse(js.contains("window.GM_"))
        assertFalse(js.contains("window.GM ="))
        assertFalse(js.contains("window.__olfactGmSeq"))
        assertFalse(js.contains("window.unsafeWindow"))
        assertEquals("能力值只能出现在闭包变量里", 1, Regex(Regex.escape("cap-secret")).findAll(js).count())
    }

    @Test
    fun `prelude 正确转义元数据和能力占位符不被二次替换`() {
        val weird = script.copy(
            name = "%SCRIPT_ID% \"x\" \\ line\n",
            description = "%CAPABILITY%",
            icon = "https://icon.example/a\"b.png"
        )
        val js = bridge.prelude(weird, capability = "c\"\\'\n")
        assertTrue(js.contains("\"name\":\"%SCRIPT_ID% \\\"x\\\" \\\\ line\\n\""))
        assertTrue(js.contains("\"description\":\"%CAPABILITY%\""))
        assertTrue(js.contains("\"icon\":\"https://icon.example/a\\\"b.png\""))
        assertTrue(js.contains("var __cap = \"c\\\"\\\\'\\n\";"))
    }

    @Test
    fun `clipboard 与 notification 原生回调`() {
        val clips = ArrayList<String>()
        val notes = ArrayList<String>()
        val native = GmBridge(
            values = GmValueStore(dir),
            http = OkHttpClient(),
            emit = {},
            clipboard = { clips.add(it) },
            notifications = { title, text -> notes.add("$title|$text") }
        )
        try {
            assertEquals("", native.dispatch(script.id, "", "clipboard", args(JsonPrimitive("复制文本"))))
            assertEquals(
                "",
                native.dispatch(
                    script.id,
                    "",
                    "notification",
                    args(JsonPrimitive("标题"), JsonPrimitive("正文"))
                )
            )
            assertEquals(listOf("复制文本"), clips)
            assertEquals(listOf("标题|正文"), notes)
        } finally {
            native.shutdown()
        }
    }

    @Test
    fun `构造默认回调存在且不向页面暴露 capability`() {
        val js = bridge.wrap(script, "void 0;", capability = "secret-cap")
        assertFalse(Regex("window\\.[A-Za-z0-9_$]*\\s*=\\s*[^;]*secret-cap").containsMatchIn(js))
        bridge.dispatch(script.id, "", "clipboard", args(JsonPrimitive("ignored")))
        bridge.dispatch(script.id, "", "notification", args(JsonPrimitive("ignored"), JsonPrimitive("ignored")))
    }

    @Test
    fun `document-start 引导脚本锁定原生桥与回包入口`() {
        val bootstrap = bridge.bootstrapScript()
        assertTrue(bootstrap != null)
        assertTrue(bootstrap!!.contains("Object.defineProperty"))
        assertTrue(bootstrap.contains("__olfactGmBridge"))
        assertTrue(bootstrap.contains("__olfactGmResolve"))
        assertTrue(bootstrap.contains("writable: false"))
        assertFalse(bootstrap.contains("secret-cap"))
    }

    @Test
    fun `关闭 GM 时 document-start 引导脚本仍然锁定原生桥`() {
        // 页面加载中途才打开 GM 开关时，document-start 必须先锁住原生桥，
        // 否则页面脚本可以先替换 __olfactGmBridge 再拿到后续 prelude 的 capability。
        val off = GmBridge(
            values = GmValueStore(dir),
            http = OkHttpClient(),
            emit = {},
            gmEnabled = { false }
        )
        try {
            val bootstrap = off.bootstrapScript()
            assertTrue("关闭 GM 也必须能注入引导脚本", bootstrap != null)
            assertTrue(bootstrap!!.contains("__olfactGmBridge"))
            assertTrue(bootstrap.contains("writable: false"))
            assertFalse("引导脚本本身不能暴露能力", bootstrap.contains("cap"))
            // 关闭时注入的脚本本体仍不暴露 GM_*。
            val js = off.wrap(script, "run();", "cap")
            assertFalse(js.contains("GM_getValue"))
        } finally {
            off.shutdown()
        }
    }

    @Test
    fun `关闭 GM 时 noframes 守卫仍然存在且不注入 GM`() {
        val off = GmBridge(
            values = GmValueStore(dir),
            http = OkHttpClient(),
            emit = {},
            gmEnabled = { false }
        )
        try {
            val js = off.wrap(script.copy(noFrames = true), "run();", "cap")
            assertTrue(js.startsWith("(function(){\nif (window.top !== window) return;\n"))
            assertFalse(js.contains("GM_getValue"))
            assertFalse(js.contains("__olfactGmBridge"))
        } finally {
            off.shutdown()
        }
    }

    @Test
    fun `xhr 异步回传结果`() {
        val server = cn.olfact.core.testutil.MiniHttpServer { req ->
            if (req.path == "/hello") cn.olfact.core.testutil.MiniHttpServer.Response(
                200,
                "pong".toByteArray(),
                mapOf("Content-Type" to "text/plain")
            ) else cn.olfact.core.testutil.MiniHttpServer.Response(404)
        }.start()
        try {
            val latch = CountDownLatch(1)
            val detailsJson = """{"method":"GET","url":"${server.baseUrl}/hello"}"""
            bridge.dispatch(script.id, "c1", "xhr", args(kotlinx.serialization.json.Json.parseToJsonElement(detailsJson)))
            val deadline = System.currentTimeMillis() + 5000
            while (System.currentTimeMillis() < deadline) {
                val hit = synchronized(emitted) { emitted.firstOrNull { it.contains("pong") } }
                if (hit != null) {
                    latch.countDown()
                    break
                }
                Thread.sleep(50)
            }
            assertTrue("xhr 结果应回传到页面", latch.await(1, TimeUnit.SECONDS))
            val js = synchronized(emitted) { emitted.first { it.contains("pong") } }
            assertTrue(js.contains("__olfactGmResolve"))
            assertTrue(js.contains("status"))
        } finally {
            server.close()
        }
    }
}
