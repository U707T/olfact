package android.net.http

/** 轻量替身：真机的 X.509 getter 是隐藏 API；测试显式控制它能否提供真实 DER。 */
class SslCertificate {
    class DName {
        var cName: String? = null
    }

    var issuedBy: DName = DName()
    var issuedTo: DName = DName()
    /** 测试直接指定 saveState 返回的 DER；不设置时走隐藏 getter 的替身。 */
    var handshakeDer: ByteArray? = null
    var handshakeCertificate: java.security.cert.X509Certificate? = null
    fun getX509Certificate(): java.security.cert.X509Certificate? = handshakeCertificate

    companion object {
        /** 与 Android 公开 API 一致：saveState 的 Bundle 里保存握手证书的 DER 字节。 */
        fun saveState(certificate: SslCertificate): android.os.Bundle = android.os.Bundle().apply {
            certificate.handshakeDer?.let { putByteArray("x509-certificate", it) }
        }
    }
}

class SslError {
    var url: String = ""
    var certificate: SslCertificate? = null
    var primaryError: Int = 0

    companion object {
        const val SSL_NOTYETVALID = 0
        const val SSL_EXPIRED = 1
        const val SSL_IDMISMATCH = 2
        const val SSL_UNTRUSTED = 3
        const val SSL_DATE_INVALID = 4
        const val SSL_INVALID = 5
    }
}
