package cn.olfact.app.ui.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException

/** 投屏错误 → 中文文案映射（纯 JVM；弹层里直接展示 userMessage）。 */
class CastErrorsTest {

    @Test
    fun mapsSoapFaultBodyToUpnpReason() {
        val faultBody = "<?xml version=\"1.0\"?>" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><s:Fault>" +
            "<faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring>" +
            "<detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\">" +
            "<errorCode>714</errorCode><errorDescription>Illegal MIME-type</errorDescription>" +
            "</UPnPError></detail></s:Fault></s:Body></s:Envelope>"
        val error = CastErrors.fromHttp(500, faultBody)
        assertTrue(error is CastError.Soap)
        val soap = error as CastError.Soap
        assertEquals(714, soap.code)
        assertTrue(soap.userMessage.contains("714"))
        assertTrue(soap.userMessage.contains("媒体格式"))
    }

    @Test
    fun unknownFaultCodeFallsBackToFaultString() {
        val body = "<s:Fault><faultstring>Action Failed</faultstring></s:Fault>"
        val soap = CastErrors.fromHttp(500, body) as CastError.Soap
        assertNull(soap.code)
        assertTrue(soap.userMessage.contains("Action Failed"))
    }

    @Test
    fun httpErrorKeepsStatusCodeWhenBodyIsNotAFault() {
        val error = CastErrors.fromHttp(403, "<html><body>Forbidden</body></html>")
        assertTrue(error is CastError.Http)
        val http = error as CastError.Http
        assertEquals(403, http.status)
        assertTrue(http.userMessage.contains("403"))
        assertTrue(http.userMessage.contains("Forbidden"))
    }

    @Test
    fun emptyFaultBodyIsPlainHttpError() {
        val error = CastErrors.fromHttp(500, "<s:Fault></s:Fault>")
        assertTrue(error is CastError.Http)
        assertTrue(error.userMessage.contains("HTTP 500"))
        assertTrue(CastErrors.fromHttp(502, null).userMessage.contains("HTTP 502"))
    }

    @Test
    fun mapsNetworkExceptionsToReadableText() {
        val timeout = CastErrors.fromException(SocketTimeoutException("timeout"))
        assertTrue(timeout is CastError.Network)
        assertTrue(timeout.userMessage.contains("超时"))

        val refused = CastErrors.fromException(ConnectException("Connection refused"))
        assertTrue(refused.userMessage.contains("拒绝连接"))

        val noRoute = CastErrors.fromException(NoRouteToHostException("No route to host"))
        assertTrue(noRoute.userMessage.contains("网络不可达"))

        val io = CastErrors.fromException(IOException("broken pipe"))
        assertTrue(io.userMessage.contains("broken pipe"))
    }

    @Test
    fun noDeviceAndNotSupportedCopyIsExplicit() {
        assertEquals("同一 Wi-Fi 下未发现投屏设备", CastError.NoDevice.userMessage)
        val unsupported = CastError.NotSupported("客厅电视")
        assertTrue(unsupported.userMessage.contains("客厅电视"))
        assertTrue(unsupported.userMessage.contains("AVTransport"))
        assertTrue(CastError.DeviceUnreachable.userMessage.contains("网络不可达"))
    }
}
