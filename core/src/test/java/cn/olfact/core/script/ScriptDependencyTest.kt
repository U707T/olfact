package cn.olfact.core.script

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/**
 * rc28 F 组：`@require` / `@resource` 解析去重、缓存、注入顺序。
 */
class ScriptDependencyTest {

    private val dirs = ArrayList<File>()

    @After
    fun tearDown() {
        dirs.forEach { it.deleteRecursively() }
    }

    private fun tempDir(prefix: String): File =
        Files.createTempDirectory(prefix).toFile().also { dirs.add(it) }

    private fun parserSample(header: String): String = """
        // ==UserScript==
        // @name         Deps
        // @namespace    olfact
        // @match        *://example.com/*
        $header
        // ==/UserScript==
        document.body.dataset.olfact = "ran";
    """.trimIndent()

    @Test
    fun `解析 require 并按声明顺序去重`() {
        val parsed = UserScriptParser.parse(
            parserSample(
                """
                // @require      https://cdn.example/lib-a.js
                // @require      https://cdn.example/lib-b.js
                // @require      https://cdn.example/lib-a.js
                """.trimIndent()
            )
        )!!
        assertEquals(
            listOf("https://cdn.example/lib-a.js", "https://cdn.example/lib-b.js"),
            parsed.meta.requires
        )
        assertTrue(parsed.meta.hasDependencies)
        assertTrue("require" in parsed.keys)
    }

    @Test
    fun `不支持的依赖地址被忽略并给出警告`() {
        val parsed = UserScriptParser.parse(
            parserSample(
                """
                // @require      ftp://cdn.example/lib.js
                // @require      ./relative/lib.js
                // @require      https://cdn.example/ok.js
                """.trimIndent()
            )
        )!!
        assertEquals(listOf("https://cdn.example/ok.js"), parsed.meta.requires)
        assertTrue("不受支持的地址要有日志/警告", parsed.warnings.size >= 2)
    }

    @Test
    fun `解析 resource 的命名写法与简写`() {
        val parsed = UserScriptParser.parse(
            parserSample(
                """
                // @resource     logo https://cdn.example/logo.png
                // @resource     https://cdn.example/data.json
                // @resource     logo https://cdn.example/other.png
                """.trimIndent()
            )
        )!!
        assertEquals(2, parsed.meta.resources.size)
        assertEquals("logo", parsed.meta.resources[0].name)
        // 同名资源后声明覆盖先声明（GM_getResourceText 按名字取，只能有一份）
        assertEquals("https://cdn.example/other.png", parsed.meta.resources[0].url)
        assertEquals("data", parsed.meta.resources[1].name)
        assertEquals("https://cdn.example/data.json", parsed.meta.resources[1].url)
    }

    @Test
    fun `旧索引没有依赖字段时照样能读`() {
        val dir = tempDir("olfact-deps-old")
        val store = ScriptStore(dir)
        store.install(parserSample("// @require https://cdn.example/a.js"))
        val reopened = ScriptStore(dir)
        assertEquals(listOf("https://cdn.example/a.js"), reopened.list().single().requires)
    }

