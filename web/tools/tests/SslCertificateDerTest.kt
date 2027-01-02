package cn.olfact.web.browser

import android.net.http.SslCertificate
import cn.olfact.web.doh.exactCertificateDer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 证书 DER 的公开读取路径与精确比对：CN 相同永远不能替代真实握手指纹。 */
class SslCertificateDerTest {

    @Test
    fun `saveState reads the exact handshake DER without hidden APIs`() {
        val der = byteArrayOf(0x30, 0x01, 0x02, 0x03)
        val certificate = SslCertificate().apply { handshakeDer = der }
        assertArrayEquals(der, extractSslCertificateDer(certificate))
    }

    @Test
    fun `missing DER is rejected instead of guessing`() {
        assertNull(extractSslCertificateDer(SslCertificate()))
    }

    @Test
    fun `exactCertificateDer only accepts identical non-empty bytes`() {
        val valid = byteArrayOf(1, 2, 3)
        assertTrue(exactCertificateDer(valid, valid.copyOf()))
        assertFalse(exactCertificateDer(valid, byteArrayOf(1, 2, 4)))
        assertFalse(exactCertificateDer(valid, null))
        assertFalse(exactCertificateDer(null, valid))
        assertFalse(exactCertificateDer(ByteArray(0), ByteArray(0)))
    }
}
