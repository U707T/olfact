package cn.olfact.core.adblock

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * 手动网址过滤：规范化 / 增删去重 / 各类规则的匹配行为。
 * 全部纯 JVM（只碰临时文件），不依赖 Android。
 */
class ManualFilterStoreTest {

    private lateinit var dir: File
    private lateinit var store: ManualFilterStore

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("olfact-manual").toFile()
        store = ManualFilterStore(File(dir, "manual_filters.json"))
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun `添加去重与注释拒绝`() {
        assertTrue(store.add("https://ads.example.com/banner.js"))
        assertFalse("重复规则不能写第二次", store.add("  https://ads.example.com/banner.js  "))
        assertFalse("注释不是规则", store.add("# 说明"))
        assertFalse("空行不是规则", store.add("   "))
        assertEquals(listOf("https://ads.example.com/banner.js"), store.rules())
    }

    @Test
    fun `落盘后重新加载保持一致`() {
        store.add("ads.example.com")
        store.add("https://cdn.example.com/x.js")
        val reopened = ManualFilterStore(File(dir, "manual_filters.json"))
        assertEquals(store.rules(), reopened.rules())
    }

    @Test
    fun `删除按规范化结果命中`() {
        store.add("ads.example.com")
        assertTrue(store.remove("  ADS.example.com "))
        assertEquals(emptyList<String>(), store.rules())
        assertFalse("删不存在的规则返回 false", store.remove("ads.example.com"))
    }

    @Test
    fun `纯域名规则拦本站与子域`() {
        store.add("ads.example.com")
        assertTrue(store.matches("https://ads.example.com/banner.js"))
        assertTrue(store.matches("https://img.ads.example.com/1.png"))
        assertFalse(store.matches("https://example.com/banner.js"))
        assertFalse(store.matches("https://ads.example.com.evil.net/x"))
    }

    @Test
    fun `星号点前缀域名规则只命中子域`() {
        // 旧实现把 `*.example.com` 当通配 URL 编译成 ^.*\.example\.com$，
        // 完整 URL 带协议和路径，永远匹配不到。
        store.add("*.example.com")
        assertTrue(store.matches("https://a.example.com/x"))
        assertTrue(store.matches("https://deep.a.example.com/x"))
        assertFalse(store.matches("https://example.com/x"))
        assertFalse(store.matches("https://notexample.com/x"))
    }

    @Test
    fun `前缀 URL 规则按前缀命中`() {
        store.add("https://example.com/adserver/")
        assertTrue(store.matches("https://example.com/adserver/x.js?v=1"))
        assertFalse(store.matches("https://example.com/news/x.js"))
    }

    @Test
    fun `通配规则`() {
        store.add("*://*.example.com/ads/*")
        assertTrue(store.matches("https://static.example.com/ads/1.js"))
        assertFalse(store.matches("https://static.example.com/news/1.js"))
    }

    @Test
    fun `含连续星号的手动规则折叠成一个通配能匹配中间段`() {
        // 旧实现遇到 ** 只跳过不追加，编译出的正则缺一段，规则永不匹配（却提示「已添加」）。
        store.add("https://ads.example.com/**/banner.js")
        assertTrue("** 应匹配一段中间路径", store.matches("https://ads.example.com/x/y/banner.js"))
        assertFalse(store.matches("https://ads.example.com/x/y/other.js"))
    }

    @Test
    fun `路径片段规则与 uBO 域名规则`() {
        store.add("/adserver/")
        store.add("||tracker.example.net^")
        assertTrue(store.matches("https://a.com/adserver/x"))
        assertTrue(store.matches("https://tracker.example.net/p.gif"))
        assertTrue(store.matches("https://sub.tracker.example.net/p.gif"))
        assertFalse(store.matches("https://a.com/content/x"))
    }

    @Test
    fun `匹配器与规则条数`() {
        val rules = ManualFilterRules(listOf("ads.example.com", "https://x.com/a/"))
        assertEquals(2, rules.size)
        assertTrue(rules.matches("https://ads.example.com/1"))
        assertTrue(rules.matches("https://x.com/a/b"))
        assertFalse(rules.matches("https://x.com/b/c"))
        assertFalse(rules.matches(""))
    }

    @Test
    fun `坏档不覆盖并降级为空`() {
        val file = File(dir, "manual_filters.json")
        file.writeText("{ 这不是 JSON")
        val reopened = ManualFilterStore(file)
        assertEquals(emptyList<String>(), reopened.rules())
        // 坏档被归档，原文件内容不再被当作规则使用。
        assertNull(reopened.rules().firstOrNull())
    }

