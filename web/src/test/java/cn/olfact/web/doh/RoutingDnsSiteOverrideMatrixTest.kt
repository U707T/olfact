package cn.olfact.web.doh

import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress

/**
 * RoutingDns 的站点覆盖 × 分流模式 × 粘性 × 原生加速组合矩阵。
 *
 * 规则：
 * - 站点 true/false 是显式决定，优先于全局模式与粘性；
 * - false 同时绕过 Linux.do 原生加速（显式直连不能被加速层重新接管）；
 * - null 时跟随全局规则与粘性；命中加速范围且未被 false 否定时交给加速层。
 */
class RoutingDnsSiteOverrideMatrixTest {

    private class FakeDns(private val address: InetAddress) : Dns {
        var calls = 0
        override fun lookup(hostname: String): List<InetAddress> {
            calls++
            return listOf(address)
        }
    }

    private fun ip(last: Int): InetAddress = InetAddress.getByAddress(byteArrayOf(10, 0, 0, last.toByte()))
    private fun edgeIp(): InetAddress =
        InetAddress.getByAddress(byteArrayOf(198.toByte(), 51, 100, 9))

    private class ModeCase(
        val mode: DohMode,
        val rules: DnsRules,
        /** 全局决定为系统 DNS 的主机。 */
        val systemHost: String,
        /** 全局决定为 DoH 的主机。 */
        val dohHost: String
    )

    @Test
    fun `site override matrix covers every mode sticky and accelerator`() {
        val cases = listOf(
            ModeCase(DohMode.SMART, DnsRules.builtin(DohMode.SMART), "www.baidu.com", "www.google.com"),
            ModeCase(
                DohMode.ONLY_LISTED,
                DnsRules.parse("+.listed.example", DohMode.ONLY_LISTED),
                "unlisted.example",
                "www.listed.example"
            ),
            ModeCase(
                DohMode.EXCLUDE_LISTED,
                DnsRules.parse("+.excluded.example", DohMode.EXCLUDE_LISTED),
                "www.excluded.example",
                "unlisted.example"
            )
        )
        val edge = edgeIp()

        for (case in cases) {
            for (override in listOf<Boolean?>(null, true, false)) {
                for (stickyOn in listOf(false, true)) {
                    // 粘性只登记 systemHost，用来检验“粘性把系统主机拉进 DoH”和“排除规则压过粘性”。
                    val stickyHost = if (stickyOn) case.systemHost else null
                    for ((host, baseDoh) in listOf(case.systemHost to false, case.dohHost to true)) {
                        val doh = FakeDns(ip(1))
                        val system = FakeDns(ip(2))
                        var accelerated = 0
                        val routing = RoutingDns(
                            rulesProvider = { case.rules },
                            doh = doh,
                            system = system,
                            sticky = { it == stickyHost },
                            siteOverride = { if (it == host) override else null },
                            accelerator = { name ->
                                if (name == "linux.do") {
                                    accelerated++
                                    listOf(edge)
                                } else {
                                    null
                                }
                            }
                        )

                        routing.lookup(host)
                        val expectedDoh = when (override) {
                            true -> true
                            false -> false
                            null -> if (stickyOn &&
                                !(case.mode == DohMode.EXCLUDE_LISTED && case.rules.contains(host))
                            ) {
                                true
                            } else {
                                baseDoh
                            }
                        }
                        val context = "${case.mode} host=$host override=$override sticky=$stickyOn"
                        assertEquals(
                            "$context：DoH 选择错误",
                            expectedDoh,
                            doh.calls == 1
                        )
                        assertEquals(
                            "$context：系统 DNS 选择错误",
                            !expectedDoh,
                            system.calls == 1
                        )
                        assertEquals("$context：普通主机不应触发原生加速", 0, accelerated)
                        assertEquals(
                            "$context：isDohHost 与 lookup 不一致",
                            expectedDoh,
                            routing.isDohHost(host)
                        )
                    }

                    // 原生加速主机：只有显式直连才绕过；null/true 仍交给加速层（加密加速）。
                    val doh = FakeDns(ip(1))
                    val system = FakeDns(ip(2))
                    var accelerated = 0
                    val routing = RoutingDns(
                        rulesProvider = { case.rules },
                        doh = doh,
                        system = system,
                        sticky = { it == stickyHost },
                        siteOverride = { if (it == "linux.do") override else null },
                        accelerator = { name ->
                            if (name == "linux.do") {
                                accelerated++
                                listOf(edge)
                            } else {
                                null
                            }
                        }
                    )
                    val result = routing.lookup("linux.do")
                    val context = "${case.mode} linux.do override=$override sticky=$stickyOn"
                    if (override == false) {
                        assertEquals("$context：显式直连必须绕过原生加速", listOf(ip(2)), result)
                        assertEquals("$context：false 不得调用加速器", 0, accelerated)
                        assertEquals("$context：false 不得走普通 DoH", 0, doh.calls)
                        assertEquals("$context：false 应走系统 DNS", 1, system.calls)
                    } else {
                        assertEquals("$context：null/true 应交给原生加速", listOf(edge), result)
                        assertEquals("$context：应调用一次加速器", 1, accelerated)
                        assertEquals("$context：不应走普通 DoH", 0, doh.calls)
                        assertEquals("$context：不应走系统 DNS", 0, system.calls)
                    }
                }
            }
        }
    }
}
