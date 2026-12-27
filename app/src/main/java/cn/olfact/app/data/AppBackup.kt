package cn.olfact.app.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import cn.olfact.app.BuildConfig
import cn.olfact.core.backup.AutoBackupScheduler
import cn.olfact.core.backup.BackupData
import cn.olfact.core.backup.BackupExportPolicy
import cn.olfact.core.backup.BackupInterval
import cn.olfact.core.backup.BackupPipeline
import cn.olfact.core.backup.BackupPipelineSlot
import cn.olfact.core.backup.BackupProviders
import cn.olfact.core.backup.BackupReader
import cn.olfact.core.backup.BackupResult
import cn.olfact.core.backup.BackupRunner
import cn.olfact.core.backup.BackupRuntime
import cn.olfact.core.backup.BackupState
import cn.olfact.core.backup.BackupStateStore
import cn.olfact.core.backup.BackupTarget
import cn.olfact.core.backup.BookmarkRecord
import cn.olfact.core.backup.FavoriteRecord
import cn.olfact.core.backup.GmValueBackupSection
import cn.olfact.core.backup.HomeShortcutRecord
import cn.olfact.core.backup.HistoryRecord
import cn.olfact.core.backup.ImportResult
import cn.olfact.core.backup.ListSection
import cn.olfact.core.backup.MergeOptions
import cn.olfact.core.backup.MergeReport
import cn.olfact.core.backup.ScriptBackupSection
import cn.olfact.core.backup.SettingsSection
import cn.olfact.core.backup.SiteConfigRecord
import cn.olfact.core.backup.SubscriptionBackupSection
import cn.olfact.core.backup.WebDavClient
import cn.olfact.core.backup.WhitelistBackupSection
import cn.olfact.core.crypto.KeystoreCrypto
import cn.olfact.core.script.GmValueStore
import cn.olfact.core.storage.DataStoreSettingsRepository
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.io.File

/**
 * 备份门面：把 B4 的 [BackupPipeline] 真正接上 B1 的设置、app 的书签/历史、B4 的脚本与拦截配置。
 *
 * 之前这里是一份读 SharedPreferences 的旧实现 —— 设置迁到 DataStore 后它读到的永远是空表，
 * 属于「备份看起来成功、实际什么都没存」，本轮修掉。
 */
object AppBackup {

    private const val DIR_NAME = "backups"
    private const val WEBDAV_SUBDIR = "olfact"
    private val anonymousConfirmed = cn.olfact.core.api.SettingsKey("backup.anonymous_confirmed", false)

    /** APP-P1-03：密码缺失时暂停自动备份的原因文案（备份页 Toast 与状态行共用）。 */
    const val WEBDAV_PASSWORD_PAUSED_REASON = BackupAutoPolicy.MISSING_WEBDAV_PASSWORD

