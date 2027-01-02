package cn.olfact.web.doh

import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/**
 * 测试用真实 X.509 证书（自签，仅用于 DER 身份比对，不包含任何生产密钥）。
 *
 * 三张证书主体都是 `CN=linux.do, O=Olfact Test`，但密钥/序列号/有效期不同：
 * - [nativeLeaf]：模拟本进程原生代理刚签发的当前叶子；
 * - [reissued]：同 CN 的重新签发证书；
 * - [old]：同 CN 的旧日期证书。
 *
 * 放在测试源码里而不是读取 PEM 文件，Android Gradle 单测（只看到测试 classpath）与
 * test-web.ps1 的轻量回归都能直接解析；只用 java.security.cert，不依赖 Android 替身。
 */
object TestCertificates {

    private val factory = CertificateFactory.getInstance("X.509")

    fun parse(pemBody: String): X509Certificate =
        factory.generateCertificate(
            "-----BEGIN CERTIFICATE-----\n$pemBody\n-----END CERTIFICATE-----\n".byteInputStream()
        ) as X509Certificate

    val nativeLeaf: X509Certificate by lazy { parse(NATIVE_LEAF_PEM) }
    val reissued: X509Certificate by lazy { parse(REISSUED_PEM) }
    val old: X509Certificate by lazy { parse(OLD_PEM) }

    const val NATIVE_LEAF_PEM =
        "MIIC9TCCAd2gAwIBAgIIJAv99uCOwTEwDQYJKoZIhvcNAQELBQAwKTEUMBIGA1UE" +
            "ChMLT2xmYWN0IFRlc3QxETAPBgNVBAMTCGxpbnV4LmRvMB4XDTI3MDEwMjA2MzA1" +
            "NFoXDTM2MTIzMDA2MzA1NFowKTEUMBIGA1UEChMLT2xmYWN0IFRlc3QxETAPBgNV" +
            "BAMTCGxpbnV4LmRvMIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAu4xl" +
            "vG2/5HVD+rM3I4OaenrIZCrYcQ/xQqYV9+vxwDue91XPZOKMyHNqFgEfuukebRxr" +
            "G36e954Mn+WX41Gg7NdpfAMFcRV2dC2sR/EPYLOkT70HthrxVSFojrV64cG8iCHH" +
            "05M2n6Ny41t+GskOZQ87f97/kQqbSfZHqGFvPZ+w77VfppZMdUo8hyVy3sEE0mpr" +
            "ftVVMEhHDfAAils9v8a7v/9eUGISCSC8HUZLG19yA1Z6BJVl5vLS71JBDGoMWbyl" +
            "HdJYw121If+BRVUU8E/GvjW4+MnDJqUxy+jlEOqQwqje2Rbs1ZNBD/mSPWuvCPGf" +
            "kjOsOXlSIv/7znRfUQIDAQABoyEwHzAdBgNVHQ4EFgQUqvOsYrvc+/gm4+nrrv7z" +
            "0F9LNGIwDQYJKoZIhvcNAQELBQADggEBAKXSu17bPB58yfADe2VwUX85GHMUg9SN" +
            "xbJXKGGPk4XSmvWc0H8XK9FNBZmtaeeRlESd4hrJ2NFQDM03GzIY8SvM93Ny4fA6" +
            "c804Qg+lYHHTZ9kWtHDB1nSvpyAAUmyPK6jXCu8Ex+/VqeU9B5pDGvRzOBHHGpGg" +
            "14qeKebo5sRpuXz9gfbqxjmq4n8n9Uipb426tWC/PpMLIB5lM/6Pk3EgJhRWAbPl" +
            "xg4cFdjaehke3KMZ7xz/lUsM1pBMjN7RljvdtsRAGPUO03QpNSB2rdwFSP6EdwKm" +
            "Tpcz3RFh1PxzP23QxlHi/6Vwub8e+6sKcat/UXlJmujgGgepAXxDoWQ="

