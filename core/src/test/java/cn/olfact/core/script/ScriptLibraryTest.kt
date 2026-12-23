package cn.olfact.core.script

import cn.olfact.core.api.UserScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * rc28 F 组：脚本库搜索（名称 / 域名 / 规则 / 描述）+ 授权提示 + 导出。
 */
class ScriptLibraryTest {

    private val scripts = listOf(
        UserScript(
            id = "bili",
            name = "B站去广告",
            version = "1.2",
            matches = listOf("*://*.bilibili.com/*"),
            description = "清理首页推荐位",
            grants = listOf("GM_addStyle"),
            sourceUrl = "https://greasyfork.org/scripts/1.user.js"
        ),
        UserScript(
            id = "yt",
            name = "YouTube 增强",
            version = "2.0",
            matches = listOf("https://www.youtube.com/*"),
            description = "快捷键与画质记忆",
            grants = listOf("GM_getValue", "GM_xmlhttpRequest"),
            requires = listOf("https://cdn.example/lib.js"),
            sourceUrl = "https://example.com/yt.user.js"
        ),
        UserScript(
            id = "all",
            name = "全站夜间",
            matches = listOf("<all_urls>"),
            enabled = false
        )
    )

    @Test
    fun `按名称搜索`() {
        assertEquals(listOf("bili"), ScriptLibraryFilter.filter(scripts, "B站").map { it.id })
        assertEquals(listOf("yt"), ScriptLibraryFilter.filter(scripts, "youtube").map { it.id })
    }

    @Test
    fun `按域名搜索命中 match 规则`() {
        assertEquals(listOf("yt"), ScriptLibraryFilter.filter(scripts, "youtube.com").map { it.id })
        assertEquals(listOf("bili"), ScriptLibraryFilter.filter(scripts, "bilibili").map { it.id })
        // 用户输入二级域名也能命中
        assertEquals(listOf("yt"), ScriptLibraryFilter.filter(scripts, "www.youtube.com").map { it.id })
    }

    @Test
    fun `仅 include 声明也能按域名和规则搜索`() {
        val item = scripts.first().copy(matches = emptyList(), includes = listOf("*://news.example.org/feed/*"))
        assertTrue(ScriptLibraryFilter.matches(item, "EXAMPLE.org 去广告"))
        assertTrue(ScriptLibraryFilter.matches(item, "news.example.org/feed"))
    }

    @Test
    fun `多词是 AND 关系`() {
        assertEquals(listOf("yt"), ScriptLibraryFilter.filter(scripts, "youtube 画质").map { it.id })
        assertTrue(ScriptLibraryFilter.filter(scripts, "youtube 画质 bilibili").isEmpty())
    }

    @Test
    fun `空查询返回全部且不改变顺序`() {
        assertEquals(scripts.map { it.id }, ScriptLibraryFilter.filter(scripts, "  ").map { it.id })
        assertEquals(scripts.map { it.id }, ScriptLibraryFilter.filter(scripts, "").map { it.id })
    }

    @Test
    fun `按描述来源和授权搜索`() {
        assertEquals(listOf("yt"), ScriptLibraryFilter.filter(scripts, "快捷键").map { it.id })
        assertEquals(listOf("bili"), ScriptLibraryFilter.filter(scripts, "greasyfork").map { it.id })
        assertEquals(listOf("yt"), ScriptLibraryFilter.filter(scripts, "example.com/yt").map { it.id })
        assertEquals(listOf("yt"), ScriptLibraryFilter.filter(scripts, "GM_xmlhttpRequest").map { it.id })
        assertEquals(listOf("yt"), ScriptLibraryFilter.filter(scripts, "cdn.example").map { it.id })
    }

    @Test
    fun `域名抽取规则`() {
        assertEquals(listOf("bilibili.com"), ScriptLibraryFilter.domainsOf("*://*.bilibili.com/*"))
        assertEquals(listOf("example.com"), ScriptLibraryFilter.domainsOf("https://example.com/path"))
        assertEquals(listOf("www.youtube.com", "youtube.com"), ScriptLibraryFilter.domainsOf("https://www.youtube.com/*"))
        assertTrue(ScriptLibraryFilter.domainsOf("<all_urls>").isEmpty())
        assertTrue(ScriptLibraryFilter.domainsOf("").isEmpty())
    }

    @Test
    fun `授权翻译与风险提示`() {
        val summary = ScriptPermissions.summary(listOf("GM_setValue", "GM_getValue", "unknownGrant"))
        assertEquals(listOf("写入脚本存储", "读取脚本存储", "unknownGrant"), summary)
        assertTrue(ScriptPermissions.warnings(listOf("GM_xmlhttpRequest")).single().contains("@connect"))
        assertTrue(ScriptPermissions.warnings(listOf("unsafeWindow")).isNotEmpty())
        assertTrue(ScriptPermissions.warnings(listOf("GM_addStyle")).isEmpty())
    }

    @Test
    fun `导出合并且保留每个脚本头`() {
        val text = ScriptBundle.export(
            listOf(
                ScriptBundle.Entry(scripts[0], "// ==UserScript==\n// @name B\n// ==/UserScript==\nA();"),
                ScriptBundle.Entry(scripts[1], "B();")
            )
        )
        assertTrue(text.contains("共 2 个脚本"))
        assertTrue(text.contains("// ===== 脚本：B站去广告 (v1.2) ====="))
        assertTrue(text.contains("// ===== 脚本：YouTube 增强 (v2.0) ====="))
        assertTrue(text.indexOf("A();") < text.indexOf("B();"))
        assertTrue(ScriptBundle.fileName().endsWith(".user.js"))
        assertTrue(ScriptBundle.export(emptyList()).startsWith("// olfact 脚本导出：共 0 个脚本"))
    }
}
