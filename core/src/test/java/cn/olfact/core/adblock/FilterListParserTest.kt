package cn.olfact.core.adblock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilterListParserTest {

    @Test
    fun `解析网络规则与选项`() {
        val text = """
            [Adblock Plus 2.0]
            ! 注释
            ||doubleclick.net^
            @@||example.com/ok.js
            ||tracker.com^${'$'}third-party
            ||cdn.com^${'$'}image,domain=a.com|~b.a.com
            /banner\d+\.js/
        """.trimIndent()

        val result = FilterListParser.parse(text, "test")
        assertEquals(5, result.networkRules.size)
        assertEquals(0, result.cosmeticRules.size)

        val tpl = result.networkRules.first { it.pattern.startsWith("||tracker") }
        assertEquals(true, tpl.thirdParty)

        val cdn = result.networkRules.first { it.pattern.startsWith("||cdn") }
        assertEquals(setOf(ResourceType.IMAGE), cdn.types)
        assertEquals(listOf("a.com"), cdn.domainsInclude)
        assertEquals(listOf("b.a.com"), cdn.domainsExcluded)
    }

    @Test
    fun `不支持的过程化过滤器与 scriptlet 会被丢弃`() {
        val text = """
            ##+js(set-constant, foo, bar)
            example.com##div:has-text(广告)
            example.com#?#div:has(.ad)
            example.com##.normal
        """.trimIndent()
        val result = FilterListParser.parse(text, "test")
        assertEquals(1, result.cosmeticRules.size)
        assertEquals(".normal", result.cosmeticRules[0].selector)
        assertEquals(3, result.skipped)
    }

    @Test
    fun `未知选项整条丢弃，避免误杀`() {
        val result = FilterListParser.parse("||a.com^\${'$'}unknown-option", "test")
        assertEquals(0, result.networkRules.size)
        assertEquals(1, result.skipped)
    }

    @Test
    fun `badfilter 会把对应规则关掉`() {
        val text = """
            ||ads.example.com^
            ||ads.example.com^${'$'}badfilter
        """.trimIndent()
        val result = FilterListParser.parse(text, "test")
        assertEquals(0, result.networkRules.size)
    }

    @Test
    fun `hosts 文件写法转成域名锚点`() {
        val result = FilterListParser.parse("0.0.0.0 ads.hosts.test\n127.0.0.1 tracker.hosts.test", "test")
        assertEquals(2, result.networkRules.size)
        assertTrue(result.networkRules.all { it.pattern.startsWith("||") && it.pattern.endsWith("^") })
    }

    @Test
    fun `订阅格式嗅探接受 hosts 与注释`() {
        // 审计 🟡-7：只有 0.0.0.0/注释的 hosts 清单也是合法规则文件。
        assertTrue(FilterListParser.looksLikeRuleFile("0.0.0.0 ads.hosts.test\n127.0.0.1 tracker.hosts.test"))
        assertTrue(FilterListParser.looksLikeRuleFile("# hosts 清单\n::1 local.hosts.test"))
        assertTrue(FilterListParser.looksLikeRuleFile("! uBlock 风格注释\n||ads.test^"))
        assertTrue(FilterListParser.looksLikeRuleFile("example.org##.banner"))
        assertFalse(FilterListParser.looksLikeRuleFile(""))
        assertFalse(FilterListParser.looksLikeRuleFile("这是一段普通文本，既不是规则也不是 hosts"))
    }

    @Test
    fun `非法正则不会让解析崩溃`() {
        val result = FilterListParser.parse("/[unclosed/", "test")
        assertEquals(0, result.networkRules.size)
        assertEquals(1, result.skipped)
    }

    @Test
    fun `以减号下划线点号波浪号开头的路径型规则不会被整条跳过`() {
        // 旧实现首字符白名单只有 @@、|、/、字母数字、*，这类合法 ABP 路径规则会被整条 skip。
        val text = """
            -ad.png
            _ad_
            .adframe
            ~banner.js
        """.trimIndent()
        val result = FilterListParser.parse(text, "test")
        assertEquals(4, result.networkRules.size)
        assertEquals(0, result.skipped)
        assertTrue("以 - 开头的路径规则必须能解析出来", result.networkRules.any { it.pattern == "-ad.png" })
    }

    @Test
    fun `内置资产能被解析出规则`() {
        val text = readAsset("builtin-ublite.txt")
        val result = FilterListParser.parse(text, "asset")
        assertTrue("内置清单应解析出网络规则", result.networkRules.size > 30)
        assertTrue("内置清单应解析出元素隐藏规则", result.cosmeticRules.size > 5)
        assertNotNull(result.networkRules.firstOrNull { it.pattern.contains("doubleclick") })
        assertNull(result.networkRules.firstOrNull { it.raw.startsWith("!") })
    }

    @Test
    fun `规则超过上限时标记截断来源而不是静默丢弃`() {
        val text = (1..50).joinToString("\n") { "||rule$it.test^" }
        val result = FilterListParser.parse(text, "big-list", limit = 10)
        assertEquals(10, result.ruleCount)
        assertTrue("必须暴露被上限截断", result.limitHit)
        assertEquals(listOf("big-list"), result.truncatedSources)
    }

    @Test
    fun `多订阅公平分配上限：靠后的清单也有规则且被标记截断`() {
        // 旧实现把所有清单拼成一份文本，20 条上限会让第二份整份为 0。
        val first = (1..50).joinToString("\n") { "||first$it.test^" }
        val second = (1..50).joinToString("\n") { "||second$it.test^" }
        val result = FilterListParser.parseFair(
            listOf(
                FilterListParser.Source("builtin", "||only.test^"),
                FilterListParser.Source("first", first),
                FilterListParser.Source("second", second),
            ),
            limit = 30
        )
        // 1（builtin）+ 14 + 14：第二轮把剩余名额均分给被截断的两份清单，总量接近上限。
        assertEquals(29, result.ruleCount)
        assertTrue("总量不能超过上限", result.ruleCount <= 30)
        assertTrue("第二份订阅必须分到规则", result.networkRules.any { it.sourceId == "second" })
        assertTrue("第一份订阅必须分到规则", result.networkRules.any { it.sourceId == "first" })
        assertTrue("内置小清单不能被挤掉", result.networkRules.any { it.sourceId == "builtin" })
        assertTrue("截断要按订阅归因", "first" in result.truncatedSources && "second" in result.truncatedSources)
        assertTrue("未截断的内置清单不应被标记", "builtin" !in result.truncatedSources)
    }

    @Test
    fun `多订阅总量不超过上限时不被标记截断`() {
        val result = FilterListParser.parseFair(
            listOf(
                FilterListParser.Source("a", "||a1.test^\n||a2.test^"),
                FilterListParser.Source("b", "||b1.test^"),
            ),
            limit = 100
        )
        assertEquals(3, result.ruleCount)
        assertTrue(result.truncatedSources.isEmpty())
    }

    private fun readAsset(name: String): String {
        val candidates = listOf(
            java.io.File("src/main/assets/adblock/$name"),
            java.io.File("core/src/main/assets/adblock/$name")
        )
        val file = candidates.firstOrNull { it.isFile } ?: error("找不到 asset $name，工作目录=${java.io.File(".").absolutePath}")
        return file.readText()
    }
}
