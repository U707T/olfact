package android.os
class Message {
    var obj: Any? = null
    fun sendToTarget() {}
}
class Looper { companion object { fun getMainLooper() = Looper() } }
class Bundle {
    private val values = HashMap<String, Any?>()
    fun putByteArray(key: String, value: ByteArray?) { values[key] = value }
    fun getByteArray(key: String): ByteArray? = values[key] as? ByteArray
}
class Handler(looper: Looper) {
    fun post(runnable: Runnable) {}
    fun removeCallbacks(runnable: Runnable) {}
    fun removeCallbacksAndMessages(token: Any?) {}
    fun postDelayed(runnable: Runnable, delayMs: Long) = true
}
object Build {
    object VERSION { const val SDK_INT = 35 }
    object VERSION_CODES { const val Q = 29 }
}
