package cn.olfact.download.queue

import android.content.Context
import cn.olfact.download.ChunkDownloader
import cn.olfact.download.DownloadConfig
import cn.olfact.download.DownloadEngine
import cn.olfact.download.DownloadKind
import cn.olfact.download.DownloadPolicy
import cn.olfact.download.DownloadPaths
import cn.olfact.download.DownloadRecord
import cn.olfact.download.DownloadSpec
import cn.olfact.download.DownloadStatus
import cn.olfact.download.SystemDownloader
import cn.olfact.download.SystemProgress
import cn.olfact.download.dash.DashDownloader
import cn.olfact.download.m3u8.M3u8Downloader
import cn.olfact.download.m3u8.TrackMerger
import cn.olfact.download.notify.DownloadNotificationSink
import cn.olfact.download.util.Http
import cn.olfact.download.util.SensitiveHeaders
import cn.olfact.download.util.SpeedMeter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.IOException
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 下载队列：入队 / 并发调度 / 进度持久化 / 取消重试。
 * UI（B5）只读 [items]，所有状态变化都写回 [DownloadStore]，杀进程不丢。
 */
class DownloadQueue(
    private val context: Context,
    private val store: DownloadStore,
    private val configProvider: () -> DownloadConfig,
    private val notifierProvider: () -> DownloadNotificationSink? = { null },
    private val client: OkHttpClient = Http.defaultClient(),
    /**
     * 按 URL 现取 Cookie。队列文件不持久化敏感头（见 `DownloadRecordCodec`），
     * 进程重启后续传要靠这里从 WebView `CookieManager` 补回来；纯 JVM 测试可传 null。
     */
    private val cookieProvider: ((String) -> String?)? = null,
    /**
     * 下载成功后的应用层收尾（转存公开目录 / 安装包登记 / 强提示 Toast）。
     *
     * 用回调而不是直接写在队列里：这些能力依赖 ContentResolver / Toast / 广播，
     * 放在 download 的纯 JVM 测试里会被迫再补一堆 Android 替身；由 app 侧注入实现。
     */
    private val postProcessor: ((DownloadRecord, DownloadConfig) -> Unit)? = null,
    /**
     * 多轨（HLS 外置音轨 / DASH）合并器工厂。生产环境用默认的 Media3 Mp4Muxer 实现；
     * 纯 JVM 测试注入替身，避免依赖 Android 的媒体运行时。
     */
    private val trackMergerProvider: () -> TrackMerger? = { null },
    /**
     * 系统下载器工厂。生产环境用 [SystemDownloader]；纯 JVM 测试注入替身，
     * 以便在不接触 Android DownloadManager 的情况下覆盖对账收尾。
     */
    private val systemDownloaderProvider: (Context) -> SystemDownloader = { SystemDownloader(it) },
) {

    // 首帧不等队列文件：先给空表，读盘在后台补一次（几百条记录时这一步能省几十毫秒）
    private val _items = MutableStateFlow<List<DownloadRecord>>(emptyList())
    val items: StateFlow<List<DownloadRecord>> = _items.asStateFlow()

    private val stateLock = Any()
    private val processMutex = Mutex()
    private val reservedTargets = ConcurrentHashMap<String, File>()
    private val jobs = ConcurrentHashMap<String, Job>()
    /** 同一任务只允许一个执行者（WorkManager 与前台 kick 可能同时触发）。 */
    private val activeIds = ConcurrentHashMap.newKeySet<String>()
    private val lastProgressPush = ConcurrentHashMap<String, Long>()
    // 写盘节流期间也要保留每个任务最新的进度。只在 stateLock 内访问，按执行轮次清空。
    private val liveProgress = mutableMapOf<String, DownloadRecord>()

    /** 全局 UI 推送节流：进度回调可能每秒上百次，不能每次都重建整张列表。 */
    @Volatile
    private var lastUiPush: Long = 0L
    /** 每个任务的实时速度（字节/秒）。只存在内存里，重启后从 0 重新估算。 */
    private val speedMeter = SpeedMeter()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        scope.launch { runCatching { publish() } }
    }

    // ---------- 对外操作 ----------

    fun enqueue(spec: DownloadSpec, engine: DownloadEngine? = null): DownloadRecord = synchronized(stateLock) {
        val config = configProvider()
        if (!spec.allowDuplicate) {
            store.all().firstOrNull { it.spec.dedupKey == spec.dedupKey && it.status.isActive }?.let { existing ->
                // 已暂停的任务再点一次同一地址：用户预期是「继续下载」，而不是收到
                // 「已加入队列」却永远停在 0%（审计 2026-12-22 P2）。
                if (existing.status == DownloadStatus.PAUSED) {
                    resume(existing.id)
                    return store.get(existing.id) ?: existing
                }
                return existing
            }
        }
        val requested = engine ?: chooseEngine(spec, config)
        // 显式指定 SYSTEM 的调用方也不能绕过这两条边界：系统 DownloadManager 没有逐跳剥离
        // 请求头的能力，而且它的完成通知无法可靠地随应用“关闭下载通知”关掉。
        // DASH 清单只能由 DASH 引擎处理：无论调用方指定什么引擎都强制改走 DASH。
        val effective = if (spec.kind == DownloadKind.DASH) {
            DownloadEngine.DASH
        } else when {
            requested == DownloadEngine.SYSTEM && SensitiveHeaders.hasSensitive(spec.headers) -> DownloadEngine.CHUNKED
            requested == DownloadEngine.SYSTEM && !config.notifyProgress -> DownloadEngine.CHUNKED
            else -> requested
        }
        val record = DownloadRecord(
            id = spec.newId(),
            spec = spec,
            engine = effective,
        )
        store.upsert(record)
        publish()
        return record
    }

    fun cancel(id: String): Unit = synchronized(stateLock) {
        val record = currentRecord(id) ?: return
        if (record.status.isTerminal) return
        store.upsert(record.copy(status = DownloadStatus.CANCELED, updatedAt = now()))
        jobs[id]?.cancel()
        speedMeter.reset(id)
        record.systemDownloadId?.let { systemDownloaderProvider(context).cancel(it) }
        notifierProvider()?.cancel(id)
        publish()
    }

    fun pause(id: String): Unit = synchronized(stateLock) {
        val record = currentRecord(id) ?: return
        if (record.status != DownloadStatus.RUNNING && record.status != DownloadStatus.QUEUED) return
        store.upsert(record.copy(status = DownloadStatus.PAUSED,
            systemDownloadId = if (record.engine == DownloadEngine.SYSTEM) null else record.systemDownloadId,
            updatedAt = now()))
        jobs[id]?.cancel()
        speedMeter.reset(id)
        // 进度通知是 ongoing 的，不会自己消失；暂停后没有后续完成/失败回调来替换它。
        notifierProvider()?.cancel(id)
        // DownloadManager 没有"暂停"语义，只能取消（进度丢失），恢复时重新入队
        if (record.engine == DownloadEngine.SYSTEM) {
            record.systemDownloadId?.let { systemDownloaderProvider(context).cancel(it) }
        }
        publish()
    }

    /** 重新入队：暂停、失败、取消三种终态/暂停态都要能继续，否则列表里的「重试/继续」点了没反应。 */
    fun resume(id: String): Unit = synchronized(stateLock) {
        val record = store.get(id) ?: return
        if (record.status != DownloadStatus.PAUSED && record.status != DownloadStatus.FAILED &&
            record.status != DownloadStatus.CANCELED) return
        // 旧版本持久化的 DASH 记录可能挂在 CHUNKED/SYSTEM 上：恢复时改回 DASH 引擎。
        val engine = if (record.spec.kind == DownloadKind.DASH) DownloadEngine.DASH else record.engine
        store.upsert(record.copy(status = DownloadStatus.QUEUED, error = null, engine = engine,
            systemDownloadId = if (record.engine == DownloadEngine.SYSTEM) null else record.systemDownloadId,
            updatedAt = now()))
        publish()
    }

    fun retry(id: String) = resume(id)

    /**
     * 删除一条任务记录。
     *
     * [deleteFile] = true：连已下载的成品文件一起删（详情页「删除下载」）；
     * [deleteFile] = false：只删记录，保留成品文件（列表「删除记录 / 清空已下载」）。
     *
     * 之前的实现不管传什么都会删文件：`remove(id, false)` 被适配成 `cancel()`，
     * 记录反而留着并显示成「失败」；`clearFinished()` 又把用户下载好的文件删了。
     * 现在临时目录（part / 分片）总是清掉，成品文件只在明确要求时删。
     */
    fun remove(id: String, deleteFile: Boolean = true): Unit = synchronized(stateLock) {
        val record = store.get(id)
        if (record != null) {
            val running = jobs.remove(id)
            running?.cancel()
            // 记录先消失（UI 立刻有反馈），产物删除丢到 IO 线程：
            // 分片目录里可能躺着上千个 part，在调用线程（多半是主线程）deleteRecursively 会直接 ANR。
            scope.launch {
                runCatching {
                    running?.join()
                    record.systemDownloadId?.takeIf { shouldRemoveSystemDownload(record, deleteFile) }
                        ?.let { systemDownloaderProvider(context).cancel(it) }
                    if (deleteFile) deleteArtifact(record)
                    DownloadPaths.workDir(context, id).deleteRecursively()
                }.onFailure { android.util.Log.w("olfact", "删除下载产物失败 id=$id", it) }
            }
        }
        speedMeter.reset(id)
        lastProgressPush.remove(id)
        store.remove(id)
        notifierProvider()?.cancel(id)
        publish()
    }

    /**
     * 批量删除记录（「清空已下载」走这条）。
     *
     * 逐条调 [remove] 时，N 条记录＝N 次全量重写 queue.json + N 次 publish()，
     * 清空几百条历史会明显卡；这里一次落盘、一次推列表。
     * 产物删除同样丢到 IO 线程（见 [remove]）。
     */
    fun removeAll(ids: Collection<String>, deleteFile: Boolean = false): Unit = synchronized(stateLock) {
        if (ids.isEmpty()) return
        val records = ids.mapNotNull { store.get(it) }
        val running = records.mapNotNull { jobs.remove(it.id) }
        running.forEach { it.cancel() }
        if (records.isNotEmpty()) {
            scope.launch {
                runCatching {
                    running.forEach { it.join() }
                    records.forEach { record ->
                        record.systemDownloadId?.takeIf { shouldRemoveSystemDownload(record, deleteFile) }
                            ?.let { systemDownloaderProvider(context).cancel(it) }
                        if (deleteFile) deleteArtifact(record)
                        DownloadPaths.workDir(context, record.id).deleteRecursively()
                    }
                }.onFailure { android.util.Log.w("olfact", "批量删除下载产物失败", it) }
            }
        }
        ids.forEach { id ->
            speedMeter.reset(id)
            lastProgressPush.remove(id)
            notifierProvider()?.cancel(id)
        }
        store.removeAll(ids)
        publish()
    }

    /** 删除成品文件：content:// 走 ContentResolver，普通路径只允许删下载目录内的文件。 */
    private fun deleteArtifact(record: DownloadRecord) {
        val path = record.filePath ?: return
        runCatching {
            if (path.startsWith("content://")) {
                context.contentResolver.delete(android.net.Uri.parse(path), null, null)
                return
            }
            val file = DownloadPaths.resolveExisting(context, path) ?: return
            val root = DownloadPaths.downloadsRoot(context).canonicalFile
            val target = file.canonicalFile
            // queue.json 损坏时 filePath 可能是任意路径：只删下载目录里的文件。
            if (!target.path.startsWith(root.path + File.separator) || !target.isFile ||
                target != File(file.parentFile!!.canonicalFile, file.name)) return
            val segments = runCatching { DownloadPaths.unmergedSegments(record, target) }.getOrDefault(emptyList())
            if (!target.delete()) return
            segments.forEach { if (it.isFile && it.canonicalFile == it) it.delete() }
            // 仅空目录可删；未引用的文件和子目录原样保留。
            segments.firstOrNull()?.parentFile?.delete()
        }
    }

    fun refresh() = publish()

    /** 当前任务的实时速度（字节/秒）；不在下载中时返回 0。 */
    fun speedOf(id: String): Long {
        val record = store.get(id) ?: return 0L
        return if (record.status == DownloadStatus.RUNNING) speedMeter.speedOf(id) else 0L
    }

    /**
     * 系统下载器在进程外继续跑：重新进入应用时把状态对齐。
     *
     * 对账发现「进程不在时已完成」的任务必须补做完成收尾（应用层后处理、
     * 安装包登记、完成通知/强提示），否则这些动作会被静默跳过。
     *
     * DownloadManager 查询放在 [stateLock] 之外；状态迁移在锁内二次核对，
     * 只有真正把记录从 RUNNING/QUEUED 改成 COMPLETED 的那一次才收集该记录。
     * 这样与 [runOne] 抢占完成、或两次对账并发时，收尾都只执行一次。
     *
     * @return 本次对账发现完成并已收尾的任务数
     */
    suspend fun reconcile(): Int {
        val system = systemDownloaderProvider(context)
        // 锁外查询：DownloadManager 是跨进程调用，完成后取本地 URI 也可能很慢。
        val observed = store.all()
            .filter { it.engine == DownloadEngine.SYSTEM && it.systemDownloadId != null }
            .filter { it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.QUEUED }
            .mapNotNull { record ->
                val id = record.systemDownloadId ?: return@mapNotNull null
                val progress = system.progressOf(id) ?: return@mapNotNull null
                val localUri = if (progress.isComplete) system.localUri(id) else null
                SystemObservation(record, progress, localUri)
            }
        val config = configProvider()
        val completed = synchronized(stateLock) {
            val finished = ArrayList<DownloadRecord>()
            observed.forEach { (record, progress, localUri) ->
                // 查询期间记录可能被取消/删除，或已由 runOne 完成：以当前状态为准。
                val latest = store.get(record.id) ?: return@forEach
                if (latest.systemDownloadId != record.systemDownloadId) return@forEach
                if (latest.status != DownloadStatus.RUNNING && latest.status != DownloadStatus.QUEUED) {
                    return@forEach
                }
                when {
                    progress.isComplete -> {
                        val done = latest.copy(
                            status = DownloadStatus.COMPLETED,
                            bytesDownloaded = if (progress.totalBytes > 0) progress.totalBytes else progress.downloadedBytes,
                            totalBytes = progress.totalBytes,
                            filePath = localUri ?: latest.filePath,
                            updatedAt = now(),
                        )
                        store.upsert(done)
                        finished += done
                    }

                    progress.isFailed -> store.upsert(
                        latest.copy(status = DownloadStatus.FAILED, error = "系统下载失败", updatedAt = now())
                    )

                    else -> store.upsert(
                        latest.copy(
                            status = DownloadStatus.RUNNING,
                            bytesDownloaded = progress.downloadedBytes,
                            totalBytes = progress.totalBytes,
                            updatedAt = now(),
                        )
                    )
                }
            }
            publish()
            finished
        }
        // 锁外执行收尾：会碰 ContentResolver / 文件系统，且可能耗时。
        completed.forEach { finalizeCompleted(it, config) }
        return completed.size
    }

    /**
     * 处理队列。由 [DownloadWorker] 调用；也可以在界面里直接调（前台下载）。
     * 并发上限 [DownloadConfig.maxConcurrentTasks]。
     */
    suspend fun processQueue(): Int = processMutex.withLock { coroutineScope {
        val config = configProvider()
        // 上次进程被杀时处于 RUNNING 的任务：自研引擎重新排队续传；系统下载器保留 id 继续跟踪。
        // 本进程正在跑的不算「上次进程留下的」，见 [requeueCandidates]。
        synchronized(stateLock) {
            requeueCandidates(store.all(), activeIds).forEach { store.upsert(it.copy(updatedAt = now())) }
        }
        publish()

        val semaphore = Semaphore(config.maxConcurrentTasks.coerceIn(1, 5))
        val pending = LinkedHashMap<String, Job>()
        val processed = HashSet<String>()
        while (true) {
            currentCoroutineContext().ensureActive()
            pending.entries.removeAll { it.value.isCompleted }
            val eligible = store.all().filter {
                it.status == DownloadStatus.QUEUED || (it.status == DownloadStatus.RUNNING &&
                    it.engine == DownloadEngine.SYSTEM && it.systemDownloadId != null)
            }.sortedBy { it.createdAt }
            eligible.forEach { record ->
                if (record.id !in pending) {
                    processed += record.id
                    pending[record.id] = launch { semaphore.withPermit { runOne(record.id, config) } }
                }
            }
            if (pending.isEmpty()) break
            // Pick up downloads added/resumed while another long task is still running.
            delay(UI_PUSH_INTERVAL_MS)
        }
        processed.size
    } }

    // ---------- 内部 ----------

    private suspend fun runOne(id: String, config: DownloadConfig) {
        val job = currentCoroutineContext()[Job] ?: return
        val record = synchronized(stateLock) {
            val latest = store.get(id) ?: return
            val tracking = latest.status == DownloadStatus.RUNNING &&
                latest.engine == DownloadEngine.SYSTEM && latest.systemDownloadId != null
            if (latest.status != DownloadStatus.QUEUED && !tracking) return
            if (!activeIds.add(id)) return
            jobs[id] = job
            latest.copy(status = DownloadStatus.RUNNING, error = null, updatedAt = now())
        }
        try {
            synchronized(stateLock) {
                if (store.get(id)?.status != DownloadStatus.QUEUED && store.get(id)?.status != DownloadStatus.RUNNING) return
                store.upsert(record)
                publish()
            }
            currentCoroutineContext().ensureActive()
            if (config.notifyProgress) notifierProvider()?.notifyProgress(record, force = true)
            // 记录里的 Cookie 可能因「不持久化」策略缺席：执行前按 URL 补一次会话 Cookie。
            val execRecord = record.copy(spec = specWithLiveCookies(record.spec))
            // 旧版本保存的 SYSTEM 任务（还没有 systemDownloadId，尚未交给系统）在用户关闭通知后
            // 改走内置引擎；已经交给系统的任务继续跟踪，不能重复下载文件。
            val runRecord = if (execRecord.engine == DownloadEngine.SYSTEM &&
                execRecord.systemDownloadId == null && !config.notifyProgress
            ) {
                execRecord.copy(engine = DownloadEngine.CHUNKED).also { converted ->
                    synchronized(stateLock) { store.upsert(converted) }
                }
            } else {
                execRecord
            }
            // 旧版本可能已经把 DASH 记录持久化在别的引擎上；执行前统一改回 DASH。
            val exec = if (runRecord.spec.kind == DownloadKind.DASH && runRecord.engine != DownloadEngine.DASH) {
                runRecord.copy(engine = DownloadEngine.DASH).also { converted ->
                    synchronized(stateLock) { store.upsert(converted) }
                }
            } else {
                runRecord
            }
            val finished = when (exec.engine) {
                DownloadEngine.SYSTEM -> runSystem(exec, config)
                DownloadEngine.CHUNKED -> runChunked(exec, config)
                DownloadEngine.M3U8 -> runM3U8(exec, config)
                DownloadEngine.DASH -> runDash(exec, config)
            }
            currentCoroutineContext().ensureActive()
            synchronized(stateLock) {
                if (store.get(id)?.status != DownloadStatus.RUNNING) return
                store.upsert(finished)
                publish()
            }
            // 完成后处理、M3U8 缓存清理、完成通知/强提示统一走 finalizeCompleted；
            // 系统下载在进程外完成时，reconcile() 也走同一份收尾逻辑。
            finalizeCompleted(finished, config)
        } catch (e: CancellationException) {
            synchronized(stateLock) {
                val latest = currentRecord(id)
                if (latest?.status == DownloadStatus.RUNNING) {
                    // Worker cancellation (constraints/process stop) must remain eligible for rescheduling.
                    store.upsert(latest.copy(status = DownloadStatus.QUEUED, error = null, updatedAt = now()))
                }
                publish()
            }
            throw e
        } catch (e: Exception) {
            synchronized(stateLock) {
                val latest = currentRecord(id) ?: return
                if (latest.status != DownloadStatus.RUNNING || !job.isActive) return
                val failed = latest.copy(status = DownloadStatus.FAILED,
                    error = e.message ?: e.javaClass.simpleName, updatedAt = now())
                store.upsert(failed)
                publish()
                if (config.notifyProgress) notifierProvider()?.notifyFailed(failed)
            }
        } finally {
            synchronized(stateLock) {
                liveProgress.remove(id)
                lastProgressPush.remove(id)
            }
            jobs.remove(id)
            activeIds.remove(id)
            reservedTargets.remove(id)
            // 任务结束（完成/失败/暂停/取消）后速度归零，避免 UI 停在最后一个瞬时值。
            speedMeter.reset(id)
        }
    }

    private fun reserveTarget(record: DownloadRecord): File = synchronized(stateLock) {
        reservedTargets.getOrPut(record.id) {
            DownloadPaths.resolveTarget(context, record.spec, reservedTargets.values.toSet())
        }
    }

    /**
     * 下载完成后的统一收尾：应用层后处理（自动转存公开目录 / 安装包登记 / Toast）、
     * M3U8 临时缓存清理、按策略发送完成通知或强提示。
     *
     * 必须在 [stateLock] 之外调用：postProcessor 会读写 ContentResolver 与文件系统。
     * 调用方负责保证同一记录只进入一次（状态已在锁内持久化为 COMPLETED）。
     */
    private suspend fun finalizeCompleted(record: DownloadRecord, config: DownloadConfig) {
        if (record.status != DownloadStatus.COMPLETED) return
        withContext(Dispatchers.IO) {
            // 完成后处理：自动转存公开目录（原版 17）与安装包登记（安装后再删）。失败不影响任务状态。
            runCatching { postProcessor?.invoke(record, config) }
                .onFailure { android.util.Log.w("olfact", "下载后处理失败 id=${record.id}", it) }
            if (record.engine == DownloadEngine.M3U8 || record.engine == DownloadEngine.DASH) {
                runCatching { DownloadPaths.workDir(context, record.id).deleteRecursively() }
                    .onFailure { android.util.Log.w("olfact", "清理已完成媒体缓存失败 id=${record.id}", it) }
            }
        }
        // 「下载完成强提示」（原版 17）：高优先级通知 + 前台 Toast；
        // 用户关了下载通知时强提示也不弹，尊重「不要打扰」。
        val alert = DownloadPolicy.completionAlert(config.strongTip, config.notifyProgress)
        if (alert != cn.olfact.download.CompletionAlert.SILENT) {
            notifierProvider()?.notifyCompleted(record, alert == cn.olfact.download.CompletionAlert.STRONG)
        }
    }

    private suspend fun runSystem(record: DownloadRecord, config: DownloadConfig): DownloadRecord {
        val downloader = systemDownloaderProvider(context)
        val subPath = reserveTarget(record).relativeTo(DownloadPaths.downloadsRoot(context).canonicalFile.parentFile!!)
            .invariantSeparatorsPath
        // 进程重启后 DownloadManager 里的任务还在：复用 id，避免重复下载
        val existingId = record.systemDownloadId
        val systemId = if (existingId != null && downloader.progressOf(existingId) != null) {
            existingId
        } else {
            downloader.enqueue(record.spec, config, subPath)
        }
        var current = record.copy(systemDownloadId = systemId, updatedAt = now())
        synchronized(stateLock) {
            if (store.get(record.id)?.status != DownloadStatus.RUNNING) {
                downloader.cancel(systemId)
                throw CancellationException("任务已停止")
            }
            store.upsert(current)
            publish()
        }

        // 系统里的任务可能被清理/丢失：progressOf 返回 null 时不能无限 continue，
        // 否则这条记录会永远停在「下载中」，每秒轮询一次直到进程结束。
        var missingPolls = 0
        while (true) {
            delay(POLL_INTERVAL_MS)
            if (store.get(record.id)?.status == DownloadStatus.CANCELED) {
                downloader.cancel(systemId)
                throw CancellationException("已取消")
            }
            val progress = downloader.progressOf(systemId)
            if (progress == null) {
                missingPolls++
                if (missingPolls >= MAX_MISSING_POLLS) {
                    throw IOException("系统下载任务已丢失（可能被系统清理）")
                }
                continue
            }
            missingPolls = 0
            when {
                progress.isComplete -> return current.copy(
                    status = DownloadStatus.COMPLETED,
                    bytesDownloaded = if (progress.totalBytes > 0) progress.totalBytes else progress.downloadedBytes,
                    totalBytes = progress.totalBytes,
                    filePath = downloader.localUri(systemId) ?: subPath,
                    updatedAt = now(),
                )

                progress.isFailed -> throw IOException("系统下载失败（reason=${progress.reason}）")

                else -> {
                    current = current.copy(
                        bytesDownloaded = progress.downloadedBytes,
                        totalBytes = progress.totalBytes,
                        updatedAt = now(),
                    )
                    pushProgress(current)
                }
            }
        }
    }

    private suspend fun runChunked(record: DownloadRecord, config: DownloadConfig): DownloadRecord {
        val workDir = DownloadPaths.workDir(context, record.id).also { it.mkdirs() }
        val target = reserveTarget(record)
        val downloader = ChunkDownloader(client, workDir)
        val threads = record.spec.threadCount.takeIf { it > 0 } ?: config.threadsPerTask
        val chunkSize = record.spec.chunkSizeBytes.takeIf { it > 0 } ?: config.chunkSizeBytes

        val result = downloader.download(record.spec, target, threads, chunkSize) { done, total ->
            val latest = store.get(record.id) ?: return@download
            pushProgress(latest.copy(bytesDownloaded = done, totalBytes = total, updatedAt = now()))
        }
        return record.copy(
            status = DownloadStatus.COMPLETED,
            bytesDownloaded = result.bytes,
            totalBytes = result.bytes,
            filePath = result.file.absolutePath,
            error = result.message,
            updatedAt = now(),
        )
    }

    private suspend fun runM3U8(record: DownloadRecord, config: DownloadConfig): DownloadRecord {
        val workDir = DownloadPaths.workDir(context, record.id).also { it.mkdirs() }
        val target = reserveTarget(record)
        // M3U8 用独立线程数（原版 17「M3U8下载线程数」），普通文件仍用 threadsPerTask。
        val downloader = M3u8Downloader(client, workDir, config.m3u8Threads, trackMerger = trackMergerProvider())

        val result = downloader.download(
            record.spec,
            target,
            config.adFilter,
            merge = config.m3u8Merge,
            autoRename = config.autoRename
        ) { done, total, bytes ->
            val latest = store.get(record.id) ?: return@download
            pushProgress(
                latest.copy(
                    segmentsDone = done,
                    segmentsTotal = total,
                    bytesDownloaded = bytes,
                    updatedAt = now(),
                )
            )
        }
        val progress = synchronized(stateLock) { liveProgress[record.id] }
        return record.copy(
            status = DownloadStatus.COMPLETED,
            segmentsDone = progress?.segmentsDone ?: record.segmentsDone,
            segmentsTotal = progress?.segmentsTotal ?: record.segmentsTotal,
            bytesDownloaded = result.bytes,
            totalBytes = result.bytes,
            filePath = result.file.absolutePath,
            error = result.message,
            updatedAt = now(),
        )
    }

    private suspend fun runDash(record: DownloadRecord, config: DownloadConfig): DownloadRecord {
        val workDir = DownloadPaths.workDir(context, record.id).also { it.mkdirs() }
        val target = reserveTarget(record)
        // DASH 与 HLS 共用分片并发设置（「M3U8下载线程数」）。
        val downloader = DashDownloader(client, workDir, config.m3u8Threads, trackMergerProvider())

        val result = downloader.download(record.spec, target) { done, total, bytes ->
            val latest = store.get(record.id) ?: return@download
            pushProgress(
                latest.copy(
                    segmentsDone = done,
                    segmentsTotal = total,
                    bytesDownloaded = bytes,
                    updatedAt = now(),
                )
            )
        }
        val progress = synchronized(stateLock) { liveProgress[record.id] }
        return record.copy(
            status = DownloadStatus.COMPLETED,
            segmentsDone = progress?.segmentsDone ?: record.segmentsDone,
            segmentsTotal = progress?.segmentsTotal ?: record.segmentsTotal,
            bytesDownloaded = result.bytes,
            totalBytes = result.bytes,
            filePath = result.file.absolutePath,
            error = result.message,
            updatedAt = now(),
        )
    }


    /**
     * 进度写盘节流：UI 最多 5 次/秒，磁盘最多 800ms 一次，通知同样按写盘节奏更新。
     *
     * 终态不经过这里：完成/失败/暂停会走 [publish]，因此 UI 一定收得到最后一条状态，
     * 不会出现「卡在 99%」。
     */
    internal fun pushProgress(update: DownloadRecord): Unit = synchronized(stateLock) {
        if (store.get(update.id)?.status != DownloadStatus.RUNNING || update.status != DownloadStatus.RUNNING) return
        val previous = liveProgress[update.id]
        // 多个分片取得原子计数后可能乱序到达；字节和片数分别取本轮高水位。
        val record = if (previous == null || update.engine == DownloadEngine.SYSTEM) update else update.copy(
            bytesDownloaded = maxOf(previous.bytesDownloaded, update.bytesDownloaded),
            segmentsDone = maxOf(previous.segmentsDone, update.segmentsDone),
            updatedAt = maxOf(previous.updatedAt, update.updatedAt),
        )
        liveProgress[record.id] = record
        val now = now()
        // 速度只用于展示，不进持久化记录（进程重启后重新估算）。
        speedMeter.sample(record.id, record.bytesDownloaded, now)
        val last = lastProgressPush[record.id] ?: 0L
        val persist = now - last >= PROGRESS_PERSIST_INTERVAL_MS
        if (persist) {
            lastProgressPush[record.id] = now
            store.upsert(record)
        }
        if (now - lastUiPush >= UI_PUSH_INTERVAL_MS) {
            lastUiPush = now
            publish()
        }
        if (persist && configProvider().notifyProgress) notifierProvider()?.notifyProgress(record)
    }

    private fun currentRecord(id: String): DownloadRecord? = store.get(id)?.let(::withLiveProgress)

    private fun withLiveProgress(record: DownloadRecord): DownloadRecord =
        if (record.isRunning && record.engine != DownloadEngine.SYSTEM) liveProgress[record.id] ?: record else record

    private fun publish() = synchronized(stateLock) {
        _items.value = store.all().map(::withLiveProgress).sortedByDescending { it.createdAt }
    }

    private fun chooseEngine(spec: DownloadSpec, config: DownloadConfig): DownloadEngine = when {
        spec.kind == DownloadKind.DASH -> DownloadEngine.DASH
        spec.kind == DownloadKind.HLS -> DownloadEngine.M3U8
        // 含 Cookie / Authorization 的请求不交给系统 DownloadManager：它跟随重定向时会
        // 沿用自定义请求头（没有逐跳剥离钩子），而自研引擎（Http.execute）会在跨源时剥离。
        // 代价只是这类任务少一个「系统托管」选项，宁可慢一点，也不把会话凭据发给第三方域。
        spec.kind == DownloadKind.PROGRESSIVE && config.preferSystemDownloader &&
            config.notifyProgress && !SensitiveHeaders.hasSensitive(spec.headers) -> DownloadEngine.SYSTEM
        else -> DownloadEngine.CHUNKED
    }

    /**
     * 队列记录不含敏感头（[DownloadRecordCodec] 不落盘）：从磁盘恢复的任务在真正执行前
     * 按 URL 向 WebView 的 CookieManager 现取一次会话 Cookie。内存里的新任务已带 Cookie，
     * 保持原值，不覆盖页面快照。
     */
    private fun specWithLiveCookies(spec: DownloadSpec): DownloadSpec {
        val provider = cookieProvider ?: return spec
        val hasCookie = spec.headers.any { (key, value) ->
            key.equals("Cookie", true) && value.isNotBlank()
        }
        if (hasCookie) return spec
        val live = runCatching { provider(spec.url) }.getOrNull()?.takeIf { it.isNotBlank() } ?: return spec
        return spec.copy(headers = spec.headers + ("Cookie" to live))
    }

    private fun now() = System.currentTimeMillis()

    /** 主动触发一次队列处理：**会绕过 WorkManager 的网络/充电约束**，只在显式"立即下载"时用。 */
    fun kick() {
        scope.launch { runCatching { processQueue() } }
    }

    companion object {
        private const val POLL_INTERVAL_MS = 1_000L
        private const val PROGRESS_PERSIST_INTERVAL_MS = 800L
        private const val UI_PUSH_INTERVAL_MS = 200L

        /** 系统任务连续查不到这么多次（≈5s）就判定丢失，避免无限轮询。 */
        private const val MAX_MISSING_POLLS = 5
    }
}

