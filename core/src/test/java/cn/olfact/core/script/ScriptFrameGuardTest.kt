package cn.olfact.core.script

import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * iframe 作用域修复：
 * - [ScriptFrameGuard.plan] / [ScriptFrameGuard.guard] 生成的规则必须与 [UserScript.matches] 一致；
 * - 守卫必须在脚本 IIFE 开头、按当前 frame 的 location.href 判定，并且不泄漏顶层变量。
 *
 * 纯 JVM 用例不执行 JS：iframe 场景用「生成器 plan 对拍 + wrap 输出结构断言」覆盖，
 * 真正在 WebView 里执行仍有待真机验证。
 */
class ScriptFrameGuardTest {

    private lateinit var dir: File
    private lateinit var bridge: GmBridge

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("olfact-frame-guard").toFile()
        bridge = GmBridge(GmValueStore(dir), OkHttpClient(), emit = {})
    }

    @After
    fun tearDown() {
        bridge.shutdown()
        dir.deleteRecursively()
    }

    // ------------------------------------------------------------------ 工具

    private fun ruleMatches(rule: ScriptFrameGuard.JsRule, url: String): Boolean {
        val options = HashSet<RegexOption>()
        if ('i' in rule.flags) options.add(RegexOption.IGNORE_CASE)
        if ('m' in rule.flags) options.add(RegexOption.MULTILINE)
        if ('s' in rule.flags) options.add(RegexOption.DOT_MATCHES_ALL)
        return runCatching { Regex(rule.source, options).containsMatchIn(url) }.getOrDefault(false)
    }

    /**
     * 按守卫的判定顺序复刻 JS：可运行 scheme → exclude（仅 URL 未超长）→ 无规则放行 →
     * 有规则但 URL 超长不命中 → include/match 任一命中。
     */
    private fun planMatches(script: UserScript, url: String): Boolean {
        val plan = ScriptFrameGuard.plan(script)
        if (!UrlPatterns.isRunnablePage(url)) return false
        if (plan.alwaysBlocked) return false
        if (url.length <= UrlPatterns.MAX_URL_LENGTH && plan.excludes.any { ruleMatches(it, url) }) return false
        if (!plan.hasRules) return true
        if (url.length > UrlPatterns.MAX_URL_LENGTH) return false
        return plan.includes.any { ruleMatches(it, url) }
    }

    private fun assertEquivalent(script: UserScript, vararg urls: String) {
        for (url in urls) {
            assertEquals("plan 与 UserScript.matches 不一致：$url", script.matches(url), planMatches(script, url))
        }
    }

    private fun testExpr(rule: ScriptFrameGuard.JsRule): String =
        "new g.RegExp(" + ScriptFrameGuard.jsString(rule.source) + "," +
            ScriptFrameGuard.jsString(rule.flags) + ").test(h)"

    // ------------------------------------------------------------------ 用例

    @Test
    fun `无规则脚本只做 scheme 检查并放行所有可运行页面`() {
        val script = UserScript(id = "all", name = "all")
        val guard = ScriptFrameGuard.guard(script)
        assertTrue(guard.startsWith("if(!(function(){try{"))
        assertTrue(guard.endsWith("})())return;\n"))
        assertTrue(guard.contains("g.location.href"))
        assertTrue(guard.contains("return true;"))
        assertFalse("无规则且无 exclude 不需要构造正则", guard.contains("RegExp"))
        assertEquivalent(
            script,
            "https://a.test/",
            "http://a.test/x",
            "file:///tmp/a.html",
            "data:text/html,x",
            "about:blank",
            "blob:https://a.test/1"
        )
    }

    @Test
    fun `只有 exclude 的无规则脚本仍保留排除语义`() {
        val script = UserScript(id = "only-exclude", name = "only-exclude", excludes = listOf("https://x.test/private*"))
        val plan = ScriptFrameGuard.plan(script)
        assertFalse(plan.hasRules)
        assertEquals(1, plan.excludes.size)
        assertTrue(plan.includes.isEmpty())
        val guard = ScriptFrameGuard.guard(script)
        assertTrue(guard.contains("if(h.length<=8192&&(" + testExpr(plan.excludes[0]) + "))return false;"))
        assertTrue(guard.contains("return true;"))
        assertEquivalent(
            script,
            "https://x.test/private/a",
            "https://x.test/public",
            "https://x.test/private",
            "data:text/html,x"
        )
    }

    @Test
    fun `include 与 exclude 规则按 UserScript 语义生成且 exclude 优先`() {
        val script = UserScript(
            id = "matrix",
            name = "matrix",
            matches = listOf("*://*.example.com/*"),
            includes = listOf("/^https:\\/\\/regex\\.test\\//i", "https://glob.test/*"),
            excludes = listOf("*://*.example.com/private/*", "/\\/skip\\b/i")
        )
        val plan = ScriptFrameGuard.plan(script)
        assertFalse(plan.alwaysBlocked)
        assertEquals(2, plan.excludes.size)
        assertEquals(3, plan.includes.size)

        // 生成的规则能用等价 Java 正则复现原规则。
        assertTrue(ruleMatches(plan.includes[0], "https://sub.example.com/a"))
        assertFalse(ruleMatches(plan.includes[0], "https://example.org/a"))
        assertTrue(ruleMatches(plan.includes[1], "https://regex.test/x"))
        assertTrue(ruleMatches(plan.includes[2], "https://glob.test/a/b"))
        assertTrue(ruleMatches(plan.excludes[0], "https://sub.example.com/private/a"))
        assertTrue(ruleMatches(plan.excludes[1], "https://x.test/SKIP/x"))

        // 守卫里 exclude 块出现在 include 返回之前，且规则文本与 plan 一致。
        val guard = ScriptFrameGuard.guard(script)
        val excludeTest = testExpr(plan.excludes[0])
        val includeTest = testExpr(plan.includes[1])
        assertTrue(guard.contains("if(h.length<=8192&&(" + excludeTest + "||"))
        assertTrue(guard.contains("return " + testExpr(plan.includes[0]) + "||" + includeTest + "||"))
        assertTrue("exclude 必须先于 include 判定", guard.indexOf(excludeTest) < guard.indexOf(includeTest))
        assertTrue(guard.contains("if(h.length>8192)return false;"))

        // 主文档／同源 iframe 路径矩阵都与 UserScript.matches 对拍。
        assertEquivalent(
            script,
            "https://sub.example.com/a",
            "https://example.com/a",
            "https://sub.example.com/private/a",
            "https://sub.example.com/PRIVATE/a",
            "https://sub.example.com/skip/x",
            "https://other.test/a",
            "https://regex.test/x",
            "https://REGEX.test/Path",
            "https://regex.test.evil/x",
            "https://glob.test/a/b",
            "https://glob.test/skip/x",
            "http://sub.example.com/a",
            "https://a.b.example.com/a",
            "https://example.com.evil/a",
            "file:///tmp/a",
            "data:text/html,x",
            "about:blank",
            "https://sub.example.com/a?x=1#frag"
        )
    }

    @Test
    fun `iframe 场景按当前 frame 的 location href 判定且守卫在 wrap 开头`() {
        val script = UserScript(
            id = "iframe",
            name = "iframe",
            matches = listOf("https://allowed.test/*"),
            excludes = listOf("https://allowed.test/excluded*"),
            grants = listOf("GM_setValue")
        )
        // 守卫生成函数不接收页面 URL：只能读取运行时的 location.href。
        val guard = ScriptFrameGuard.guard(script)
        assertTrue(guard.contains("g.location.href"))
        assertFalse(guard.contains("window.location"))

        // 主文档 /allowed 命中；同源 iframe /excluded 必须被 exclude 拦住。
        val plan = ScriptFrameGuard.plan(script)
        assertFalse(plan.alwaysBlocked)
        assertEquals(1, plan.includes.size)
        assertEquivalent(
            script,
            "https://allowed.test/allowed",
            "https://allowed.test/excluded/frame",
            "https://allowed.test/other/frame",
            "https://other.test/allowed"
        )
        assertTrue("主文档 /allowed 应命中", planMatches(script, "https://allowed.test/allowed"))
        assertFalse("同源 iframe /excluded 不应命中", planMatches(script, "https://allowed.test/excluded/frame"))

        val js = bridge.wrap(script, "BODY_MARKER();", capability = "cap")
        val guardAt = js.indexOf("if(!(function(){try{")
        val preludeAt = js.indexOf("var __id")
        val bodyAt = js.indexOf("BODY_MARKER")
        assertTrue("守卫必须在 wrap 内", guardAt > 0)
        assertTrue("守卫必须在 prelude 之前", guardAt < preludeAt)
        assertTrue("守卫必须在脚本体之前", guardAt < bodyAt)
        assertTrue("守卫不能被包进用户脚本的 try/catch", guardAt < js.lastIndexOf("\ntry {\n", bodyAt))
        assertTrue(js.contains("g.location.href"))
        assertTrue("脚本仍以 IIFE 闭合", js.trimEnd().endsWith("})();"))
    }

    @Test
    fun `非法与超长规则按不命中处理且非法 exclude 不误伤`() {
        val longPattern = "https://long.test/" + "a".repeat(UrlPatterns.MAX_PATTERN_LENGTH + 10)
        val script = UserScript(
            id = "bad",
            name = "bad",
            matches = listOf("not a match pattern", longPattern),
            includes = listOf("/[unclosed/", longPattern, "https://ok.test/*"),
            excludes = listOf("/[also-bad/", longPattern)
        )
        val plan = ScriptFrameGuard.plan(script)
        assertFalse("非法 exclude 在 Kotlin 侧本来就不命中，不能失败关闭", plan.alwaysBlocked)
        assertEquals("只有合法的 include 被保留", 1, plan.includes.size)
        assertTrue(plan.excludes.isEmpty())
        assertTrue(ruleMatches(plan.includes[0], "https://ok.test/a"))
        assertFalse(ruleMatches(plan.includes[0], "https://other.test/a"))

        val guard = ScriptFrameGuard.guard(script)
        assertFalse("非法规则不应出现在守卫里", guard.contains("unclosed"))
        assertFalse("非法 exclude 不应出现在守卫里", guard.contains("also-bad"))
        assertFalse("超长规则不应出现在守卫里", guard.contains("long.test/"))

        assertEquivalent(
            script,
            "https://ok.test/a",
            "https://other.test/a",
            longPattern,
            "data:text/html,x"
        )

        // 所有规则都非法：Kotlin 侧不命中，守卫也应固定不命中。
        val onlyBad = UserScript(id = "only-bad", name = "only-bad", includes = listOf("/[unclosed/"))
        val onlyBadPlan = ScriptFrameGuard.plan(onlyBad)
        assertTrue(onlyBadPlan.hasRules)
        assertTrue(onlyBadPlan.includes.isEmpty())
        assertTrue(ScriptFrameGuard.guard(onlyBad).contains("return false;"))
        assertEquivalent(onlyBad, "https://ok.test/a", "https://any.test/")
    }

    @Test
    fun `超长 URL 边界与 UserScript matches 一致`() {
        val prefix = "https://x.test/"
        val atLimit = prefix + "a".repeat(UrlPatterns.MAX_URL_LENGTH - prefix.length)
        val overLimit = prefix + "a".repeat(UrlPatterns.MAX_URL_LENGTH - prefix.length + 1)
        assertEquals(UrlPatterns.MAX_URL_LENGTH, atLimit.length)
        assertEquals(UrlPatterns.MAX_URL_LENGTH + 1, overLimit.length)

        val includeOnly = UserScript(id = "limit-inc", name = "limit-inc", includes = listOf("https://x.test/*"))
        assertTrue(includeOnly.matches(atLimit))
        assertFalse("超长 URL 不参与规则匹配", includeOnly.matches(overLimit))
        assertEquivalent(includeOnly, atLimit, overLimit)

        // 无规则 + exclude：超长 URL 时 Kotlin 的 matchesGlob 直接返回 false（不排除），
        // 因此脚本仍按全站放行。
        val excludeOnly = UserScript(id = "limit-exc", name = "limit-exc", excludes = listOf("https://x.test/*"))
        assertFalse(excludeOnly.matches(atLimit))
        assertTrue("超长 URL 上 exclude 不命中，无规则脚本仍放行", excludeOnly.matches(overLimit))
        assertEquivalent(excludeOnly, atLimit, overLimit)
    }

    @Test
    fun `all_urls 与星号通配 match 规则复用 UrlPatterns 语义`() {
        val allUrls = UserScript(id = "all-urls", name = "all-urls", matches = listOf("<all_urls>"))
        val allPlan = ScriptFrameGuard.plan(allUrls)
        assertFalse(allPlan.alwaysBlocked)
        assertEquals(1, allPlan.includes.size)
        assertTrue(ScriptFrameGuard.guard(allUrls).contains("new g.RegExp("))
        assertEquivalent(
            allUrls,
            "http://x.test/a",
            "https://x.test/a",
            "file:///tmp/a",
            "ftp://x.test/a",
            "wss://x.test/a",
            "data:text/html,x",
            "about:blank"
        )

        val wildcard = UserScript(id = "wildcard", name = "wildcard", matches = listOf("*://*/*"))
        assertTrue(ScriptFrameGuard.plan(wildcard).includes.isNotEmpty())
        assertEquivalent(
            wildcard,
            "http://x.test/a",
            "https://x.test/a",
            "wss://x.test/a",
            "file:///tmp/a",
            "data:text/html,x"
        )
    }

    @Test
    fun `Java 专有正则写法不会被不安全地搬进 JS`() {
        val unsafePatterns = listOf(
            "/\\p{L}+/",
            "/\\P{L}+/",
            "/\\Qliteral\\E/",
            "/a++/",
            "/a*+/",
            "/a?+/",
            "/a{2,3}+/",
            "/[a-z&&[^b]]/",
            "/[a[b]]/",
            "/(?i)foo/",
            "/(?i:foo)/",
            "/(?>a)/",
            "/\\R/",
            "/\\h/",
            "/\\v/",
            "/\\X/",
            "/\\A/",
            "/\\z/",
            "/\\Z/",
            "/\\G/",
            "/\\N{LATIN CAPITAL LETTER A}/",
            "/\\e/",
            "/\\a/",
            "/\\x{41}/",
            "/foo/x"
        )
        for (pattern in unsafePatterns) {
            // 前提：Kotlin 侧能把这条规则编译成正则（不是非法规则）。
            assertTrue("测试前提：Kotlin 应接受 $pattern", UrlPatterns.globRegex(pattern) != null)
            val script = UserScript(id = "unsafe", name = "unsafe", includes = listOf(pattern))
            val plan = ScriptFrameGuard.plan(script)
            assertTrue("hasRules 应保持 true：$pattern", plan.hasRules)
            assertTrue("不安全的 include 必须被丢弃：$pattern", plan.includes.isEmpty())
            assertFalse("无法复现的 include 不能放行：$pattern", planMatches(script, "https://x.test/foo"))
            assertTrue("守卫应固定不命中：$pattern", ScriptFrameGuard.guard(script).contains("return false;"))
        }
    }

    @Test
    fun `无法等价复现的 exclude 失败关闭`() {
        val script = UserScript(
            id = "unsafe-exclude",
            name = "unsafe-exclude",
            includes = listOf("https://x.test/*"),
            excludes = listOf("/private/x")
        )
        val plan = ScriptFrameGuard.plan(script)
        assertTrue("不安全的 exclude 不能让脚本继续注入", plan.alwaysBlocked)
        val guard = ScriptFrameGuard.guard(script)
        assertTrue(guard.contains("return false;"))
        assertFalse("失败关闭时不应再尝试匹配 include", guard.contains("new g.RegExp("))
        assertFalse(planMatches(script, "https://x.test/public"))
        assertFalse(planMatches(script, "https://x.test/private"))
        // 与 Kotlin 侧刻意不同：宁可整个脚本不执行，也不越过排除规则。
        assertTrue("Kotlin 侧仍会放行", script.matches("https://x.test/public"))

        // 非法 exclude（Kotlin 本身就不命中）不应失败关闭。
        val invalidExclude = UserScript(
            id = "invalid-exclude",
            name = "invalid-exclude",
            includes = listOf("https://x.test/*"),
            excludes = listOf("/[bad/")
        )
        assertFalse(ScriptFrameGuard.plan(invalidExclude).alwaysBlocked)
        assertTrue(planMatches(invalidExclude, "https://x.test/public"))
        assertEquivalent(invalidExclude, "https://x.test/public", "https://other.test/")
    }

    @Test
    fun `JS 与 Java 语义一致的写法会被保留并正确映射 flags`() {
        val script = UserScript(
            id = "safe",
            name = "safe",
            includes = listOf(
                "/foo/mi",
                "/bar/s",
                "/baz/guy",
                "/(?<n>a)\\k<n>/",
                "/(?<=a)b/",
                "/\\d+\\w*\\s?/",
                "/\\x41\\u0041/"
            )
        )
        val plan = ScriptFrameGuard.plan(script)
        assertEquals(7, plan.includes.size)
        val bySource = plan.includes.associateBy { it.source }
        assertEquals("im", bySource["foo"]!!.flags)
        assertEquals("s", bySource["bar"]!!.flags)
        assertEquals("g/u/y 等 Kotlin 忽略的标志不能带进 JS（g/y 会让 test 有状态）", "", bySource["baz"]!!.flags)
        assertEquals("", bySource["(?<n>a)\\k<n>"]!!.flags)
        assertEquals("", bySource["(?<=a)b"]!!.flags)
        assertEquals("", bySource["\\d+\\w*\\s?"]!!.flags)
        assertEquals("", bySource["\\x41\\u0041"]!!.flags)

        val guard = ScriptFrameGuard.guard(script)
        assertFalse("不能把 g 标志带进 JS", guard.contains("new g.RegExp(\"baz\",\"g"))
        assertTrue(ruleMatches(bySource["foo"]!!, "https://x.test/FOO"))
        assertTrue(ruleMatches(bySource["(?<=a)b"]!!, "ab"))
        assertFalse(ruleMatches(bySource["(?<=a)b"]!!, "xb"))
        assertTrue(ruleMatches(bySource["\\x41\\u0041"]!!, "AA"))
    }

    @Test
    fun `noFrames 守卫仍在最前且 URL 守卫紧随其后`() {
        val script = UserScript(
            id = "nf",
            name = "nf",
            matches = listOf("https://a.test/*"),
            noFrames = true,
            grants = listOf("GM_setValue")
        )
        val js = bridge.wrap(script, "BODY();", capability = "cap")
        assertTrue(js.startsWith("(function(){\nif (window.top !== window) return;\nif(!(function(){try{"))
        val topAt = js.indexOf("window.top !== window")
        val guardAt = js.indexOf("if(!(function(){try{")
        val idAt = js.indexOf("var __id")
        val bodyAt = js.indexOf("BODY();")
        assertTrue(topAt in 0 until guardAt)
        assertTrue(guardAt < idAt && idAt < bodyAt)
        assertTrue(js.contains("g.location.href"))

        // @grant none 路径同样保留 noframes + URL 守卫，且不暴露 GM。
        val none = script.copy(grants = listOf("none"))
        val noneJs = bridge.wrap(none, "BODY();", capability = "must-not-leak")
        assertTrue(noneJs.startsWith("(function(){\nif (window.top !== window) return;\nif(!(function(){try{"))
        assertFalse(noneJs.contains("var GM_"))
        assertFalse(noneJs.contains("must-not-leak"))
        assertTrue(noneJs.indexOf("BODY();") > noneJs.indexOf("if(!(function(){try{"))

        // 关闭 GM 桥的路径同样保留守卫。
        val off = GmBridge(GmValueStore(dir), OkHttpClient(), emit = {}, gmEnabled = { false })
        try {
            val offJs = off.wrap(script, "BODY();", capability = "cap")
            assertTrue(offJs.startsWith("(function(){\nif (window.top !== window) return;\nif(!(function(){try{"))
            assertFalse(offJs.contains("GM_getValue"))
            assertTrue(offJs.contains("g.location.href"))
        } finally {
            off.shutdown()
        }

        // 去掉 @noframes 后只剩 URL 守卫，不再有 window.top 判断。
        val framed = script.copy(noFrames = false)
        val framedJs = bridge.wrap(framed, "BODY();")
        assertFalse(framedJs.contains("window.top !== window"))
        assertTrue(framedJs.startsWith("(function(){\nif(!(function(){try{"))
    }

    @Test
    fun `守卫是单条前置语句且不向脚本顶层泄漏变量`() {
        val script = UserScript(
            id = "scope",
            name = "scope",
            matches = listOf("https://a.test/*"),
            grants = listOf("none")
        )
        val guard = ScriptFrameGuard.guard(script)
        // 整段守卫是一条 if + 嵌套 IIFE 语句；var 全部关在函数表达式内部。
        assertTrue(
            Regex(
                """^if\(!\(function\(\)\{try\{.*\}catch\(e\)\{return false;\}\}\)\(\)\)return;$""",
                RegexOption.DOT_MATCHES_ALL
            ).matches(guard.trim())
        )
        // 用 this 取全局，避免用户脚本顶层 var/function 提升后遮蔽 window/RegExp。
        assertTrue(guard.contains("var g=this;"))
        assertTrue(guard.contains("g.location.href"))
        assertTrue(guard.contains("new g.RegExp("))
        assertFalse(guard.contains("window."))

        val body = "var TOP_LEVEL = 1;\nfunction topLevelFn() { return TOP_LEVEL; }"
        val js = bridge.wrap(script, body)
        assertTrue(js.startsWith("(function(){\nif(!(function(){try{"))
        assertTrue("脚本体必须原样保留", js.contains(body))
        // 守卫之前不存在任何 var/function 声明；守卫之后紧跟原有 try 包装。
        val guardAt = js.indexOf("if(!(function(){try{")
        val tryAt = js.indexOf("try {\nvar TOP_LEVEL")
        assertTrue(guardAt > 0 && tryAt > guardAt)
        assertEquals("守卫后应直接进入原有 try 包装，中间不能多出顶层声明", guardAt + guard.length, tryAt)
    }

    @Test
    fun `规则里的脚本结束标签与引号反斜杠在守卫中安全转义`() {
        val pattern = "/<\\/script>\"x\\\\y/"
        val script = UserScript(id = "esc", name = "esc", includes = listOf(pattern))
        val plan = ScriptFrameGuard.plan(script)
        assertEquals(1, plan.includes.size)
        val rule = plan.includes.single()
        assertEquals("<\\/script>\"x\\\\y", rule.source)
        assertEquals("", rule.flags)
        assertTrue("规则本身应匹配含 </script> 与引号反斜杠的 URL", ruleMatches(rule, "</script>\"x\\y"))

        // jsString 的基础转义：</script> 与 U+2028/2029、引号、反斜杠、换行。
        assertEquals("\"\\u003c/script\\u003e\"", ScriptFrameGuard.jsString("</script>"))
        assertEquals("\"a\\\"b\"", ScriptFrameGuard.jsString("a\"b"))
        assertEquals("\"a\\\\b\"", ScriptFrameGuard.jsString("a\\b"))
        assertEquals("\"a\\nb\"", ScriptFrameGuard.jsString("a\nb"))
        assertEquals("\"a\\tb\"", ScriptFrameGuard.jsString("a\tb"))
        assertEquals("\"a\\u2028b\"", ScriptFrameGuard.jsString("a\u2028b"))
        assertEquals("\"a\\u2029b\"", ScriptFrameGuard.jsString("a\u2029b"))

        val guard = ScriptFrameGuard.guard(script)
        assertFalse("守卫里不能出现原始 </script>", guard.contains("</script"))
        assertTrue(guard.contains("\\u003c"))
        assertTrue(guard.contains("\\u003e"))
        assertTrue("守卫里的规则字符串必须与 jsString 一致", guard.contains(testExpr(rule)))
        // 转义后仍是合法 JS 字符串：引号与反斜杠成对转义。
        assertTrue(guard.contains("new g.RegExp(" + ScriptFrameGuard.jsString(rule.source) + ","))

        val js = bridge.wrap(script, "BODY();")
        assertFalse("注入脚本里不能出现原始 </script>", js.contains("</script"))
        assertTrue(js.contains(testExpr(rule)))
    }
}
