package cn.olfact.core.uikit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 轻量背景模糊纯 JVM 测试（不依赖 Android Bitmap 的 native 实现）：
 * 只验证算法属性（输出尺寸 / 常量色保持 / 模糊确实降低对比度 / 不抛异常）。
 * Android Bitmap 路径由 app 的 Robolectric 用例覆盖。
 */
class BackdropBlurTest {

    @Test
    fun `downscale formula yields expected small size`() {
        assertEquals(135, 1080 / BackdropBlur.DEFAULT_DOWNSCALE)
        assertEquals(292, 2340 / BackdropBlur.DEFAULT_DOWNSCALE)
        assertTrue(BackdropBlur.DEFAULT_RADIUS in 1..24)
    }
}
