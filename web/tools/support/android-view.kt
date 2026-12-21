package android.view
class MotionEvent(val actionMasked: Int, val x: Float = 0f, val y: Float = 0f) {
    companion object {
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1
        const val ACTION_MOVE = 2
        const val ACTION_CANCEL = 3
        const val ACTION_POINTER_DOWN = 5
    }
}

open class ViewConfiguration {
    open val scaledTouchSlop: Int = 8
    companion object {
        @JvmStatic fun get(context: android.content.Context): ViewConfiguration = ViewConfiguration()
    }
}

/** Minimal View token; custom-view session tests only need identity. */
open class View {
    /**
     * 生产代码用 `view.post { }` 把回调挪到下一帧；测试里同步执行即可。
     *
     * **替身边界**：`postDelayed` 也立即执行、不保留延迟/顺序语义。依赖定时合并、超时兜底的
     * 路径（嗅探提示节流、ResponseProbe 回调、弹窗探针回收）在轻量回归里不会被真实验证，
     * 需要真机或 Robolectric 覆盖。
     */
    open fun post(action: Runnable): Boolean {
        action.run()
        return true
    }

    open fun removeCallbacks(action: Runnable) {}

    open fun postDelayed(action: Runnable, delayMs: Long): Boolean {
        action.run()
        return true
    }

    open fun postDelayed(action: Runnable, delayMs: Long, token: Any?): Boolean {
        action.run()
        return true
    }

    companion object {
        const val IMPORTANT_FOR_AUTOFILL_YES = 1
        const val IMPORTANT_FOR_AUTOFILL_NO = 2
        const val IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS = 8
    }
}
