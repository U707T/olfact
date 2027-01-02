package cn.olfact.app.data

import android.content.Context
import android.widget.Toast
import cn.olfact.core.api.DownloadCenter
import cn.olfact.core.api.DownloadState
import cn.olfact.core.api.DownloadTask
import cn.olfact.download.DownloadFacade
import cn.olfact.download.DownloadEngine
import cn.olfact.download.DownloadStatus
import cn.olfact.download.DownloadSpec
import cn.olfact.download.DownloaderKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** `core/api` 下载面板 → B3 的 `DownloadFacade`。 */
class DownloadAdapter(
    private val facade: DownloadFacade,
    private val scope: CoroutineScope,
    private val appContext: Context
) : DownloadCenter {

    private val queueUpdates = Mutex()

    override fun tasks(): List<DownloadTask> =
        facade.queue.items.value.map { it.toTask(speed = facade.queue.speedOf(it.id)) }

    override fun enqueue(
        url: String,
        name: String?,
        pageUrl: String,
        referer: String,
        userAgent: String?,
        mimeType: String?,
        headers: Map<String, String>
    ) {
        enqueueInternal(url, name, pageUrl, referer, userAgent, mimeType, headers, null)
    }

    /** 嗅探面板可跟踪真实入队结果；其它 DownloadCenter 调用方仍保留原接口和 Toast。 */
    fun enqueue(
        url: String,
        name: String?,
        pageUrl: String,
        referer: String,
        userAgent: String?,
        mimeType: String?,
        headers: Map<String, String>,
        onResult: (Boolean, String?) -> Unit,
    ) {
        enqueueInternal(url, name, pageUrl, referer, userAgent, mimeType, headers, onResult)
    }

    private fun enqueueInternal(
        url: String,
        name: String?,
        pageUrl: String,
        referer: String,
        userAgent: String?,
        mimeType: String?,
        headers: Map<String, String>,
        onResult: ((Boolean, String?) -> Unit)?,
    ) {
        val spec = downloadSpecForRequest(url, name, pageUrl, referer, userAgent, mimeType, headers)
        // 「自定义下载器」（原版 17 第一行）在这里统一分流：网页下载、脚本 GM_download、
        // 界面新增下载都经过 DownloadCenter.enqueue，所以只改这一处就全链路生效。
        val kind = facade.downloaderKind()
        if (kind == DownloaderKind.EXTERNAL) {
            val pkg = facade.dispatchExternal(spec)
            if (pkg != null) {
                if (onResult == null) {
                    // 空串 = 已弹出系统选择器（用户自己选哪个下载器）。
                    toastToMain(if (pkg.isBlank()) "请选择下载器，取消后不会下载" else "已打开 ${facade.externalLabel(pkg)}")
                } else {
                    scope.launch { withContext(Dispatchers.Main) { onResult(true, null) } }
                }
                return
            }
            // 外部下载器不可用不能静默丢请求：回退内置并明确提示。
            toastToMain("没有可用的外部下载器，已改用内置下载器")
        }
        val forcedEngine = if (kind == DownloaderKind.SYSTEM) DownloadEngine.SYSTEM else null
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            enqueueWithResult(
                enqueue = {
                    queueUpdates.withLock { withContext(Dispatchers.IO) { facade.enqueue(spec, forcedEngine) } }
                },
                report = { result ->
                    val failure = result.exceptionOrNull()
                    if (failure != null) android.util.Log.w("olfact", "添加下载失败", failure)
                    withContext(Dispatchers.Main) {
                        val message = failure?.message ?: "未知错误"
                        if (onResult == null) {
                            if (failure == null) {
                                Toast.makeText(appContext, "已加入下载队列", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(appContext, "添加下载失败：$message", Toast.LENGTH_LONG).show()
                            }
                        } else {
                            if (failure == null) onResult(true, null) else onResult(false, message)
                        }
                    }
                },
            )
        }
    }

    private fun toastToMain(message: String) {
        scope.launch { withContext(Dispatchers.Main) {
            Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
        } }
    }

    override fun pause(id: String) { updateQueue { facade.pause(id) } }

    override fun resume(id: String) { updateQueue { facade.resume(id) } }

    private fun updateQueue(operation: () -> Unit) {
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            try {
                queueUpdates.withLock { withContext(Dispatchers.IO) { operation() } }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("olfact", "下载队列更新失败", e)
                withContext(Dispatchers.Main) {
                    Toast.makeText(appContext, "操作失败：${e.message ?: "无法保存下载队列"}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /**
     * 删除记录：删除的是**记录**，文件是否保留由 [deleteFile] 决定。
     * 旧实现把 false 映射成 cancel()，结果记录没删、状态还变成「失败」。
     */
    override fun remove(id: String, deleteFile: Boolean) {
        updateQueue { facade.remove(id, deleteFile) }
    }

    /** 「清空已下载」= 只删记录，绝不删用户已经下载好的文件。 */
    override fun clearFinished() {
        val ids = facade.queue.items.value.filter { it.status.isTerminal }.map { it.id }
        if (ids.isEmpty()) return
        // 批量：之前逐条 remove，200 条历史＝写 200 次 queue.json + 推 200 次列表。
        updateQueue { facade.removeAll(ids, deleteFile = false) }
    }

    override val changes: Flow<Unit> = facade.queue.items.map { }
}

/**
 * 只在 [enqueue] 抛错时判定入队失败；[report] 自身抛错（例如 UI 回调/Toast 异常）原样抛出，
 * 不能被 catch 成「入队失败」再回调一次。取消异常照常传播。
 */
internal suspend fun <T> enqueueWithResult(
    enqueue: suspend () -> T,
    report: suspend (Result<T>) -> Unit,
) {
    val result = try {
        Result.success(enqueue())
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
    report(result)
}

internal fun downloadSpecForRequest(
    url: String, name: String?, pageUrl: String, referer: String, userAgent: String?,
    mimeType: String?, headers: Map<String, String>
): DownloadSpec = DownloadSpec(
    url = url,
    kind = cn.olfact.download.DownloadKind.detect(url, mimeType),
    fileName = name?.ifBlank { null }
        ?: url.substringBefore('?').substringBefore('#').substringAfterLast('/').ifBlank { "download-${UUID.randomUUID()}" },
    mimeType = mimeType,
    userAgent = userAgent,
    referer = referer.ifBlank { pageUrl }.ifBlank { null },
    pageUrl = pageUrl.ifBlank { null },
    headers = headers.toMap()
)

internal fun cn.olfact.download.DownloadRecord.toTask(speed: Long = 0L): DownloadTask = DownloadTask(
    id = id,
    name = spec.fileName,
    url = spec.url,
    state = when (status) {
        DownloadStatus.QUEUED -> DownloadState.QUEUED
        DownloadStatus.RUNNING -> DownloadState.RUNNING
        DownloadStatus.PAUSED -> DownloadState.PAUSED
        DownloadStatus.COMPLETED -> DownloadState.DONE
        DownloadStatus.FAILED -> DownloadState.FAILED
        DownloadStatus.CANCELED -> DownloadState.FAILED
    },
    totalBytes = totalBytes.coerceAtLeast(0L),
    doneBytes = bytesDownloaded.coerceAtLeast(0L),
    speedBytesPerSec = speed,
    createdAt = createdAt,
    finishedAt = if (status.isTerminal) updatedAt else 0L,
    pageUrl = spec.pageUrl.orEmpty(),
    savePath = filePath.orEmpty(),
    mimeType = spec.mimeType,
    error = error,
    // HLS 没有总字节数：带上分段进度，列表/详情才不会永远停在 0%（通知本来就用这个口径）。
    segmentsDone = segmentsDone,
    segmentsTotal = segmentsTotal
)
