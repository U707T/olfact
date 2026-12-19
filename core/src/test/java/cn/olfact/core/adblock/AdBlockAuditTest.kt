package cn.olfact.core.adblock

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 广告拦截审计回归：
 * - 请求类型（Accept / Sec-Fetch-Dest / 后缀 / 是否主框架）能正确映射到规则引擎；
 * - 带 `$script` / `$image` / `$document` / `$subdocument` / `$xhr` 等类型选项的规则按真实语义生效；
 * - 真实 EasyList China + 两条内置 asset 在生产上限（3 万）下不截断，典型广告命中、正常内容不误伤；
 * - 不依赖本机样本的 fixture 覆盖类型选项与 30k 上限，CI 也能跑。
 */
class AdBlockAuditTest {

    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("olfact-adblock-audit").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun readAsset(name: String): String {
        val candidates = listOf(
            File("src/main/assets/adblock/$name"),
            File("core/src/main/assets/adblock/$name")
        )
        return candidates.firstOrNull { it.isFile }?.readText()
            ?: error("找不到 asset $name，工作目录=${File(".").absolutePath}")
    }

    private fun typeOf(url: String, accept: String?, dest: String?, main: Boolean = false): ResourceType =
        ResourceType.fromRequest(url, accept, dest, isForMainFrame = main)

    @Test
    fun `request hints map to resource types`() {
        assertEquals(ResourceType.SCRIPT, ResourceType.fromRequest("https://x.test/a.js", null, "script"))
        assertEquals(ResourceType.SCRIPT, ResourceType.fromRequest("https://x.test/a", "application/javascript", null))
        assertEquals(ResourceType.SCRIPT, ResourceType.fromRequest("https://x.test/a.js", "*/*", null))
        assertEquals(ResourceType.IMAGE, ResourceType.fromRequest("https://x.test/a.png", null, "image"))
        assertEquals(ResourceType.IMAGE, ResourceType.fromRequest("https://x.test/a", "image/webp,*/*", null))
        assertEquals(ResourceType.STYLESHEET, ResourceType.fromRequest("https://x.test/a.css", null, null))
        assertEquals(ResourceType.XMLHTTPREQUEST, ResourceType.fromRequest("https://x.test/api/data.json", null, null))
        assertEquals(
            "带 dest=document 的主框架才是 DOCUMENT",
            ResourceType.DOCUMENT,
            ResourceType.fromRequest("https://x.test/", "text/html", "document", isForMainFrame = true)
        )
        assertEquals(
            "非主框架的 document 是子文档",
            ResourceType.SUBDOCUMENT,
            ResourceType.fromRequest("https://x.test/frame", "text/html", "document")
        )
        assertEquals(ResourceType.SUBDOCUMENT, ResourceType.fromRequest("https://x.test/frame", null, "iframe"))
        assertEquals(ResourceType.MEDIA, ResourceType.fromRequest("https://x.test/v.mp4", "video/mp4", null))
        assertEquals(ResourceType.MEDIA, ResourceType.fromRequest("https://x.test/v", null, "video"))
        // Sec-Fetch-Dest 优先于扩展名：fetch() 取回 .js 文本（dest=empty）仍是 xhr，不是页面脚本。
        assertEquals(ResourceType.XMLHTTPREQUEST, ResourceType.fromRequest("https://x.test/a.js", "application/javascript", "empty"))
    }

    @Test
    fun `main frame document is DOCUMENT while subframe navigations are SUBDOCUMENT`() {
        val htmlAccept = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
        // 主框架：dest=document 或无提示都必须是 DOCUMENT。
        assertEquals(ResourceType.DOCUMENT, typeOf("https://x.test/", htmlAccept, "document", main = true))
        assertEquals(ResourceType.DOCUMENT, typeOf("https://x.test/", "text/html", null, main = true))
        assertEquals(
            "主框架即使没带 Accept / dest，导航类型也是 document（不能因 .json 后缀猜成 XHR）",
            ResourceType.DOCUMENT,
            typeOf("https://x.test/api.json", "*/*", null, main = true)
        )
        // 子框架导航：WebView 对 iframe 也可能报 document（非主框架），必须归 SUBDOCUMENT。
        assertEquals(ResourceType.SUBDOCUMENT, typeOf("https://x.test/frame", htmlAccept, "document"))
        assertEquals(ResourceType.SUBDOCUMENT, typeOf("https://x.test/frame", "text/html", null))
        assertEquals(ResourceType.SUBDOCUMENT, typeOf("https://x.test/frame", "application/xhtml+xml", null))
        assertEquals(ResourceType.SUBDOCUMENT, typeOf("https://x.test/frame.html", "*/*", null))
        // 完全没有 Accept / dest / 扩展名时无法判断是导航还是普通资源，保守归 OTHER（见 fromRequest 取舍）。
        assertEquals(ResourceType.OTHER, typeOf("https://x.test/frame", null, null))
        // 显式 iframe/frame 目标不管主框架标志都是子文档。
        assertEquals(ResourceType.SUBDOCUMENT, typeOf("https://x.test/frame", "text/html", "iframe"))
        assertEquals(ResourceType.SUBDOCUMENT, typeOf("https://x.test/frame", "text/html", "frame"))
        // object / embed → OBJECT；fetch / XHR 的 empty → XMLHTTPREQUEST。
        assertEquals(ResourceType.OBJECT, typeOf("https://x.test/player", null, "embed"))
        assertEquals(ResourceType.OBJECT, typeOf("https://x.test/player", null, "object"))
        assertEquals(ResourceType.XMLHTTPREQUEST, typeOf("https://x.test/api", null, "empty"))
        assertEquals(ResourceType.FONT, typeOf("https://x.test/f", "font/woff2", null))
    }