/**
 * 上次进程留下的 RUNNING 记录 → 重新排队续传。
 *
 * 两个例外：
 * - 系统下载器任务（有 [DownloadRecord.systemDownloadId]）：DownloadManager 可能还在下，
 *   保留 RUNNING 继续跟踪，绝不重新入队；
 * - 本进程正在跑的任务（[active] 里的 id）：WorkManager 与前台 `kick()` 会同时调
 *   `processQueue()`，若把在跑的记录改回 QUEUED，UI 会一直显示「排队中」，
 *   而 `runOne` 又因为 `activeIds` 已被占用直接跳过，这条任务到下载结束前都是错的。
 */
internal fun requeueCandidates(records: List<DownloadRecord>, active: Set<String>): List<DownloadRecord> =
    records
        .filter { it.status == DownloadStatus.RUNNING }
        .filterNot { it.engine == DownloadEngine.SYSTEM && it.systemDownloadId != null }
        .filterNot { it.id in active }
        .map { it.copy(status = DownloadStatus.QUEUED, error = "进程重启，自动续传") }

/** DownloadManager.remove deletes completed files as well as cancelling active work. */
internal fun shouldRemoveSystemDownload(record: DownloadRecord, deleteFile: Boolean): Boolean =
    deleteFile || record.status != DownloadStatus.COMPLETED

/** reconcile 锁外查询到的系统任务状态快照。 */
private data class SystemObservation(
    val record: DownloadRecord,
    val progress: SystemProgress,
    val localUri: String?,
)
