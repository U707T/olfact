package cn.olfact.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 网络安全配置的信任边界回归。
 *
 * 代理 CA 只能出现在覆盖 linux.do/ldstatic.com/challenges.cloudflare.com 的
 * `domain-config` 里；一旦有人把它加回 `base-config`，本应用就会接受该 CA 对任意域名
 * 签发的证书（该 CA 私钥随仓库分发，等同公开值）。
 */
class NetworkSecurityConfigTest {

    private val config: String by lazy {
        val candidates = listOf(
            File("src/main/res/xml/network_security_config.xml"),
            File("app/src/main/res/xml/network_security_config.xml")
        )
        candidates.firstOrNull { it.isFile }?.readText()
            ?: error("network_security_config.xml not found from ${File(".").absolutePath}")
    }

    @Test
    fun proxyCaIsNotTrustedByBaseConfig() {
        val base = config.substringAfter("<base-config", "").substringBefore("</base-config>")
        assertTrue("base-config should exist", base.isNotBlank())
        assertFalse(
            "proxy_ca must never be a base-config trust anchor",
            base.contains("@raw/proxy_ca")
        )
        assertTrue("base-config should still trust system roots", base.contains("src=\"system\""))
    }

    @Test
    fun proxyCaIsScopedToAcceleratedDomains() {
        val domainConfigs = Regex("<domain-config[\\s\\S]*?</domain-config>")
            .findAll(config)
            .map { it.value }
            .toList()
        val scoped = domainConfigs.firstOrNull { it.contains("@raw/proxy_ca") }
        assertTrue("proxy_ca should be trusted by a domain-config", scoped != null)
        listOf("linux.do", "ldstatic.com", "challenges.cloudflare.com").forEach { domain ->
            assertTrue("domain-config must cover $domain", scoped!!.contains(domain))
        }
    }
}