    private val scope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )

    private val pipelineSlot = BackupPipelineSlot<BackupPipeline>()
    private val pipeline: BackupPipeline? get() = pipelineSlot.current()
    private var sideEffectsStarted = false

    @Volatile
    private var localDir: File? = null

    @Volatile
    private var stateStore: BackupStateStore? = null

    private var appContext: Context? = null

    /** 某个可选数据段缺失时的降级原因（备份仍能跑，只是少一段）；null 表示完整。 */
    @Volatile
    private var degraded: String? = null

    /**
     * 备份/导出/WebDAV 测试/预览/恢复/定时备份共用的应用级互斥门。
     *
     * 以前备份类操作和恢复各自一个标志，互相看不见；恢复优先、备份照跑，会互相踩数据。
     * 现在所有长操作都先 compareAndSet 这道门，同一时刻只允许一个。
     */
    private val operationGate = java.util.concurrent.atomic.AtomicBoolean(false)

    /** 仅用于界面显示「正在恢复」，互斥由 [operationGate] 负责。 */
    private val restoring = java.util.concurrent.atomic.AtomicBoolean(false)

    fun isBusy(): Boolean = operationGate.get()

    @Synchronized
    fun install(context: Context) {
        val app = context.applicationContext
        appContext = app

        val dir = File(app.filesDir, DIR_NAME).also { it.mkdirs() }
        localDir = dir

        val settings = AppSettings.repo as? DataStoreSettingsRepository
        // 脚本/拦截是可选数据段：模块初始化失败时只少导出一段，不能因此让整条备份链停摆。
        // （之前这里用 checkNotNull，异常被 BackendInstall 吞成一条日志，用户看到的是"还没有备份过"。）
        val scriptStore = ModuleBackends.scriptStore
        // 与 BackendInstall 里 GM 桥/脚本清理使用同一目录；GmValueStore 按目录共享缓存，
        // 这里另建实例也能读到同一份值，恢复写回对页面立即生效。
        val gmStore = GmValueStore(File(app.filesDir, "gm"))
        val adblock = ModuleBackends.adBlockManager
        val store = stateStore ?: BackupStateStore(File(app.filesDir, "backup-state.json")).also {
            stateStore = it
        }
        val missing = buildSet {
            if (settings == null) add("设置")
            if (scriptStore == null) add("脚本")
            if (adblock == null) add("拦截/订阅/白名单/手动规则/元素隐藏")
        }

        val installed = pipelineSlot.getOrBuild(missing) {
            BackupPipeline(
                workDir = File(app.cacheDir, "backup-work"),
                providers = BackupProviders(
                    settings = settings?.let { SettingsSectionImpl(it) },
                    bookmarks = BookmarkSection(app),
                    history = HistorySection(app),
                    favorites = FavoriteSection(app),
                    scripts = scriptStore?.let { ScriptBackupSection(it) },
                    subscriptions = adblock?.subscriptionBackupSection(),
                    whitelist = adblock?.whitelistBackupSection(),
                    // v5 新增四段：都是用户手工积累、无法从订阅/云端重建的数据。
                    homeShortcuts = HomeShortcutSection(app),
                    manualFilters = adblock?.manualFilterBackupSection(),
                    cosmeticRules = adblock?.cosmeticRuleBackupSection(),
                    siteConfigs = SiteConfigSection(app),
                    // v6：UserScript 的 GM 值；随脚本段恢复，只写回仍存在的脚本。
                    gmValues = scriptStore?.let { GmValueBackupSection(it, gmStore) }
                ),
                targetProvider = { target(app, dir) },
                stateStore = store,
                appVersion = BuildConfig.VERSION_NAME,
                // 备份文件标识：多设备共用同一 WebDAV 目录时互不覆盖（docs/refs/12）。
                identity = { AppSettings.get(K.BACKUP_IDENT) },
                periodicTargetProvider = { target(app, dir, periodic = true) }
            )
        }
        // 相同缺失集合下的并发/重复调用复用现有流水线；只有原先缺失的依赖现已可用时才重建。
        if (!installed.rebuilt) return
        degraded = missing.takeIf { it.isNotEmpty() }?.let {
            "以下模块未就绪，本次备份会缺少对应数据段：${it.joinToString("、")}"
        }
        // AutoBackupWorker 通过这个全局点拿执行器；委托到带互斥门的入口，避免绕过备份门。
        BackupRuntime.runner = object : BackupRunner {
            override suspend fun run(trigger: String): BackupResult = runScheduled(trigger)
        }

        // WorkManager 首次 getInstance 要建库，别放在 Application.onCreate 里等它
        if (!sideEffectsStarted) {
            sideEffectsStarted = true
            scope.launch {
                try {
                    WebDavSecret.migrateLegacy()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("AppBackup", "旧 WebDAV 密码迁移失败，保留原值等待重试", e)
                }
                syncSchedule(app)
            }
        }
    }

    fun setAutoInterval(context: Context, interval: String) {
        AppSettings.set(anonymousConfirmed, interval != "off" && AppSettings.get(K.BACKUP_WEBDAV_URL).isNotBlank() &&
            AppSettings.get(K.BACKUP_WEBDAV_USER).isBlank())
        AppSettings.set(K.BACKUP_AUTO, interval)
        syncSchedule(context)
    }

    fun pauseReason() = if (AppSettings.get(K.BACKUP_WEBDAV_USER).isBlank())
        BackupAutoPolicy.CONFIRM_ANONYMOUS else WEBDAV_PASSWORD_PAUSED_REASON

    /**
     * 「自动备份」四个档位 → WorkManager 周期任务（12 小时档对应原版 WebDAV 的「12小时」）。
     *
     * APP-P1-03：地址在但密码为空（新设备恢复、Keystore 重置后）时**不排程**。
     * 否则每次定时任务都失败，且用户只会在备份页看到一行 lastError，以为自动备份在跑。
     */
    fun syncSchedule(context: Context) {
        val url = AppSettings.get(K.BACKUP_WEBDAV_URL).trim()
        val interval = when (AppSettings.get(K.BACKUP_AUTO)) {
            "twelve" -> BackupInterval.H12
            "daily" -> BackupInterval.H24
            "weekly" -> BackupInterval.WEEK
            else -> null
        }
        runCatching {
            val scheduler = AutoBackupScheduler(context.applicationContext)
            if (BackupAutoPolicy.shouldPause(
                    auto = AppSettings.get(K.BACKUP_AUTO),
                    url = url,
                    password = WebDavSecret.decode(AppSettings.get(K.BACKUP_WEBDAV_PASS)),
                    username = AppSettings.get(K.BACKUP_WEBDAV_USER),
                    anonymousConfirmed = AppSettings.get(anonymousConfirmed)
                )
            ) {
                scheduler.cancel()
                recordAutoBackupPaused()
                return@runCatching
            }
            if (interval != null) {
                scheduler.schedule(interval, requireNetwork = url.isNotBlank())
            } else scheduler.cancel()
        }
    }

    /**
     * 暂停自动备份并把原因写进备份状态（备份页「上次结果」直接显示）。
     * 只在命中 [BackupAutoPolicy] 时调用；重复调用无害。
     */
    private fun recordAutoBackupPaused() {
        AppSettings.set(K.BACKUP_AUTO, "off")
        val reason = pauseReason()
        AppLog.w("backup", reason)
        stateStore?.let { store ->
            runCatching { store.save(store.load().copy(lastError = reason)) }
        }
    }

    /**
     * 备份页打开时兜底重试一次安装：BackendInstall 里的首次安装失败会被吞成日志，
     * 页面至少要能自己再试一次并明确告诉用户原因，而不是显示"还没有备份过"。
     */
    fun ensureInstalled(context: Context): Boolean {
        // 即使已有流水线也再走一次：上次可能因冷启动模块未装完而降级，此时可原地重建自愈。
        runCatching { install(context) }
            .onFailure { android.util.Log.w("AppBackup", "备份初始化重试失败", it) }
        return pipeline != null
    }

    /** 备份链的降级原因（可选数据段缺失）；null 表示各段齐全。 */
    fun degradedReason(): String? = degraded

    fun isRestoring(): Boolean = restoring.get()

    suspend fun backupNow(trigger: String = "manual"): BackupResult {
        if (!operationGate.compareAndSet(false, true)) {
            return BackupResult(success = false, trigger = trigger, error = BackupRuntime.BUSY_ERROR)
        }
        return try {
            backupNowLocked(trigger)
        } finally {
            operationGate.set(false)
        }
    }

    /**
     * 定时/Worker 触发的备份入口：与页面的备份、恢复共用同一互斥门。
     * 门被占用时返回失败结果，Worker 据此跳过本次而不是重试风暴。
     */
    suspend fun runScheduled(trigger: String): BackupResult {
        if (!operationGate.compareAndSet(false, true)) {
            return BackupResult(success = false, trigger = trigger, error = BackupRuntime.BUSY_ERROR)
        }
        return try {
            backupNowLocked(trigger)
        } finally {
            operationGate.set(false)
        }
    }

    /** 调用方已持有 [operationGate] 时执行的备份本体。 */
    private suspend fun backupNowLocked(trigger: String): BackupResult {
        val runner = pipeline ?: return BackupResult(success = false, error = "备份模块未初始化，请重启应用后重试", trigger = trigger)
        WebDavSecret.migrateLegacy()
        val result = runner.run(trigger)
        if (result.success) {
            AppSettings.set(K.BACKUP_LAST_AT, result.at)
            // 成功但缺段：把降级原因落到 lastError，备份页与日志都能看到"这次备份不完整"。
            degraded?.let { reason ->
                stateStore?.let { store -> store.save(store.load().copy(lastError = reason)) }
            }
        }
        return result
    }

    /**
     * 备份/导出/WebDAV 等长操作的应用级执行器：页面离开不取消，结果回主线程。
     *
     * @param operation 在应用级 IO scope 执行；抛出异常时通过 `onDone(null, error)` 回传。
     * @return null 表示已有一个长操作在跑（调用方提示稍候即可）。
     */
    private fun <T> runDetached(operation: suspend () -> T, onDone: (T?, Throwable?) -> Unit): kotlinx.coroutines.Job? {
        if (!operationGate.compareAndSet(false, true)) return null
        return scope.launch {
            var result: T? = null
            var error: Throwable? = null
            try {
                result = operation()
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (t: Throwable) {
                error = t
            } finally {
                operationGate.set(false)
            }
            withContext(Dispatchers.Main) { onDone(result, error) }
        }
    }

    /** 「立即备份」：应用级执行，页面销毁不取消。 */
    fun backupInBackground(
        trigger: String = "manual",
        onDone: (BackupResult?, Throwable?) -> Unit
    ): kotlinx.coroutines.Job? = runDetached({ backupNowLocked(trigger) }, onDone)

    /** 导出本地 ZIP 到 SAF：失败路径只删除本次新建的空文档（见 [BackupExportPolicy]）。 */
    fun exportLocalInBackground(
        context: Context,
        uri: Uri,
        onDone: (Throwable?) -> Unit
    ): kotlinx.coroutines.Job? = runDetached(
        operation = { exportLocal(context, uri) },
        onDone = { _, error -> onDone(error) },
    )

    /** 测试 WebDAV 连接：慢/超时也不随设置页销毁而取消。 */
    fun testRemoteInBackground(onDone: (Boolean?, Throwable?) -> Unit): kotlinx.coroutines.Job? =
        runDetached({ testRemote() }, onDone)

    /** 拉取 WebDAV 最近备份条目（列表本身可能是网络请求）。 */
    fun latestRemoteInBackground(
        onDone: (cn.olfact.core.backup.DavEntry?, Throwable?) -> Unit
    ): kotlinx.coroutines.Job? = runDetached({ latestRemote() }, onDone)

    /** 读取本地备份摘要（解压在 IO，页面离开也跑完）。 */
    fun previewInBackground(
        file: File,
        onDone: (BackupData?, Throwable?) -> Unit
    ): kotlinx.coroutines.Job? = runDetached({ preview(file) }, onDone)

    /**
     * 直接调用的恢复入口同样走互斥门：门被占用时返回带错误的结果，不抛异常。
     */
    private suspend fun restoreGuarded(open: suspend () -> ImportResult): ImportResult {
        if (!operationGate.compareAndSet(false, true)) {
            return ImportResult(error = BackupRuntime.BUSY_ERROR)
        }
        restoring.set(true)
        return try {
            open()
        } finally {
            restoring.set(false)
            operationGate.set(false)
        }
    }

    suspend fun restore(file: File): ImportResult =
        restoreGuarded { restoreArchive(sourceFile = file) { file.inputStream() } }

    /** SAF 的一次性读授权足够完成本次恢复；不保存 URI，不申请整盘存储权限。 */
    suspend fun restore(context: Context, uri: Uri): ImportResult = restoreGuarded {
        restoreArchive {
            context.applicationContext.contentResolver.openInputStream(uri)
                ?: throw IOException("无法读取所选 ZIP，请重新选择文件")
        }
    }

    /**
     * 恢复移出页面（View）生命周期：用应用级 [scope] 执行，用户按返回/切页也不会取消，
     * 结果回调到主线程。之前挂在 `viewLifecycleOwner.lifecycleScope` 上，取消路径静默，
     * 用户不知道恢复是"没做"还是"做了一半"。
     *
     * @param onDone 主线程回调；[error] 非 null 时表示恢复失败/中断。
     */
    fun restoreInBackground(
        open: suspend () -> java.io.InputStream,
        sourceFile: File? = null,
        onDone: (result: ImportResult?, error: Throwable?) -> Unit
    ): kotlinx.coroutines.Job? {
        if (!operationGate.compareAndSet(false, true)) return null
        restoring.set(true)
        return scope.launch {
            var result: ImportResult? = null
            var error: Throwable? = null
            try {
                result = restoreArchive(sourceFile = sourceFile, open = open)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                error = t
            } finally {
                restoring.set(false)
                operationGate.set(false)
            }
            withContext(Dispatchers.Main) { onDone(result, error) }
        }
    }

    /** 始终先生成本地备份，再以固定缓冲区流式导出；WebDAV 配置不影响此入口。 */
    suspend fun exportLocal(context: Context, uri: Uri) = withContext(Dispatchers.IO) {
        val resolver = context.applicationContext.contentResolver
        // 写入前记录目标是否为空文档：部分文件管理器允许「覆盖已有文件」，失败时无脑
        // deleteDocument 会把用户旧的备份一起删掉（审计 🔵-3）。只有确认是空文档才删。
        val sizeBeforeWrite = documentSize(resolver, uri)
        var complete = false
        try {
            val runner = checkNotNull(pipeline) { "备份未初始化" }
            val dir = checkNotNull(localDir) { "本地备份目录未初始化" }
            val result = runner.runLocal(dir, "manual-export")
            if (!result.success) throw IOException(result.error ?: "生成本地备份失败")
            currentCoroutineContext().ensureActive()
            File(result.location).inputStream().use { input ->
                (resolver.openOutputStream(uri, "wt") ?: throw IOException("无法写入所选位置")).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                    output.flush()
                }
            }
            currentCoroutineContext().ensureActive()
            complete = true
        } finally {
            // 只删「本次真正新建/原本为空」的目标；完整本地副本仍然保留。
            if (!complete && BackupExportPolicy.shouldDeleteAfterFailure(sizeBeforeWrite)) {
                runCatching { DocumentsContract.deleteDocument(resolver, uri) }
            }
        }
    }

    /** SAF 文档写入前尺寸；查询失败/不支持返回 null（保守：失败后不删）。 */
    private fun documentSize(resolver: android.content.ContentResolver, uri: Uri): Long? = runCatching {
        resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
        }
    }.getOrNull()

    suspend fun latestRemote(): cn.olfact.core.backup.DavEntry? {
        val identity = AppSettings.get(K.BACKUP_IDENT)
        return remoteClient()
            .list(WEBDAV_SUBDIR)
            // 只看「本设备标识」的备份：同一目录里别的设备/用途的备份不该被当成"最近备份"恢复。
            .filter { !it.isDirectory && BackupPipeline.isBackupFileNameFor(it.name, identity) }
            .maxByOrNull { it.name }
    }

    suspend fun restoreRemote(entry: cn.olfact.core.backup.DavEntry): ImportResult =
        restoreGuarded { restoreArchive { openRemote(entry) } }

    /** 打开 WebDAV 备份的输入流（恢复用；调用方负责 use/关闭）。 */
    suspend fun openRemote(entry: cn.olfact.core.backup.DavEntry): java.io.InputStream {
        require(!entry.isDirectory && BackupPipeline.isBackupFileName(entry.name)) { "无效的备份文件" }
        return remoteClient().get("$WEBDAV_SUBDIR/${entry.name}").inputStream()
    }

    suspend fun testRemote(): Boolean = remoteClient().test()

    private suspend fun restoreArchive(
        sourceFile: File? = null,
        open: suspend () -> java.io.InputStream,
    ): ImportResult {
        val p = pipeline ?: return ImportResult(error = "备份模块未初始化，请重启应用后重试")
        // 流水线先读取并完整校验备份，成功后才生成恢复前快照；无效源不会轮换旧回滚点。
        // 本地恢复额外保护源文件：快照裁剪时不能把用户刚选中、即将读取的旧快照删掉。
        var result = p.restoreWithPreRestoreSnapshot(
            open = open,
            snapshotDir = localDir,
            sourceFile = sourceFile,
            options = MergeOptions(overwriteSettings = true),
        )
        // APP-P1-03：备份里的「自动备份开 + WebDAV 地址」会跟着 settings 一起回来，但密码永远不随备份迁移
        // （Keystore 密文绑定原安装）。新设备上密码必然为空，照旧排程只会每次静默失败。
        // 这里暂停自动备份，并在恢复结果里追加一条 "backup" 报告，让 UI 明确提示重新输入密码。
        if (result.merged.any { it.section == "settings" } && BackupAutoPolicy.shouldPause(
                auto = AppSettings.get(K.BACKUP_AUTO),
                url = AppSettings.get(K.BACKUP_WEBDAV_URL),
                password = WebDavSecret.decode(AppSettings.get(K.BACKUP_WEBDAV_PASS)),
                username = AppSettings.get(K.BACKUP_WEBDAV_USER)
            )
        ) {
            recordAutoBackupPaused()
            result = result.copy(merged = result.merged + MergeReport("backup", skipped = 1))
        }
        // 脚本/订阅/白名单/手动规则/元素规则恢复后让内存态跟上（否则界面还是旧的，注入也不生效）。
        // 手动规则与元素规则写的是文件，必须 reload() 重读四份 store；其余走 refresh() 足够。
        val restoredManualRules = result.merged.any {
            it.changed > 0 && (it.section == "manualFilters" || it.section == "cosmeticRules")
        }
        ModuleBackends.adBlockManager?.let { manager ->
            runCatching {
                if (restoredManualRules) manager.reload() else manager.refresh()
            }
        }
        // 站点配置是独立 DataStore（olfact_sites）：导入已写回缓存，这里再显式 load 一次对齐磁盘，
        // 并让已打开的页面在下次回到前台时重新应用站点规则。
        if (result.merged.any { it.section == "siteConfigs" && it.changed > 0 }) {
            appContext?.let { app ->
                runCatching { cn.olfact.web.browser.SiteConfigStore.get(app).load() }
            }
            RuntimeFlags.reloadPagesOnResume = true
        }
        if (result.merged.any { it.section == "settings" }) {
            ModuleBackends.adBlockManager?.setEnabled(AppSettings.get(K.AD_ENABLED))
            (cn.olfact.core.api.OlfactServices.doh as? DohAdapter)?.let { doh ->
                doh.applySettingsAsync().await()
            }
            appContext?.let(::syncSchedule)
            RuntimeFlags.reloadPagesOnResume = true
        }
        return result
    }

    /** 最近一份「正常」备份（不含恢复前快照）。 */
    fun latestLocal(): File? =
        localFiles().firstOrNull { BackupPipeline.isBackupFileName(it.name) }

    /**
     * 本地备份目录里的全部 zip（正常备份 + 恢复前快照），按修改时间从新到旧。
     * 恢复前快照用独立前缀 `olfact-prerestore-`，界面要加标签区分（审计 🔵-1）。
     */
    fun localFiles(): List<File> =
        localDir?.listFiles { f -> f.isFile && BackupPipeline.isAnyBackupFileName(f.name) }
            ?.sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })
            .orEmpty()

    /** 是否是恢复前快照（恢复列表里加「恢复前快照」标签）。 */
    fun isPreRestoreSnapshot(file: File): Boolean =
        BackupPipeline.isPreRestoreFileName(file.name)

    fun state(): BackupState? = stateStore?.load()

    /** 只读预览：给「恢复前确认」显示份数。 */
    fun preview(file: File): BackupData? = runCatching {
        file.inputStream().use { BackupReader().read(it).data }
    }.getOrNull()

    // ------------------------------------------------------------------ 数据段

    private class SettingsSectionImpl(
        private val repo: DataStoreSettingsRepository
    ) : SettingsSection {

        /**
         * 不属于「可迁移设置」的键：密码/匿名确认是老语义；另外三个是设备绑定值——
         * 备份文件标识（多设备共用 WebDAV 目录时区分设备）、SAF 转存授权、壁纸本机绝对路径。
         * 导出不写、导入也忽略，避免把另一台设备的值落到本机。
         */
        private val excludedKeys: Set<String> = setOf(
            K.BACKUP_WEBDAV_PASS.name,
            anonymousConfirmed.name,
            K.BACKUP_IDENT.name,
            K.DL_TRANSFER_TREE_URI.name,
            K.HOME_WALLPAPER_PATH.name,
        )

        override fun exportSettings(): Map<String, String> =
            repo.exportMap() - excludedKeys

        override suspend fun importSettings(values: Map<String, String>, overwrite: Boolean): MergeReport {
            // Keystore ciphertext is tied to its original installation; never replace this device's credential.
            val portable = values - excludedKeys
            val written = WebDavSecret.credentialLock.withLock {
                // 同一地址恢复也不能借用本机上一次匿名授权；和新排程一起原子写入。
                val imported = if (overwrite) portable + (anonymousConfirmed.name to "b:false") else portable
                val count = repo.importMap(imported, overwrite, clearOnChange = clearPasswordOnTargetChange)
                if (overwrite) (count - 1).coerceAtLeast(0) else count
            }
            // importMap 直写 DataStore，绕过了 AppSettings.set 的派生钩子：恢复的日志级别
            // 必须立刻同步到 AppLog 的采集阈值，否则要重启才生效（发版复核）。
            if (written > 0 && portable.containsKey(K.LOG_LEVEL.name)) {
                runCatching { AppLog.setThreshold(AppLog.fromSetting(AppSettings.get(K.LOG_LEVEL))) }
            }
            // 被排除的键（密码/匿名确认/设备绑定值）计入 skipped，保持 added+skipped == 原 values.size。
            return MergeReport("settings", added = written, updated = 0, skipped = values.size - written)
        }
    }

    private class BookmarkSection(private val context: Context) : ListSection<BookmarkRecord> {
        override fun exportItems(): List<BookmarkRecord> = BookmarkStore.all().map {
            BookmarkRecord(
                id = it.id.toString(),
                title = it.title,
                url = it.url,
                folderId = it.folder,
                createdAt = it.createdAt,
                icon = it.icon
            )
        }

        override fun importItems(items: List<BookmarkRecord>, options: MergeOptions): MergeReport {
            val imported = BookmarkStore.importAll(
                context,
                items.map {
                    Bookmark(
                        id = it.id.toLongOrNull() ?: 0L,
                        title = it.title,
                        url = it.url,
                        folder = it.folderId ?: "默认",
                        createdAt = it.createdAt,
                        icon = it.icon
                    )
                }.filter { it.url.isNotBlank() }
            )
            return MergeReport("bookmarks", imported, 0, items.size - imported)
        }
    }

    private class HistorySection(private val context: Context) : ListSection<HistoryRecord> {
        override fun exportItems(): List<HistoryRecord> = HistoryStore.items.map {
            HistoryRecord(id = it.url, title = it.title, url = it.url, visitedAt = it.visitedAt)
        }

        override fun importItems(items: List<HistoryRecord>, options: MergeOptions): MergeReport {
            val now = System.currentTimeMillis()
            val imported = HistoryStore.importAll(
                context,
                items.map {
                    HistoryEntry(
                        title = it.title,
                        url = it.url,
                        visitedAt = it.visitedAt.takeIf { at -> at > 0 } ?: now
                    )
                }
            )
            return MergeReport("history", imported, 0, items.size - imported)
        }
    }

    private class FavoriteSection(private val context: Context) : ListSection<FavoriteRecord> {
        override fun exportItems(): List<FavoriteRecord> = FavoriteStore.items.map {
            FavoriteRecord(
                id = it.id.toString(), title = it.title, url = it.url, createdAt = it.at,
                sourcePage = it.sourcePage, mediaType = it.mediaType, mimeType = it.mimeType
            )
        }

        override fun importItems(items: List<FavoriteRecord>, options: MergeOptions): MergeReport {
            val imported = FavoriteStore.importAll(
                context,
                items.map {
                    FavoriteStore.Favorite(
                        id = it.id.toLongOrNull() ?: 0L,
                        title = it.title,
                        url = it.url,
                        at = it.createdAt,
                        sourcePage = it.sourcePage,
                        mediaType = it.mediaType,
                        mimeType = it.mimeType
                    )
                }
            )
            return MergeReport("favorites", imported, 0, items.size - imported)
        }
    }

    /** v5：首页自定义快捷方式（`filesDir/home_shortcuts.json`），按 id 合并、缺失保留。 */
    private class HomeShortcutSection(private val context: Context) : ListSection<HomeShortcutRecord> {
        override fun exportItems(): List<HomeShortcutRecord> =
            HomeShortcutStore.all(context).map {
                HomeShortcutRecord(id = it.id, name = it.name, url = it.url, icon = it.icon, type = it.type)
            }

        override fun importItems(items: List<HomeShortcutRecord>, options: MergeOptions): MergeReport =
            HomeShortcutStore.importAll(
                context,
                items.map {
                    cn.olfact.core.home.HomeShortcut(
                        id = it.id,
                        name = it.name,
                        url = it.url,
                        icon = it.icon,
                        type = it.type
                    )
                },
                preferIncoming = options.preferIncoming
            )
    }

    /** v5：按域名网站配置（独立 DataStore `olfact_sites`），按 host 合并、缺失保留。 */
    private class SiteConfigSection(private val context: Context) : ListSection<SiteConfigRecord> {
        override fun exportItems(): List<SiteConfigRecord> =
            cn.olfact.web.browser.SiteConfigStore.get(context).exportForBackup()

        override fun importItems(items: List<SiteConfigRecord>, options: MergeOptions): MergeReport =
            cn.olfact.web.browser.SiteConfigStore.get(context)
                .importForBackup(items, preferIncoming = options.preferIncoming)
    }

    // ------------------------------------------------------------------ 投递目标

    private fun target(app: Context, dir: File, periodic: Boolean = false): BackupTarget {
        val client = configuredRemoteClient(periodic) ?: return BackupTarget.Local(dir)
        return BackupTarget.WebDav(client, dir = WEBDAV_SUBDIR)
    }

    private suspend fun remoteClient(): WebDavClient {
        WebDavSecret.migrateLegacy()
        return requireNotNull(configuredRemoteClient()) { "请先配置 WebDAV 地址" }
    }

    private fun configuredRemoteClient(periodic: Boolean = false): WebDavClient? {
        val settings = (AppSettings.repo as? DataStoreSettingsRepository)?.exportMap().orEmpty()
        fun read(key: cn.olfact.core.api.SettingsKey<String>) = settings[key.name]?.removePrefix("s:").orEmpty()
        // WorkManager 取消是异步的，旧任务也必须按构造客户端的同一份设置快照复核。
        if (periodic) check(read(K.BACKUP_AUTO) in setOf("twelve", "daily", "weekly")) { "自动备份已关闭" }
        val url = read(K.BACKUP_WEBDAV_URL).trim().takeIf { it.isNotEmpty() } ?: return null
        val user = read(K.BACKUP_WEBDAV_USER)
        val password = WebDavSecret.decode(read(K.BACKUP_WEBDAV_PASS))
        if (periodic) check(!BackupAutoPolicy.shouldPause(read(K.BACKUP_AUTO), url, password, user,
            settings[anonymousConfirmed.name] == "b:true")) { pauseReason() }
        return WebDavClient(url, user.ifBlank { null }, password)
    }

    suspend fun setRemoteTarget(key: cn.olfact.core.api.SettingsKey<String>, value: String) {
        require(key == K.BACKUP_WEBDAV_URL || key == K.BACKUP_WEBDAV_USER)
        val repo = checkNotNull(AppSettings.repo as? DataStoreSettingsRepository) { "设置尚未就绪" }
        WebDavSecret.credentialLock.withLock {
            repo.importMap(mapOf(key.name to "s:$value"), overwrite = true, clearOnChange = clearPasswordOnTargetChange)
        }
        appContext?.let(::syncSchedule)
    }

    private val clearPasswordOnTargetChange = listOf(K.BACKUP_WEBDAV_URL, K.BACKUP_WEBDAV_USER)
        .associate { it.name to setOf(K.BACKUP_WEBDAV_PASS.name, anonymousConfirmed.name) }
}

