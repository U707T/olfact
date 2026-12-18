package cn.olfact.web.browser

import kotlin.math.hypot

/**
 * Tracks one touch sequence and reports whether it can still be a primary-pointer tap.
 *
 * [BrowserView] uses this before asking the IME to show again after a tap. Drags, cancelled
 * gestures and multi-touch gestures must never trigger that recovery path.
 */
internal class WebTapTracker(private val touchSlop: Float) {
    private var downX = 0f
    private var downY = 0f
    private var tracking = false
    private var exceededSlop = false

    fun down(x: Float, y: Float) {
        downX = x
        downY = y
        tracking = true
        exceededSlop = false
    }

    fun move(x: Float, y: Float) {
        if (!tracking || exceededSlop) return
        if (hypot(x - downX, y - downY) > touchSlop) exceededSlop = true
    }

    /** A second finger makes this a multi-touch gesture, not a plain tap. */
    fun pointerDown() {
        if (tracking) exceededSlop = true
    }

    fun up(x: Float, y: Float): Boolean {
        val tap = tracking && !exceededSlop && hypot(x - downX, y - downY) <= touchSlop
        cancel()
        return tap
    }

    fun cancel() {
        tracking = false
        exceededSlop = false
    }
}
