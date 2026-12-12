package cn.olfact.core.script

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 审计 🟡-3：document-start 脚本不能注入到页面内跨源 iframe。 */
class ScriptOriginRulesTest {

    private fun script(
        matches: List<String> = emptyList(),
        includes: List<String> = emptyList(),
    ) = UserScript(id = "1", name = "t", matches = matches, includes = includes)

    @Test
    fun `有 match 规则时只允许当前页面 origin`() {
        val rules = ScriptOriginRules.forScript(
            script(matches = listOf("*://*.example.com/*")),
            "https://www.example.com/a",
        )
        assertEquals(setOf("https://www.example.com"), rules)
    }

    @Test
    fun `include 规则同样收窄到页面 origin`() {
        val rules = ScriptOriginRules.forScript(
            script(includes = listOf("https://nas.example.com/*")),
            "https://nas.example.com/admin",
        )
        assertEquals(setOf("https://nas.example.com"), rules)
    }

    @Test
    fun `非默认端口要写进 origin 规则`() {
        val rules = ScriptOriginRules.forScript(
            script(includes = listOf("https://nas.example.com:*/*")),
            "https://nas.example.com:8443/admin",
        )
        assertEquals(setOf("https://nas.example.com:8443"), rules)
    }

    @Test
    fun `没有匹配规则时保持不限来源`() {
        assertTrue(ScriptOriginRules.forScript(script(), "https://a.test/").isEmpty())
    }

    @Test
    fun `all_urls 与无法表达的页面退回不限来源`() {
        assertTrue(
            "显式 <all_urls> 语义是全站，不猜 origin 规则",
            ScriptOriginRules.forScript(script(matches = listOf("<all_urls>")), "https://a.test/").isEmpty()
        )
        assertTrue(
            "file 页面没有可用的 http(s) origin",
            ScriptOriginRules.forScript(script(matches = listOf("*://*/*")), "file:///sdcard/a.html").isEmpty()
        )
    }

    @Test
    fun `originRuleOf 只输出可安全注册的 origin`() {
        assertEquals("https://example.com", ScriptOriginRules.originRuleOf("https://example.com:443/a?b#c"))
        assertEquals("https://example.com", ScriptOriginRules.originRuleOf("https://EXAMPLE.com/a"))
        assertEquals("http://example.com", ScriptOriginRules.originRuleOf("http://example.com:80/"))
        assertEquals("http://example.com:8080", ScriptOriginRules.originRuleOf("http://example.com:8080/a"))
        assertNull(ScriptOriginRules.originRuleOf("file:///sdcard/a.html"))
        assertNull(ScriptOriginRules.originRuleOf("ftp://example.com/a"))
        assertNull(ScriptOriginRules.originRuleOf("not a url"))
        assertNull("IPv6 字面量的 origin 规则格式没把握，保守放弃", ScriptOriginRules.originRuleOf("https://[::1]/a"))
    }
}