    @Test
    fun `写盘失败时内存回滚且返回失败`() {
        val file = File(dir, "manual_filters.json")
        var failWrites = false
        val guarded = ManualFilterStore(file, writer = { target, text ->
            if (failWrites) throw IOException("disk full")
            cn.olfact.core.b4.StoreFiles.writeAtomic(target, text)
        })
        assertTrue(guarded.add("ads.example.com"))
        failWrites = true

        assertFalse("新增写盘失败要返回 false", guarded.add("tracker.example.com"))
        assertEquals("失败的新增不能进入内存", listOf("ads.example.com"), guarded.rules())
        assertFalse(guarded.matches("https://tracker.example.com/x"))

        assertEquals("批量新增写盘失败要返回 0", 0, guarded.addAll(listOf("a.com", "b.com")))
        assertEquals(listOf("ads.example.com"), guarded.rules())

        assertFalse("删除写盘失败要返回 false", guarded.remove("ads.example.com"))
        assertEquals("失败的删除要回滚", listOf("ads.example.com"), guarded.rules())

        assertFalse("整体替换写盘失败要返回 false", guarded.replaceAll(listOf("x.com")))
        assertEquals(listOf("ads.example.com"), guarded.rules())

        assertFalse("清空写盘失败要返回 false", guarded.clear())
        assertEquals(listOf("ads.example.com"), guarded.rules())
        assertEquals(
            "磁盘也必须是原规则",
            listOf("ads.example.com"),
            ManualFilterStore(file).rules()
        )
    }
}

/**
 * 网页元素拦截：按站点增删、去重、父域合并注入、非法 selector 拒绝。
 */
class CosmeticRuleStoreTest {

    private lateinit var dir: File
    private lateinit var store: CosmeticRuleStore

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("olfact-cosmetic").toFile()
        store = CosmeticRuleStore(File(dir, "cosmetic_rules.json"))
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun `增删与去重`() {
        assertTrue(store.add("example.com", ".ad-banner"))
        assertFalse("同站点同 selector 不重复写", store.add("example.com", ".ad-banner"))
        assertTrue(store.add("example.com", "#top-ad"))
        assertEquals(listOf(".ad-banner", "#top-ad"), store.list("example.com"))
        assertTrue(store.remove("example.com", ".ad-banner"))
        assertEquals(listOf("#top-ad"), store.list("example.com"))
        assertFalse(store.remove("example.com", ".ad-banner"))
        assertFalse("删空的站点不再出现在列表里", store.hosts().contains("example.com").not())
    }

    @Test
    fun `host 与 selector 规范化`() {
        assertTrue(store.add("https://www.Example.com:8443/path", "  .ad  "))
        assertEquals(listOf(".ad"), store.list("www.example.com"))
        assertFalse("空 selector 拒绝", store.add("example.com", "   "))
        assertFalse("花括号能注入声明，必须拒绝", store.add("example.com", ".a{color:red}"))
        assertFalse("非法 host 拒绝", store.add("exam ple.com", ".a"))
        assertFalse("空 selector 不能被写成空站点", store.add("", ".a"))
    }

    @Test
    fun `父域规则在子域生效`() {
        store.add("example.com", ".ads")
        store.add("m.example.com", ".m-ads")
        assertEquals(listOf(".m-ads"), store.list("m.example.com"))
        assertEquals(listOf(".m-ads", ".ads"), store.selectorsFor("m.example.com"))
        assertTrue(store.injectCss("m.example.com")!!.startsWith(".m-ads,.ads{display:none!important}"))
        assertNull(store.injectCss("other.net"))
    }

    @Test
    fun `清空站点与落盘重载`() {
        store.add("a.com", ".x")
        store.add("b.com", ".y")
        assertTrue(store.clearHost("a.com"))
        assertEquals(listOf("b.com"), store.hosts())
        val reopened = CosmeticRuleStore(File(dir, "cosmetic_rules.json"))
        assertEquals(mapOf("b.com" to listOf(".y")), reopened.load())
    }

    @Test
    fun `注入上限与去重`() {
        repeat(5) { store.add("example.com", ".dup") }
        assertEquals(listOf(".dup"), store.selectorsFor("example.com"))
    }

    @Test
    fun `写盘失败时元素规则回滚且返回失败`() {
        val file = File(dir, "cosmetic_rules.json")
        var failWrites = false
        val guarded = CosmeticRuleStore(file, writer = { target, text ->
            if (failWrites) throw IOException("disk full")
            cn.olfact.core.b4.StoreFiles.writeAtomic(target, text)
        })
        assertTrue(guarded.add("example.com", ".x"))
        failWrites = true

        assertFalse(guarded.add("example.com", ".y"))
        assertEquals(listOf(".x"), guarded.list("example.com"))

        assertEquals(0, guarded.addAll("example.com", listOf(".y", ".z")))
        assertEquals(listOf(".x"), guarded.list("example.com"))

        assertFalse(guarded.remove("example.com", ".x"))
        assertEquals(listOf(".x"), guarded.list("example.com"))

        assertFalse(guarded.clearHost("example.com"))
        assertEquals(listOf("example.com"), guarded.hosts())

        assertFalse(guarded.clear())
        assertEquals(listOf("example.com"), guarded.hosts())
        assertEquals(
            "磁盘也必须是原规则",
            mapOf("example.com" to listOf(".x")),
            CosmeticRuleStore(file).load()
        )
    }
}
