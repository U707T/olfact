package cn.olfact.app.menu

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.view.View
import cn.olfact.core.uikit.BackdropBlur

/**
 * 主菜单 / 弹层的高斯模糊背景（原版外观手势里的「高级材质显示（高斯模糊）」，refs `08b`）。
 *
 * 实现委托给 core 的 [BackdropBlur]：把画面缩到 1/8 后做两轮盒式模糊，
 * 常驻内存只有约 150KB 的小位图；真机用 PixelCopy 读取窗口像素（WebView 是硬件层，
 * 软件 `View.draw` 可能拿不到内容），不可用时退回同步绘制。
 */
object BlurBackdrop {
    /** 当前有一次异步截图在途；菜单提前关闭时它回来不能再碰旧窗口。 */
    private var liveCheck: (() -> Boolean)? = null
    /** 每次菜单显示/收起自增；迟到回调必须与发起时的令牌一致才可交付。 */
    private var generation = 0L

    /** 同步截取当前 Activity 画面并模糊（测试 / PixelCopy 不可用的降级路径）。 */
    fun capture(activity: Activity, radius: Int = BackdropBlur.DEFAULT_RADIUS): Bitmap? =
        BackdropBlur.captureView(activity.window?.decorView, radius = radius)

    /**
     * 真机异步路径：发起 PixelCopy，完成后在主线程回调可显示的位图。
     * @return true = 已发起；false = 不支持，调用方可立即用 [backdropFor] 同步降级。
     */
    fun captureAsync(
        activity: Activity,
        token: Long,
        onReady: (BitmapDrawable?) -> Unit
    ): Boolean =
        BackdropBlur.captureWindow(activity.window) { bitmap ->
            val drawable = bitmap?.let { BitmapDrawable(activity.resources, it) }
            val live = if (token == generation) liveCheck.also { liveCheck = null } else null
            if (live?.invoke() == true && !activity.isFinishing && !activity.isDestroyed) {
                onReady(drawable)
            } else {
                bitmap?.recycle()
            }
        }

    /** 登记「本次菜单仍有效」并返回令牌；同一次显示内只允许一个异步结果生效。 */
    fun expect(isLive: () -> Boolean): Long {
        generation++
        liveCheck = isLive
        return generation
    }

    fun cancelPending() {
        generation++
        liveCheck = null
    }

    /** 弹层背景：模糊图 + 半透明遮罩（同步降级用）。 */
    fun backdropFor(activity: Activity): BitmapDrawable? {
        val bitmap = capture(activity) ?: return null
        return BitmapDrawable(activity.resources, bitmap)
    }

    fun isUsable(view: View?): Boolean = view != null && view.width > 0 && view.height > 0
}
