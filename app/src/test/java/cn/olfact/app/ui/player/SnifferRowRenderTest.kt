package cn.olfact.app.ui.player

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.RippleDrawable
import android.view.View
import androidx.test.core.app.ApplicationProvider
import cn.olfact.app.data.AppSettings
import cn.olfact.core.api.MediaItem
import cn.olfact.core.api.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 嗅探列表行可见性回归。
 *
 * 真机现象：嗅探面板摘要与分类计数正常（共 83 条），列表区域却完全空白。
 * 根因：SnifferRowView 用只有 mask 的 `uikit_ripple_row` 作背景并 `clipToOutline = true`，
 * 真机 `RippleDrawable.getOutline` 取不到内容层 → 空 outline → 整行被裁成透明。
 * 这里直接断言背景是带内容层的 RippleDrawable、outline 可裁剪，并实际绘制出非透明像素。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class SnifferRowRenderTest {

    @Before
    fun setUp() {
        AppSettings.init(ApplicationProvider.getApplicationContext())
    }

    private fun sampleItem(url: String = "https://cdn.example/live/master.m3u8") = MediaItem(
        url = url,
        type = MediaType.HLS,
        title = "Master playlist",
        pageUrl = "https://site.example/watch",
        extras = mapOf("category" to "video", "ext" to "m3u8"),
    )

    @Test
    fun rowBackgroundHasContentLayerAndClipableOutline() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val row = SnifferRowView(activity)
        row.bind(sampleItem(), recent = false, selecting = false, checked = false)
        val bg = row.background
        assertTrue("行背景应是 RippleDrawable：$bg", bg is RippleDrawable)
        val ripple = bg as RippleDrawable
        assertTrue(
            "RippleDrawable 必须有内容层（只有 mask 时真机 outline 为空会整行消失），当前层数=${ripple.numberOfLayers}",
            ripple.numberOfLayers >= 2,
        )
        val outline = Outline()
        ripple.getOutline(outline)
        assertTrue("背景 outline 应可裁剪（alpha > 0）", outline.alpha > 0f)
        assertTrue("行仍裁剪到圆角", row.clipToOutline)
    }

    @Test
    fun rowActuallyDrawsOpaquePixelsWhenLaidOut() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val row = SnifferRowView(activity)
        row.bind(sampleItem(), recent = false, selecting = false, checked = false)
        val width = 1040
        val height = 200
        row.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST),
        )
        val h = if (row.measuredHeight > 0) row.measuredHeight else height
        row.layout(0, 0, width, h)
        val bitmap = Bitmap.createBitmap(width, h, Bitmap.Config.ARGB_8888)
        row.draw(Canvas(bitmap))
        var opaque = 0
        for (y in 0 until h step 8) {
            for (x in 0 until width step 8) {
                if (Color.alpha(bitmap.getPixel(x, y)) == 255) opaque++
            }
        }
        bitmap.recycle()
        assertTrue("列表行应绘制出不透明的卡片像素，实际不透明采样点=$opaque", opaque > 100)
    }

    @Test
    fun rowCardUsesSheetSurfaceColorInDay() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val row = SnifferRowView(activity)
        row.bind(sampleItem(), recent = false, selecting = false, checked = false)
        assertEquals(
            androidx.core.content.ContextCompat.getColor(activity, cn.olfact.core.R.color.uikit_sheet_surface),
            cardFillColor(row),
        )
    }

    // 单独用 night qualifier 建夜间环境；直接改 resources.configuration.uiMode
    // 不会刷新 Robolectric 已加载的主题/资源，夜间仍会取到日间白色。
    @Test
    @Config(qualifiers = "w360dp-h780dp-night-xxhdpi")
    fun rowCardUsesSheetSurfaceColorAtNight() {
        val nightActivity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val nightRow = SnifferRowView(nightActivity)
        nightRow.bind(sampleItem(), recent = false, selecting = false, checked = false)
        val nightColor = androidx.core.content.ContextCompat.getColor(
            nightActivity, cn.olfact.core.R.color.uikit_sheet_surface
        )
        assertTrue("夜间主题应切到深色卡面，实际为 $nightColor", nightColor != Color.WHITE)
        assertEquals("夜间应取主题卡色，而不是写死的浅色", nightColor, cardFillColor(nightRow))
    }

    private fun cardFillColor(row: SnifferRowView): Int {
        val ripple = row.background as RippleDrawable
        val drawable = ripple.getDrawable(0) as android.graphics.drawable.GradientDrawable
        return drawable.color?.defaultColor ?: error("内容层应为纯色圆角 GradientDrawable")
    }
}
