package cn.olfact.web.browser

import android.webkit.WebView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P1-7 长按命中判定回归：图片菜单必须按内核命中类型（`IMAGE_TYPE`）决定，
 * 而不是靠 URL 后缀猜——无后缀 CDN 图片（`picsum.photos/200`、`/image?id=123`）
 * 在旧实现里拿不到图片 7 项。
 */
class LongPressTargetTest {

    @Test
    fun `无后缀图片地址按命中类型仍识别为图片`() {
        listOf(
            "https://picsum.photos/200",
            "https://cdn.example/image?id=123",
            "data:image/png;base64,iVBORw0KGgo="
        ).forEach { url ->
            val target = LongPressTarget.from(WebView.HitTestResult.IMAGE_TYPE, url)
            assertTrue("内核命中图片就必须给图片菜单：$url", target!!.isImage)
            assertEquals(LongPressTarget.Kind.IMAGE, target.kind)
            assertEquals(url, target.imageUrl)
        }
    }

    @Test
    fun `普通链接不是图片`() {
        val target = LongPressTarget.from(WebView.HitTestResult.SRC_ANCHOR_TYPE, "https://example.com/a")
        assertFalse(target!!.isImage)
        assertEquals(LongPressTarget.Kind.LINK, target.kind)
    }

    @Test
    fun `图片被链接包住时仍按链接处理 避免把页面地址当图片保存`() {
        val target = LongPressTarget.from(
            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE,
            "https://example.com/article"
        )
        assertFalse("anchor 命中拿不到图片地址（需要 requestImageRef），不能置 isImage", target!!.isImage)
        assertEquals(LongPressTarget.Kind.IMAGE_LINK, target.kind)
        assertEquals("https://example.com/article", target.url)
    }

    @Test
    fun `文本框命中不是图片`() {
        val target = LongPressTarget.from(WebView.HitTestResult.EDIT_TEXT_TYPE, "hello")
        assertFalse(target!!.isImage)
        assertEquals(LongPressTarget.Kind.TEXT, target.kind)
    }

    @Test
    fun `未知命中没有附加数据时返回 null`() {
        assertNull(LongPressTarget.from(0, null))
        assertNull(LongPressTarget.from(0, ""))
    }
}
