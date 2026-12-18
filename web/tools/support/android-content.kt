package android.content

open class Context {
    val applicationContext: Context get() = this
    val filesDir: java.io.File = java.io.File(System.getProperty("java.io.tmpdir") ?: ".", "olfact-stub-files")
    /** 与真实 SDK 一致：Java 的 getResources() 在 Kotlin 里就是 `context.resources`。 */
    open val resources: android.content.res.Resources = android.content.res.Resources()
    fun getSystemService(name: String): Any? = null
    companion object {
        const val CONNECTIVITY_SERVICE = "connectivity"
        const val INPUT_METHOD_SERVICE = "input_method"
    }
}
