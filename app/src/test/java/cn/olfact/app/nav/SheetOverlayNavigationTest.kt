package cn.olfact.app.nav

import android.os.Looper
import android.view.View
import androidx.core.view.WindowCompat
import cn.olfact.app.MainActivity
import cn.olfact.app.R
import cn.olfact.app.ui.HomeFragment
import cn.olfact.app.ui.tools.ToolsFragment
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 真 Activity + 真返回栈：一级页是 add 上来的覆盖层，下面首页不能被 replace 掉；
 * 关闭覆盖层后底栏和状态栏图标都要按最上层页面恢复（add 不会重新 onResume 首页）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class SheetOverlayNavigationTest {

    private fun MainActivity.settle() {
        shadowOf(Looper.getMainLooper()).idle()
        supportFragmentManager.executePendingTransactions()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun overlayKeepsUnderlyingPageAndRestoresChromeOnPop() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        activity.settle()
        val home = Nav.current()
        assertTrue("初始页应为首页，实际 $home", home is HomeFragment)
        val bottomBar = activity.findViewById<View>(R.id.bottomBar)
        assertTrue("首页应显示底栏", bottomBar.visibility == View.VISIBLE)

        Nav.pushOverlay(ToolsFragment())
        activity.settle()
        assertTrue("最上层应为新推入的工具箱", Nav.current() is ToolsFragment)
        assertNotNull("首页仍须留在容器里作为被压暗的底层", home?.view?.parent)
        assertTrue("第一级面板要隐藏底栏", bottomBar.visibility != View.VISIBLE)
        assertFalse(
            "面板上方是半透明黑遮罩，状态栏图标应为浅色",
            WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                .isAppearanceLightStatusBars
        )

        Nav.pop()
        activity.settle()
        assertTrue("关闭面板应回到原首页实例", Nav.current() === home)
        assertTrue("回到首页应恢复底栏", bottomBar.visibility == View.VISIBLE)
        assertTrue(
            "回到首页应恢复深色状态栏图标",
            WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                .isAppearanceLightStatusBars
        )
    }
}