/**
 * WebDAV 密码：落盘前用 Keystore AES-GCM 加密（原来存在 DataStore 里是明文）。
 *
 * 兼容旧数据：读出来不是 `enc:` 前缀时当作明文，读取成功后自动改写为密文。
 */
object WebDavSecret {

    private const val PREFIX = "enc:"
    internal val credentialLock = Mutex()

    /** 在 IO 中加密成功后才提交；与用户修改目标/密码互斥，避免迁移覆盖新凭据。 */
    suspend fun migrateLegacy() = withContext(Dispatchers.IO) {
        credentialLock.withLock {
            val repo = AppSettings.repo as? DataStoreSettingsRepository ?: return@withLock
            val raw = repo.get(K.BACKUP_WEBDAV_PASS)
            if (raw.isBlank() || raw.startsWith(PREFIX)) return@withLock
            val encrypted = PREFIX + KeystoreCrypto.encryptString(raw)
            repo.importMap(mapOf(K.BACKUP_WEBDAV_PASS.name to "s:$encrypted"), overwrite = true)
        }
    }

    suspend fun write(plain: String) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        credentialLock.withLock {
            val repo = checkNotNull(AppSettings.repo as? DataStoreSettingsRepository) { "设置尚未就绪" }
            val encoded = if (plain.isEmpty()) "" else PREFIX + KeystoreCrypto.encryptString(plain)
            repo.importMap(mapOf(K.BACKUP_WEBDAV_PASS.name to "s:$encoded"), overwrite = true)
            Unit
        }
    }

    /** Read legacy plaintext for compatibility. New passwords are only written after encryption succeeds. */
    fun decode(raw: String): String? {
        if (raw.isBlank()) return null
        if (!raw.startsWith(PREFIX)) return raw
        return runCatching { KeystoreCrypto.decryptString(raw.removePrefix(PREFIX)) }.getOrNull()
    }

    fun masked(): String = if (AppSettings.get(K.BACKUP_WEBDAV_PASS).isBlank()) "未配置" else "••••••"
}
