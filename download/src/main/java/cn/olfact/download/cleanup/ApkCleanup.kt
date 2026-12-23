package cn.olfact.download.cleanup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.os.Build
import cn.olfact.download.DownloadPolicy
import cn.olfact.download.DownloadSettings
import cn.olfact.download.util.Files
import java.io.File

/**
 * 「安装包自动清理」（原版 17）。
 *
 * 语义：开了开关后，下载完成的 .apk 在**系统真的装上**之后自动删掉，
 * 避免 `Android/data/.../Download/olfact` 里攒一堆几十 MB 的安装包。
 *
 * 实现：完成时不删（删了用户就没法安装了），只登记到待清理清单；
 * 进程存活期间监听安装广播，只清理包名、版本与文件登记信息均匹配的原件。
 */
object ApkCleanup {

    private const val PREFS = "olfact_download_apk"
    private const val KEY_PENDING = "pending"

    @Volatile
    private var registered = false

    /** 登记一个待清理的安装包路径（只登记，不删）。 */
    @Synchronized
    fun record(context: Context, path: String?, fileName: String?, mimeType: String?) {
        if (path.isNullOrBlank()) return
        if (!DownloadPolicy.isApk(fileName, mimeType) && !path.endsWith(".apk", true)) return
        val file = File(path).canonicalFile
        if (!file.isFile || !isInsideDownloadRoot(context, file)) return
        val archive = context.packageManager.getPackageArchiveInfo(file.path, 0) ?: return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val current = prefs.getStringSet(KEY_PENDING, emptySet()).orEmpty()
        prefs.edit().putStringSet(KEY_PENDING, current + file.path)
            .putString(file.path, identity(archive, file)).apply()
    }

    @Suppress("DEPRECATION")
    private fun identity(info: PackageInfo, file: File): String {
        val version = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        return "${info.packageName}:$version:${file.length()}:${file.lastModified()}"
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
                    val installed = intent.data?.schemeSpecificPart?.takeIf { it.isNotBlank() } ?: return
                    val result = goAsync()
                    java.util.concurrent.ForkJoinPool.commonPool().execute {
                        try {
                            runCatching { cleanPending(app, installed) }
                        } finally {
                            result.finish()
                        }
                    }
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

    @Synchronized
    private fun cleanPending(context: Context, installed: String) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val pending = prefs.getStringSet(KEY_PENDING, emptySet()).orEmpty()
        if (pending.isEmpty() || !DownloadSettings(context).apkCleanup) return
        val info = context.packageManager.getPackageInfo(installed, 0)
        val keep = pending.toMutableSet()
        val editor = prefs.edit()
        pending.forEach { path ->
            val saved = prefs.getString(path, null) ?: return@forEach
            val file = File(path)
            if (!file.isFile || file.canonicalPath != path || !isInsideDownloadRoot(context, file)) return@forEach
            if (saved != identity(info, file)) return@forEach
            val archive = context.packageManager.getPackageArchiveInfo(path, 0) ?: return@forEach
            if (saved == identity(archive, file) && file.delete()) {
                keep.remove(path)
                editor.remove(path)
            }
        }
        editor.putStringSet(KEY_PENDING, keep).apply()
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

    /** 旧版只有路径，没有身份信息；只撤销登记，保留文件。 */
    @Synchronized
    fun pruneMissing(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val pending = prefs.getStringSet(KEY_PENDING, emptySet()).orEmpty()
        if (pending.isEmpty()) return
        val alive = pending.filterTo(HashSet()) { prefs.contains(it) && File(it).isFile }
        if (alive.size != pending.size) {
            val editor = prefs.edit().putStringSet(KEY_PENDING, alive)
            (pending - alive).forEach { editor.remove(it) }
            editor.apply()
        }
    }

    /** 下载详情页展示用的文件大小（避免为了清理逻辑再引一次 Files）。 */
    fun humanSize(file: File): String = Files.humanSize(file.length())
}
