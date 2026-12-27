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
    private val appVersion: String = "",
    /**
     * 「备份文件标识」（原版 docs/refs/12）：拼进备份文件名，多设备共用同一 WebDAV 目录时互不覆盖。
     * 传 lambda 而不是字符串，是因为用户改标识后不需要重建流水线（每次备份时现读）。
     */
    private val identity: () -> String = { "" },
    private val periodicTargetProvider: () -> BackupTarget = targetProvider
) : BackupRunner {

    override suspend fun run(trigger: String): BackupResult = runBackup(trigger, null)

    /** 用户导出始终生成本地 ZIP，不受自动备份的 WebDAV 目标影响。 */
    suspend fun runLocal(dir: File, trigger: String = "manual-local"): BackupResult =
        runBackup(trigger, BackupTarget.Local(dir))

    /**
     * 恢复前快照：独立前缀 + 独立保留数，不占普通备份的保留窗口，也不更新"上次备份"状态
     * （它不是一次用户/自动备份，恢复后备份页不该显示"刚刚备份成功"）。
     */
    suspend fun runPreRestore(
        dir: File,
        trigger: String = "pre-restore",
        preserve: File? = null,
    ): BackupResult =
        runBackup(trigger, BackupTarget.Local(dir), preRestore = true, preserve = preserve)

    private suspend fun runBackup(
        trigger: String,
        forcedTarget: BackupTarget?,
        preRestore: Boolean = false,
        preserve: File? = null,
    ): BackupResult = withContext(Dispatchers.IO) {
        val started = clock()
        var size = 0L
        val result = try {
            val data = collect()
            val context = currentCoroutineContext()
            context.ensureActive()
            val target = forcedTarget ?: if (trigger == "periodic") periodicTargetProvider() else targetProvider()
            val ident = sanitizeIdentity(identity())
            val name = if (preRestore) preRestoreFileName(started) else fileName(started, ident)
            val location = when (target) {
                is BackupTarget.Local -> {
                    val file = File(target.dir, name)
                    StoreFiles.writeAtomic(file) { out ->
                        writer.write(data, out, appVersion)
                        context.ensureActive()
                    }
                    size = file.length()
                    if (preRestore) {
                        pruneLocal(target.dir, PRE_RESTORE_RETENTION, keep = file, preserve = preserve) { candidate ->
                            BackupPipeline.isPreRestoreFileName(candidate)
                        }
                    } else {
                        // 只清理「同标识」的旧备份：别的设备/用途的备份不归本次保留策略管。
                        pruneLocal(target.dir, target.retention, keep = file) { candidate ->
                            BackupPipeline.isBackupFileNameFor(candidate, ident)
                        }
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
                    if (pruneWebDav(client, target.dir, target.retention, keepPath = remotePath, identity = ident) == false) {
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
        adblockWhitelist = providers.whitelist?.exportWhitelist() ?: emptyList(),
        homeShortcuts = providers.homeShortcuts?.exportItems() ?: emptyList(),
        manualFilters = providers.manualFilters?.exportItems() ?: emptyList(),
        cosmeticRules = providers.cosmeticRules?.exportItems() ?: emptyList(),
        siteConfigs = providers.siteConfigs?.exportItems() ?: emptyList(),
        gmValues = providers.gmValues?.exportItems() ?: emptyList()
    )

    fun exportBytes(data: BackupData = collect()): ByteArray {
        val out = ByteArrayOutputStream(256 * 1024)
        writer.write(data, out, appVersion)
        return out.toByteArray()
    }

    suspend fun importBytes(bytes: ByteArray, options: MergeOptions = MergeOptions()): ImportResult =
        importArchive(ByteArrayInputStream(bytes), options)

    /** 读取并完整校验备份；格式错误抛 [BackupFormatException]，不触碰任何恢复前快照或现有数据。 */
    suspend fun readArchive(input: InputStream): BackupReader.Archive = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        reader.read(input) { context.ensureActive() }
    }

    /**
     * 先读取/校验备份，成功后才生成恢复前快照；无效备份不会创建快照或轮换旧回滚点。
     * 本地源文件由 [preserve] 保护，不会在快照保留裁剪中被删掉。
     */
    suspend fun restoreWithPreRestoreSnapshot(
        open: suspend () -> InputStream,
        snapshotDir: File?,
        sourceFile: File? = null,
        options: MergeOptions = MergeOptions(),
    ): ImportResult = withContext(Dispatchers.IO) {
        val archive = try {
            readArchive(open())
        } catch (e: CancellationException) {
            throw e
        } catch (t: Exception) {
            B4Log.e("Backup", "备份文件校验失败", t)
            return@withContext ImportResult(error = t.message ?: "备份文件损坏")
        }
        var snapshotName: String? = null
        if (snapshotDir != null) {
            val snapshot = runPreRestore(snapshotDir, preserve = sourceFile)
            if (!snapshot.success) {
                return@withContext ImportResult(
                    error = "恢复前生成当前数据快照失败，已中止恢复（现有数据未改动）：${snapshot.error ?: "未知错误"}"
                )
            }
            snapshotName = File(snapshot.location).name
        }
        applyArchive(archive, options).copy(preRestoreBackup = snapshotName)
    }

    /** 先整体校验，任何格式错误都不动现有数据；写入失败时报告已完成的分段。 */
    suspend fun importArchive(input: InputStream, options: MergeOptions = MergeOptions()): ImportResult =
        withContext(Dispatchers.IO) {
            val archive = try {
                readArchive(input)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Exception) {
                B4Log.e("Backup", "备份文件校验失败", t)
                return@withContext ImportResult(error = t.message ?: "备份文件损坏")
            }
            applyArchive(archive, options)
        }

    /** 应用一份已经由 [readArchive] 校验过的备份，用于恢复前快照成功后不重复读源文件。 */
    suspend fun importPrepared(archive: BackupReader.Archive, options: MergeOptions = MergeOptions()): ImportResult =
        withContext(Dispatchers.IO) { applyArchive(archive, options) }

    private suspend fun applyArchive(archive: BackupReader.Archive, options: MergeOptions): ImportResult {
        val context = currentCoroutineContext()
        val data = archive.data
        val reports = ArrayList<MergeReport>(11)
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
                ?.let { return it }
        }
        providers.bookmarks?.let { section ->
            applySection("书签") { section.importItems(data.bookmarks, options) }?.let { return it }
        }
        providers.history?.let { section ->
            applySection("历史") { section.importItems(data.history, options) }?.let { return it }
        }
        providers.favorites?.let { section ->
            applySection("收藏") { section.importItems(data.favorites, options) }?.let { return it }
        }
        providers.scripts?.let { section ->
            applySection("脚本") { section.importItems(data.scripts, options) }?.let { return it }
        }
        // GM 值紧跟脚本：只写回本机仍存在的脚本（脚本段刚合并完），不复活已删除的脚本。
        providers.gmValues?.let { section ->
            applySection("GM 值") { section.importItems(data.gmValues, options) }?.let { return it }
        }
        providers.subscriptions?.let { section ->
            applySection("订阅") { section.importItems(data.subscriptions, options) }?.let { return it }
        }
        providers.whitelist?.let { section ->
            applySection("白名单") { section.importWhitelist(data.adblockWhitelist) }?.let { return it }
        }
        providers.homeShortcuts?.let { section ->
            applySection("快捷方式") { section.importItems(data.homeShortcuts, options) }?.let { return it }
        }
        providers.manualFilters?.let { section ->
            applySection("手动网址过滤") { section.importItems(data.manualFilters, options) }?.let { return it }
        }
        providers.cosmeticRules?.let { section ->
            applySection("元素隐藏规则") { section.importItems(data.cosmeticRules, options) }?.let { return it }
        }
        providers.siteConfigs?.let { section ->
            applySection("网站配置") { section.importItems(data.siteConfigs, options) }?.let { return it }
        }
        B4Log.d("Backup", "导入完成：${reports.joinToString { "${it.section}+${it.added}/~${it.updated}" }}")
        return ImportResult(merged = reports)
    }

    // ---------------------------------------------------------------- 保留策略

    /**
     * 先 PUT 到本次上传独占的临时名，再 MOVE 成最终名。
     *
     * 中断/超时只会在服务器上留下 `.part`，不会把半截 zip 当成「最新一份备份」——
     * 那份假成品既恢复不了，还会在保留策略里把真正可恢复的旧备份挤掉。
     * 服务器不支持 MOVE 时退回旧行为（直接 PUT 最终名），至少不丢这次备份。
     */
    private suspend fun uploadBackup(client: WebDavClient, remotePath: String, bytes: ByteArray) {
        val tempPath = "$remotePath.${java.util.UUID.randomUUID()}.part"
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
        client.put(remotePath, bytes)
    }

    private fun pruneLocal(
        dir: File,
        retention: Int,
        keep: File,
        preserve: File? = null,
        matcher: (String) -> Boolean = { candidate -> BackupPipeline.isBackupFileName(candidate) },
    ) {
        if (retention <= 0) return
        val files = dir.listFiles { f -> f.isFile && matcher(f.name) } ?: return
        // 只按文件名（本地时间）降序会在时钟回拨/跨时区时把刚写出的那份排到最后，
        // 于是它立刻被自己删掉、而 runBackup 已经报告 success。这里改成：
        // ① 排序键取「文件名里的时间」和 mtime 的较大者（见 [nameTimestamp]）；
        // ② 本次刚写出的 [keep] 直接排除在候选之外，最新一份永不删除（排序救不回来时靠这条）。
        // 本次写出的文件与正在被恢复的旧源文件都不能删；它们占用保留名额，不再向它们伸手。
        val protected = files.filter {
            it.absoluteFile == keep.absoluteFile || (preserve != null && it.absoluteFile == preserve.absoluteFile)
        }
        val remainingSlots = (retention - protected.size).coerceAtLeast(0)
        val protectedPaths = protected.mapTo(HashSet()) { it.absoluteFile }
        val ordered = files.sortedByDescending { maxOf(nameTimestamp(it.name), it.lastModified()) }
        ordered.asSequence()
            .filterNot { it.absoluteFile in protectedPaths }
            .drop(remainingSlots)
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
    private suspend fun pruneWebDav(
        client: WebDavClient,
        dir: String,
        retention: Int,
        keepPath: String,
        identity: String = "",
    ): Boolean? {
        if (retention <= 0) return null
        val entries = try {
            client.list(dir, 1)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            B4Log.w("Backup", "WebDAV 列表失败，跳过清理", e)
            return null
        }
        val files = entries.filter { !it.isDirectory && isBackupFileNameFor(it.name, identity) }
        // 列表可能尚未同步；确认新包存在之前，不得腾出保留位或删除旧包。
        if (files.none { matchesKeep(it, keepPath) }) return false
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
        return true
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

        /** 备份文件标识的最大长度（与设置页输入校验一致）。 */
        const val IDENT_MAX = 24

        /** 标识只保留字母/数字/横线/下划线：文件名里出现路径分隔符或空格会弄坏 WebDAV 路径。 */
        fun sanitizeIdentity(raw: String?): String =
            raw?.trim()?.filter { it.isLetterOrDigit() || it == '-' || it == '_' }?.take(IDENT_MAX).orEmpty()

        /** 某个标识对应的备份文件名前缀。 */
        fun prefixFor(identity: String): String {
            val id = sanitizeIdentity(identity)
            return if (id.isEmpty()) FILE_PREFIX else "$FILE_PREFIX$id-"
        }

        /**
         * 形如 `olfact-backup-<可选标识>-20261219-221500000.zip`。
         *
         * 标识字符类必须与 [sanitizeIdentity] / 设置页校验一致（`isLetterOrDigit` 放行 Unicode），
         * 否则中文等非 ASCII 标识生成的文件名不被认可：WebDAV 备份会被判「写入后未保留」而失败，
         * 本地保留策略也永远清不掉旧包。
         */
        private val BACKUP_FILENAME = Regex(
            """${FILE_PREFIX}(?:[\p{L}\p{N}_-]{1,$IDENT_MAX}-)?[0-9]{8}-[0-9]{6}([0-9]{3})?\.zip"""
        )
        /** 前缀之后必须紧跟的时间戳部分：`yyyyMMdd-HHmmssSSS.zip`（毫秒可省略）。 */
        private val BACKUP_TIMESTAMP_NAME = Regex("[0-9]{8}-[0-9]{6}(?:[0-9]{3})?\\.zip")
        private val PRE_RESTORE_FILENAME = Regex("${PRE_RESTORE_PREFIX}[0-9]{8}-[0-9]{6}([0-9]{3})?\\.zip")

        fun isBackupFileName(name: String): Boolean = BACKUP_FILENAME.matches(name)

        /**
         * 名是否属于指定标识的备份（标识为空 = 不带标识的旧格式/默认格式）。
         *
         * 前缀之后必须紧跟时间戳，按整名匹配：只用 startsWith 判断时，标识留空的前缀就是公共的
         * `olfact-backup-`，别的设备的 `olfact-backup-phone-...` 也会被当成本机备份——WebDAV
         * 保留策略会按保留数删掉它，恢复时也可能选错包覆盖本机设置。
         */
        fun isBackupFileNameFor(name: String, identity: String): Boolean {
            val prefix = prefixFor(identity)
            return isBackupFileName(name) &&
                name.startsWith(prefix) &&
                BACKUP_TIMESTAMP_NAME.matches(name.substring(prefix.length))
        }

        fun isPreRestoreFileName(name: String): Boolean = PRE_RESTORE_FILENAME.matches(name)

        /** 本地目录里的备份/快照（恢复列表用）。 */
        fun isAnyBackupFileName(name: String): Boolean =
            isBackupFileName(name) || isPreRestoreFileName(name)

        fun fileName(timestamp: Long, identity: String = ""): String =
            "${prefixFor(identity)}${timestampText(timestamp)}.zip"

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
            // 标识可含横线或本身就是八位数字，只认末尾时间；旧秒级格式补零。
            val body = TIMESTAMP_SUFFIX.find(name)?.groupValues?.get(1)?.padEnd(18, '0') ?: return 0L
            return runCatching { SimpleDateFormat("yyyyMMdd-HHmmssSSS", Locale.US).apply { isLenient = false }.parse(body)?.time ?: 0L }
                .getOrDefault(0L)
        }

        private val TIMESTAMP_SUFFIX = Regex("""-([0-9]{8}-[0-9]{6}(?:[0-9]{3})?)\.zip$""")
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
