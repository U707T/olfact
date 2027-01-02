package cn.olfact.app.ui

import android.os.Looper
import androidx.core.view.WindowCompat
import cn.olfact.app.MainActivity
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.tools.ToolsFragment
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 状态栏实际背景是 page_bg；覆盖页及系统返回都不能改掉当前日夜配置。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StatusBarChromeTest {

    private fun MainActivity.settle() {
        shadowOf(Looper.getMainLooper()).idle()
        supportFragmentManager.executePendingTransactions()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun MainActivity.usesDarkStatusBarIcons(): Boolean =
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars

    @Test
    fun lightPageBgUsesDarkIconsOnHomeAndSheet() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        activity.settle()
        assertTrue(activity.usesDarkStatusBarIcons())

        Nav.pushOverlay(ToolsFragment())
        activity.settle()
        assertTrue(activity.usesDarkStatusBarIcons())

        Nav.pop()
        activity.settle()
        assertTrue(activity.usesDarkStatusBarIcons())
    }

    @Test
    @Config(qualifiers = "night")
    fun nightPageBgUsesLightIconsOnHomeAndSheet() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        activity.settle()
        assertFalse(activity.usesDarkStatusBarIcons())

        Nav.pushOverlay(ToolsFragment())
        activity.settle()
        assertFalse(activity.usesDarkStatusBarIcons())

        Nav.pop()
        activity.settle()
        assertFalse(activity.usesDarkStatusBarIcons())
    }
}