    @Test
    fun `fetch and XHR Accept hints map to XMLHTTPREQUEST`() {
        assertEquals(ResourceType.XMLHTTPREQUEST, typeOf("https://x.test/api", "application/json", null))
        assertEquals(ResourceType.XMLHTTPREQUEST, typeOf("https://x.test/api", "application/json, text/plain, */*", null))
        assertEquals(ResourceType.XMLHTTPREQUEST, typeOf("https://x.test/api", "application/vnd.api+json", null))
        assertEquals(ResourceType.XMLHTTPREQUEST, typeOf("https://x.test/events", "text/event-stream", null))
        assertEquals(ResourceType.XMLHTTPREQUEST, typeOf("https://x.test/form", "application/x-www-form-urlencoded", null))
        assertEquals(ResourceType.XMLHTTPREQUEST, typeOf("https://x.test/api", "application/xml", null))
        assertEquals(ResourceType.XMLHTTPREQUEST, typeOf("https://x.test/api", "text/plain", null))
        // 只有 */* 且 URL 带扩展名时仍可靠后缀识别。
        assertEquals(ResourceType.XMLHTTPREQUEST, typeOf("https://x.test/api.json", "*/*", null))
        // 只有 */* 且无扩展名：非主框架下无法与普通资源区分，保守归 OTHER，不扩大 $xhr 误杀面。
        assertEquals(ResourceType.OTHER, typeOf("https://x.test/track", "*/*", null))
        assertEquals(ResourceType.OTHER, typeOf("https://x.test/track", null, null))
    }

    @Test
    fun `document and subdocument options follow the real frame semantics`() {
        val engine = KotlinAdBlockEngine(
            FilterListParser.parse(
                """
                ||ads.test/only-main^${'$'}document
                ||ads.test/only-frame^${'$'}subdocument
                ||ads.test/xhr-api^${'$'}xhr
                ||ads.test/fetch-api^${'$'}fetch
                ||ads.test/legacy-api^${'$'}xmlhttprequest
                ||ads.test/loader.js^${'$'}script
                """.trimIndent(),
                "types"
            )
        )
        fun blocked(url: String, accept: String?, dest: String?, main: Boolean = false): Boolean {
            val type = ResourceType.fromRequest(url, accept, dest, isForMainFrame = main)
            return engine.check(url, "https://news.test/", type)
        }

        // $document 只命中主框架；同样带 Sec-Fetch-Dest=document 的 iframe 不能被它误杀。
        assertTrue(blocked("https://ads.test/only-main", "text/html", "document", main = true))
        assertFalse(blocked("https://ads.test/only-main", "text/html", "document", main = false))
        assertFalse(blocked("https://ads.test/only-main", "text/html", null, main = false))
        // $subdocument 命中子框架（iframe 目标或非主框架的 document / text/html），不命中主框架。
        assertTrue(blocked("https://ads.test/only-frame", "text/html", "iframe"))
        assertTrue(blocked("https://ads.test/only-frame", "text/html", "document", main = false))
        assertTrue(blocked("https://ads.test/only-frame", "text/html", null, main = false))
        assertFalse(blocked("https://ads.test/only-frame", "text/html", "document", main = true))
        // XHR 别名 / 标准名都按 XMLHTTPREQUEST 生效；同一 URL 作为 script 不应命中 $xhr。
        assertTrue(blocked("https://ads.test/xhr-api", "application/json", null))
        assertTrue(blocked("https://ads.test/fetch-api", "*/*", "empty"))
        assertTrue(blocked("https://ads.test/legacy-api", "application/json, text/plain, */*", null))
        assertFalse(blocked("https://ads.test/xhr-api", null, "script"))
        assertFalse(blocked("https://ads.test/fetch-api", "application/javascript", "script"))
        assertTrue(blocked("https://ads.test/loader.js", "*/*", "script"))
        assertFalse(blocked("https://ads.test/loader.js", "application/json", null))
    }

