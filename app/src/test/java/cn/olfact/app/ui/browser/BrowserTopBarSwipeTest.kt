package cn.olfact.app.ui.browser

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import cn.olfact.app.MainActivity
import cn.olfact.app.R
import cn.olfact.app.data.ActiveSurface
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.nav.Nav
import cn.olfact.core.api.BrowserSurface
import cn.olfact.core.api.BrowserSurfaceFactory
import cn.olfact.core.api.BrowserSurfaceHost
import cn.olfact.core.api.OlfactServices
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Via 式顶栏滑动切标签的 Robolectric 回归：
 * 标题左滑切到下一个标签、右滑切回；只切相邻标签，不循环。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserTopBarSwipeTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private var original: BrowserSurfaceFactory? = null

    private class Page(context: Context) : BrowserSurface by DefaultBrowserSurface(context) {
        private val view = View(context)
        override fun createView(host: BrowserSurfaceHost): View = view
        override fun loadUrl(url: String) = Unit
        override fun url(): String = ""
    }

    @Before
    fun setup() {
        AppSettings.init(context)
        AppSettings.reset()
        BrowserSession.resetForTest()
        SurfaceCache.destroyCurrent()
        original = OlfactServices.browserSurfaceFactory
        OlfactServices.browserSurfaceFactory = BrowserSurfaceFactory { Page(context) }
    }

    @After
    fun cleanup() {
        OlfactServices.browserSurfaceFactory = original
        ActiveSurface.current?.let { ActiveSurface.clear(it) }
        SurfaceCache.destroyCurrent()
        BrowserSession.resetForTest()
        AppSettings.reset()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun openBrowserOnTwoTabs(): Triple<MainActivity, BrowserFragment, TextView> {
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        // MainActivity 已落好首页；重置后造两个有标题的标签，并打开第一个。
        BrowserSession.resetForTest()
        val first = BrowserSession.open("https://example.com/one", "One")
        BrowserSession.open("https://example.com/two", "Two", selectNew = false)
        BrowserSession.select(first.id)
        Nav.openTab(first.id)
        main.supportFragmentManager.executePendingTransactions()
        idle()
        val browser = Nav.current() as BrowserFragment
        val title = browser.requireView().findViewById<TextView>(R.id.topBarTitle)
        assertEquals("One", title.text.toString())
        return Triple(main, browser, title)
    }

    private fun drag(view: View, fromX: Float, fromY: Float, toX: Float, toY: Float) {
        val downTime = SystemClock.uptimeMillis()
        fun event(action: Int, x: Float, y: Float, time: Long) {
            val ev = MotionEvent.obtain(downTime, time, action, x, y, 0)
            view.dispatchTouchEvent(ev)
            ev.recycle()
        }
        event(MotionEvent.ACTION_DOWN, fromX, fromY, downTime)
        event(MotionEvent.ACTION_MOVE, (fromX + toX) / 2f, (fromY + toY) / 2f, downTime + 40)
        event(MotionEvent.ACTION_MOVE, toX, toY, downTime + 80)
        event(MotionEvent.ACTION_UP, toX, toY, downTime + 120)
        idle()
    }

    @Test
    fun swipeLeftSwitchesToNextTabAndRightSwitchesBack() {
        val (main, browser, title) = openBrowserOnTwoTabs()
        val tabs = BrowserSession.tabs
        assertEquals(2, tabs.size)

        drag(title, fromX = 700f, fromY = 30f, toX = 420f, toY = 34f)
        assertEquals("左滑应切到下一个标签", tabs[1].id, BrowserSession.current()?.id)
        assertEquals("Two", title.text.toString())

        drag(title, fromX = 300f, fromY = 30f, toX = 620f, toY = 34f)
        assertEquals("右滑应切回上一个标签", tabs[0].id, BrowserSession.current()?.id)
        assertEquals("One", title.text.toString())

        main.finish()
    }

    @Test
    fun edgeSwipeDoesNotWrapAndVerticalDragDoesNotSwitch() {
        val (main, _, title) = openBrowserOnTwoTabs()
        val firstId = BrowserSession.current()?.id

        // 第一个标签继续右滑：不循环到末尾。
        drag(title, fromX = 300f, fromY = 30f, toX = 700f, toY = 32f)
        assertEquals(firstId, BrowserSession.current()?.id)

        // 横向 140px 但纵向 130px（未达到 1.5 倍横向占优）：视为竖向拖动，不切标签。
        drag(title, fromX = 700f, fromY = 30f, toX = 560f, toY = 160f)
        assertEquals(firstId, BrowserSession.current()?.id)

        main.finish()
    }
}
