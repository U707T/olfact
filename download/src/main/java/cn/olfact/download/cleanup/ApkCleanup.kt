package cn.olfact.download.cleanup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import cn.olfact.download.DownloadPolicy
import cn.olfact.download.util.Files
import java.io.File

/**
 * 「安装包自动清理」（原版 17）。
 *
 * 语义：开了开关后，下载完成的 .apk 在**系统真的装上**之后自动删掉，
 * 避免 `Android/data/.../Download/olfact` 里攒一堆几十 MB 的安装包。
 *
 * 实现：完成时不删（删了用户就没法安装了），只登记到待清理清单；
 * 监听 `ACTION_PACKAGE_ADDED`（安装完成），一次性清掉登记过的安装包。
 * 不用 Manifest 静态注册（那要改 AndroidManifest，本轮由 lead 统一改），
 * 运行时注册用 application context，进程活着就一直有效。
 *
 * 边界：监听的是「有应用被安装」而不是「这个 apk 被安装」——包名与 apk 的对应关系
 * 需要 PackageInstaller 会话 id，代价远大于收益。任何安装完成就清理登记的安装包，
 * 对用户是可接受的（安装包本来就可以随时重下）。
 */
object ApkCleanup {

    private const val PREFS = "olfact_download_apk"
    private const val KEY_PENDING = "pending"

    @Volatile
    private var registered = false

    /** 登记一个待清理的安装包路径（只登记，不删）。 */
    fun record(context: Context, path: String?, fileName: String?, mimeType: String?) {
        if (path.isNullOrBlank()) return
        if (!DownloadPolicy.isApk(fileName, mimeType) && !path.endsWith(".apk", true)) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val current = prefs.getStringSet(KEY_PENDING, emptySet()).orEmpty()
        if (path in current) return
        prefs.edit().putStringSet(KEY_PENDING, current + path).apply()
    }

    /**
     * 注册安装广播。重复调用安全（只注册一次）。
     * 由 [cn.olfact.download.DownloadFacade] 初始化时调用。
     */
    @Suppress("UnspecifiedRegisterReceiverFlag")
    fun install(context: Context) {
        if (registered) return
        synchronized(this) {
            if (registered) return
            val app = context.applicationContext
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addDataScheme("package")
            }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action != Intent.ACTION_PACKAGE_ADDED) return
                    // 覆盖安装（升级）不算「装完了」——清掉的话用户就装不了新版本。
                    if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
                    runCatching { cleanPending(app) }
                }
            }
            val ok = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    app.registerReceiver(receiver, filter)
                }
            }.isSuccess
            registered = ok
        }
    }

    /** 立即清理登记过的安装包（安装广播触发 / 测试）。@return 删掉的个数。 */
    fun cleanPending(context: Context): Int {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val pending = prefs.getStringSet(KEY_PENDING, emptySet()).orEmpty()
        if (pending.isEmpty()) return 0
        var removed = 0
        val keep = HashSet<String>()
        pending.forEach { path ->
            val file = runCatching { File(path).canonicalFile }.getOrNull()
            // 只删下载目录里的文件：清单是明文 prefs，不能变成任意路径删除器。
            if (file == null || !file.exists()) return@forEach
            if (!isInsideDownloadRoot(context, file)) return@forEach
            if (file.delete()) removed++ else keep.add(path)
        }
        prefs.edit().putStringSet(KEY_PENDING, keep).apply()
        return removed
    }

    /** 待清理数量（设置页展示用）。 */
    fun pendingCount(context: Context): Int =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_PENDING, emptySet()).orEmpty().size

    private fun isInsideDownloadRoot(context: Context, file: File): Boolean {
        val root = runCatching {
            cn.olfact.download.DownloadPaths.downloadsRoot(context).canonicalFile
        }.getOrNull() ?: return false
        return file.path.startsWith(root.path + File.separator)
    }

    /** 供设置页展示：把待清理清单换成人可读的说明。 */
    fun summary(context: Context): String {
        val count = pendingCount(context)
        return if (count == 0) "暂无待清理的安装包" else "$count 个安装包将在安装后自动删除"
    }

    /** 应用启动时兜底清理一次：上次进程里已经装完但没收到广播（进程被杀）的情况。 */
    fun pruneMissing(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val pending = prefs.getStringSet(KEY_PENDING, emptySet()).orEmpty()
        if (pending.isEmpty()) return
        val alive = pending.filterTo(HashSet()) { File(it).exists() }
        if (alive.size != pending.size) {
            prefs.edit().putStringSet(KEY_PENDING, alive).apply()
        }
    }

    /** 下载详情页展示用的文件大小（避免为了清理逻辑再引一次 Files）。 */
    fun humanSize(file: File): String = Files.humanSize(file.length())
}
