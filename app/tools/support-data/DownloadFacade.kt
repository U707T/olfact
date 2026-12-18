package cn.olfact.download
import kotlinx.coroutines.flow.MutableStateFlow
/** Facade shape only: adapter mapping tests use actual DownloadRecord/Spec/Status sources. */
class DownloadFacade {
    val queue = Queue()
    @Volatile var onOperation: (String) -> Unit = {}
    suspend fun enqueue(spec: DownloadSpec) {}
    /** 指定引擎（系统/内置）的入队重载，与真实 Facade 保持一致。 */
    suspend fun enqueue(spec: DownloadSpec, engine: DownloadEngine?) {}
    fun pause(id: String) { onOperation("pause:$id") }
    fun resume(id: String) { onOperation("resume:$id") }
    fun remove(id: String, deleteFile: Boolean) { onOperation("remove:$id:$deleteFile") }
    fun removeAll(ids: List<String>, deleteFile: Boolean) { onOperation("removeAll:${ids.joinToString()}:$deleteFile") }
    /** 「自定义下载器」档位：默认内置，与真实 Facade 行为一致。 */
    fun downloaderKind(): DownloaderKind = DownloaderKind.BUILTIN
    /** 外部下载器委派：替身永远返回 null（= 无可用外部下载器，回退内置）。 */
    fun dispatchExternal(spec: DownloadSpec): String? = null
    fun externalLabel(packageName: String): String = packageName
    class Queue {
        val items = MutableStateFlow<List<DownloadRecord>>(emptyList())
        fun speedOf(id: String) = 0L
    }
}