    @Test
    fun `parser accepts xhr and fetch aliases while keeping xmlhttprequest`() {
        val parsed = FilterListParser.parse(
            """
            ||api.test/data${'$'}xhr
            ||api.test/submit${'$'}fetch
            ||api.test/legacy${'$'}xmlhttprequest
            ||api.test/negative${'$'}~xhr
            """.trimIndent(),
            "aliases"
        )
        assertEquals(4, parsed.networkRules.size)
        assertEquals(0, parsed.skipped)
        val byPattern = parsed.networkRules.associateBy { it.pattern }
        listOf("||api.test/data", "||api.test/submit", "||api.test/legacy").forEach { pattern ->
            assertEquals("$pattern 的选项应解析为 XMLHTTPREQUEST", setOf(ResourceType.XMLHTTPREQUEST), byPattern.getValue(pattern).types)
        }
        assertEquals(setOf(ResourceType.XMLHTTPREQUEST), byPattern.getValue("||api.test/negative").typesExcluded)
        // 标准名与别名都能在类型字符串重载里使用；枚举的 optionName 仍是 Rust 侧标准名。
        assertEquals(ResourceType.XMLHTTPREQUEST, ResourceType.fromOption("xhr"))
        assertEquals(ResourceType.XMLHTTPREQUEST, ResourceType.fromOption("fetch"))
        assertEquals(ResourceType.XMLHTTPREQUEST, ResourceType.fromOption("xmlhttprequest"))
        assertEquals("xmlhttprequest", ResourceType.XMLHTTPREQUEST.optionName)
        // 未知选项仍然整条丢弃（不能因为补别名而放宽）。
        assertEquals(0, FilterListParser.parse("||api.test/x${'$'}definitely-not-an-option", "x").networkRules.size)
    }

    @Test
    fun `typed subscription rules only match the inferred type`() = runBlocking {
        val store = SubscriptionStore(dir)
        store.save(listOf(Subscription(id = "t", title = "t", enabled = true)))
        store.writeRules("t", "||ads.test/loader.js\$script,third-party\n||ads.test/pixel.gif\$image")
        val manager = AdBlockManager(AdBlockConfig(dataDir = dir, preferNative = false))
        manager.refresh()

        assertTrue(manager.shouldBlock("https://ads.test/loader.js", "https://site.test/", "script"))
        assertFalse(manager.shouldBlock("https://ads.test/loader.js", "https://site.test/", "image"))
        assertTrue(manager.shouldBlock("https://ads.test/pixel.gif", "https://site.test/", "image"))
        assertFalse(manager.shouldBlock("https://ads.test/pixel.gif", "https://site.test/", "script"))
        manager.close()
    }

    @Test
    fun `builtin defaults include an enabled online list and at least one enabled local list`() {
        val defaults = SubscriptionCatalog.builtins()
        assertTrue("必须有默认启用的内置清单", defaults.any { it.enabled && it.isBuiltin })
        val online = defaults.firstOrNull { it.id == "easylist-china" }
        assertTrue("EasyList China 默认启用，否则中文站点几乎拦不住", online?.enabled == true)
        assertTrue(online!!.url.startsWith("https://"))
    }

    @Test
    fun `production Kotlin rule cap is 30000 and keeps 20k plus rules`() {
        // 上一轮 20k 上限：EasyList China + 两个内置约 17.3k，再启 AdGuard 就截断；统一提到 30k。
        assertEquals(30_000, FilterListParser.DEFAULT_RULE_LIMIT)
        assertEquals(30_000, AdBlockConfig(dataDir = dir).maxKotlinRules)

        val bulk = (1..20_500).joinToString("\n") { "||bulk$it.test^" }
        val parsed = FilterListParser.parse(bulk, "bulk")
        assertFalse("20,500 条不应再被旧 20k 上限截断", parsed.limitHit)
        assertEquals(20_500, parsed.ruleCount)
        val engine = KotlinAdBlockEngine(parsed)
        assertEquals("KotlinAdBlockEngine 默认上限也应放行 20k+ 规则", 20_500, engine.ruleCount)
        assertTrue(engine.check("https://bulk20500.test/a.js", "https://site.test/", ResourceType.SCRIPT))

        // parseFair（生产路径）同样使用 30k 默认上限，小内置清单 + 20k+ 清单不截断。
        val builtin = readAsset("builtin-ublite.txt")
        val builtinParsed = FilterListParser.parse(builtin, "builtin-ublite")
        val fair = FilterListParser.parseFair(
            listOf(
                FilterListParser.Source("builtin-ublite", builtin),
                FilterListParser.Source("bulk", bulk)
            )
        )
        assertFalse("parseFair 默认上限不应截断 20k+ 的清单", fair.limitHit)
        assertTrue(fair.truncatedSources.isEmpty())
        assertEquals(builtinParsed.ruleCount + 20_500, fair.ruleCount)
        assertTrue(fair.networkRules.any { it.sourceId == "bulk" })
        assertTrue(fair.networkRules.any { it.sourceId == "builtin-ublite" })
    }

