package cn.olfact.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import cn.olfact.app.R
import cn.olfact.app.data.BrowserSession
import cn.olfact.core.uikit.BottomDrawerLayout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.time.Duration
import kotlin.math.abs

/**
 * 标签抽屉（多窗口）UI 回归：
 *
 * - Via 的标签抽屉贴内容：只有两个标签时面板只占内容高度（下限走 BottomDrawerLayout 的
 *   260dp 夹取），不再固定 68% 留一大片空白；
 * - 标签很多时才长到 68% 上限；
 * - 搜索过滤后高度回落、计数显示匹配数；
 * - 顺便出图 `tabs-two.png` / `tabs-many.png` 供人工核对。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class TabsFragmentUiTest {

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
            id = 0x3001
            setBackgroundColor(ContextCompat.getColor(host, R.color.page_bg))
        }
        host.setContentView(container)
        fragment = TabsFragment()
        host.supportFragmentManager.beginTransaction().add(0x3001, fragment).commitNow()
        shadowOf(Looper.getMainLooper()).idle()
        // 让抽屉入场动画（translationY/alpha）走完，避免预览图截到半透明/位移中的面板。
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        layout()
        return fragment
    }

    private fun layout() {
        val metrics = host.resources.displayMetrics
        val decor = host.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.EXACTLY)
        )
        decor.layout(0, 0, metrics.widthPixels, metrics.heightPixels)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun drawer(): BottomDrawerLayout = fragment.requireView().findViewById(R.id.tabsDrawer)

    /** BottomDrawerLayout 的第三个子 View 是面板（前两个是底图与遮罩）。 */
    private fun panel(): View = drawer().getChildAt(2)

    private fun density(): Float = host.resources.displayMetrics.density

    private fun shot(name: String) {
        layout()
        val metrics = host.resources.displayMetrics
        val bitmap = Bitmap.createBitmap(metrics.widthPixels, metrics.heightPixels, Bitmap.Config.ARGB_8888)
        host.window.decorView.draw(Canvas(bitmap))
        val dir = File("build/preview").apply { mkdirs() }
        FileOutputStream(File(dir, name)).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun twoTabsPanelWrapsContentInsteadOfFixedSixtyEightPercent() {
        openTabs(2)
        render()
        val d = drawer()
        assertTrue("抽屉应已布局出高度", d.height > 0)
        assertTrue(
            "两个标签时面板比例应贴近内容（< 0.5），实际 ${d.panelHeightRatio}",
            d.panelHeightRatio < 0.5f
        )
        val panelHeight = panel().height
        val minHeight = (260f * density()).toInt()
        assertTrue(
            "面板保留 260dp 最小高度（实际 ${panelHeight / density()}dp）",
            panelHeight >= minHeight - 2
        )
        assertTrue(
            "面板不应超过 68% 上限（实际 ${panelHeight / density()}dp / ${d.height / density()}dp）",
            panelHeight <= (d.height * 0.68f).toInt() + 2
        )
        val list = fragment.requireView().findViewById<LinearLayout>(R.id.tabList)
        assertEquals("两个标签应渲染两行", 2, list.childCount)
        shot("tabs-two.png")
    }

    @Test
    fun manyTabsGrowToSixtyEightPercentCap() {
        openTabs(10)
        render()
        val d = drawer()
        assertEquals("标签多时最多占内容区 68%", 0.68f, d.panelHeightRatio, 0.001f)
        assertTrue(
            "面板高度应等于可用高度 × 68%（实际 ${panel().height} / ${(d.height * 0.68f).toInt()}）",
            abs(panel().height - (d.height * 0.68f).toInt()) <= 2
        )
        shot("tabs-many.png")
    }

    @Test
    fun closingSelectedTabSelectsRemainingRowAndClearingSearchRestoresIt() {
        openTabs(2)
        val root = render().requireView()
        val list = root.findViewById<LinearLayout>(R.id.tabList)
        val active = (0 until list.childCount).map { list.getChildAt(it) }.single { it.isSelected } as LinearLayout
        val previous = BrowserSession.currentId
        active.getChildAt(active.childCount - 1).performClick()
        assertTrue(previous != BrowserSession.currentId)
        assertTrue(list.getChildAt(0).isSelected)
        val search = root.findViewById<EditText>(R.id.tabSearch)
        search.setText("   ")
        val clear = root.findViewById<View>(R.id.tabSearchClear)
        assertEquals(View.VISIBLE, clear.visibility)
        search.setText("missing-site")
        assertTrue(!list.getChildAt(0).isSelected)
        clear.performClick()
        assertEquals(View.GONE, clear.visibility)
        assertTrue(list.getChildAt(0).isSelected)
    }

    @Test
    fun filteringShrinksPanelAndShowsMatchCount() {
        openTabs(8)
        render()
        assertEquals(0.68f, drawer().panelHeightRatio, 0.001f)

        fragment.requireView().findViewById<EditText>(R.id.tabSearch).setText("标签 3")
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(
            "过滤到 1 个标签后抽屉应收窄，实际 ${drawer().panelHeightRatio}",
            drawer().panelHeightRatio < 0.5f
        )
        assertEquals(1, fragment.requireView().findViewById<LinearLayout>(R.id.tabList).childCount)
        assertTrue(
            fragment.requireView().findViewById<TextView>(R.id.tabsCount).text.toString().contains("匹配 1")
        )
    }
}
