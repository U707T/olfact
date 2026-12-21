package cn.olfact.core.uikit

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.View
import android.view.Window

/**
 * 轻量背景模糊（主菜单 / 一级面板共用）。
 *
 * 做法：把当前画面画进一张 1/8 的小位图，再在小图上做两轮可分离盒式模糊，
 * 最后交给 ImageView 用双线性过滤放大。1080×2340 屏幕最终只保留约 135×292 的位图
 * （约 150 KB），没有 RenderScript / 新依赖，也不需要长期持有全尺寸截图。
 *
 * 真机用 [PixelCopy] 读取窗口像素（WebView 是硬件层，软件 `View.draw` 可能拿不到内容）；
 * PixelCopy 先写入一张临时全尺寸位图，缩小后立即回收。单测 / 不支持时退回 [captureView]。
 */
object BackdropBlur {

    /** 缩小倍数：8 在 1080p 屏幕上约 135×292，放大后仍足够平滑。 */
    const val DEFAULT_DOWNSCALE = BackdropBlurConfig.DEFAULT_DOWNSCALE

    /** 模糊半径（小图像素）。 */
    const val DEFAULT_RADIUS = BackdropBlurConfig.DEFAULT_RADIUS

    /** 同步软件绘制路径（测试与降级路径）。 */
    fun captureView(
        view: View?,
        downscale: Int = DEFAULT_DOWNSCALE,
        radius: Int = DEFAULT_RADIUS
    ): Bitmap? {
        val v = view ?: return null
        val width = v.width
        val height = v.height
        if (width <= 0 || height <= 0) return null
        val factor = downscale.coerceIn(2, 16)
        val smallWidth = (width / factor).coerceAtLeast(1)
        val smallHeight = (height / factor).coerceAtLeast(1)
        return runCatching {
            val small = Bitmap.createBitmap(smallWidth, smallHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(small)
            canvas.scale(smallWidth / width.toFloat(), smallHeight / height.toFloat())
            v.draw(canvas)
            boxBlur(small, radius)
            small
        }.getOrNull()
    }

    /**
     * 真机路径：在 [window] 上发起一次异步 PixelCopy，缩成 1/[downscale] 的小图后模糊。
     *
     * @param onDone 主线程回调；成功给模糊位图，失败给 null（调用方退回纯色遮罩）。
     * @return true = 已发起异步拷贝；false = 当前环境不能异步拷贝（调用方自行降级）。
     */
    fun captureWindow(
        window: Window?,
        downscale: Int = DEFAULT_DOWNSCALE,
        radius: Int = DEFAULT_RADIUS,
        onDone: (Bitmap?) -> Unit
    ): Boolean {
        val w = window ?: return false
        val decor = w.decorView
        val width = decor.width
        val height = decor.height
        if (width <= 0 || height <= 0) return false
        // Robolectric 的 PixelCopy 是空实现，单测走同步路径才能得到可断言的位图。
        if (Build.FINGERPRINT.startsWith("robolectric")) return false
        // PixelCopy 从 API 26 才有；Android 7.x（minSdk 24）走同步降级路径。
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        val factor = downscale.coerceIn(2, 16)
        val full = runCatching {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        }.getOrNull() ?: return false
        return try {
            PixelCopy.request(
                w,
                full,
                { result ->
                    if (result == PixelCopy.SUCCESS) {
                        val smallWidth = (width / factor).coerceAtLeast(1)
                        val smallHeight = (height / factor).coerceAtLeast(1)
                        if (smallWidth == width && smallHeight == height) {
                            // 极端 1×1 窗口：createScaledBitmap 会返回原图，不能回收后还继续用。
                            runCatching { boxBlur(full, radius) }
                            onDone(full)
                        } else {
                            val small = runCatching {
                                val scaled = Bitmap.createScaledBitmap(full, smallWidth, smallHeight, true)
                                if (scaled !== full) full.recycle()
                                boxBlur(scaled, radius)
                                scaled
                            }.getOrNull()
                            if (small == null) full.recycle()
                            onDone(small)
                        }
                    } else {
                        full.recycle()
                        onDone(null)
                    }
                },
                Handler(Looper.getMainLooper())
            )
            true
        } catch (_: Throwable) {
            full.recycle()
            false
        }
    }

    /** 两轮横纵盒式模糊 ≈ 高斯模糊；直接在小图上原地计算。 */
    internal fun boxBlur(bitmap: Bitmap, radius: Int) {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 1 || h <= 1 || radius <= 0) return
        val r = (radius.coerceIn(1, 24) / 2).coerceAtLeast(1)
        val count = r * 2 + 1
        val pixels = IntArray(w * h)
        val temp = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        repeat(2) {
            blurHorizontal(pixels, temp, w, h, r, count)
            blurVertical(temp, pixels, w, h, r, count)
        }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
    }

    private fun blurHorizontal(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, count: Int) {
        for (y in 0 until h) {
            val row = y * w
            var a = 0; var red = 0; var green = 0; var blue = 0
            for (x in -r..r) {
                val c = src[row + x.coerceIn(0, w - 1)]
                a += c ushr 24; red += (c shr 16) and 0xFF
                green += (c shr 8) and 0xFF; blue += c and 0xFF
            }
            for (x in 0 until w) {
                dst[row + x] = ((a / count) shl 24) or ((red / count) shl 16) or
                    ((green / count) shl 8) or (blue / count)
                val out = src[row + (x - r).coerceIn(0, w - 1)]
                val into = src[row + (x + r + 1).coerceIn(0, w - 1)]
                a += (into ushr 24) - (out ushr 24)
                red += ((into shr 16) and 0xFF) - ((out shr 16) and 0xFF)
                green += ((into shr 8) and 0xFF) - ((out shr 8) and 0xFF)
                blue += (into and 0xFF) - (out and 0xFF)
            }
        }
    }

