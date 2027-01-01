package cn.olfact.web.browser

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `PageSnifferScript.buildCached` 回归 + 微基准。
 *
 * 生产路径（BrowserView）每次导航会构建同一份资源钩子脚本 2 次以上；缓存只是复用
 * `build` 的结果，因此必须保证：缓存输出与 `build` 逐字节一致、不同接口名/capability
 * 不串用、容量有上限且按最近使用淘汰。
 * 微基准在本机对照「每次重建」与「命中缓存」，只打印不断言（慢机器不误报）；
 * 数字详见交付记录。
 */
class PageSnifferScriptCacheTest {

    @After
    fun cleanup() {
        PageSnifferScript.clearCacheForTests()
    }

    @Test
    fun cachedBuildIsByteIdenticalToUncachedBuild() {
        PageSnifferScript.clearCacheForTests()
        val cases = listOf(
            "__olfactSniffer_abc123" to "cap-1234-5678",
            "__olfactSniffer_x" to "cap\"quote\\slash\u0000nul",
            "__olfactSniffer_中文" to "令牌-é"
        )
        cases.forEach { (name, cap) ->
            val expected = PageSnifferScript.build(name, cap)
            val cached = PageSnifferScript.buildCached(name, cap)
            assertEquals("name=$name", expected, cached)
            assertSame("同 key 第二次命中同一实例", cached, PageSnifferScript.buildCached(name, cap))
        }
    }

    @Test
    fun differentInterfaceNameOrCapabilityNeverShareScript() {
        PageSnifferScript.clearCacheForTests()
        val a = PageSnifferScript.buildCached("__olfactSniffer_a", "cap1")
        val b = PageSnifferScript.buildCached("__olfactSniffer_b", "cap1")
        val c = PageSnifferScript.buildCached("__olfactSniffer_a", "cap2")
        assertTrue(a != b && a != c && b != c)
        assertEquals(PageSnifferScript.build("__olfactSniffer_b", "cap1"), b)
        assertEquals(PageSnifferScript.build("__olfactSniffer_a", "cap2"), c)
        // 不同 key 的脚本不能含对方的接口名/capability（缓存 key 不能碰撞）。
        assertTrue(a.contains("__olfactSniffer_a") && !a.contains("__olfactSniffer_b"))
        assertTrue(c.contains("cap2") && !c.contains("cap1"))
    }

    @Test
    fun cacheIsBoundedAndEvictsLeastRecentlyUsed() {
        PageSnifferScript.clearCacheForTests()
        val first = PageSnifferScript.buildCached("__olfactSniffer_0", "cap")
        val second = PageSnifferScript.buildCached("__olfactSniffer_1", "cap")
        // 触碰 first，使 second 成为最久未用。
        assertSame(first, PageSnifferScript.buildCached("__olfactSniffer_0", "cap"))
        for (i in 2..PageSnifferScript.CACHE_LIMIT) {
            PageSnifferScript.buildCached("__olfactSniffer_$i", "cap")
        }
        assertSame(first, PageSnifferScript.buildCached("__olfactSniffer_0", "cap"))
        val rebuilt = PageSnifferScript.buildCached("__olfactSniffer_1", "cap")
        assertNotSame(second, rebuilt)
        assertEquals(second, rebuilt)
    }

    @Test
    fun microBenchmarkReportsBuildVersusCachedCost() {
        PageSnifferScript.clearCacheForTests()
        val name = "__olfactSniffer_perf"
        val cap = "cap-perf-1234"
        val sample = PageSnifferScript.buildCached(name, cap)
        // warmup
        repeat(100) { PageSnifferScript.build(name, cap) }
        repeat(100) { PageSnifferScript.buildCached(name, cap) }

        fun millisPerCall(runs: Int, block: () -> Unit): Double {
            val started = System.nanoTime()
            repeat(runs) { block() }
            return (System.nanoTime() - started) / runs / 1_000_000.0
        }
        val rebuild = millisPerCall(500) { PageSnifferScript.build(name, cap) }
        val cached = millisPerCall(500) { PageSnifferScript.buildCached(name, cap) }
        val report = "===== PageSnifferScript microbenchmark (JDK ${System.getProperty("java.version")}) =====\n" +
            "script length=${sample.length} chars; build=%.4f ms/call, cached=%.6f ms/call (%.0fx)\n" +
            "====================================================================="
        println(report.format(rebuild, cached, rebuild / cached.coerceAtLeast(1e-9)))
        assertEquals(sample, PageSnifferScript.build(name, cap))
    }

    @Test
    fun uncachedBuildStillHonoursCustomExtensionLists() {
        // 生产缓存只覆盖默认扩展名；build 的自定义参数行为不变。
        val custom = PageSnifferScript.build(
            interfaceName = "__olfactSniffer_custom",
            capability = "cap",
            videoExts = listOf("foo"),
            audioExts = listOf("bar"),
            imageExts = listOf("baz")
        )
        assertTrue(custom.contains("[\"foo\"]"))
        assertTrue(custom.contains("[\"bar\"]"))
        assertTrue(custom.contains("[\"baz\"]"))
        assertTrue(custom != PageSnifferScript.buildCached("__olfactSniffer_custom", "cap"))
    }
}
