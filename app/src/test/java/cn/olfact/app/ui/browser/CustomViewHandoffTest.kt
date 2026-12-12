package cn.olfact.app.ui.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 网页全屏的宿主交接：暂停/恢复不能关掉全屏，换宿主才收。
 *
 * 回归的是 rc17 的真实缺陷：`attachHost(null)`（onPause）之后 `attachHost(host)`
 * （onResume）被当成「换了宿主」，于是切出去看个通知/开个文件选择器再回来，
 * 正在播放的网页全屏就被关掉了。
 */
class CustomViewHandoffTest {

    private class Host

    @Test
    fun `pause and resume of the same host keep the presentation`() {
        val host = Host()
        assertFalse(shouldEndCustomViewOnHostChange(host, null))
        assertFalse(shouldEndCustomViewOnHostChange(null, host))
        assertFalse(shouldEndCustomViewOnHostChange(host, host))
        assertFalse(shouldEndCustomViewOnHostChange(null, null))
    }

    @Test
    fun `handing the page to another host ends the presentation`() {
        assertTrue(shouldEndCustomViewOnHostChange(Host(), Host()))
    }
}
