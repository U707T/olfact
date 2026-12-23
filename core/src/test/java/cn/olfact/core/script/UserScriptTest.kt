package cn.olfact.core.script

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class UserScriptTest {

    private val sample = """
        // ==UserScript==
        // @name         Olfact 去广告
        // @namespace    https://olfact.cn/scripts
        // @version      1.2.3
        // @description  去掉示例站的广告位
        // @match        *://*.example.com/*
        // @match        https://news.example.org/*
        // @exclude      *://*.example.com/private/*
        // @run-at       document-start
        // @grant        GM_addStyle
        // @grant        GM_setValue
        // ==/UserScript==

        document.querySelectorAll('.ad').forEach(function (el) { el.remove(); });
    """.trimIndent()

    @Test
    fun `解析元数据与脚本体`() {
        val parsed = UserScriptParser.parse(sample, "https://greasyfork.org/x.user.js")
        assertNotNull(parsed)
        val meta = parsed!!.meta
        assertEquals("Olfact 去广告", meta.name)
        assertEquals("https://olfact.cn/scripts", meta.namespace)
        assertEquals("1.2.3", meta.version)
        assertEquals(RunAt.DOCUMENT_START, meta.runAt)
        assertEquals(2, meta.matches.size)
        assertEquals(listOf("GM_addStyle", "GM_setValue"), meta.grants)
        assertTrue(meta.hasGmApi)
        assertTrue("正常元数据头必须标记 hasMetadata", parsed.hasMetadata)
        assertTrue(parsed.body.contains("querySelectorAll"))
    }

    @Test
    fun `无效 match 警告且不回退到全站匹配`() {
        for (rule in listOf("", "not-a-pattern", "https:///path")) {
            val parsed = UserScriptParser.parse("// ==UserScript==\n// @match\t$rule\n// ==/UserScript==\nrun()")!!
            assertTrue(parsed.warnings.any { "@match" in it })
            assertFalse(parsed.meta.matches("https://example.com/"))
        }
        assertTrue(UserScriptParser.parse(sample)!!.warnings.isEmpty())
    }

    @Test
    fun `match 与 exclude 语义`() {
        val meta = UserScriptParser.parse(sample)!!.meta
        assertTrue(meta.matches("https://www.example.com/a"))
        assertTrue(meta.matches("http://example.com/"))
        assertTrue(meta.matches("https://news.example.org/2024"))
        assertFalse(meta.matches("https://www.example.com/private/x"))
        assertFalse(meta.matches("https://other.com/"))
    }

    @Test
    fun `通配 include 生效`() {
        val script = UserScript(
            id = "1",
            name = "t",
            includes = listOf("*://example.net/*"),
            excludes = listOf("*://example.net/skip*")
        )
        assertTrue(script.matches("https://example.net/a"))
        assertFalse(script.matches("https://example.net/skip/1"))
        assertFalse(script.matches("https://example.org/a"))
    }

    @Test
    fun `同名脚本 id 稳定`() {
        val a = UserScriptParser.parse(sample)!!.meta.id
        val b = UserScriptParser.parse(sample)!!.meta.id
        assertEquals(a, b)
    }

    @Test
    fun `裸脚本也能安装`() {
        val parsed = UserScriptParser.parse("document.body.style.background='#000';", "https://example.com/x.user.js")
        assertNotNull(parsed)
        assertEquals("example.com", parsed!!.meta.name)
        assertEquals(1, parsed.warnings.size)
        assertFalse("裸脚本不能被当成有元数据头，否则会冲掉调用方规则", parsed.hasMetadata)
    }

    @Test
    fun `未知 run-at 落回 document-end`() {
        val text = """
            // ==UserScript==
            // @name   x
            // @run-at weird-stage
            // ==/UserScript==
            console.log(1);
        """.trimIndent()
        assertEquals(RunAt.DOCUMENT_END, UserScriptParser.parse(text)!!.meta.runAt)
    }

    @Test
    fun `解析并持久化无值 noframes 标记`() {
        val text = """
            // ==UserScript==
            // @name         Frame Guard
            // @namespace    test
            // @match        *://*.example.com/*
            // @noframes
            // ==/UserScript==
            console.log(1);
        """.trimIndent()
        val parsed = UserScriptParser.parse(text)!!
        assertTrue(parsed.meta.noFrames)
        assertTrue("noframes" in parsed.keys)
        assertTrue(parsed.hasMetadata)

        val dir = Files.createTempDirectory("olfact-scripts-noframes").toFile()
        try {
            val store = ScriptStore(dir)
            val id = store.install(text)!!.meta.id
            val reopened = ScriptStore(dir).find(id)!!
            assertTrue("索引重开后仍保留 noframes", reopened.noFrames)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `旧索引缺少 noframes 字段时默认 false 且保留其他元数据`() {
        val dir = Files.createTempDirectory("olfact-scripts-old-index").toFile()
        try {
            val store = ScriptStore(dir)
            val oldId = "old-script"
            store.bodyFile(oldId).writeText("console.log('old');")
            File(dir, "index.json").writeText(
                """
                {
                  "version": 1,
                  "items": [
                    {
                      "id": "old-script",
                      "name": "Old Script",
                      "namespace": "legacy",
                      "version": "1.5",
                      "matches": ["https://old.example/*"],
                      "grants": ["GM_setValue"],
                      "runAt": "DOCUMENT_START",
                      "enabled": true,
                      "installedAt": 111,
                      "updatedAt": 222
                    }
                  ]
                }
                """.trimIndent()
            )

            val reopened = ScriptStore(dir)
            val meta = reopened.find(oldId)!!
            assertFalse("旧索引没有 noframes 时不能默认启用顶层守卫", meta.noFrames)
            assertEquals("Old Script", meta.name)
            assertEquals("legacy", meta.namespace)
            assertEquals("1.5", meta.version)
            assertEquals(listOf("https://old.example/*"), meta.matches)
            assertEquals(listOf("GM_setValue"), meta.grants)
            assertEquals(RunAt.DOCUMENT_START, meta.runAt)
            assertEquals(111L, meta.installedAt)
            assertEquals("console.log('old');", reopened.body(oldId))
            assertFalse(UserScript(id = "fresh", name = "fresh").noFrames)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `仓库安装 停用 删除 全流程`() {
        val dir = Files.createTempDirectory("olfact-scripts").toFile()
        val store = ScriptStore(dir)
        val installed = store.install(sample, "https://greasyfork.org/x.user.js")
        assertNotNull(installed)
        val id = installed!!.meta.id

        assertEquals(1, store.count())
        assertTrue(store.body(id)!!.contains("querySelectorAll"))
        assertEquals(1, store.enabledFor("https://www.example.com/a", RunAt.DOCUMENT_START).size)
        assertEquals(0, store.enabledFor("https://www.example.com/a", RunAt.DOCUMENT_END).size)

        store.setEnabled(id, false)
        assertEquals(0, store.enabledFor("https://www.example.com/a", RunAt.DOCUMENT_START).size)

        // 重新打开一个新 store：索引与脚本体都要能读回来
        val reopened = ScriptStore(dir)
        assertEquals(1, reopened.count())
        assertFalse(reopened.list()[0].enabled)

        assertTrue(reopened.delete(id))
        assertEquals(0, ScriptStore(dir).count())
        dir.deleteRecursively()
    }

    @Test
    fun `脚本源只返回 document-start 命中项`() {
        val dir = Files.createTempDirectory("olfact-scripts2").toFile()
        val store = ScriptStore(dir)
        store.install(sample)
        val bridge = GmBridge(GmValueStore(dir), okhttp3.OkHttpClient(), emit = {})
        val source = ScriptSourceImpl(store, bridge)

        val scripts = source.documentStartScripts("https://www.example.com/a")
        assertEquals(1, scripts.size)
        assertTrue(scripts[0].js.contains("GM_getValue"))
        assertTrue(scripts[0].js.trimEnd().endsWith("})();"))
        // 脚本有 @match 规则：只允许注入当前页面 origin，避免跨源 iframe 执行（审计 🟡-3）。
        assertEquals(setOf("https://www.example.com"), scripts[0].allowedOriginRules)
        assertEquals(0, source.documentStartScripts("https://other.com/").size)

        assertEquals("bridge 必须可由 app 接线读取", bridge, source.bridge)
        val capped = source.documentStartScriptsFor("https://www.example.com/a", "cap-1")
        assertTrue(capped.single().js.contains("var __cap = \"cap-1\";"))
        val late = source.scriptsFor("https://www.example.com/a", RunAt.DOCUMENT_START, "cap-2")
        assertTrue(late.single().js.contains("var __cap = \"cap-2\";"))
        assertTrue(
            "未传 capability 的旧接口不能意外带上空能力以外的值",
            scripts[0].js.contains("var __cap = \"\";")
        )

        dir.deleteRecursively()
        bridge.shutdown()
    }
}