    private fun blurVertical(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, count: Int) {
        for (x in 0 until w) {
            var a = 0; var red = 0; var green = 0; var blue = 0
            for (y in -r..r) {
                val c = src[y.coerceIn(0, h - 1) * w + x]
                a += c ushr 24; red += (c shr 16) and 0xFF
                green += (c shr 8) and 0xFF; blue += c and 0xFF
            }
            for (y in 0 until h) {
                dst[y * w + x] = ((a / count) shl 24) or ((red / count) shl 16) or
                    ((green / count) shl 8) or (blue / count)
                val out = src[(y - r).coerceIn(0, h - 1) * w + x]
                val into = src[(y + r + 1).coerceIn(0, h - 1) * w + x]
                a += (into ushr 24) - (out ushr 24)
                red += ((into shr 16) and 0xFF) - ((out shr 16) and 0xFF)
                green += ((into shr 8) and 0xFF) - ((out shr 8) and 0xFF)
                blue += (into and 0xFF) - (out and 0xFF)
            }
        }
    }
}

/**
 * 跨 Fragment 事务传递「打开面板前的一帧」：Nav 在 add 面板之前发起截图，
 * [SheetPageView] 挂到窗口时登记接收；截图到位（或失败）后只交付给一个面板。
 * 超时未取走或其它导航会丢弃并回收，避免旧画面串到下一页。
 */
object SheetBackdrop {
    private const val MAX_AGE_MS = 1_500L

    /** 每次 prepare/clear 自增，异步截图回来时用它识别过期的结果并回收。 */
    private var generation = 0L
    private var pending: Bitmap? = null
    private var createdAt = 0L
    private var ready = false
    private var waiter: ((Bitmap?) -> Unit)? = null

    /**
     * 在面板挂载前调用：发起一次轻量截图。返回 true 表示已安排（成功时面板会收到位图）。
     */
    @Synchronized
    fun prepare(window: Window?): Boolean {
        clear()
        val token = generation
        // 先记开始时间：极少数实现可能在 request 返回前就同步回调。
        createdAt = SystemClock.uptimeMillis()
        val started = BackdropBlur.captureWindow(window) { bitmap ->
            deliver(token, bitmap)
        }
        if (!started) {
            val bitmap = BackdropBlur.captureView(window?.decorView)
            if (bitmap == null) {
                clear()
                return false
            }
            pending = bitmap
            ready = true
            createdAt = SystemClock.uptimeMillis()
        }
        return true
    }

    /** 测试用：直接放入一张已就绪的位图。 */
    @Synchronized
    fun seedForTest(bitmap: Bitmap) {
        clear()
        pending = bitmap
        ready = true
        createdAt = SystemClock.uptimeMillis()
    }

    /** 测试用：模拟一次仍在进行的异步截图（尚未有结果）。 */
    @Synchronized
    fun seedWaitingForTest() {
        clear()
        createdAt = SystemClock.uptimeMillis()
        ready = false
    }

    @Synchronized
    private fun deliver(token: Long, bitmap: Bitmap?) {
        // 对应的面板已经关闭/换页：这张迟到的图直接回收，不能再交给下一个面板。
        if (token != generation) {
            bitmap?.recycle()
            return
        }
        val w = waiter
        if (w != null) {
            waiter = null
            pending = null
            val age = SystemClock.uptimeMillis() - createdAt
            val fresh = bitmap != null && createdAt != 0L && age <= MAX_AGE_MS
            ready = false
            createdAt = 0L
            if (fresh) {
                w(bitmap)
            } else {
                bitmap?.recycle()
                w(null)
            }
            return
        }
        pending = bitmap
        ready = true
    }

    /**
     * 面板挂载时登记接收。位图已就绪或已确认失败时同步回调并返回 null；
     * 仍在拷贝中则等异步回调，并返回本次请求的取消令牌；没安排过截图返回 null。
     *
     * 回调参数允许为 null（截图失败/超时），调用方据此恢复为纯色遮罩。
     */
    @Synchronized
    fun consume(onReady: (Bitmap?) -> Unit): Long? {
        if (createdAt == 0L) return null
        if (ready && pending == null) {
            // 上一次异步截图已失败（deliver(null)）：不再等待，调用方保持纯色遮罩。
            ready = false
            createdAt = 0L
            return null
        }
        val bitmap = pending
        if (ready && bitmap != null) {
            pending = null
            ready = false
            val fresh = SystemClock.uptimeMillis() - createdAt <= MAX_AGE_MS
            createdAt = 0L
            if (fresh) {
                onReady(bitmap)
                return null
            }
            bitmap.recycle()
            onReady(null)
            return null
        }
        waiter = onReady
        return generation
    }

    /**
     * 面板销毁时只取消自己登记的那一次请求；不能误清后续面板刚发起的新截图。
     */
    @Synchronized
    fun cancel(token: Long) {
        if (token == generation) clear()
    }

    @Synchronized
    fun clear() {
        generation++
        waiter = null
        pending?.recycle()
        pending = null
        ready = false
        createdAt = 0L
    }
}
