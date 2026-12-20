package cn.olfact.app.ui.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P1-7 图片长按菜单判定的纯逻辑回归。
 *
 * 旧实现只看 URL 后缀（`.png/.jpg/...`），现代站点的无后缀/CDN 图片
 * （`https://picsum.photos/200`、`/image?id=123`、`data:image/...`）永远拿不到
 * 「全屏查看 / 保存图片 / 看图模式 / 识别二维码」这几项。
 * 现在以内核命中类型为主（`hitTestResult.type == IMAGE_TYPE`），URL 后缀只作兜底。
 */
class LongPressImageDecisionTest {

    @Test
    fun `命中类型是图片时 无后缀地址也给图片菜单`() {
        listOf(
            "https://picsum.photos/200",
            "https://cdn.example/image?id=123",
            "https://cdn.example/avatar/1"
        ).forEach { url ->
            assertTrue(
                "内核命中图片就必须给图片菜单：$url",
                resolveImageHit(
                    pressedUrl = url,
                    hitUrl = url,
                    hitTargetIsImage = true,
                    urlLooksLikeImage = false
                )
            )
        }
    }

    @Test
    fun `链接本身指向图片时 URL 后缀兜底仍给图片菜单`() {
        val url = "https://example.com/picture.png"
        assertTrue(
            "长按的是指向图片的链接（内核没报图片命中），旧行为也要能「全屏查看」",
            resolveImageHit(
                pressedUrl = url,
                hitUrl = url,
                hitTargetIsImage = false,
                urlLooksLikeImage = true
            )
        )
    }

    @Test
    fun `普通链接与文本不会误给图片菜单`() {
        assertFalse(
            resolveImageHit(
                pressedUrl = "https://example.com/article",
                hitUrl = "https://example.com/article",
                hitTargetIsImage = false,
                urlLooksLikeImage = false
            )
        )
    }

    @Test
    fun `命中结果对不上这次长按时不误用`() {
        // 缓存标签 / 非 BrowserView 兜底渲染器：命中结果可能来自别的页面。
        assertFalse(
            "命中结果属于别的地址，不能把普通链接变成图片菜单",
            resolveImageHit(
                pressedUrl = "https://example.com/article",
                hitUrl = "https://other.example/photo",
                hitTargetIsImage = true,
                urlLooksLikeImage = false
            )
        )
        assertTrue(
            resolveImageHit(
                pressedUrl = "https://example.com/a.webp",
                hitUrl = null,
                hitTargetIsImage = false,
                urlLooksLikeImage = true
            )
        )
    }
}
