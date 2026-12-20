package cn.olfact.web.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P1-2 新窗口准入策略回归（`target=_blank` / `window.open`）。
 *
 * 背景：`setSupportMultipleWindows(false)` 时内核根本不回调 `onCreateWindow`，页面里的
 * 「在新窗口打开」会把当前页导航走。改成 true 之后所有新窗口请求都会进来，所以准入必须收紧：
 * 只放行用户手势 + http/https，广告脚本的定时弹窗与 `about:blank` 弹窗不进新标签。
 */
class NewWindowPolicyTest {

    @Test
    fun `用户手势打开的 http 页面应开新标签`() {
        assertTrue(NewWindowPolicy.shouldOpen("https://example.com/a", isUserGesture = true))
        assertTrue(NewWindowPolicy.shouldOpen("http://example.com/a", isUserGesture = true))
    }

    @Test
    fun `没有用户手势的弹窗默认丢弃`() {
        assertFalse(
            "广告/定时脚本的 window.open 不应刷出新标签",
            NewWindowPolicy.shouldOpen("https://ads.example/pop", isUserGesture = false)
        )
    }

    @Test
    fun `站点级或全局开关放开后允许无手势弹窗`() {
        assertTrue(
            NewWindowPolicy.shouldOpen(
                "https://pay.example/step2",
                isUserGesture = false,
                allowWithoutGesture = true
            )
        )
    }

    @Test
    fun `只接受 http 与 https`() {
        listOf(
            "about:blank",
            "javascript:void(0)",
            "data:text/html,<script>alert(1)</script>",
            "intent://scan/#Intent;scheme=zxing;end",
            "blob:https://example.com/uuid",
            "file:///sdcard/a.html",
            "//example.com/path"
        ).forEach { url ->
            assertFalse("不应为新窗口打开非 http(s) 地址：$url", NewWindowPolicy.shouldOpen(url, true))
        }
    }

    @Test
    fun `空地址与非法规地址不开标签`() {
        assertFalse(NewWindowPolicy.shouldOpen(null, true))
        assertFalse(NewWindowPolicy.shouldOpen("", true))
        assertFalse(NewWindowPolicy.shouldOpen("   ", true))
        assertFalse(NewWindowPolicy.shouldOpen("http//missing-colon", true))
    }

    @Test
    fun `scheme 大小写不敏感`() {
        assertTrue(NewWindowPolicy.shouldOpen("HTTPS://Example.com/x", true))
        assertTrue(NewWindowPolicy.shouldOpen("  https://example.com/x  ", true))
    }
}
