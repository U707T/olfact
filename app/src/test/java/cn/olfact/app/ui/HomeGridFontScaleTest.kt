package cn.olfact.app.ui

import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import cn.olfact.app.R
import cn.olfact.app.data.BookmarkStore
import cn.olfact.app.data.HomeLayoutStore
import cn.olfact.app.data.HomeShortcutStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.abs

/**
 * 首页 5 列快捷方式在 360dp 宽 + 1.3 倍字体下不挤爆：
 *
 * - 顶部 4 固定入口 + 第 5 格「添加」恰好 5 列，每格等宽 = 可用宽度 / 5；
 * - 6 个自定义项排成 2 行（5 + 1），每行仍 5 格；
 * - 标签单行省略（maxLines=1 + ellipsize），不换行、不超出单元格；
 * - 图标保持 50dp（cell 68dp 内放得下）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class HomeGridFontScaleTest {

    private lateinit var context: Context
    private lateinit var activity: FragmentActivity

    @Before
    fun setUp() {
        RuntimeEnvironment.setFontScale(1.3f)
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(HomeLayoutStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        HomeShortcutStore.clearCacheForTests()
        BookmarkStore.clearForTests()
        File(context.filesDir, "home_shortcuts.json").delete()
        activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
    }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1f)
    }

    @Test
    fun fiveColumnGridStaysInsideScreenAtLargeFont() {
        // 6 个长名称自定义项：一行 5 个 + 第二行 1 个。
        repeat(6) { index ->
            HomeShortcutStore.add(
                context,
                "很长很长的快捷方式名称$index",
                "https://shortcut$index.example",
                ""
            )
        }
        val container = FrameLayout(activity).apply { id = 0x2004 }
        activity.setContentView(container)
        activity.supportFragmentManager.beginTransaction()
            .add(0x2004, HomeFragment())
            .commitNow()
        shadowOf(Looper.getMainLooper()).idle()

        val density = activity.resources.displayMetrics.density
        val widthPx = (360 * density).toInt()
        val content = activity.findViewById<View>(R.id.homeContent)
        content.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        content.layout(0, 0, widthPx, content.measuredHeight)

        // 顶部固定行：4 入口 + 添加 = 5 格等宽。
        val shortcuts = activity.findViewById<LinearLayout>(R.id.shortcuts)
        val fixedRow = shortcuts.getChildAt(0) as ViewGroup
        assertEquals(5, fixedRow.childCount)
        val expectedCell = (widthPx - (20 * density).toInt()) / 5
        val labelTexts = ArrayList<String>()
        for (i in 0 until fixedRow.childCount) {
            val cell = fixedRow.getChildAt(i)
            assertTrue(
                "固定行第 $i 格宽度应 = 可用宽度/5 ≈ ${expectedCell}px，实际 ${cell.measuredWidth}px",
                abs(cell.measuredWidth - expectedCell) <= 2
            )
            val label = (cell as ViewGroup).getChildAt(1) as TextView
            labelTexts += label.text.toString()
            assertEquals("大字号下标签应保持单行", 1, label.lineCount)
            assertTrue("标签不超出单元格", label.measuredWidth <= cell.measuredWidth + 1)
        }
        assertEquals(
            listOf("书签", "下载", "历史", "设置", "添加"),
            labelTexts
        )
        // 图标不缩小：仍按 home_shortcut_icon_size（50dp），在 68dp 格内。
        val iconPx = activity.resources.getDimensionPixelSize(R.dimen.home_shortcut_icon_size)
        val icon = (fixedRow.getChildAt(0) as ViewGroup).getChildAt(0) as View
        assertEquals(iconPx, icon.layoutParams.width)
        assertTrue("50dp 图标应小于单元格宽度", iconPx.toFloat() < expectedCell.toFloat())

        // 自定义区：6 项 → 2 行 × 5 格（第二行 1 项 + 4 占位）。
        val custom = activity.findViewById<LinearLayout>(R.id.customShortcuts)
        assertEquals(2, custom.childCount)
        for (rowIndex in 0 until custom.childCount) {
            val row = custom.getChildAt(rowIndex) as ViewGroup
            assertEquals("自定义第 ${rowIndex + 1} 行应为 5 列", 5, row.childCount)
            for (i in 0 until row.childCount) {
                val cell = row.getChildAt(i)
                if (cell is ViewGroup) {
                    val label = cell.getChildAt(1) as? TextView
                    if (label != null) {
                        assertEquals("自定义标签应单行省略", 1, label.lineCount)
                        assertTrue("自定义标签不超出单元格", label.measuredWidth <= cell.measuredWidth + 1)
                    }
                }
            }
        }
    }
}
