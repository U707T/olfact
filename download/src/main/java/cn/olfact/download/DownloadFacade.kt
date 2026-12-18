package cn.olfact.download

import android.content.Context
import android.net.Uri
import cn.olfact.download.cleanup.ApkCleanup
import cn.olfact.download.external.ExternalDownloaders
import cn.olfact.download.notify.DownloadNotifier
import cn.olfact.download.notify.DownloadTips
import cn.olfact.download.queue.DownloadQueue
import cn.olfact.download.queue.DownloadWorker
import cn.olfact.download.queue.JsonDownloadStore
import cn.olfact.download.transfer.PublicTransfer
import java.io.File

/**
 * download 模块对外唯一入口。
 * app 侧只需：
 * ```
 * val facade = DownloadFacade.get(context).apply { contentActivity = DownloadListActivity::class.java }
 * facade.enqueue(DownloadSpec(url = ..., fileName = ...))
 * ```
 */
class DownloadFacade private constructor(private val appContext: Context) {

    val settings = DownloadSettings(appContext)

    init {
        // 「安装包自动清理」需要常驻监听安装完成广播；顺便清掉上次进程遗留的失效登记。
        runCatching { ApkCleanup.install(appContext) }
        runCatching { ApkCleanup.pruneMissing(appContext) }
    }

    @Volatile
    private var notifier: DownloadNotifier = DownloadNotifier(appContext, null)

    /** 下载列表 Activity（由 app 注入）。改了之后新通知才会带跳转。 */
    var contentActivity: Class<*>? = null
        set(value) {
            field = value
            notifier = DownloadNotifier(appContext, value)
        }

    private val store = JsonDownloadStore(File(appContext.filesDir, "download/queue.json"))

    val queue: DownloadQueue = DownloadQueue(
        context = appContext,
        store = store,
        configProvider = { settings.snapshot() },
        notifierProvider = { notifier },
        // 队列不持久化 Cookie（见 DownloadRecordCodec）：续传前按 URL 从 WebView 现取。
        cookieProvider = { url ->
            runCatching { android.webkit.CookieManager.getInstance().getCookie(url) }.getOrNull()
        },
        // 完成后的应用层收尾（转存 / 安装包清理 / 强提示 Toast）：
        // 依赖 ContentResolver、Toast 与系统广播，放在这里而不是队列里，纯 JVM 队列测试就不用替身。
        postProcessor = { record, config -> postProcess(record, config) },
    )

    fun enqueue(spec: DownloadSpec, engine: DownloadEngine? = null): DownloadRecord {
        val record = queue.enqueue(spec, engine)
        // 只交给 WorkManager：约束（仅 WiFi / 充电）由它保证，不能在这里 kick 绕过。
        // WorkManager 起不来（未初始化 / 被 ROM 禁用）时才退回前台队列，否则任务会一直排队。
        val scheduled = DownloadWorker.schedule(appContext, settings.snapshot())
        if (!scheduled) scheduleFallback()
        return record
    }

    /** 当前「自定义下载器」档位（原版 17 第一行）。 */
    fun downloaderKind(): DownloaderKind = DownloadPolicy.parseKind(settings.downloader)

    /**
     * 按 `dl.downloader = external` 把一次下载交给外部应用。
     * @return 实际委派的包名；null = 没有可用外部下载器（调用方回退内置并提示）
     */
    fun dispatchExternal(spec: DownloadSpec): String? =
        ExternalDownloaders.dispatch(appContext, spec, settings.externalPackage)

    /** 外部下载器展示名（界面提示「已交给 ADM」用），避免 app 层直接依赖 external 包。 */
    fun externalLabel(packageName: String): String = ExternalDownloaders.labelOf(packageName)

    /**
     * 下载成功的收尾动作（都不改变任务状态，失败只提示）：
     * - 「下载完成强提示」：前台 Toast（后台时有高优先级通知兜底，见 DownloadNotifier）；
     * - 「安装包自动清理」：先登记，等系统安装完成再删；
     * - 「自动转存公开目录」：SAF 目录优先，MediaStore 兜底。
     */
    private fun postProcess(record: DownloadRecord, config: DownloadConfig) {
        if (record.status != DownloadStatus.COMPLETED) return
        if (config.strongTip) {
            DownloadTips.toast(appContext, "下载完成：${record.spec.fileName.ifBlank { "文件已保存" }}")
        }
        val path = record.filePath ?: return
        val file = DownloadPaths.resolveExisting(appContext, path) ?: return
        if (!file.isFile) return
        if (config.apkCleanup && DownloadPolicy.isApk(record.spec.fileName, record.spec.mimeType)) {
            ApkCleanup.record(appContext, file.absolutePath, record.spec.fileName, record.spec.mimeType)
        }
        if (!config.transferPublic) return
        if (config.transferTreeUri.isBlank()) {
            DownloadTips.toast(appContext, "已开启「自动转存公开目录」，但还没有选择目录（设置 - 下载相关）")
            return
        }
        val displayName = record.spec.fileName.ifBlank { file.name }
        try {
            val result = if (config.transferTreeUri.startsWith("content://")) {
                PublicTransfer.copyToTree(
                    appContext, Uri.parse(config.transferTreeUri), file, displayName, record.spec.mimeType
                )
            } else {
                PublicTransfer.copyToMediaStore(appContext, file, displayName, record.spec.mimeType)
            }
            DownloadTips.toast(appContext, "已转存到公开目录：${result.displayName}")
        } catch (e: Exception) {
            DownloadTips.toast(appContext, "转存失败：${e.message ?: "未知错误"}")
        }
    }

    fun cancel(id: String) = queue.cancel(id)
    fun pause(id: String) = queue.pause(id)
    fun resume(id: String) {
        queue.resume(id)
        if (!DownloadWorker.schedule(appContext, settings.snapshot())) scheduleFallback()
    }
    fun retry(id: String) = resume(id)

    /**
     * 删除任务记录。
     *
     * [deleteFile] = true 时连成品文件一起删；false 只删记录。默认 true 与旧调用点
     * 「详情页删除」的语义一致，列表/清空这类「只删记录」的路径必须显式传 false。
     */
    fun remove(id: String, deleteFile: Boolean = true) = queue.remove(id, deleteFile)

    /** 批量删记录（「清空已下载」）：一次落盘、一次推列表。 */
    fun removeAll(ids: Collection<String>, deleteFile: Boolean = false) = queue.removeAll(ids, deleteFile)
    fun refresh() = queue.refresh()

    /** WorkManager 被用户禁用/未初始化时的兜底：前台直接跑。 */
    fun scheduleFallback() {
        queue.kick()
    }

    companion object {
        @Volatile
        private var instance: DownloadFacade? = null

        fun get(context: Context): DownloadFacade =
            instance ?: synchronized(this) {
                instance ?: DownloadFacade(context.applicationContext).also { instance = it }
            }
    }
}
