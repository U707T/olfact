package cn.olfact.app.ui

import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import cn.olfact.app.R
import cn.olfact.app.data.BrowserSession
import cn.olfact.core.uikit.BottomDrawerLayout
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * 横屏/矮屏下的标签抽屉：动态高度必须保留 BottomDrawerLayout 的最小高度与「不超过可用高度」
 * 夹取，不能因为内容高度比例算出 > 1 或 < 最小高度的面板。
 *
 * 780×360dp（通用手机横屏）：面板仍为 min(260dp, 可用高度)，内容在列表区滚动。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w780dp-h360dp-xxhdpi")
class TabsFragmentLandscapeUiTest {

    private lateinit var host: FragmentActivity
    private lateinit var fragment: TabsFragment

    @Before
    fun setUp() {
        BrowserSession.resetForTest()
        host = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
    }

    @After
    fun tearDown() {
        BrowserSession.resetForTest()
    }

    private fun openTabs(count: Int) {
        repeat(count) { index ->
            BrowserSession.open("https://site$index.example/page", "标签 $index")
        }
    }

    private fun render(): TabsFragment {
        val container = FrameLayout(host).apply {
            id = 0x3002
            setBackgroundColor(ContextCompat.getColor(host, R.color.page_bg))
        }
        host.setContentView(container)
        fragment = TabsFragment()
        host.supportFragmentManager.beginTransaction().add(0x3002, fragment).commitNow()
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val metrics = host.resources.displayMetrics
        val decor = host.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.EXACTLY)
        )
        decor.layout(0, 0, metrics.widthPixels, metrics.heightPixels)
        shadowOf(Looper.getMainLooper()).idle()
        return fragment
    }

    private fun drawer(): BottomDrawerLayout = fragment.requireView().findViewById(R.id.tabsDrawer)

    private fun panel(): View = drawer().getChildAt(2)

    @Test
    fun twoTabsInLandscapeStayWithinAvailableHeightAndKeepMinimumPanel() {
        openTabs(2)
        render()
        val d = drawer()
        val density = host.resources.displayMetrics.density
        val minHeight = (260f * density).toInt().coerceAtMost(d.height)
        assertTrue("横屏可用高度应 > 0（实际 ${d.height}px）", d.height > 0)
        assertTrue("比例应被夹在 0.25..0.68（实际 ${d.panelHeightRatio}）", d.panelHeightRatio in 0.25f..0.681f)
        assertTrue(
            "面板不得超出可用高度（面板 ${panel().height}px / 可用 ${d.height}px）",
            panel().height <= d.height + 2
        )
        assertTrue(
            "面板不得低于 min(260dp, 可用高度)（面板 ${panel().height}px / 下限 ${minHeight}px）",
            panel().height >= minHeight - 2
        )
    }

    @Test
    fun manyTabsInLandscapeStayWithinAvailableHeightAndScroll() {
        openTabs(10)
        render()
        val d = drawer()
        val density = host.resources.displayMetrics.density
        val minHeight = (260f * density).toInt().coerceAtMost(d.height)
        assertTrue("比例应被夹在 0.25..0.68（实际 ${d.panelHeightRatio}）", d.panelHeightRatio in 0.25f..0.681f)
        assertTrue("面板不得超出可用高度", panel().height <= d.height + 2)
        assertTrue("面板不得低于下限", panel().height >= minHeight - 2)
        val scroll = fragment.requireView().findViewById<View>(R.id.tabsScroll)
        assertTrue("列表区应可滚动（高度 > 0）", scroll.height > 0)
    }
}
