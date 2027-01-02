package cn.olfact.app.ui.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import cn.olfact.app.data.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.io.FileOutputStream

/** 主题色页渲染与可点性回归：每个色卡都有稳定 tag；点色卡只预览，不写入设置。 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class ThemeColorPageRenderTest {

    @Before
    fun setUp() {
        AppSettings.init(ApplicationProvider.getApplicationContext())
        AppSettings.reset()
    }

    @Test
    fun rendersAllSwatchesWithCurrentOneSelected() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val container = FrameLayout(activity).apply { id = 0x2f01 }
        activity.setContentView(container)
        activity.supportFragmentManager.beginTransaction()
            .add(container.id, ThemeColorFragment())
            .commitNow()
        shadowOf(Looper.getMainLooper()).idle()
        val root = activity.findViewById<ViewGroup>(0x2f01)
        ThemePalette.entries.forEach { palette ->
            val cell = root.findViewWithTag<View>("theme_color_" + palette.id)
            assertNotNull("主题色页缺少 ${palette.label} 色卡", cell)
            assertEquals(if (palette == ThemePalette.DEFAULT) "原版，已选中" else palette.label, cell!!.contentDescription)
        }

        root.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, 1080, 2340)
        shadowOf(Looper.getMainLooper()).idle()
        val bitmap = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val dir = File("build/preview").apply { mkdirs() }
        FileOutputStream(File(dir, "theme-colors.png")).use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test
    fun tappingSwatchOnlyPreviewsUntilApplied() {
        val root = launchPage()
        assertEquals("原版", previewName(root))
        assertEquals("正在使用「原版」", root.findViewWithTag<TextView>("theme_apply").text.toString())

        root.findViewWithTag<View>("theme_color_ink").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("玄墨", previewName(root))
        assertEquals("应用「玄墨」", root.findViewWithTag<TextView>("theme_apply").text.toString())
        assertEquals("原版，已选中", root.findViewWithTag<View>("theme_color_default").contentDescription)
        assertEquals("预览不应改变当前主题", ThemePalette.DEFAULT, ThemePalette.current())

        root.findViewWithTag<View>("theme_shuffle").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("随机预览应换一个不同的色卡", previewName(root) != "玄墨")
        assertEquals("随机预览不应改变当前主题", ThemePalette.DEFAULT, ThemePalette.current())
    }

    private fun launchPage(): View {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val container = FrameLayout(activity).apply { id = 0x2f01 }
        activity.setContentView(container)
        activity.supportFragmentManager.beginTransaction()
            .add(container.id, ThemeColorFragment())
            .commitNow()
        shadowOf(Looper.getMainLooper()).idle()
        return activity.findViewById<ViewGroup>(0x2f01)
    }

    private fun previewName(root: View): String =
        root.findViewWithTag<TextView>("theme_preview_name").text.toString().removePrefix("预览 · ")
}
