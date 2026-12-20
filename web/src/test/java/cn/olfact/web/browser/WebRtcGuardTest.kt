package cn.olfact.web.browser

import android.net.Uri
import android.webkit.PermissionRequest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WebRTC 默认关闭 / DNT / 采集权限的 JVM 回归（Gradle `:web:testDebugUnitTest`）。
 *
 * 真机 WebView 的 document-start 注入时机、iframe contentWindow 重定义与
 * 系统权限弹窗仍需设备验证；这里覆盖纯逻辑与 ChromeClient 的授权决策。
 */
class WebRtcGuardTest {

    private class FakePermissionRequest(
        private val requested: Array<String>
    ) : PermissionRequest() {
        var granted: Array<String>? = null
        var denied = false
        override fun getOrigin(): Uri? = Uri.parse("https://meet.example/")
        override fun getResources(): Array<String> = requested
        override fun grant(resources: Array<String>) { granted = resources }
        override fun deny() { denied = true }
    }

    @Test
    fun `default config keeps webrtc off and dnt on`() {
        val config = BrowserConfig()
        assertFalse("默认必须关闭 WebRTC", config.webrtcEnabled)
        assertTrue("默认发送 DNT", config.doNotTrack)
        assertTrue(WebRtcGuard.shouldBlock(config.webrtcEnabled))
        assertFalse(WebRtcGuard.shouldBlock(true))
    }

    @Test
    fun `webrtc script removes rtc globals media capture and recurses into iframes`() {
        val js = WebRtcGuard.script()
        // 覆盖 Via 证据里的 9 个接口 + 补充的 RTCDataChannel/RTCRtp*
        listOf(
            "RTCPeerConnection", "webkitRTCPeerConnection", "mozRTCPeerConnection", "msRTCPeerConnection",
            "RTCSessionDescription", "webkitRTCSessionDescription", "mozRTCSessionDescription",
            "RTCIceCandidate", "webkitRTCIceCandidate", "mozRTCIceCandidate",
            "RTCDataChannel", "RTCRtpSender", "RTCRtpReceiver", "RTCRtpTransceiver"
        ).forEach { assertTrue("应移除 $it", js.contains("\"$it\"")) }
        // 采集接口：原型 getter 也要覆盖（用 defineProperty 而不是直接赋值）
        assertTrue(js.contains("mediaDevices"))
        assertTrue(js.contains("getUserMedia"))
        assertTrue(js.contains("getDisplayMedia"))
        assertTrue(js.contains("enumerateDevices"))
        assertTrue(js.contains("WebRTC disabled"))
        assertTrue(js.contains("__olfactOverride"))
        assertTrue(js.contains("Object.getOwnPropertyDescriptor(md,k)"))
        // iframe 递归与幂等标记
        assertTrue(js.contains("HTMLIFrameElement"))
        assertTrue(js.contains("contentWindow"))
        assertTrue(js.contains("w.frames"))
        assertTrue(js.contains(WebRtcGuard.FLAG))
        assertTrue(js.contains("Object.defineProperty"))
        // 不破坏页面其它能力
        assertFalse(js.contains("XMLHttpRequest=undefined"))
        assertTrue(js.startsWith("(function(){"))
        assertTrue(js.trimEnd().endsWith("})();"))
    }

    @Test
    fun `documentStartScripts includes guard only when webrtc disabled and dnt only when enabled`() {
        assertEquals(1, WebRtcGuard.documentStartScripts(webrtcEnabled = false, doNotTrack = false).size)
        assertEquals(2, WebRtcGuard.documentStartScripts(webrtcEnabled = false, doNotTrack = true).size)
        assertEquals(1, WebRtcGuard.documentStartScripts(webrtcEnabled = true, doNotTrack = true).size)
        assertEquals(0, WebRtcGuard.documentStartScripts(webrtcEnabled = true, doNotTrack = false).size)
        val dnt = WebRtcGuard.dntScript(true)
        assertTrue(dnt!!.contains("doNotTrack"))
        assertTrue(dnt.contains("'1'"))
        assertNull(WebRtcGuard.dntScript(false))
    }

    @Test
    fun `permission request is denied when webrtc disabled and only granted for system permissions`() {
        val video = WebRtcGuard.VIDEO_CAPTURE
        val audio = WebRtcGuard.AUDIO_CAPTURE
        val midi = WebRtcGuard.MIDI_SYSEX
        val requested = arrayOf(video, audio, midi)
        // 关闭：无论系统是否授权一律拒绝
        assertArrayEquals(
            emptyArray<String>(),
            WebRtcGuard.grantedResources(webrtcEnabled = false, requested = requested) { true }
        )
        // 开启 + 仅授权摄像头：只授予 VIDEO_CAPTURE；MIDI 永不授予
        assertArrayEquals(
            arrayOf(video),
            WebRtcGuard.grantedResources(webrtcEnabled = true, requested = requested) { it == video }
        )
        // 开启 + 都未授权：拒绝
        assertArrayEquals(
            emptyArray<String>(),
            WebRtcGuard.grantedResources(webrtcEnabled = true, requested = requested) { false }
        )
        // EME/DRM 与 WebRTC 开关解耦：关闭 WebRTC 时也应允许受保护媒体播放（不授予采集权限）。
        val eme = WebRtcGuard.PROTECTED_MEDIA_ID
        assertArrayEquals(
            arrayOf(eme),
            WebRtcGuard.grantedResources(webrtcEnabled = false, requested = arrayOf(eme, video, audio)) { true }
        )
        assertArrayEquals(
            arrayOf(eme),
            WebRtcGuard.grantedResources(webrtcEnabled = true, requested = arrayOf(eme, video, audio)) { false }
        )
        // 未知资源不授予
        assertArrayEquals(
            emptyArray<String>(),
            WebRtcGuard.grantedResources(webrtcEnabled = true, requested = arrayOf("android.webkit.resource.UNKNOWN")) { true }
        )
    }

    @Test
    fun `chrome client denies capture by default and grants when enabled and permitted`() {
        val requested = arrayOf(WebRtcGuard.VIDEO_CAPTURE, WebRtcGuard.AUDIO_CAPTURE)

        val denied = FakePermissionRequest(requested)
        BrowserChromeClient("tab").onPermissionRequest(denied)
        assertTrue("默认关闭 WebRTC 时应调用 deny()", denied.denied)
        assertTrue(denied.granted == null)

        val allowed = FakePermissionRequest(requested)
        val on = BrowserChromeClient(
            "tab",
            webrtcEnabled = { true },
            hasCapturePermission = { it == WebRtcGuard.VIDEO_CAPTURE }
        )
        on.onPermissionRequest(allowed)
        assertFalse(allowed.denied)
        assertArrayEquals(arrayOf(WebRtcGuard.VIDEO_CAPTURE), allowed.granted)

        val noPerm = FakePermissionRequest(requested)
        val onNoPerm = BrowserChromeClient("tab", webrtcEnabled = { true }, hasCapturePermission = { false })
        onNoPerm.onPermissionRequest(noPerm)
        assertTrue("未获系统权限时仍应拒绝", noPerm.denied)
        // 防御：null 请求不能崩
        onNoPerm.onPermissionRequest(null)
    }
}