    @Test
    fun `手动刷新共享依赖只请求一次且失败保留旧缓存`() {
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val n = requests.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (n == 1) 200 else 503).message("test")
                .body("version $n".toResponseBody()).build()
        }.build()
        val deps = ScriptDependencyStore(tempDir("olfact-refresh"), client)
        val url = "https://cdn.example/shared.js"
        val scripts = listOf(
            UserScript("a", "a", requires = listOf(url)),
            UserScript("b", "b", resources = listOf(ScriptResource("data", url)))
        )
        fun awaitIdle() {
            val start = System.nanoTime()
            while (deps.pendingCount() > 0 && System.nanoTime() - start < 5_000_000_000L) Thread.sleep(10)
            assertEquals(0, deps.pendingCount())
        }
        try {
            deps.cacheFile(url).writeText("old")
            deps.prefetch(scripts)
            awaitIdle()
            assertEquals(0, requests.get())
            repeat(2) {
                deps.prefetch(scripts, refresh = true)
                awaitIdle()
                assertEquals(it + 1, requests.get())
                assertEquals("version 1", deps.resourceText(url))
            }
        } finally {
            deps.shutdown()
        }
    }

    @Test
    fun `依赖缓存按 URL 复用且状态正确`() {
        val dir = tempDir("olfact-deps-cache")
        val scripts = listOf(
            UserScript(
                id = "s1",
                name = "s1",
                requires = listOf("https://cdn.example/a.js", "https://cdn.example/b.js"),
                resources = listOf(ScriptResource("icon", "https://cdn.example/icon.png"))
            )
        )
        val deps = ScriptDependencyStore(dir, OkHttpClient(), autoDownload = false)
        try {
            assertEquals(ScriptDependencyStore.Status(total = 3, cached = 0), deps.scriptStatus(scripts))
            deps.cacheFile("https://cdn.example/a.js").apply {
                parentFile.mkdirs()
                writeText("var a = 1;")
            }
            assertEquals(ScriptDependencyStore.Status(total = 3, cached = 1), deps.scriptStatus(scripts))
            assertTrue(deps.isCached("https://cdn.example/a.js"))
            assertFalse(deps.isCached("https://cdn.example/b.js"))

            // 只返回已缓存的依赖，且保持脚本声明顺序
            val cached = deps.requiresFor(scripts.single())
            assertEquals(1, cached.size)
            assertEquals("https://cdn.example/a.js", cached[0].url)
            assertEquals("var a = 1;", cached[0].code)
        } finally {
            deps.shutdown()
        }
    }

    @Test
    fun `resource 文本与 data URL 从缓存读取`() {
        val dir = tempDir("olfact-deps-res")
        val deps = ScriptDependencyStore(dir, OkHttpClient(), autoDownload = false)
        try {
            val textUrl = "https://cdn.example/hello.txt"
            deps.cacheFile(textUrl).apply {
                parentFile.mkdirs()
                writeText("hi")
            }
            assertEquals("hi", deps.resourceText(textUrl))

            val pngUrl = "https://cdn.example/dot.png"
            deps.cacheFile(pngUrl).apply {
                parentFile.mkdirs()
                writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
            }
            val dataUrl = deps.resourceDataUrl(pngUrl)
            assertNotNull(dataUrl)
            assertTrue(dataUrl!!.startsWith("data:image/png;base64,"))
            assertNull("没缓存的资源不能编出内容", deps.resourceDataUrl("https://cdn.example/none.png"))
        } finally {
            deps.shutdown()
        }
    }

    @Test
    fun `注入时 require 按顺序拼在脚本体之前`() {
        val dir = tempDir("olfact-deps-inject")
        val store = ScriptStore(dir)
        val source = """
            // ==UserScript==
            // @name         Ordered
            // @namespace    olfact
            // @match        *://example.com/*
            // @require      https://cdn.example/first.js
            // @require      https://cdn.example/second.js
            // @require      https://cdn.example/missing.js
            // ==/UserScript==
            BODY_MARKER();
        """.trimIndent()
        store.install(source)
        val bridge = GmBridge(GmValueStore(dir), OkHttpClient(), emit = {})
        val deps = ScriptDependencyStore(dir, OkHttpClient(), autoDownload = false)
        deps.cacheFile("https://cdn.example/first.js").apply {
            parentFile.mkdirs()
            writeText("var FIRST_LIB = 1;")
        }
        deps.cacheFile("https://cdn.example/second.js").apply {
            parentFile.mkdirs()
            writeText("var SECOND_LIB = 1;")
        }
        val impl = ScriptSourceImpl(store, bridge, dependencies = deps)
        try {
            // 脚本没写 @run-at，默认 document-end 阶段注入
            val js = impl.scriptsFor("https://example.com/page", RunAt.DOCUMENT_END, "cap").single().js
            val first = js.indexOf("FIRST_LIB")
            val second = js.indexOf("SECOND_LIB")
            val body = js.indexOf("BODY_MARKER")
            assertTrue("第一份依赖要注入", first > 0)
            assertTrue("依赖顺序必须是声明顺序", first < second)
            assertTrue("依赖要在脚本体之前", second < body)
            assertTrue("缺依赖只跳过，不影响注入", js.contains("==require: https://cdn.example/first.js =="))
            assertFalse("缺失依赖的内容不会被拼进来", js.contains("missing.js =="))
            assertTrue("脚本仍以 IIFE 闭合", js.trimEnd().endsWith("})();"))
            // 依赖与脚本体必须处于同一作用域：旧实现给每个依赖单独包 try {}，
            // 块级作用域会让依赖导出的 const/let/class 对脚本体不可见。
            val depSection = js.substring(
                js.indexOf("==require: https://cdn.example/first.js =="),
                body
            )
            assertFalse("依赖不能再被单独的 try 块包裹", depSection.contains("try {"))
            assertFalse("不应再有单个依赖的 catch 包装", js.contains("__olfactRequireErr"))
        } finally {
            impl.shutdown()
            bridge.shutdown()
        }
    }

    @Test
    fun `依赖缓存文件名与 URL 一一对应`() {
        val dir = tempDir("olfact-deps-name")
        val deps = ScriptDependencyStore(dir, OkHttpClient(), autoDownload = false)
        try {
            val a = deps.cacheFile("https://cdn.example/a.js")
            val b = deps.cacheFile("https://cdn.example/a.js?v=2")
            assertFalse("不同 URL 不能共用缓存文件", a.name == b.name)
            assertTrue(a.name.endsWith(".js"))
            assertEquals(a.name, deps.cacheFile("https://cdn.example/a.js").name)
        } finally {
            deps.shutdown()
        }
    }
}