    @Test
    fun `real EasyList China plus builtin assets fit production cap and block typical ads`() {
        // 本机审计时下载到工作区外；CI 没有该文件则跳过（不把网络依赖带进单测）。
        val list = File("D:/caches/olfact-filter-test/easylistchina.txt")
        assumeTrue("未提供真实 EasyList China 样本", list.isFile)
        val sources = listOf(
            FilterListParser.Source("builtin-ublite", readAsset("builtin-ublite.txt")),
            FilterListParser.Source("builtin-abp-cn", readAsset("builtin-abp-cn.txt")),
            FilterListParser.Source("easylist-china", list.readText())
        )
        // 生产默认上限（30k）走与 AdBlockManager 相同的 parseFair 路径。
        val parsed = FilterListParser.parseFair(sources)
        println(
            "EasyList China: lines=${parsed.totalLines} network=${parsed.networkRules.size} " +
                "cosmetic=${parsed.cosmeticRules.size} total=${parsed.ruleCount} skipped=${parsed.skipped} " +
                "truncated=${parsed.truncatedSources}"
        )
        assertFalse("生产 30k 上限下不应截断", parsed.limitHit)
        assertTrue("不应有订阅被截断：${parsed.truncatedSources}", parsed.truncatedSources.isEmpty())
        assertTrue("解析出的网络规则应超过 1000 条，实际 ${parsed.networkRules.size}", parsed.networkRules.size > 1000)
        assertTrue("元素规则应具实际规模，实际 ${parsed.cosmeticRules.size}", parsed.cosmeticRules.size > 1000)

        // 用生产默认上限构造 Kotlin 引擎（不传 maxRules），规则应完整进入引擎。
        val engine = KotlinAdBlockEngine(parsed)
        assertEquals("引擎应完整保留生产上限内的规则", parsed.ruleCount, engine.ruleCount)

        // 典型广告请求：先由 Accept / Sec-Fetch-Dest 推类型，再查引擎，四条都应命中。
        val ads = listOf(
            Triple("https://cpro.baidu.com/cpro/ui/c.js", "https://www.baidu.com/", Triple("application/javascript", "script", false)),
            Triple("https://cpro.baidustatic.com/cpro/ui/c.js", "https://www.example.com/", Triple("*/*", "script", false)),
            Triple("https://pos.baidu.com/s?hei=250", "https://www.example.com/", Triple("*/*", "script", false)),
            Triple("https://gdt.qq.com/gdt_stats.fcg", "https://www.qq.com/", Triple("application/json", "empty", false))
        )
        val blockedCount = ads.count { (url, page, hints) ->
            val type = ResourceType.fromRequest(url, hints.first, hints.second, isForMainFrame = hints.third)
            engine.check(url, page, type)
        }
        println("EasyList China 命中典型广告请求：$blockedCount/${ads.size}")
        for ((url, page, hints) in ads) {
            val type = ResourceType.fromRequest(url, hints.first, hints.second, isForMainFrame = hints.third)
            assertTrue("典型广告应命中：$url（推断类型=$type）", engine.check(url, page, type))
        }

        // 正常内容不应被拦：主文档、脚本、样式、图片与普通 XHR。
        val normal = listOf(
            Triple("https://www.example.com/", "https://www.example.com/", ResourceType.DOCUMENT),
            Triple("https://www.example.com/assets/app.js", "https://www.example.com/", ResourceType.SCRIPT),
            Triple("https://www.example.com/static/main.css", "https://www.example.com/", ResourceType.STYLESHEET),
            Triple("https://www.example.com/images/logo.png", "https://www.example.com/", ResourceType.IMAGE),
            Triple("https://news.example.com/article/123", "https://news.example.com/", ResourceType.XMLHTTPREQUEST)
        )
        for ((url, page, type) in normal) {
            assertFalse("正常内容被误拦：$url（类型=$type）", engine.check(url, page, type))
        }
        // 整页 HTML 返回的“规则文件”应被拒绝。
        val validator = SubscriptionUpdater(SubscriptionStore(dir), SubscriptionUpdater.defaultClient())
        val method = SubscriptionUpdater::class.java.getDeclaredMethod("validate", String::class.java)
        method.isAccessible = true
        assertTrue(method.invoke(validator, "<!DOCTYPE html><html>...") != null)
    }
}
