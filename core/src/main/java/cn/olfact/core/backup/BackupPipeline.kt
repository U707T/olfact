package cn.olfact.core.backup

import cn.olfact.core.b4.B4Log
import cn.olfact.core.b4.StoreFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

sealed class BackupTarget {
    abstract val retention: Int

    /** 本地目录（App 私有目录或用户选的 SAF 目录）。 */
    data class Local(val dir: File, override val retention: Int = 5) : BackupTarget()

    /** WebDAV 目录（相对 baseUrl 的子目录）。 */
    data class WebDav(
        val client: WebDavClient,
        val dir: String = "olfact",
        override val retention: Int = 5
    ) : BackupTarget()
}

interface BackupRunner {
    suspend fun run(trigger: String): BackupResult
}

/**
 * 备份流水线：抽取 → 打包 → 投递（本地/WebDAV）→ 保留策略 → 记录状态。
 *
 * 所有 IO 在 Dispatchers.IO；失败不抛，返回 [BackupResult]，由 Worker 决定是否重试。
 */
class BackupPipeline(
    private val workDir: File,
    private val providers: BackupProviders,
    private val targetProvider: () -> BackupTarget,
    private val stateStore: BackupStateStore? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val writer: BackupWriter = BackupWriter(),
    private val reader: BackupReader = BackupReader(),
    private val appVersion: String = ""
) : BackupRunner {

    override suspend fun run(trigger: String): BackupResult = runBackup(trigger, null)

    /** 用户导出始终生成本地 ZIP，不受自动备份的 WebDAV 目标影响。 */
    suspend fun runLocal(dir: File, trigger: String = "manual-local"): BackupResult =
        runBackup(trigger, BackupTarget.Local(dir))

    /**
     * 恢复前快照：独立前缀 + 独立保留数，不占普通备份的保留窗口，也不更新"上次备份"状态
     * （它不是一次用户/自动备份，恢复后备份页不该显示"刚刚备份成功"）。
     */
    suspend fun runPreRestore(dir: File, trigger: String = "pre-restore"): BackupResult =
        runBackup(trigger, BackupTarget.Local(dir), preRestore = true)

    private suspend fun runBackup(
        trigger: String,
        forcedTarget: BackupTarget?,
        preRestore: Boolean = false,
    ): BackupResult = withContext(Dispatchers.IO) {
        val started = clock()
        var size = 0L
        val result = try {
            val data = collect()
            val context = currentCoroutineContext()
            context.ensureActive()
            val target = forcedTarget ?: targetProvider()
            val name = if (preRestore) preRestoreFileName(started) else fileName(started)
            val location = when (target) {
                is BackupTarget.Local -> {
                    val file = File(target.dir, name)
                    StoreFiles.writeAtomic(file) { out ->
                        writer.write(data, out, appVersion)
                        context.ensureActive()
                    }
                    size = file.length()
                    if (preRestore) {
                        pruneLocal(target.dir, PRE_RESTORE_RETENTION, keep = file) { candidate ->
                            BackupPipeline.isPreRestoreFileName(candidate)
                        }
                    } else {
                        pruneLocal(target.dir, target.retention, keep = file)
                    }
                    // 保留策略跑完后确认真实留存：刚写出的那份被删掉（外部清理、磁盘异常）时
                    // 不能继续报 success，否则界面上的 lastLocation 指向一个不存在的文件。
                    if (!file.isFile) throw IOException("备份文件未保留：${file.name}")
                    file.absolutePath
                }

                is BackupTarget.WebDav -> {
                    val bytes = exportBytes(data)
                    size = bytes.size.toLong()
                    val client = target.client
                    context.ensureActive()
                    if (target.dir.isNotBlank()) client.mkcol(target.dir)
                    val remotePath = if (target.dir.isBlank()) name else "${target.dir.trimEnd('/')}/$name"
                    uploadBackup(client, remotePath, bytes)
                    // 裁剪会删远端文件：复核同一份列表里还有刚上传的那份，否则这次不能算成功。
                    if (pruneWebDav(client, target.dir, target.retention, keepPath = remotePath) == false) {
                        throw IOException("WebDAV 备份写入后未保留：$remotePath")
                    }
                    "webdav:$remotePath"
                }
            }
            B4Log.d("Backup", "备份完成 $location（${size / 1024} KB）")
            BackupResult(true, size, location, trigger, started)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Exception) {
            B4Log.e("Backup", "备份失败（$trigger）", t)
            BackupResult(false, 0L, "", trigger, started, t.message ?: t.javaClass.simpleName)
        }
        if (!preRestore) {
            stateStore?.save(
                BackupState(
                    lastRunAt = result.at,
                    lastSuccess = result.success,
                    lastBytes = result.bytes,
                    lastLocation = result.location,
                    lastTrigger = trigger,
                    lastError = result.error
                )
            )
        }
        result
    }

    fun collect(): BackupData = BackupData(
        settings = providers.settings?.exportSettings() ?: emptyMap(),
        bookmarks = providers.bookmarks?.exportItems() ?: emptyList(),
        history = providers.history?.exportItems() ?: emptyList(),
        favorites = providers.favorites?.exportItems() ?: emptyList(),
        scripts = providers.scripts?.exportItems() ?: emptyList(),
        subscriptions = providers.subscriptions?.exportItems() ?: emptyList(),
        adblockWhitelist = providers.whitelist?.exportWhitelist() ?: emptyList()
    )

    fun exportBytes(data: BackupData = collect()): ByteArray {
        val out = ByteArrayOutputStream(256 * 1024)
        writer.write(data, out, appVersion)
        return out.toByteArray()
    }

    suspend fun importBytes(bytes: ByteArray, options: MergeOptions = MergeOptions()): ImportResult =
        importArchive(ByteArrayInputStream(bytes), options)

    /** 先整体校验，任何格式错误都不动现有数据；写入失败时报告已完成的分段。 */
    suspend fun importArchive(input: InputStream, options: MergeOptions = MergeOptions()): ImportResult =
        withContext(Dispatchers.IO) {
            val context = currentCoroutineContext()
            val archive = try {
                reader.read(input) { context.ensureActive() }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Exception) {
                B4Log.e("Backup", "备份文件校验失败", t)
                return@withContext ImportResult(error = t.message ?: "备份文件损坏")
            }
            val data = archive.data
            val reports = ArrayList<MergeReport>(7)
            suspend fun applySection(name: String, merge: suspend () -> MergeReport): ImportResult? {
                context.ensureActive()
                return try {
                    reports.add(merge())
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    B4Log.e("Backup", "恢复${name}失败", e)
                    ImportResult(reports, "恢复${name}失败；部分数据可能已合并：${e.message ?: e.javaClass.simpleName}")
                }
            }

            providers.settings?.let { section ->
                applySection("设置") { section.importSettings(data.settings, options.overwriteSettings) }
                    ?.let { return@withContext it }
            }
            providers.bookmarks?.let { section ->
                applySection("书签") { section.importItems(data.bookmarks, options) }?.let { return@withContext it }
            }
            providers.history?.let { section ->
                applySection("历史") { section.importItems(data.history, options) }?.let { return@withContext it }
            }
            providers.favorites?.let { section ->
                applySection("收藏") { section.importItems(data.favorites, options) }?.let { return@withContext it }
            }
            providers.scripts?.let { section ->
                applySection("脚本") { section.importItems(data.scripts, options) }?.let { return@withContext it }
            }
            providers.subscriptions?.let { section ->
                applySection("订阅") { section.importItems(data.subscriptions, options) }?.let { return@withContext it }
            }
            providers.whitelist?.let { section ->
                applySection("白名单") { section.importWhitelist(data.adblockWhitelist) }?.let { return@withContext it }
            }
            B4Log.d("Backup", "导入完成：${reports.joinToString { "${it.section}+${it.added}/~${it.updated}" }}")
            ImportResult(merged = reports)
        }

    // ---------------------------------------------------------------- 保留策略

    /**
     * 先 PUT 到 `<name>.part` 再 MOVE 成最终名。
     *
     * 中断/超时只会在服务器上留下 `.part`，不会把半截 zip 当成「最新一份备份」——
     * 那份假成品既恢复不了，还会在保留策略里把真正可恢复的旧备份挤掉。
     * 服务器不支持 MOVE 时退回旧行为（直接 PUT 最终名），至少不丢这次备份。
     */
    private suspend fun uploadBackup(client: WebDavClient, remotePath: String, bytes: ByteArray) {
        val tempPath = "$remotePath.part"
        val moved = try {
            client.put(tempPath, bytes)
            client.move(tempPath, remotePath)
        } catch (error: Exception) {
            runCatching { client.delete(tempPath) }
            throw error
        }
        if (moved) return
        // 服务器不支持 MOVE（405/501，或拒绝 Destination）：删掉临时名，退回直接 PUT 正式名。
        runCatching { client.delete(tempPath) }
        try {
            client.put(remotePath, bytes)
        } catch (error: Exception) {
            runCatching { client.delete(tempPath) }
            throw error
        }
    }

    private fun pruneLocal(
        dir: File,
        retention: Int,
        keep: File,
        matcher: (String) -> Boolean = { candidate -> BackupPipeline.isBackupFileName(candidate) },
    ) {
        if (retention <= 0) return
        val files = dir.listFiles { f -> f.isFile && matcher(f.name) } ?: return
        // 只按文件名（本地时间）降序会在时钟回拨/跨时区时把刚写出的那份排到最后，
        // 于是它立刻被自己删掉、而 runBackup 已经报告 success。这里改成：
        // ① 排序键取「文件名里的时间」和 mtime 的较大者（见 [nameTimestamp]）；
        // ② 本次刚写出的 [keep] 直接排除在候选之外，最新一份永不删除（排序救不回来时靠这条）。
        val ordered = files.sortedByDescending { maxOf(nameTimestamp(it.name), it.lastModified()) }
        ordered.asSequence()
            .filter { it != keep }
            .drop((retention - 1).coerceAtLeast(0))
            .forEach { runCatching { it.delete() } }
    }

    /**
     * WebDAV 侧裁剪。返回「刚上传的那份是否还在远端」：`true` 在、`false` 不在、
     * `null` 表示没有裁剪（retention<=0）或列表失败——两种情况都无从判断。
     *
     * `keep` 按**条目路径**比对，不只比名字：服务器可能把名字规范化（大小写、百分号编码、
     * 空格/加号），只比 `entry.name` 会把刚上传那份当成最旧的候选删掉，然后仍报 success、
     * `lastLocation` 指向一个已经不在的远端名。名字比对只作为「宁可少删」的兜底。
     */
    private suspend fun pruneWebDav(client: WebDavClient, dir: String, retention: Int, keepPath: String): Boolean? {
        if (retention <= 0) return null
        val entries = try {
            client.list(dir, 1)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            B4Log.w("Backup", "WebDAV 列表失败，跳过清理", e)
            return null
        }
        val files = entries.filter { !it.isDirectory && isBackupFileName(it.name) }
        files.asSequence()
            .filterNot { matchesKeep(it, keepPath) }
            .sortedByDescending { maxOf(nameTimestamp(it.name), it.lastModified) }
            .drop((retention - 1).coerceAtLeast(0))
            .forEach { entry ->
                try {
                    if (!client.delete(if (dir.isBlank()) entry.name else "${dir.trimEnd('/')}/${entry.name}")) {
                        B4Log.w("Backup", "WebDAV 清理失败：${entry.name}")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    B4Log.w("Backup", "WebDAV 清理失败：${entry.name}", e)
                }
            }
        // 同一份列表正好用来复核本次上传：列表里找不到它，就别报成功。
        return files.any { matchesKeep(it, keepPath) }
    }

    private fun matchesKeep(entry: DavEntry, keepPath: String): Boolean {
        val keep = keepPath.trim().trim('/')
        if (entry.path.trim().trim('/').equals(keep, ignoreCase = true)) return true
        // 服务器只改了大小写或做了名字编码时，退回比对文件名：多留一份无妨，删掉刚上传的那份才是事故。
        return entry.name.equals(keep.substringAfterLast('/'), ignoreCase = true)
    }

    companion object {
        const val FILE_PREFIX = "olfact-backup-"

        /** 恢复前快照的独立前缀：不与普通备份混排，也不参与普通备份保留数（审计 🔵-1）。 */
        const val PRE_RESTORE_PREFIX = "olfact-prerestore-"

        /** 恢复前快照单独保留份数：连续恢复几次也有安全网，又不会无限堆积。 */
        const val PRE_RESTORE_RETENTION = 2

        private val BACKUP_FILENAME = Regex("${FILE_PREFIX}[0-9]{8}-[0-9]{6}([0-9]{3})?\\.zip")
        private val PRE_RESTORE_FILENAME = Regex("${PRE_RESTORE_PREFIX}[0-9]{8}-[0-9]{6}([0-9]{3})?\\.zip")

        fun isBackupFileName(name: String): Boolean = BACKUP_FILENAME.matches(name)

        fun isPreRestoreFileName(name: String): Boolean = PRE_RESTORE_FILENAME.matches(name)

        /** 本地目录里的备份/快照（恢复列表用）。 */
        fun isAnyBackupFileName(name: String): Boolean =
            isBackupFileName(name) || isPreRestoreFileName(name)

        fun fileName(timestamp: Long): String = "${FILE_PREFIX}${timestampText(timestamp)}.zip"

        fun preRestoreFileName(timestamp: Long): String =
            "${PRE_RESTORE_PREFIX}${timestampText(timestamp)}.zip"

        private fun timestampText(timestamp: Long): String {
            val c = Calendar.getInstance()
            c.timeInMillis = timestamp
            val fmt = SimpleDateFormat("yyyyMMdd-HHmmssSSS", Locale.US)
            return fmt.format(c.time)
        }

        /**
         * 排序键的一半：文件名里写的是**本地时间**（`yyyyMMdd-HHmmssSSS`，普通备份与恢复前快照
         * 两个前缀都认），解析不出来返回 0。
         *
         * 排序键取「文件名时间」与 mtime 的较大者：文件名会跟着时钟回拨/跨时区变化，mtime 则可能
         * 因为拷贝、恢复、部分文件系统精度而失真，两边各信一次取大者比只信一边稳。
         * 但**保证「刚写出的那份不删」的不是这里的排序**——那由裁剪时候选里排除 keep 完成；
         * 时钟整体回拨时新备份的名字和 mtime 都会变小，单靠排序救不回来。
         */
        private fun nameTimestamp(name: String): Long {
            val body = name.removePrefix(PRE_RESTORE_PREFIX).removePrefix(FILE_PREFIX).removeSuffix(".zip")
            return runCatching { SimpleDateFormat("yyyyMMdd-HHmmssSSS", Locale.US).parse(body)?.time ?: 0L }
                .getOrDefault(0L)
        }
    }
}

class BackupStateStore(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
) {

    @Synchronized
    fun load(): BackupState {
        val text = StoreFiles.readText(file) ?: return BackupState()
        return runCatching { json.decodeFromString(BackupState.serializer(), text) }.getOrDefault(BackupState())
    }

    @Synchronized
    fun save(state: BackupState) {
        runCatching { StoreFiles.writeAtomic(file, json.encodeToString(BackupState.serializer(), state)) }
            .onFailure { B4Log.w("BackupState", "写入状态失败", it) }
    }
}
