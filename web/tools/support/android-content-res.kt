package android.content.res

/**
 * 纯 JVM 测试用的最小资源桩：`BrowserView` 的边缘手势要按 dp 换算阈值，
 * 所以 `Context.resources.displayMetrics.density` 必须存在且形状与真机一致。
 */
class DisplayMetrics {
    @JvmField var density: Float = 2f
    @JvmField var scaledDensity: Float = 2f
    @JvmField var widthPixels: Int = 1080
    @JvmField var heightPixels: Int = 1920
    @JvmField var densityDpi: Int = 480
}

open class Resources {
    val displayMetrics = DisplayMetrics()
}
