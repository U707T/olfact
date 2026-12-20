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
    companion object {
        const val IMPORTANT_FOR_AUTOFILL_YES = 1
        const val IMPORTANT_FOR_AUTOFILL_NO = 2
        const val IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS = 8
    }
}
