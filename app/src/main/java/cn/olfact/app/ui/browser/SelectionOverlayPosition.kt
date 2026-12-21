package cn.olfact.app.ui.browser

/**
 * 划词翻译浮层的位置计算（纯逻辑，便于单测）。
 *
 * 网页给的是 viewport CSS px；WebView 可能被捏合缩放，所以先乘 [scale]。
 * 默认放在选区下方：系统自带的文字选择工具栏（复制/分享/全选…）在选区上方，
 * 放上方会被它盖住。下方空间不足时再放到上方；最后夹在容器内，避免按钮跑出屏幕。
 */
internal object SelectionOverlayPosition {

    data class Point(val x: Int, val y: Int)

    fun place(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        scale: Float,
        containerWidth: Int,
        containerHeight: Int,
        buttonSize: Int,
        gap: Int
    ): Point {
        val safeScale = scale.takeIf { it.isFinite() && it > 0f } ?: 1f
        val selLeft = left * safeScale
        val selTop = top * safeScale
        val selRight = right * safeScale
        val selBottom = bottom * safeScale
        val centerX = ((selLeft + selRight) / 2f).toInt()
        val below = selBottom.toInt() + gap
        val above = selTop.toInt() - buttonSize - gap
        val y = if (below + buttonSize <= containerHeight) below else above
        val maxX = (containerWidth - buttonSize).coerceAtLeast(0)
        val maxY = (containerHeight - buttonSize).coerceAtLeast(0)
        return Point(
            x = (centerX - buttonSize / 2).coerceIn(0, maxX),
            y = y.coerceIn(0, maxY)
        )
    }
}
