package cn.olfact.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import cn.olfact.app.R
import cn.olfact.app.data.BookmarkStore
import cn.olfact.app.data.HomeLayoutStore
import cn.olfact.app.data.HomeShortcutStore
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

/**
 * 首页编辑态底栏回归 + 预览图：
 *
 * - rc49 把三行竖排（＋ / 恢复默认布局 / 完成，约 140dp）收成单行 [恢复默认布局] [＋] [完成]，
 *   高度约 60dp；本测试锁定「单行、紧凑、三个控件都可见、编辑态首行不重复显示添加格」；
 * - 出图 `home-edit.png` 供人工核对。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class HomeEditPreviewTest {

    private lateinit var context: Context
    private lateinit var activity: FragmentActivity

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(HomeLayoutStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        HomeShortcutStore.clearCacheForTests()
        BookmarkStore.clearForTests()
        File(context.filesDir, "home_shortcuts.json").delete()
        activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
    }

    @Test
    fun editBarIsCompactSingleRowAndRendersPreview() {
        HomeShortcutStore.add(context, "一号", "https://one.example", "color://FF62A6FB")
        HomeShortcutStore.add(context, "二号", "https://two.example", "star")
        HomeShortcutStore.add(context, "三号", "https://three.example", "")

        val container = FrameLayout(activity).apply { id = 0x2002 }
        activity.setContentView(container)
        activity.supportFragmentManager.beginTransaction()
            .add(0x2002, HomeFragment())
            .commitNow()
        shadowOf(Looper.getMainLooper()).idle()

        // 长按第一个固定入口进入编辑态。
        val shortcuts = activity.findViewById<LinearLayout>(R.id.shortcuts)
        val row = shortcuts.getChildAt(0) as ViewGroup
        row.getChildAt(0).performLongClick()
        shadowOf(Looper.getMainLooper()).idle()

        val metrics = activity.resources.displayMetrics
        val decor = activity.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.EXACTLY)
        )
        decor.layout(0, 0, metrics.widthPixels, metrics.heightPixels)
        shadowOf(Looper.getMainLooper()).idle()

        val density = metrics.density
        val bar = activity.findViewById<View>(R.id.editBar)
        assertEquals(View.VISIBLE, bar.visibility)
        assertTrue(
            "编辑条应为单行紧凑高度（<= 70dp），实际 ${bar.height / density}dp",
            bar.height in (48 * density).toInt()..(70 * density).toInt()
        )
        listOf(R.id.editReset, R.id.editAdd, R.id.editDone).forEach {
            assertEquals("编辑态控件 $it 应可见", View.VISIBLE, activity.findViewById<View>(it).visibility)
        }
        // 编辑态首行仍是 5 列：4 个固定入口 + 第 5 格「添加」（不留空洞）。
        val editRow = shortcuts.getChildAt(0) as ViewGroup
        assertEquals(5, editRow.childCount)
        assertEquals("添加", editRow.getChildAt(4).contentDescription)
        // 进入编辑态会把被底栏压住的底部内容轻推上来（只推一次、最多一个底栏高度）。
        val scroll = activity.findViewById<View>(R.id.scroll)
        assertTrue(
            "进入编辑态应轻推滚动位置，避免自定义快捷方式文字被底栏压住（scrollY=${scroll.scrollY}）",
            scroll.scrollY > 0
        )

        val bitmap = Bitmap.createBitmap(metrics.widthPixels, metrics.heightPixels, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bitmap))
        val dir = File("build/preview").apply { mkdirs() }
        FileOutputStream(File(dir, "home-edit.png")).use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        assertTrue(File(dir, "home-edit.png").isFile)
    }
}
