package cn.olfact.core.uikit

/**
 * 背景模糊的可调参数（纯 Kotlin，不依赖 Android 类型）。
 *
 * 抽出来的原因：[BackdropBlur] 本体要用 Bitmap / PixelCopy，纯 JVM 测试编译不了；
 * 但「缩小倍数 / 模糊半径」这类常量是最容易改错又最该被用例守住的部分。
 * 真机实现与测试共用这一份，避免两处漂移。
 */
object BackdropBlurConfig {

    /** 缩小倍数：8 在 1080p 屏幕上约 135×292，放大后仍足够平滑。 */
    const val DEFAULT_DOWNSCALE = 8

    /** 盒式模糊半径（小图像素）：两轮可分离模糊后约等于 2×半径。 */
    const val DEFAULT_RADIUS = 8
}
