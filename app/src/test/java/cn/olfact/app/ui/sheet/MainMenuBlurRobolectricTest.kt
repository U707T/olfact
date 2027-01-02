package cn.olfact.app.ui.sheet

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import cn.olfact.app.MainActivity
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.K
import cn.olfact.app.menu.MainMenuSheet
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.io.FileOutputStream

/**
 * 主菜单模糊：Robolectric 走同步降级路径（真机 PixelCopy 路径由 BackdropBlurRobolectricTest
 * 覆盖算法/状态机）。验证开启了「高斯模糊背景」时 Dialog 里确实有一张 1/8 小图并可见，
 * 关闭时退回纯色遮罩；同时保留原版 15 格文本并出预览图。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class MainMenuBlurRobolectricTest {

    private lateinit var main: MainActivity

    @Before
    fun setUp() {
        AppSettings.init(ApplicationProvider.getApplicationContext())
        AppSettings.reset()
        BrowserSession.resetForTest()
        MainMenuSheet.dismiss()
        main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        main.supportFragmentManager.executePendingTransactions()
        val decor = main.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY)
        )
        decor.layout(0, 0, 1080, 2340)
    }

    @After
    fun tearDown() {
        MainMenuSheet.dismiss()
        shadowOf(Looper.getMainLooper()).idle()
        AppSettings.reset()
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
    fun enabledBlurShowsSmallBackdropAndKeepsOriginal15Items() {
        assertTrue("默认应开启模糊背景", AppSettings.get(K.GAUSSIAN_BLUR))
        MainMenuSheet.show(main)
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull("主菜单应显示", dialog)
        assertTrue(dialog!!.isShowing)
        val decor = dialog.window!!.decorView
        val views = allViews(decor)
        val text = views.filterIsInstance<TextView>().map { it.text.toString() }
        listOf("加书签", "悬浮嗅探", "网络日志", "工具箱", "阅读模式", "网站配置").forEach {
            assertTrue("主菜单应保留原版入口：$it；实际=$text", text.contains(it))
        }
        // 底部是 Via 式纯图标动作：电源 / 收起 / 背景模糊（图标化，不再有文字按钮）。
        val footerDescs = views.filterIsInstance<ImageView>().mapNotNull { it.contentDescription?.toString() }
        listOf("退出软件", "收起菜单", "关闭背景模糊").forEach {
            assertTrue("主菜单底部应有图标动作：$it；实际=$footerDescs", footerDescs.contains(it))
        }
        // 底部电源/模糊与九宫格图标同为 24dp 可绘区（44dp 热区 - 2×10dp 内边距）；
        // 收起箭头只占视口一半宽，保留 32dp 可绘区（6dp 内边距），避免缩小后过细。
        val density = main.resources.displayMetrics.density
        val footerButtons = views.filterIsInstance<ImageView>().associateBy {
            it.contentDescription?.toString()
        }
        listOf("退出软件", "关闭背景模糊").forEach { label ->
            val button = footerButtons.getValue(label)
            assertEquals(
                "$label 可绘区应为 24dp",
                24f * density,
                (button.layoutParams.height - button.paddingTop - button.paddingBottom).toFloat(),
                0.6f
            )
            assertEquals("$label 热区高度应保持 44dp", 44f * density, button.layoutParams.height.toFloat(), 0.6f)
        }
        val collapse = footerButtons.getValue("收起菜单")
        assertEquals(
            "收起箭头可绘区应为 32dp",
            32f * density,
            (collapse.layoutParams.height - collapse.paddingTop - collapse.paddingBottom).toFloat(),
            0.6f
        )
        assertEquals("收起箭头热区高度应保持 44dp", 44f * density, collapse.layoutParams.height.toFloat(), 0.6f)
        val backdrop = views.filterIsInstance<ImageView>().firstOrNull {
            it.visibility == View.VISIBLE && it.drawable is BitmapDrawable
        }
        assertNotNull("开启模糊后应显示 BitmapDrawable 底图", backdrop)
        val bitmap = (backdrop!!.drawable as BitmapDrawable).bitmap
        assertEquals("底图应为 1/8 宽", 135, bitmap.width)
        assertEquals("底图应为 1/8 高", 292, bitmap.height)

        // 给人工核对出图：dialog 的 decor 可能为 0 尺寸，按窗口宽度量一次再画。
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY)
        )
        decor.layout(0, 0, 1080, 2340)
        val out = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(out))
        val dir = File("build/preview").apply { mkdirs() }
        FileOutputStream(File(dir, "menu-blur.png")).use {
            out.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        assertTrue(File(dir, "menu-blur.png").isFile)
    }

    @Test
    fun disabledBlurUsesSolidScrimOnly() {
        AppSettings.set(K.GAUSSIAN_BLUR, false)
        MainMenuSheet.show(main)
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull(dialog)
        val images = allViews(dialog!!.window!!.decorView).filterIsInstance<ImageView>()
        assertTrue(
            "关闭模糊后不应有可见的 BitmapDrawable 底图",
            images.none { it.visibility == View.VISIBLE && it.drawable is BitmapDrawable }
        )
    }

    @Test
    fun footerBlurSwitchUsesIconAndTogglesSettingAndReopensMenu() {
        assertTrue(AppSettings.get(K.GAUSSIAN_BLUR))
        MainMenuSheet.show(main)
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull(dialog)
        val views = allViews(dialog!!.window!!.decorView)
        val blurButton = views.filterIsInstance<ImageView>()
            .firstOrNull { it.tag == MainMenuSheet.BLUR_FOOTER_TAG }
        assertNotNull("底部应有图标化的背景模糊开关", blurButton)
        assertEquals("关闭背景模糊", blurButton!!.contentDescription)
        assertTrue(
            "底部不应再有「模糊/不模糊」文字按钮",
            views.filterIsInstance<TextView>().none {
                it.text.toString() == "模糊" || it.text.toString() == "不模糊"
            }
        )
        blurButton.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("点底部背景模糊图标应关闭高斯模糊", AppSettings.get(K.GAUSSIAN_BLUR))
        val reopened = ShadowDialog.getLatestDialog()
        assertNotNull("切换后应重新打开菜单", reopened)
        assertTrue(reopened!!.isShowing)
        val blurAgain = allViews(reopened.window!!.decorView)
            .filterIsInstance<ImageView>()
            .firstOrNull { it.tag == MainMenuSheet.BLUR_FOOTER_TAG }
        assertNotNull("新菜单底部应仍有背景模糊图标", blurAgain)
        assertEquals(
            "关闭后图标按钮播报「开启背景模糊」",
            "开启背景模糊",
            blurAgain!!.contentDescription
        )
    }

}
