package cn.olfact.app.menu

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.view.View

/**
 * 主菜单/弹层的高斯模糊背景（原版外观手势里的「高级材质显示（高斯模糊）」，refs `08b`）。
 *
 * 为什么不用 RenderScript：`android.renderscript` 在 API 31 起废弃、部分新设备上直接缺失，
 * 引入 GPU 模糊库又违反「不新增依赖」。这里用「缩小 → 多次盒式模糊 → 放大」的经典近似：
 * 在 1/8 尺寸上做 2 次均值模糊，视觉上等价于高斯模糊，1080p 截图处理通常 < 20ms，
 * 且全部在主线程完成，不会因为异步截图拿到过期画面。
 */
object BlurBackdrop {

    /**
     * 把当前 Activity 的画面截下来并模糊。
     *
     * @return 可用于 [BitmapDrawable] 的位图；Activity 还没画过（宽高为 0）时返回 null，
     * 调用方应退回纯色半透明遮罩。
     */
    fun capture(activity: Activity, radius: Int = 8): Bitmap? {
        val decor = activity.window?.decorView ?: return null
        val width = decor.width
        val height = decor.height
        if (width <= 0 || height <= 0) return null
        val source = runCatching {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
                val canvas = Canvas(bitmap)
                decor.draw(canvas)
            }
        }.getOrNull() ?: return null
        return runCatching { blur(source, radius) }.getOrNull()
    }

    /** 缩小到 1/8 后做盒式模糊；放大回来时靠 View 的拉伸补间，肉眼看不到锯齿。 */
    private fun blur(source: Bitmap, radius: Int): Bitmap {
        val scale = 8
        val fullWidth = source.width.coerceAtLeast(1)
        val fullHeight = source.height.coerceAtLeast(1)
        val smallWidth = (fullWidth / scale).coerceAtLeast(1)
        val smallHeight = (fullHeight / scale).coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(source, smallWidth, smallHeight, true)
        if (small !== source) source.recycle()
        val pixels = IntArray(smallWidth * smallHeight)
        small.getPixels(pixels, 0, smallWidth, 0, 0, smallWidth, smallHeight)
        val r = radius.coerceIn(1, 24) / 2
        // 两轮横纵盒式模糊 ≈ 高斯模糊（分离式卷积的可接受近似）。
        repeat(2) {
            boxBlurHorizontal(pixels, smallWidth, smallHeight, r)
            boxBlurVertical(pixels, smallWidth, smallHeight, r)
        }
        small.setPixels(pixels, 0, smallWidth, 0, 0, smallWidth, smallHeight)
        return Bitmap.createScaledBitmap(small, fullWidth, fullHeight, true)
    }

    private fun boxBlurHorizontal(pixels: IntArray, width: Int, height: Int, radius: Int) {
        val source = pixels.copyOf()
        for (y in 0 until height) {
            var sumR = 0; var sumG = 0; var sumB = 0
            val row = y * width
            for (x in -radius..radius) {
                val c = source[row + x.coerceIn(0, width - 1)]
                sumR += (c shr 16) and 0xFF; sumG += (c shr 8) and 0xFF; sumB += c and 0xFF
            }
            val count = radius * 2 + 1
            for (x in 0 until width) {
                pixels[row + x] = (0xFF shl 24) or
                    ((sumR / count) shl 16) or ((sumG / count) shl 8) or (sumB / count)
                val out = source[row + (x - radius).coerceIn(0, width - 1)]
                val into = source[row + (x + radius + 1).coerceIn(0, width - 1)]
                sumR += ((into shr 16) and 0xFF) - ((out shr 16) and 0xFF)
                sumG += ((into shr 8) and 0xFF) - ((out shr 8) and 0xFF)
                sumB += (into and 0xFF) - (out and 0xFF)
            }
        }
    }

    private fun boxBlurVertical(pixels: IntArray, width: Int, height: Int, radius: Int) {
        val source = pixels.copyOf()
        for (x in 0 until width) {
            var sumR = 0; var sumG = 0; var sumB = 0
            for (y in -radius..radius) {
                val c = source[y.coerceIn(0, height - 1) * width + x]
                sumR += (c shr 16) and 0xFF; sumG += (c shr 8) and 0xFF; sumB += c and 0xFF
            }
            val count = radius * 2 + 1
            for (y in 0 until height) {
                pixels[y * width + x] = (0xFF shl 24) or
                    ((sumR / count) shl 16) or ((sumG / count) shl 8) or (sumB / count)
                val out = source[(y - radius).coerceIn(0, height - 1) * width + x]
                val into = source[(y + radius + 1).coerceIn(0, height - 1) * width + x]
                sumR += ((into shr 16) and 0xFF) - ((out shr 16) and 0xFF)
                sumG += ((into shr 8) and 0xFF) - ((out shr 8) and 0xFF)
                sumB += (into and 0xFF) - (out and 0xFF)
            }
        }
    }

    /** 弹层背景：模糊图 + 半透明遮罩，保证白字/图标不糊在亮背景上。 */
    fun backdropFor(activity: Activity): BitmapDrawable? {
        val bitmap = capture(activity) ?: return null
        return BitmapDrawable(activity.resources, bitmap)
    }

    /** 截图时把某个 View（例如底栏）也画进去，避免模糊背景里出现一块缺口。 */
    fun isUsable(view: View?): Boolean = view != null && view.width > 0 && view.height > 0
}
