package cn.olfact.core.script

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * rc28 F 组：桥接层的三个新能力（GM_download / GM_registerMenuCommand / @resource 读取）。
 */
class GmBridgeGm28Test {

    private lateinit var dir: File
    private lateinit var menus: ScriptMenuStore
    private lateinit var bridge: GmBridge

    private val script = UserScript(
        id = "script28",
        name = "带依赖的脚本",
        requires = listOf("https://cdn.example/lib.js"),
        resources = listOf(ScriptResource("logo", "https://cdn.example/logo.png"))
    )

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("olfact-gm28").toFile()
        menus = ScriptMenuStore()
        bridge = GmBridge(
            values = GmValueStore(dir),
            http = OkHttpClient(),
            emit = {},
            menus = menus
        )
    }

    @After
    fun tearDown() {
        bridge.shutdown()
        dir.deleteRecursively()
    }

    private fun args(vararg items: JsonElement): String = JsonArray(items.toList()).toString()

    @Test
    fun `未接线下载时返回错误字符串`() {
        val result = bridge.dispatch(script.id, "", "download", args(JsonPrimitive("""{"url":"https://x.test/a"}""")))
        assertTrue("缺少下载服务要返回可读错误", result.contains("下载服务"))
        assertTrue(result.isNotEmpty())
    }

    @Test
    fun `下载回调的 null 表示成功 非空表示错误`() {
        val received = ArrayList<String>()
        bridge.downloadHandler = { details ->
            received.add(details)
            if (details.contains("bad")) "下载被拒绝" else null
        }
        assertEquals("", bridge.dispatch(script.id, "", "download", args(JsonPrimitive("""{"url":"https://x.test/ok"}"""))))
        assertEquals("下载被拒绝", bridge.dispatch(script.id, "", "download", args(JsonPrimitive("""{"url":"https://x.test/bad"}"""))))
        assertEquals(2, received.size)
        assertTrue(received[0].contains("ok"))
    }

    @Test
    fun `菜单命令注册与注销`() {
        val id = bridge.dispatch(
            script.id,
            "",
            "menuRegister",
            args(JsonPrimitive("打开面板"), JsonPrimitive("https://a.example/page"), JsonPrimitive("带依赖的脚本"))
        )
        assertTrue("注册成功要返回命令 id", id.isNotBlank())
        val command = menus.list().single()
        assertEquals("打开面板", command.caption)
        assertEquals(script.id, command.scriptId)
        assertEquals("https://a.example/page", command.pageUrl)

        assertEquals("", bridge.dispatch(script.id, "", "menuUnregister", args(JsonPrimitive(id))))
        assertEquals(0, menus.count())
    }

    @Test
    fun `resource 文本与地址回传 JSON 字符串`() {
        bridge.resourceText = { url -> if (url.endsWith("logo.png")) "PNG-TEXT" else null }
        bridge.resourceDataUrl = { url -> if (url.endsWith("logo.png")) "data:image/png;base64,AAAA" else null }
        assertEquals(
            GmBridge.jsString("PNG-TEXT"),
            bridge.dispatch(script.id, "", "resourceText", args(JsonPrimitive("https://cdn.example/logo.png")))
        )
        assertEquals(
            GmBridge.jsString("data:image/png;base64,AAAA"),
            bridge.dispatch(script.id, "", "resourceUrl", args(JsonPrimitive("https://cdn.example/logo.png")))
        )
        assertEquals("", bridge.dispatch(script.id, "", "resourceText", args(JsonPrimitive("https://cdn.example/none"))))
        assertEquals("", bridge.dispatch(script.id, "", "resourceText", args(JsonPrimitive(""))))
    }

    @Test
    fun `prelude 暴露新 GM API 且带依赖元数据`() {
        val js = bridge.wrap(script, "MAIN_BODY();")
        assertTrue(js.contains("var GM_download = function"))
        assertTrue(js.contains("var GM_registerMenuCommand = function"))
        assertTrue(js.contains("var GM_unregisterMenuCommand = function"))
        assertTrue(js.contains("var GM_getResourceText = function"))
        assertTrue(js.contains("var GM_getResourceURL = function"))
        assertTrue(js.contains("window.__olfactGmMenuInvoke"))
        assertTrue(js.contains("GM.download = function"))
        assertTrue(js.contains("GM.getResourceText = function"))
        assertTrue(js.contains("\"requires\":[\"https://cdn.example/lib.js\"]"))
        assertTrue(js.contains("\"resources\":[{\"name\":\"logo\",\"url\":\"https://cdn.example/logo.png\"}]"))
        assertTrue("脚本体要能看见 GM_* 闭包变量", js.indexOf("var GM_download") < js.indexOf("MAIN_BODY"))
        assertTrue(js.trimEnd().endsWith("})();"))
    }

    @Test
    fun `菜单命令 id 是 JS 安全字符串`() {
        val id = menus.register(script.id, script.name, "x", "https://a.example/")!!
        assertNotNull(ScriptMenuRunner.invocationScript(id))
        assertTrue(ScriptMenuRunner.invocationScript(id).contains(GmBridge.jsString(id)))
        assertFalse(ScriptMenuRunner.invocationScript(id).contains("\n"))
    }
}
