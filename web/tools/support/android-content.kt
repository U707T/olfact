package android.content

open class Context {
    val applicationContext: Context get() = this
    val filesDir: java.io.File = java.io.File(System.getProperty("java.io.tmpdir") ?: ".", "olfact-stub-files")
    fun getSystemService(name: String): Any? = null
    companion object {
        const val CONNECTIVITY_SERVICE = "connectivity"
        const val INPUT_METHOD_SERVICE = "input_method"
    }
}
