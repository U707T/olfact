package cn.olfact.web.doh

import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class RoutingDnsTest {

    private class FakeDns(private val address: InetAddress) : Dns {
        var calls = 0
            private set
        var lastHost: String? = null
            private set

        override fun lookup(hostname: String): List<InetAddress> {
            calls++
            lastHost = hostname
            return listOf(address)
        }
    }

    private fun ip(last: Int): InetAddress = InetAddress.getByAddress(byteArrayOf(10, 0, 0, last.toByte()))

    @Test
    fun `国内域名走系统，国外走 DoH`() {
        val doh = FakeDns(ip(1))
        val system = FakeDns(ip(2))
        val routing = RoutingDns(
            rulesProvider = { DnsRules.builtin(DohMode.SMART) },
            doh = doh,
            system = system
        )

        routing.lookup("www.baidu.com")
        assertEquals(1, system.calls)
        assertEquals(0, doh.calls)

        routing.lookup("www.google.com")
        assertEquals(1, doh.calls)
        assertEquals("www.google.com", doh.lastHost)
    }

    @Test
    fun `系统通道结果按 sys 前缀缓存`() {
        val doh = FakeDns(ip(1))
        val system = FakeDns(ip(2))
        val cache = DnsCache()
        val routing = RoutingDns(
            rulesProvider = { DnsRules.builtin(DohMode.SMART) },
            doh = doh,
            system = system,
            cache = cache
        )

        routing.lookup("www.qq.com")
        routing.lookup("www.qq.com")
        assertEquals(1, system.calls)
        assertNotNull(cache.get(DnsCache.PREFIX_SYSTEM, "www.qq.com", DnsCache.TYPE_A))
        assertNull(cache.get(DnsCache.PREFIX_DOH, "www.qq.com", DnsCache.TYPE_A))
    }

    @Test
    fun `粘性会话覆盖分流决定`() {
        val doh = FakeDns(ip(1))
        val system = FakeDns(ip(2))
        var sticky = false
        val routing = RoutingDns(
            rulesProvider = { DnsRules.builtin(DohMode.SMART) },
            doh = doh,
            system = system,
            sticky = { sticky }
        )
        sticky = true
        routing.lookup("www.baidu.com")
        assertEquals(1, doh.calls)
        assertEquals(0, system.calls)
    }

    @Test
    fun `system lookup cannot repopulate cache cleared while resolving`() {
        val cache = DnsCache()
        val system = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                cache.clear()
                return listOf(ip(2))
            }
        }
        val routing = RoutingDns({ DnsRules.of(DohMode.ONLY_LISTED) }, FakeDns(ip(1)), system, cache)
        assertEquals(listOf(ip(2)), routing.lookup("local.example"))
        assertEquals(0, cache.size())
    }

    @Test
    fun `规则变化立即生效`() {
        val doh = FakeDns(ip(1))
        val system = FakeDns(ip(2))
        var rules = DnsRules.of(DohMode.ONLY_LISTED)
        val routing = RoutingDns(rulesProvider = { rules }, doh = doh, system = system)

        routing.lookup("example.com")
        assertEquals(1, system.calls)

        rules = rules.plus("example.com")
        routing.lookup("example.com")
        assertEquals(1, doh.calls)
    }

    @Test
    fun `规则或模式切换清空旧粘性后主域按新规则立即改走系统`() {
        val doh = FakeDns(ip(1))
        val system = FakeDns(ip(2))
        val sticky = SessionSticky()
        var rules = DnsRules.of(DohMode.ONLY_LISTED).plus("example.com")
        val routing = RoutingDns(
            rulesProvider = { rules },
            doh = doh,
            system = system,
            sticky = sticky::isStickyHost
        )
        sticky.onMainFrame("tab1", "example.com", useDoh = true)
        sticky.touch("tab1", "thirdparty.test")
        routing.lookup("example.com")
        assertEquals(1, doh.calls)

        // DohManagerImpl.updateRules / DohAdapter.applyMode：先撤销旧文档粘性，再使用新模式。
        rules = rules.withMode(DohMode.EXCLUDE_LISTED)
        sticky.reset()

        assertFalse(routing.isDohHost("example.com"))
        assertFalse(sticky.isStickyHost("thirdparty.test"))
        routing.lookup("example.com")
        assertEquals(1, doh.calls)
        assertEquals(1, system.calls)
    }

    @Test
    fun `站点显式覆盖优先于全局规则并可控地绕过原生加速`() {
        val doh = FakeDns(ip(1))
        val system = FakeDns(ip(2))
        var override: Boolean? = false
        var accelerated = 0
        val routing = RoutingDns(
            rulesProvider = { DnsRules.parse("", DohMode.ONLY_LISTED) },
            doh = doh,
            system = system,
            siteOverride = { override },
            accelerator = { host ->
                if (host == "linux.do") {
                    accelerated++
                    listOf(ip(9))
                } else {
                    null
                }
            }
        )

        routing.lookup("example.com")
        assertEquals(0, doh.calls)
        assertEquals(1, system.calls)

        override = true
        routing.lookup("example.com")
        assertEquals(1, doh.calls)
        assertEquals(1, system.calls)

        override = false
        routing.lookup("linux.do")
        assertEquals("显式直连必须绕过原生加速", 0, accelerated)
        assertEquals(2, system.calls)
        assertEquals(1, doh.calls)
    }

    @Test
    fun `默认保障站点在仅指定模式下也走 DoH`() {
        val doh = FakeDns(ip(1))
        val system = FakeDns(ip(2))
        val routing = RoutingDns(
            rulesProvider = { DnsRules.parse("", DohMode.ONLY_LISTED) },
            doh = doh,
            system = system
        )
        for (host in listOf("linux.do", "www.linux.do", "hb.unsnow.org", "hb.lafi.sh")) {
            routing.lookup(host)
        }
        assertEquals(4, doh.calls)
        assertEquals(0, system.calls)
    }

    @Test
    fun `linux accelerator bypasses normal split only for covered hosts`() {
        val doh = FakeDns(ip(1))
        val system = FakeDns(ip(2))
        val edge = ip(9)
        val routing = RoutingDns(
            rulesProvider = { DnsRules.of(DohMode.ONLY_LISTED) },
            doh = doh,
            system = system,
            accelerator = { host -> if (LinuxDoHosts.matches(host)) listOf(edge) else null }
        )
        assertEquals(listOf(edge), routing.lookup("cdn.linux.do"))
        assertEquals(0, doh.calls)
        assertEquals(0, system.calls)
        routing.lookup("example.com")
        assertEquals(1, system.calls)
    }
}
