package cn.olfact.app.ui.sheet

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import cn.olfact.core.uikit.BackdropBlur
import cn.olfact.core.uikit.SheetBackdrop
import cn.olfact.core.uikit.SheetPageView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

/**
 * 背景模糊的 Robolectric 真实图形回归：
 * - 1080×2340 画面只保留 135×292 小图；
 * - 黑白分界被模糊（对比度下降）；
 * - 面板挂载时取到位图；没有准备时保持纯色遮罩；
 * - 渲染一张打开状态预览供人工核对。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class BackdropBlurRobolectricTest {

    private fun halfBlackHalfWhite(activity: Activity): FrameLayout {
        val root = FrameLayout(activity)
        root.addView(View(activity).apply { setBackgroundColor(Color.WHITE) }, FrameLayout.LayoutParams(540, 2340))
        root.addView(View(activity).apply { setBackgroundColor(Color.BLACK) },
            FrameLayout.LayoutParams(540, 2340).apply { leftMargin = 540 })
        activity.setContentView(root)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        root.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, 1080, 2340)
        return root
    }

    @Test
    fun blurKeepsSmallBitmapAndReducesContrast() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = halfBlackHalfWhite(activity)
        val bitmap = BackdropBlur.captureView(root)
        assertNotNull("应得到模糊位图", bitmap)
        assertEquals(135, bitmap!!.width)
        assertEquals(292, bitmap.height)
        // 分界线附近应出现灰阶过渡（不是仍然 0/255 的硬边）。
        val row = (60..76).map { Color.red(bitmap.getPixel(it, 146)) }
        assertTrue("分界处应有中间灰阶过渡：$row", row.any { it in 30..225 })
        assertTrue("硬边应被柔化：$row", row.zipWithNext().any { (a, b) -> a - b in 1..100 })
        // 远离分界线的大片纯色保持原样。
        assertEquals("左侧大片纯白保持原样", 255, Color.red(bitmap.getPixel(2, 2)))
        assertEquals("右侧大片纯黑保持原样", 0, Color.red(bitmap.getPixel(132, 289)))
        bitmap.recycle()
    }

    @Test
    fun panelWithoutPreparedBackdropStaysOnScrim() {
        SheetBackdrop.clear()
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val sheet = SheetPageView(activity).apply { animateEnter = false }
        activity.setContentView(sheet)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        // 没有准备过底图：不应有可见的模糊 ImageView。
        val images = (0 until sheet.childCount).map { sheet.getChildAt(it) }.filterIsInstance<ImageView>()
        assertTrue("默认不应显示模糊图", images.none { it.visibility == View.VISIBLE })
    }

    @Test
    fun preparedBackdropIsConsumedOnceByNextPanel() {
        SheetBackdrop.clear()
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = halfBlackHalfWhite(activity)
        val prepared = BackdropBlur.captureView(root)
        assertNotNull(prepared)
        SheetBackdrop.seedForTest(prepared!!)

        val sheet = SheetPageView(activity).apply { animateEnter = false }
        activity.setContentView(sheet)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val visible = (0 until sheet.childCount).map { sheet.getChildAt(it) }
            .filterIsInstance<ImageView>().firstOrNull { it.visibility == View.VISIBLE }
        assertNotNull("面板应显示准备好的模糊底图", visible)
        assertEquals(135, (visible!!.drawable as android.graphics.drawable.BitmapDrawable).bitmap.width)

        // 同一张底图只能被一个面板消费（已交付后再登记拿不到令牌）。
        assertNull("同一张底图只能被一个面板消费", SheetBackdrop.consume { })
        sheet.applyBackdrop(null)
    }

    @Test
    fun waitingPanelStaysVisibleWhileOnlyBackdropWaits() {
        SheetBackdrop.clear()
        SheetBackdrop.seedWaitingForTest()
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val sheet = SheetPageView(activity).apply { animateEnter = false }
        activity.setContentView(sheet)
        shadowOf(Looper.getMainLooper()).idle()
        // 等待窗口位图时不隐藏面板本身：只隐藏模糊底图，入场动画照常播（UI 复核）。
        assertEquals("面板在等底图期间应保持可见", View.VISIBLE, sheet.visibility)
        val images = (0 until sheet.childCount).map { sheet.getChildAt(it) }.filterIsInstance<ImageView>()
        assertTrue("等底图期间不应显示模糊图", images.none { it.visibility == View.VISIBLE })
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        assertEquals("超时后面板仍然可见（底图迟到只影响材质）", View.VISIBLE, sheet.visibility)
        assertTrue(
            "超时也不应凭空补一张底图",
            (0 until sheet.childCount).map { sheet.getChildAt(it) }
                .filterIsInstance<ImageView>().none { it.visibility == View.VISIBLE }
        )
    }

    @Test
    fun renderBlurredSettingsPanelPreview() {
        SheetBackdrop.clear()
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        // 底图模拟：模糊的原版页面截屏（用一半暗蓝一半浅色）。
        val prepared = halfBlackHalfWhite(activity).let { BackdropBlur.captureView(it) }
        SheetBackdrop.seedForTest(prepared!!)
        val sheet = SheetPageView(activity).apply {
            animateEnter = false
            panelTopDp = 194
            panelBackgroundRes = cn.olfact.core.R.drawable.uikit_bg_sheet_gray
            header.visibility = View.GONE
        }
        activity.setContentView(sheet)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        sheet.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY)
        )
        sheet.layout(0, 0, 1080, 2340)
        val bitmap = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888)
        sheet.draw(Canvas(bitmap))
        val dir = File("build/preview").apply { mkdirs() }
        FileOutputStream(File(dir, "backdrop-blur-panel.png")).use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        assertTrue(File(dir, "backdrop-blur-panel.png").isFile)
    }
}
