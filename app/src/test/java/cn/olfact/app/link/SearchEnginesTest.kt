package cn.olfact.app.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchEnginesTest {

    @Test
    fun `网址原样补 scheme`() {
        assertEquals("https://example.com/a", SearchEngines.urlFor("example.com/a", "baidu"))
    }

    @Test
    fun `完整HTTP网址保留路径查询和片段尾部标点`() {
        val urls = listOf(
            "https://en.wikipedia.org/wiki/Function_(mathematics)",
            "https://example.com/report!",
            "https://example.com/path?query=value!",
            "https://example.com/path#section)"
        )
        urls.forEach { assertEquals(it, SearchEngines.urlFor(it, "baidu")) }
    }

    @Test
    fun `普通词走默认引擎并做 URL 编码`() {
        assertEquals(
            "https://www.baidu.com/s?wd=%E7%88%B1%E6%83%85+%E7%94%B5%E5%BD%B1",
            SearchEngines.urlFor("爱情 电影", "baidu")
        )
    }

    @Test
    fun `切换引擎`() {
        assertEquals("https://www.bing.com/search?q=hi", SearchEngines.urlFor("hi", "bing"))
    }

    @Test
    fun `自定义模板替换占位符`() {
        assertEquals(
            "https://s.example.com/?q=hello",
            SearchEngines.urlFor("hello", "custom", "https://s.example.com/?q=%s")
        )
    }

    @Test
    fun `自定义模板缺少占位符时回退到默认引擎`() {
        // 不能拼成 https://s.example.com/searchhello 这种废链接
        assertEquals(
            "https://www.baidu.com/s?wd=hello",
            SearchEngines.urlFor("hello", "custom", "https://s.example.com/search")
        )
    }

    @Test
    fun `显式搜索不会直接导航到域名`() {
        assertEquals("https://www.bing.com/search?q=example.com", SearchEngines.searchUrlFor("example.com", "bing"))
    }

    @Test
    fun `非网页或缺主机的自定义模板回退默认引擎`() {
        for (template in listOf("file:///search?q=%s", "https:///search?q=%s", "https://exa mple.com/%s")) {
            assertEquals("https://www.baidu.com/s?wd=hello", SearchEngines.searchUrlFor("hello", "custom", template))
        }
        assertEquals("http://localhost:8080/search?q=a+b", SearchEngines.searchUrlFor("a b", "custom", "http://localhost:8080/search?q=%s"))
    }

    @Test
    fun `空白输入返回 about blank`() {
        assertEquals("about:blank", SearchEngines.urlFor("   ", "baidu"))
    }

    @Test
    fun `未知引擎 id 退回第一个引擎`() {
        assertEquals(
            "https://www.baidu.com/s?wd=hi",
            SearchEngines.urlFor("hi", "nope")
        )
    }

    @Test
    fun `带空格的整句不当成网址`() {
        val url = SearchEngines.urlFor("hello world", "bing")
        assertEquals(true, url.startsWith("https://www.bing.com/search?q="))
    }

    @Test
    fun `IP 地址直接打开而不是搜索`() {
        assertEquals("http://192.168.1.1", SearchEngines.urlFor("192.168.1.1", "baidu"))
        assertEquals("http://192.168.1.1:8080/admin", SearchEngines.urlFor("192.168.1.1:8080/admin", "baidu"))
    }

    @Test
    fun `localhost 直接打开而不是搜索`() {
        assertEquals("http://localhost:3000", SearchEngines.urlFor("localhost:3000", "baidu"))
    }

    // ------------------------------------------------------------ 动态引擎列表

    private val engines = listOf(
        SearchEngines.Engine("a", "Alpha", "https://a.example/search?q=%s"),
        SearchEngines.Engine("b", "Beta", "https://b.example/?q=%s", "#3B82F6", "常用")
    )

    @Test
    fun `默认引擎 id 不存在时回退列表第一个`() {
        assertEquals("https://a.example/search?q=hi", SearchEngines.searchUrlFor("hi", "gone", null, engines))
        assertEquals("a", SearchEngines.byId("gone", engines).id)
        assertEquals("a", SearchEngines.byId(null, engines).id)
    }

    @Test
    fun `不传引擎 id 时使用列表默认`() {
        assertEquals("https://a.example/search?q=hi", SearchEngines.searchUrlFor("hi", null, null, engines))
        assertEquals("https://a.example/search?q=example.com", SearchEngines.searchUrlFor("example.com", null, null, engines))
    }

    @Test
    fun `列表里模板失效时回退到第一个合法模板`() {
        val broken = listOf(
            SearchEngines.Engine("bad", "Bad", "https://bad.example/no-placeholder"),
            SearchEngines.Engine("ok", "Ok", "https://ok.example/?q=%s")
        )
        assertEquals("https://ok.example/?q=hi", SearchEngines.searchUrlFor("hi", "bad", null, broken))
        // 整张列表都不合法时，回退内置百度，而不是拼出坏链接。
        val allBroken = listOf(SearchEngines.Engine("bad", "Bad", "https://bad.example/no-placeholder"))
        assertEquals("https://www.baidu.com/s?wd=hi", SearchEngines.searchUrlFor("hi", "bad", null, allBroken))
    }

    @Test
    fun `新增引擎追加到末尾并生成唯一 id`() {
        val next = SearchEngines.add(engines, "  C  ", " https://c.example/?q=%s ", " #3b82f6 ", " 常用 ", idSeed = 7)
        assertEquals(3, next.size)
        assertEquals("https://c.example/?q=%s", next.last().template)
        assertEquals("engine_7", next.last().id)
        assertEquals("C", next.last().name)
        assertEquals("#3b82f6", next.last().color)
        assertEquals("常用", next.last().group)
        // 同一 seed 再来一条：id 冲突时追加序号，不会覆盖已有引擎。
        val again = SearchEngines.add(next, "D", "https://d.example/?q=%s", idSeed = 7)
        assertEquals("engine_7_1", again.last().id)
        assertEquals(listOf("a", "b", "engine_7", "engine_7_1"), again.map { it.id })
    }

    @Test
    fun `修改引擎保持顺序与 id`() {
        val next = SearchEngines.update(engines, "a", " Alpha2 ", " https://a2.example/?q=%s ")
        assertEquals(listOf("a", "b"), next.map { it.id })
        assertEquals("Alpha2", next[0].name)
        assertEquals("https://a2.example/?q=%s", next[0].template)
        // id 不存在时原样返回
        assertEquals(engines, SearchEngines.update(engines, "missing", "X", "https://x.example/?q=%s"))
    }

    @Test
    fun `删除引擎与拒绝删除最后一个`() {
        assertNull(SearchEngines.delete(listOf(engines[0]), "a"))
        assertNull(SearchEngines.delete(engines, "missing"))
        assertEquals(listOf("b"), SearchEngines.delete(engines, "a")!!.map { it.id })
    }

    @Test
    fun `上移下移与越界保护`() {
        assertEquals(listOf("b", "a"), SearchEngines.move(engines, 0, 1).map { it.id })
        assertEquals(listOf("b", "a"), SearchEngines.move(engines, 1, 0).map { it.id })
        assertEquals(listOf("a", "b"), SearchEngines.move(engines, 0, 5).map { it.id })
        assertEquals(listOf("a", "b"), SearchEngines.move(engines, -1, 0).map { it.id })
        assertEquals(listOf("a", "b"), SearchEngines.move(engines, 1, 1).map { it.id })
    }

    @Test
    fun `默认 id 解析`() {
        assertEquals("b", SearchEngines.resolveDefaultId(engines, "b"))
        assertEquals("a", SearchEngines.resolveDefaultId(engines, "gone"))
        assertEquals("a", SearchEngines.resolveDefaultId(engines, null))
    }

    @Test
    fun `旧自定义模板迁移成一条自定义引擎`() {
        val migrated = SearchEngines.resolveList(null, "https://s.example.com/?q=%s")
        assertEquals(SearchEngines.builtIn.size + 1, migrated.size)
        assertEquals(SearchEngines.LEGACY_CUSTOM_ID, migrated.last().id)
        assertEquals("自定义", migrated.last().name)
        // 模板非法 / 没填：不生成空模板引擎
        assertEquals(SearchEngines.builtIn.size, SearchEngines.resolveList(null, "").size)
        assertEquals(SearchEngines.builtIn.size, SearchEngines.resolveList(null, "https://s.example.com/").size)
        // 用户已经管理过列表：不再把旧模板追加回来（删了又自己冒出来）
        assertEquals(engines, SearchEngines.resolveList(engines, "https://s.example.com/?q=%s"))
    }

    @Test
    fun `迁移后的自定义引擎可被默认使用`() {
        val migrated = SearchEngines.resolveList(null, "https://s.example.com/?q=%s")
        assertEquals("https://s.example.com/?q=hi", SearchEngines.searchUrlFor("hi", SearchEngines.LEGACY_CUSTOM_ID, null, migrated))
        assertEquals("https://s.example.com/?q=hi", SearchEngines.templateFor("custom", "https://s.example.com/?q=%s", migrated).replace("%s", "hi"))
    }

    @Test
    fun `搜索建议来源映射到实际存在的引擎`() {
        val named = listOf(
            SearchEngines.Engine("baidu", "百度", "https://www.baidu.com/s?wd=%s"),
            SearchEngines.Engine("bing", "必应", "https://www.bing.com/search?q=%s")
        )
        assertEquals("bing", SearchEngines.suggestionEngine("bing", named)?.id)
        assertEquals("baidu", SearchEngines.suggestionEngine("baidu", named)?.id)
        // 来源引擎被删掉：回退列表默认（第一条），不会指向已删的 google。
        assertEquals("baidu", SearchEngines.suggestionEngine("google", named)?.id)
        assertEquals("baidu", SearchEngines.suggestionEngine("weird", named)?.id)
        assertNull(SearchEngines.suggestionEngine("off", named))
        assertNull(SearchEngines.suggestionEngineId("off", named))
    }

    @Test
    fun `颜色归一化只接受十六进制`() {
        assertEquals("", SearchEngines.normalizeColor("  "))
        assertEquals("#3B82F6", SearchEngines.normalizeColor("#3b82f6"))
        assertEquals("#FFF", SearchEngines.normalizeColor("#fff"))
        assertEquals("#8033AABB", SearchEngines.normalizeColor("#8033aabb"))
        assertNull(SearchEngines.normalizeColor("red"))
        assertNull(SearchEngines.normalizeColor("3b82f6"))
        assertNull(SearchEngines.normalizeColor("#12345"))
        assertNull(SearchEngines.normalizeColor("#GGGGGG"))
    }

    @Test
    fun `内置列表永远可用`() {
        assertNotNull(SearchEngines.all.firstOrNull())
        assertEquals(3, SearchEngines.builtIn.size)
        assertTrue(SearchEngines.builtIn.all { SearchEngines.isCustomTemplateValid(it.template) })
    }
}
