package cn.olfact.web.doh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 精确 DER 比对的纯逻辑回归（Android Gradle 单测与 test-web.ps1 都运行）。
 *
 * 用三张真实 X.509 证书验证：同 CN 的重新签发证书、旧日期证书、单字节篡改的 DER
 * 都不能代替当前叶子；只有非空且逐字节相同的 DER 才通过。仅凭 CN 永远不能放行。
 */
class ExactCertificateDerTest {

    @Test
    fun `same CN reissued and old certificates never match the native leaf DER`() {
        val nativeLeaf = TestCertificates.nativeLeaf
        val reissued = TestCertificates.reissued
        val old = TestCertificates.old
        val subjects = listOf(nativeLeaf, reissued, old).map { it.subjectX500Principal.name }
        assertTrue("三张测试证书必须具有相同 CN：$subjects", subjects.all { it.contains("CN=linux.do") })

        val nativeDer = nativeLeaf.encoded
        val reissuedDer = reissued.encoded
        val oldDer = old.encoded
        assertFalse("同 CN 的重新签发证书必须是不同字节", nativeDer.contentEquals(reissuedDer))
        assertFalse("同 CN 的旧签发证书必须是不同字节", nativeDer.contentEquals(oldDer))
        assertNotEquals("重新签发应具有不同序列号", nativeLeaf.serialNumber, reissued.serialNumber)

        // 只有精确相同的非空 DER 才通过。
        assertTrue(exactCertificateDer(nativeDer, nativeDer.copyOf()))
        assertFalse("同 CN 的重新签发证书必须拒绝", exactCertificateDer(reissuedDer, nativeDer))
        assertFalse("同 CN 的旧日期证书必须拒绝", exactCertificateDer(oldDer, nativeDer))
        assertFalse("反向也不匹配", exactCertificateDer(nativeDer, reissuedDer))

        // 单字节篡改即失效，不能因为仍能解析出相同 CN 而放行。
        val tampered = nativeDer.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0x01).toByte() }
        assertFalse("篡改 DER 必须拒绝", exactCertificateDer(tampered, nativeDer))
        assertFalse("原生叶子缺失/篡改时同样拒绝", exactCertificateDer(nativeDer, tampered))

        // 边界：空 DER/缺失 DER 永远不匹配。
        assertFalse(exactCertificateDer(ByteArray(0), nativeDer))
        assertFalse(exactCertificateDer(nativeDer, ByteArray(0)))
        assertFalse(exactCertificateDer(ByteArray(0), ByteArray(0)))
        assertFalse(exactCertificateDer(null, nativeDer))
        assertFalse(exactCertificateDer(nativeDer, null))

        // 前缀相同但长度不同的 DER 也不能因截断而通过。
        assertFalse("截断 DER 必须拒绝", exactCertificateDer(nativeDer.copyOf(nativeDer.size - 1), nativeDer))
        assertEquals("三张证书都应带相同 CN，仅 DER 才能区分", 3, subjects.count { it.contains("CN=linux.do") })
    }
}
