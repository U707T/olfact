package android.net.http

/** 轻量替身：只保留 BrowserClient 判断证书错误需要的字段（真机同样没有 DER 访问器）。 */
class SslCertificate {
    class DName {
        var cName: String? = null
    }

    var issuedBy: DName = DName()
    var issuedTo: DName = DName()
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
