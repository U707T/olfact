package cn.olfact.app.data

import cn.olfact.core.api.DohConfig
import cn.olfact.core.api.DohMode
import cn.olfact.web.doh.DohManagerImpl
import cn.olfact.web.doh.RoutingDns
import cn.olfact.web.doh.SessionSticky
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Exercises the real adapter and manager, with background IO deliberately left unscheduled. */
class DohAdapterIntegrationTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val manager = DohManagerImpl(android.content.Context(), scope)
    private val settings = MemorySettings()
    private val adapter = DohAdapter(manager, settings)

    @After fun cleanup() { manager.stop(); scope.coroutineContext[Job]!!.cancel() }

    private fun runtimeConfig(): cn.olfact.web.doh.DohConfig {
        val field = DohManagerImpl::class.java.getDeclaredField("config")
        field.isAccessible = true
        return field.get(manager) as cn.olfact.web.doh.DohConfig
    }

    @Test fun `preset selection pins preset without forcing custom-only pool`() {
        settings.set(K.DOH_UPSTREAM, "https://doh.pub/dns-query")
        settings.set(K.DOH_ENABLED, true)
        adapter.applySettings()
        val cfg = runtimeConfig()
        assertEquals("tencent", cfg.preferredUpstreamId)
        assertTrue(cfg.customUpstreams.isEmpty())
        assertFalse(cfg.customOnly)
    }

    @Test fun `local HTTP custom setting reaches manager as custom-only normalized endpoint`() {
        settings.set(K.DOH_UPSTREAM, "http://[::1]:8080")
        settings.set(K.DOH_ENABLED, true)
        adapter.applySettings()
        val cfg = runtimeConfig()
        assertNull(cfg.preferredUpstreamId)
        assertTrue(cfg.customOnly)
        assertEquals(2, cfg.customUpstreams.size)
        assertTrue(cfg.customUpstreams.all { it.url == "http://[::1]:8080/dns-query" })
    }

    @Test fun `automatic setting keeps full built-in pool`() {
        settings.set(K.DOH_UPSTREAM, "auto")
        settings.set(K.DOH_ENABLED, true)
        adapter.applySettings()
        assertFalse(runtimeConfig().customOnly)
        assertTrue(runtimeConfig().customUpstreams.isEmpty())
        assertNull(runtimeConfig().preferredUpstreamId)
    }

    @Test fun `linux acceleration defaults on and follows the user setting`() {
        settings.set(K.DOH_ENABLED, true)
        adapter.applySettings()
        assertTrue(runtimeConfig().linuxAcceleration)
        // 引擎协程未调度：还没启动原生代理，就不该声称某站点已被接管。
        assertFalse(manager.linuxAccelerationActive("linux.do"))

        settings.set(K.DOH_LINUX_ACCEL, false)
        adapter.applySettings()
        assertFalse(runtimeConfig().linuxAcceleration)
        assertNull(manager.linuxAccelerationStatus())

        settings.set(K.DOH_LINUX_ACCEL, true)
        adapter.applySettings()
        assertTrue(runtimeConfig().linuxAcceleration)
        assertEquals(true, manager.linuxAccelerationStatus()?.enabled)
    }

    @Test fun `disabled snapshot wins over stale queued enable and initializes configured mode`() {
        settings.set(K.DOH_ENABLED, true)
        settings.set(K.DOH_MODE, "exclude")
        settings.set(K.DOH_RULES, "local.example")
        settings.set(K.DOH_ENABLED, false)
        adapter.applySettings()
        assertFalse(adapter.status().enabled)
        assertEquals(DohMode.EXCLUDE, adapter.status().mode)
        assertFalse(manager.rules().useDoh("local.example"))
        assertNull(manager.appDns())
    }

    @Test fun `rule edits update running resolver without L2 rebuild and reset stops it`() {
        settings.set(K.DOH_ENABLED, true)
        adapter.applySettings()
        val resolver = manager.appDns()
        settings.set(K.DOH_RULES, "listed.example")
        settings.set(K.DOH_MODE, "include")
        adapter.applySettings()
        assertSame(resolver, manager.appDns())
        assertTrue(manager.rules().useDoh("listed.example"))
        assertFalse(manager.rules().useDoh("unlisted.example"))
        settings.reset()
        adapter.applySettings()
        assertFalse(adapter.status().enabled)
        assertEquals(DohMode.SMART, adapter.status().mode)
        assertNull(manager.appDns())
    }

    @Test fun `saved legacy Cloudflare preset remains a built-in preference`() {
        settings.set(K.DOH_ENABLED, true)
        settings.set(K.DOH_UPSTREAM, "https://1.1.1.1/dns-query")
        adapter.applySettings()
        assertEquals("cloudflare", runtimeConfig().preferredUpstreamId)
        assertFalse(runtimeConfig().customOnly)
    }

    @Test fun `public controller start follows same preset and custom routing decisions`() {
        adapter.start(DohConfig(true, DohMode.INCLUDE, listOf("https://dns.google/dns-query"), listOf("+.example.com")))
        assertEquals("google", runtimeConfig().preferredUpstreamId)
        assertFalse(runtimeConfig().customOnly)
        assertTrue(manager.rules().useDoh("example.com"))
        assertFalse(manager.rules().useDoh("other.example"))
        adapter.start(DohConfig(true, DohMode.SMART, listOf("https://dns.example.com"), emptyList()))
        assertTrue(runtimeConfig().customOnly)
        assertTrue(runtimeConfig().customUpstreams.all { it.url == "https://dns.example.com/dns-query" })
    }

    @Test
    fun `toggle off removes only the site rule and keeps wide rules`() {
        settings.set(K.DOH_ENABLED, true)
        settings.set(K.DOH_MODE, "include")
        settings.set(K.DOH_RULES, "*.wide.example\n+.site.example.com")
        adapter.applySettings()
        assertTrue(manager.rules().useDoh("site.example.com"))
        assertNotNull(adapter.toggleHostDoh("site.example.com"))
        // 关闭本站只删「本站专属规则」，覆盖其它站点的宽规则必须保留。
        assertEquals("*.wide.example", settings.get(K.DOH_RULES))
        assertFalse(manager.rules().useDoh("site.example.com"))
        assertTrue(manager.rules().useDoh("cdn.wide.example"))
    }

    @Test
    fun `SMART mode hides the toggle when it cannot change the route`() {
        settings.set(K.DOH_ENABLED, true)
        settings.set(K.DOH_MODE, "smart")
        adapter.applySettings()
        // 国外域名默认就走 DoH，加减规则都改不了：不显示点了没反应的菜单项。
        assertNull(adapter.hostToggleLabel("example.org"))
        assertNull(adapter.toggleHostDoh("example.org"))
        assertEquals("", settings.get(K.DOH_RULES))
        // 国内域名默认系统 DNS，可以加一条本站规则切到 DoH。
        assertNotNull(adapter.hostToggleLabel("example.cn"))
    }

    @Test fun `mode and rule changes immediately update manager and settings`() {
        adapter.applyRules("+.example.com", DohMode.INCLUDE)
        assertEquals("include", settings.get(K.DOH_MODE))
        assertEquals("+.example.com", settings.get(K.DOH_RULES))
        assertTrue(manager.rules().useDoh("cdn.example.com"))
        assertFalse(manager.rules().useDoh("unlisted.example"))
        adapter.applyMode(DohMode.EXCLUDE)
        assertFalse(manager.rules().useDoh("cdn.example.com"))
        assertTrue(manager.rules().useDoh("unlisted.example"))
        assertEquals("exclude", settings.get(K.DOH_MODE))
    }

    @Test fun `config enabled state tracks actual manager stop`() {
        adapter.start(DohConfig(true, DohMode.SMART, listOf("auto"), emptyList()))
        assertTrue(adapter.config().enabled)
        adapter.stop()
        assertFalse(adapter.config().enabled)
        assertNull(manager.appDns())
    }

    @Test
    fun `rule and mode changes immediately invalidate document sticky hosts`() {
        val sticky = SessionSticky()
        val scopedManager = DohManagerImpl(android.content.Context(), scope, sticky)
        try {
            val adapter = DohAdapter(scopedManager, MemorySettings())
            adapter.start(DohConfig(true, DohMode.INCLUDE, listOf("auto"), listOf("+.example.com")))
            val routing = scopedManager.appDns() as RoutingDns
            sticky.onMainFrame("tab1", "example.com", useDoh = true)
            sticky.touch("tab1", "thirdparty.test")
            assertTrue(routing.isDohHost("example.com"))
            assertTrue(routing.isDohHost("thirdparty.test"))

            adapter.applyRules("", DohMode.INCLUDE)
            assertFalse(routing.isDohHost("example.com"))
            assertFalse(routing.isDohHost("thirdparty.test"))
            assertFalse(sticky.isStickyHost("thirdparty.test"))

            adapter.applyRules("example.com", DohMode.INCLUDE)
            sticky.onMainFrame("tab1", "example.com", useDoh = true)
            sticky.touch("tab1", "thirdparty.test")
            assertTrue(routing.isDohHost("example.com"))
            assertTrue(routing.isDohHost("thirdparty.test"))

            adapter.applyMode(DohMode.EXCLUDE)
            assertFalse(routing.isDohHost("example.com"))
            // 排除模式下未列出的第三方 host 本来就走 DoH，但旧文档的粘性登记本身已撤销。
            assertTrue(routing.isDohHost("thirdparty.test"))
            assertFalse(sticky.isStickyHost("thirdparty.test"))
        } finally {
            scopedManager.stop()
        }
    }

    @Test
    fun `toggle host drops the old sticky registration for that site`() {
        val sticky = SessionSticky()
        val scopedManager = DohManagerImpl(android.content.Context(), scope, sticky)
        val settings = MemorySettings().apply {
            set(K.DOH_ENABLED, true)
            set(K.DOH_MODE, "include")
            set(K.DOH_RULES, "+.site.example.com")
        }
        try {
            val adapter = DohAdapter(scopedManager, settings)
            adapter.applySettings()
            val routing = scopedManager.appDns() as RoutingDns
            sticky.onMainFrame("tab1", "site.example.com", useDoh = true)
            sticky.touch("tab1", "cdn.site.test")
            assertTrue(routing.isDohHost("site.example.com"))
            assertTrue(routing.isDohHost("cdn.site.test"))

            assertNotNull(adapter.toggleHostDoh("site.example.com"))

            assertFalse(routing.isDohHost("site.example.com"))
            assertFalse(routing.isDohHost("cdn.site.test"))
            assertEquals("", settings.get(K.DOH_RULES))
        } finally {
            scopedManager.stop()
        }
    }
}
