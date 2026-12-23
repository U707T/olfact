package cn.olfact.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 网络安全配置的信任边界回归。
 *
 * 共享代理 CA 在任何域名下都不能再被信任。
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
    fun allDomainsUseOnlySystemRoots() {
        assertFalse(config.contains("@raw/"))
        assertFalse(config.contains("src=\"user\""))
    }
}
