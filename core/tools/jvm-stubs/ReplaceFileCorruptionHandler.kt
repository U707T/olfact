package androidx.datastore.core.handlers

import androidx.datastore.core.CorruptionException

/** JVM 替身：只保留构造函数形状，真机由 androidx.datastore 提供实现。 */
class ReplaceFileCorruptionHandler<T>(private val produceNewData: suspend (CorruptionException) -> T) {
    suspend fun handleCorruption(ex: CorruptionException): T = produceNewData(ex)
}
