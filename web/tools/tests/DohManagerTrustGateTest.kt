package cn.olfact.web.doh

import android.content.Context
import androidx.webkit.ProxyController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [DohManagerImpl.trustLinuxDoCertificate] 的拒绝门槛回归（仅 test-web.ps1 运行）。
 *
 * 这里需要 `android.content.Context` 与 `androidx.webkit.ProxyController` 替身，因此和
 * PlatformBoundaryTest 一样放在 `web/tools/tests/`，不进入 Android Gradle 单测源码集。
 * 真实同 CN 证书的精确 DER 比对在 `web/src/test/java/.../ExactCertificateDerTest.kt`。
 *
 * 替身边界：纯 JVM 无法加载 `libdoh_proxy.so`，[LinuxDoNativeBridge] 是 final 类且没有测试
 * 注入点，因此“原生加速已就绪 + observedDER == 当前叶子”的放行正路径无法在轻量回归中真实
 * 执行；这里覆盖全部可观察的拒绝门槛。正路径需要 Robolectric/真机，或给原生桥加测试接缝。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DohManagerTrustGateTest {

    private val nativeLeafDer: ByteArray get() = TestCertificates.nativeLeaf.encoded
    private val reissuedDer: ByteArray get() = TestCertificates.reissued.encoded

    @Test
    fun `real DER is rejected before the manager is running or proxying`() {
        val der = nativeLeafDer
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = DohManagerImpl(
            Context(),
            scope = scope,
            upstreamRaceStarter = {},
            tunnelSelfCheck = { _, _ -> false },
            nanoTime = { 0L }
        )
        try {
            assertFalse("未启动时不能放行", manager.trustLinuxDoCertificate("linux.do", der))
            assertFalse("未启动时不能放行子域", manager.trustLinuxDoCertificate("cdn.linux.do", der))

            manager.start(DohConfig(useProxy = false, linuxAcceleration = false))
            assertFalse("仅 L1 运行、未挂载代理时必须拒绝", manager.trustLinuxDoCertificate("linux.do", der))
            assertFalse("仅 L1 运行、未挂载代理时必须拒绝子域", manager.trustLinuxDoCertificate("cdn.linux.do", der))
            assertFalse("范围外主机必须拒绝", manager.trustLinuxDoCertificate("example.com", der))
        } finally {
            manager.stop()
            scope.cancel()
        }
    }

    @Test
    fun `real DER is rejected when proxy is attached but linux acceleration is disabled`() {
        val scheduler = TestCoroutineScheduler()
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(scheduler))
        val controller = ProxyController.getInstance()
        controller.reset()
        val manager = DohManagerImpl(
            Context(),
            scope = scope,
            upstreamRaceStarter = {},
            tunnelSelfCheck = { _, _ -> true },
            nanoTime = { 0L }
        )
        try {
            manager.start(DohConfig(useProxy = true, linuxAcceleration = false))
            scheduler.runCurrent()
            scheduler.runCurrent()
            assertTrue("前提：测试替身成功发出 ProxyController 挂载命令", controller.setCalls == 1)
            controller.callbacks.last().run()
            assertTrue("前提：L2 已真正挂载代理", manager.isProxying())
            assertFalse("未启用原生加速时 linux.do 不应被原生链路接管", manager.linuxAccelerationActive("linux.do"))

            val der = nativeLeafDer
            assertFalse("挂载代理但未启用原生加速必须拒绝", manager.trustLinuxDoCertificate("linux.do", der))
            assertFalse("挂载代理但未启用原生加速必须拒绝子域", manager.trustLinuxDoCertificate("cdn.linux.do", der))
            assertFalse("范围外主机必须拒绝", manager.trustLinuxDoCertificate("example.com", der))
        } finally {
            manager.stop()
            scope.cancel()
            controller.reset()
        }
    }

    @Test
    fun `real DER is rejected when acceleration is configured but the native bridge is unavailable`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val manager = DohManagerImpl(
            Context(),
            scope = scope,
            upstreamRaceStarter = {},
            tunnelSelfCheck = { _, _ -> false },
            nanoTime = { 0L }
        )
        try {
            manager.start(DohConfig(useProxy = false, linuxAcceleration = true))
            val status = manager.linuxAccelerationStatus()
            assertNotNull("启用加速后应能查询原生加速状态", status)
            assertTrue("配置已启用", status!!.enabled)
            assertFalse("原生代理未启动时不能放行", manager.trustLinuxDoCertificate("linux.do", nativeLeafDer))
            assertFalse("原生代理未启动时不能放行子域", manager.trustLinuxDoCertificate("cdn.linux.do", reissuedDer))
        } finally {
            manager.stop()
            scope.cancel()
        }
    }
}
