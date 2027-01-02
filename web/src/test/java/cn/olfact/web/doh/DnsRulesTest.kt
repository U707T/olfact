package cn.olfact.web.doh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsRulesTest {

    @Test
    fun `精确规则优先于通配与正则`() {
        val rules = DnsRules.parse(
            """
            re:.*example\.com
            *.example.com
            ads.example.com
            """.trimIndent()
        )
        val matched = rules.match("ads.example.com")
        assertNotNull(matched)
        assertEquals(DnsRule.PRIORITY_EXACT, matched!!.priority)
        assertEquals("ads.example.com", matched.text)

        val wildcardMatched = rules.match("cdn.example.com")
        assertEquals(DnsRule.PRIORITY_WILDCARD, wildcardMatched!!.priority)
    }

    @Test
    fun `星号通配不含自身，加号通配含自身`() {
        val wildcard = DnsRules.parse("*.google.com")
        assertFalse(wildcard.contains("google.com"))
        assertTrue(wildcard.contains("www.google.com"))
        assertTrue(wildcard.contains("a.b.google.com"))

        val plus = DnsRules.parse("+.google.com")
        assertTrue(plus.contains("google.com"))
        assertTrue(plus.contains("mail.google.com"))
        assertFalse(plus.contains("notgoogle.com"))
    }

    @Test
    fun `智能分流把国内域名交给系统 DNS`() {
        val rules = DnsRules.builtin(DohMode.SMART)
        assertFalse(rules.useDoh("www.baidu.com"))
        assertFalse(rules.useDoh("www.qq.com"))
        assertTrue(rules.useDoh("www.google.com"))
        assertTrue(rules.useDoh("x.com"))
    }

    @Test
    fun `仅指定域名模式默认走系统`() {
        val rules = DnsRules.parse("+.example.com", DohMode.ONLY_LISTED)
        assertTrue(rules.useDoh("www.example.com"))
        assertFalse(rules.useDoh("www.google.com"))
    }

    @Test
    fun `仅排除域名模式默认走 DoH`() {
        val rules = DnsRules.parse("+.cn.example.com", DohMode.EXCLUDE_LISTED)
        assertFalse(rules.useDoh("www.cn.example.com"))
        assertTrue(rules.useDoh("www.baidu.com"))
    }

    @Test
    fun `会话粘性强制走 DoH`() {
        val rules = DnsRules.parse("", DohMode.SMART)
        assertFalse(rules.useDoh("www.baidu.com"))
        assertTrue(rules.useDoh("www.baidu.com", sticky = true))
    }

    @Test
    fun `会话粘性不能越过仅排除模式的排除规则`() {
        val rules = DnsRules.parse("+.bank.example\n+.corp.example", DohMode.EXCLUDE_LISTED)
        // 被排除的域名（内网/银行）在会话粘性期间仍必须走系统 DNS。
        assertFalse(rules.useDoh("bank.example", sticky = true))
        assertFalse(rules.useDoh("www.bank.example", sticky = true))
        // 未命中的域名粘性语义不变，照常走 DoH。
        assertTrue(rules.useDoh("www.example.com", sticky = true))
        // 其它模式不受影响：粘性仍强制走 DoH。
        assertTrue(DnsRules.parse("+.example.com", DohMode.ONLY_LISTED).useDoh("www.example.com", sticky = true))
        assertTrue(DnsRules.parse("", DohMode.SMART).useDoh("www.baidu.com", sticky = true))
        // 非粘性行为保持原样。
        assertTrue(rules.useDoh("www.example.com"))
        assertFalse(rules.useDoh("bank.example"))
    }

    @Test
    fun `IP 字面量不进 DoH`() {
        val rules = DnsRules.builtin(DohMode.SMART)
        assertFalse(rules.useDoh("127.0.0.1"))
        assertFalse(rules.useDoh("192.168.1.1"))
        assertFalse(rules.useDoh("2001:db8::1"))
        assertFalse(rules.useDoh("[2001:db8::1]:443"))
        assertFalse(rules.useDoh("::1"))
        assertTrue(rules.contains("HTTPS://WWW.GOOGLE.COM/path"))
    }

    @Test
    fun `注释与非法正则被忽略`() {
        val rules = DnsRules.parse(
            """
            # 注释
            ! 也算注释
            // 还是注释
            re:[unclosed
            good.com
            """.trimIndent()
        )
        assertEquals(1, rules.rules.size)
        assertEquals("good.com", rules.rules.first().text)
    }

    @Test
    fun `文本导入导出可往返`() {
        val original = DnsRules.parse("a.com\n*.b.com\n+.c.com\nre:^ad\\d+\\.net$")
        val round = DnsRules.parse(original.toText())
        assertEquals(original.rules.map { it.text }, round.rules.map { it.text })
    }

    @Test
    fun `内置清单可解析且数量合理`() {
        val builtin = DnsRules.builtin()
        assertTrue(builtin.rules.size > 40)
        assertTrue(builtin.contains("ytimg.com"))
    }

    @Test
    fun `默认保障站点在所有分流模式下都走 DoH`() {
        val modes = listOf(DohMode.SMART, DohMode.ONLY_LISTED, DohMode.EXCLUDE_LISTED)
        for (mode in modes) {
            val rules = DnsRules.parse("", mode)
            for (host in listOf(
                "linux.do", "cdn.linux.do", "a.b.linux.do",
                "hb.unsnow.org", "sub.hb.unsnow.org",
                "hb.lafi.sh", "sub.hb.lafi.sh"
            )) {
                assertTrue("$mode 下 $host 应默认走 DoH", rules.useDoh(host))
            }
        }
        assertFalse(DnsRules.isPriorityDohHost("notlinux.do"))
        assertFalse(DnsRules.isPriorityDohHost("linux.do.evil"))
        assertFalse(DnsRules.isPriorityDohHost("evil-hb.lafi.sh.example"))
        // 仅指定模式里，相似域名没有被默认保障误命中，仍按原规则走系统 DNS。
        val onlyListed = DnsRules.parse("", DohMode.ONLY_LISTED)
        assertFalse(onlyListed.useDoh("notlinux.do"))
        assertFalse(onlyListed.useDoh("linux.do.evil"))
        val builtin = DnsRules.builtin(DohMode.SMART)
        assertTrue(builtin.contains("hb.unsnow.org"))
        assertTrue(builtin.contains("hb.lafi.sh"))
        assertTrue(builtin.contains("linux.do"))
        assertTrue(DnsRules.parse("", DohMode.ONLY_LISTED).explain("hb.lafi.sh").contains("默认保障"))
    }

    @Test
    fun `加规则与删规则`() {
        val base = DnsRules.parse("")
        val added = base.plus("https://News.Example.com/path?q=1")
        assertTrue(added.contains("news.example.com"))
        assertTrue(added.contains("cdn.news.example.com"))

        val removed = added.minus("news.example.com")
        assertFalse(removed.contains("news.example.com"))
    }

    @Test
    fun `一键关闭本站只删本站专属规则，不误删覆盖本站的宽规则`() {
        val text = """
            # 用户规则
            +.example.com
            example.com
            *.example.com
            +.com
            re:^ads?\.example\.com$
        """.trimIndent()
        val rules = DnsRules.parse(text, DohMode.ONLY_LISTED)
        assertTrue(rules.contains("example.com"))

        val updated = rules.minusSite("example.com")
        assertFalse("精确域名规则应删除", updated.rules.any { it.text == "example.com" })
        assertFalse("一键开关写入的 +. 规则应删除", updated.rules.any { it.text == "+.example.com" })
        assertTrue("子域通配规则不能被误删", updated.rules.any { it.text == "*.example.com" })
        assertTrue("更宽的通配规则不能被误删", updated.rules.any { it.text == "+.com" })
        assertTrue("正则规则不能被误删", updated.rules.any { it.text.startsWith("re:") })
        // 宽规则仍在，其它站点（含本站子域）的分流结果不变。
        assertTrue(updated.contains("cdn.example.com"))
        assertTrue(updated.contains("other.com"))

        val trimmed = DnsRules.removeSiteRuleLines(text, "example.com")
        assertTrue("注释要保留", trimmed.contains("# 用户规则"))
        assertFalse(trimmed.contains("+.example.com"))
        assertFalse(trimmed.lineSequence().any { it.trim() == "example.com" })
        assertTrue(trimmed.contains("*.example.com"))
        assertTrue(trimmed.contains("+.com"))
        assertTrue(trimmed.contains("re:^ads?\\.example\\.com$"))
    }

    @Test
    fun `删除本站规则不影响子域和其它精确规则`() {
        val rules = DnsRules.parse(
            "+.example.com\n+.www.example.com\nother.example.com",
            DohMode.ONLY_LISTED
        )
        // 关闭 www.example.com 只删除它自己的规则，不动父域和其它站点。
        val updated = rules.minusSite("www.example.com")
        assertTrue(updated.rules.any { it.text == "+.example.com" })
        assertFalse(updated.rules.any { it.text == "+.www.example.com" })
        assertTrue(updated.rules.any { it.text == "other.example.com" })
    }

    @Test
    fun `explain 带上命中规则`() {
        val rules = DnsRules.parse("+.example.com")
        assertTrue(rules.explain("www.example.com").contains("+.example.com"))
    }

    @Test
    fun `ECS 前缀按位截断`() {
        val ecs = EcsSubnet.parse("116.24.99.7/16")
        assertNotNull(ecs)
        assertEquals(16, ecs!!.prefixLength)
        assertEquals(2, ecs.address.size)
        assertEquals(116.toByte(), ecs.address[0])
        assertEquals(24.toByte(), ecs.address[1])

        assertNull(EcsSubnet.parse("not-an-ip/16"))
        assertNull(EcsSubnet.parse("example.com/24"))
    }
}
