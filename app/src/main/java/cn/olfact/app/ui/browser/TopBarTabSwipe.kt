package cn.olfact.app.ui.browser

/**
 * 顶栏左右滑动切标签的纯逻辑（对齐 Via 地址栏拖拽切标签的手势直觉）。
 *
 * 只在位移足够大、横向明显占优且目标方向确有相邻标签时切换：
 * 反向拖拽不循环，避免「在最后一个标签往左滑却回到第一个」的意外跳转。
 */
internal object TopBarTabSwipe {

    /** 手势位移阈值：Via 地址栏拖拽距离 84dp。 */
    const val DISTANCE_DP = 84f

    /** 横向位移至少是纵向的 1.5 倍，避免在标题上竖向滚动时误切标签。 */
    private const val HORIZONTAL_DOMINANCE = 1.5f

    /**
     * @param currentIndex 当前标题对应的标签下标
     * @param tabCount 标签总数
     * @param dx 手指横向位移（左滑为负、右滑为正）
     * @param dy 手指纵向位移
     * @param thresholdPx 触发切换的最小横向位移（像素）
     * @return 目标标签下标；不满足切换条件时返回 null
     */
    fun targetIndex(
        currentIndex: Int,
        tabCount: Int,
        dx: Float,
        dy: Float,
        thresholdPx: Float
    ): Int? {
        if (tabCount <= 1 || currentIndex !in 0 until tabCount) return null
        if (thresholdPx <= 0f || kotlin.math.abs(dx) < thresholdPx) return null
        if (kotlin.math.abs(dx) <= kotlin.math.abs(dy) * HORIZONTAL_DOMINANCE) return null
        // 左滑（dx<0）看下一个标签；右滑（dx>0）看上一个标签。
        val target = if (dx < 0f) currentIndex + 1 else currentIndex - 1
        return target.takeIf { it in 0 until tabCount }
    }
}