    const val REISSUED_PEM =
        "MIIC9jCCAd6gAwIBAgIJAP4HMsF06NMYMA0GCSqGSIb3DQEBCwUAMCkxFDASBgNV" +
            "BAoTC09sZmFjdCBUZXN0MREwDwYDVQQDEwhsaW51eC5kbzAeFw0yNzAxMDIwNjMx" +
            "MDZaFw0zNjEyMzAwNjMxMDZaMCkxFDASBgNVBAoTC09sZmFjdCBUZXN0MREwDwYD" +
            "VQQDEwhsaW51eC5kbzCCASIwDQYJKoZIhvcNAQEBBQADggEPADCCAQoCggEBAOXH" +
            "vZDE8X86drES5OpJXAgjwfeo7wSsAJfSnaiTeAZ/olKBt9av2gjBImBwix91aWyU" +
            "q9jo+pyH2yus3Qvgrb2s7rpTCgKkq443yZFtapr3MtMOdZ/bTa7YIVAVRT/ewb8N" +
            "WvT08xNoZVzE7TRbhEiwmZFauygt1IrjenH0be6PcEmdY+id6lL7BhAlDg8tvTYx" +
            "0HYky45rkHn2qDnn+adNZItLkCqmwptOL/2fNVSNimZv22uDCnxldLCeHl/JcPqcz" +
            "RxsQYaVrRaWdC8oLJMhv7j1YCte9E2QM0LNUpAtndkMd2M1lLcAPsmm1R/Z4995D" +
            "jKxVzrYIfqgbpIfPIsCAwEAAaMhMB8wHQYDVR0OBBYEFPCJD1VTBa+kV/bQUO2I" +
            "cTBOev8RMA0GCSqGSIb3DQEBCwUAA4IBAQAyQOsMOCFvhRVL+8HQcCrJaUIS+W2l" +
            "dt/WiZgosTxfhxlcc49ouTVDzgUh2lrWksa9kz5hgRKkeLl/mHGIstHr4fA6SILN" +
            "g4Dg0L0ZHIXvlfj9v3QVu0KV+VeHG80bwSSXNZPM93z73hlw0VVNFdE9NJ0qsh3o" +
            "jvQez/SKOeW25z6Y806dbl/gT9IMvnoigSXeiJxHmpWUDNuUaZFc+70ZJLWCs78y" +
            "QfqzX8LZ1se8dJ1lF7/0SERnhao5DWXCWbUtv0p8YJbfgCsWfhfQ7xkIRu30nSKX" +
            "+iGimJ+wbTRp8Z5evAGtbqJsc9vfKvcGAX+jZRclZEBNDSkg+BsDISio"

    const val OLD_PEM =
        "MIIC9TCCAd2gAwIBAgIIZFU6uIWhOC0wDQYJKoZIhvcNAQELBQAwKTEUMBIGA1UE" +
            "ChMLT2xmYWN0IFRlc3QxETAPBgNVBAMTCGxpbnV4LmRvMB4XDTE5MTIzMTE2MDAw" +
            "MFoXDTIxMTIzMDE2MDAwMFowKTEUMBIGA1UEChMLT2xmYWN0IFRlc3QxETAPBgNV" +
            "BAMTCGxpbnV4LmRvMIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAp3uj" +
            "F19iOds4QiuR79UHVPRzqPU4VNzk8v37uDKrk4fUvTgsepmtFL5Ct4Z/ohVkozTf" +
            "vbXLeJljugcbZ1Wpv3gWnKHVMg3Oh5VBm9AxWHcFZMq6SNHhKrfscy6DLsCI+AD7" +
            "69AKJ6V4v/x9bUbHoP4srxIZGvzCvHewuMZqSyAPcC3AYTFxoo/LeljeZDZDoI2a" +
            "BE/AhPPlx90BH3k/3mC2FfoiPbYOdEyfiEa3S9vFCiJb+3jZk1FwfGi6XN+SIXBf" +
            "8vgD3qayccmKk7ZLKrAn+wWoxn3uT1BUlPwihPGdEdeBrzpph6+IciTFA7VizpXdh" +
            "GALLdrcPmmCrIt9pQIDAQABoyEwHzAdBgNVHQ4EFgQUA5QtriIAiGYBFa7hitNmC" +
            "SZnhiowDQYJKoZIhvcNAQELBQADggEBAHcLXZ0KA13by/LgozGmTVB92stLe1B6" +
            "heGwjhDxbQ6y5DRAh8XRaKI/3BECwRPyWJPJFXDiX5kUs/uSM4e1Nt/EME6VuQU2" +
            "V02S/EQSpX4Dt3jccEkXxJ165Xu0fpsej2eUMdDXM5lmGGyRKRLPKU4RKQTkfpUo" +
            "sIm63bE7NKP25Hr+epmyA0jn7Xyx+yJ4cSYkS1rYbmdWT5p1wLQy7Lwc3zFP0pb8i" +
            "Rm2jL+CcvUS8QBNvMmAYkc3sAi0QgbrHatR2PHgoGdY+7yone+Qq/gaoC22hVLne" +
            "uxshNoblM/ZI6zKPG03xr+0XjegbH1QiHodyohuZxPr38WswkAFA+A="
}
