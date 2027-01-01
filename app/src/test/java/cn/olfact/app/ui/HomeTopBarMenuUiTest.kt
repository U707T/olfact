package cn.olfact.app.ui

import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import cn.olfact.app.MainActivity
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BookmarkStore
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.HomeLayoutStore
import cn.olfact.app.data.HomeShortcutStore
import cn.olfact.app.data.K
import cn.olfact.app.menu.MainMenuSheet
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.io.File

/**
 * 根首页顶栏右侧「菜单」按钮（rc49 对齐 Via 首页三段式顶栏）：
 * 复用 MainActivity 底栏「菜单」的 MainMenuSheet 入口，点击弹出主菜单。
 * 浏览器内嵌首页隐藏整条顶栏（见 HomeLayoutUiTest.nestedHomeHidesTopBar...）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class HomeTopBarMenuUiTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettings.init(context)
        AppSettings.reset()
        AppSettings.set(K.PROTOCOL_AGREED, true)
        BrowserSession.resetForTest()
        MainMenuSheet.dismiss()
        BookmarkStore.clearForTests()
        HomeShortcutStore.clearCacheForTests()
        context.getSharedPreferences(HomeLayoutStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        File(context.filesDir, "home_shortcuts.json").delete()
    }

    @After
    fun tearDown() {
        MainMenuSheet.dismiss()
        AppSettings.reset()
        BrowserSession.resetForTest()
    }

    private fun allViews(root: View): List<View> {
        val out = ArrayList<View>()
        fun walk(v: View) {
            out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    @Test
    fun rootHomeTopMenuButtonOpensMainMenuSheet() {
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        main.supportFragmentManager.executePendingTransactions()

        val bar = main.findViewById<View>(R.id.homeTopBar)
        val button = main.findViewById<View>(R.id.homeTopMenu)
        assertNotNull("根首页应显示 Via 式顶栏", bar)
        assertEquals("根首页顶栏应可见（非内嵌）", View.VISIBLE, bar.visibility)
        assertNotNull("根首页顶栏右侧应有菜单按钮", button)
        assertEquals("菜单", button.contentDescription)

        button.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull("点顶栏菜单按钮应弹出主菜单", dialog)
        assertTrue("主菜单应处于显示状态", dialog!!.isShowing)
        val texts = allViews(dialog.window!!.decorView)
            .filterIsInstance<TextView>()
            .map { it.text.toString() }
        assertTrue("主菜单应包含第一页入口「夜间模式」，实际=$texts", texts.contains("夜间模式"))
        assertTrue("主菜单应包含「书签」", texts.contains("书签"))
    }
}
