package androidx.datastore.core

import java.io.File
import java.io.IOException

/** DataStore 读坏档时抛的异常；JVM 替身只保留 "带文件名" 这一个形状。 */
class CorruptionException(
    val file: File,
    message: String? = null,
    cause: Throwable? = null,
) : IOException(message, cause)
