package cn.olfact.app.data

import android.content.Context
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.backup.PrivacyCleanOption
import cn.olfact.core.backup.PrivacyCleaner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 隐私清理的应用级调度。
 *
 * `PrivacyCleaner.clearCache()` 会递归统计并删除缓存目录（WebView 缓存稍大就是成百上千
 * 文件），还可能临时创建 WebView：这些都不能放主线程。退出路径（`MainActivity.onDestroy`）
 * 与设置页「清除缓存 / 清除数据」统一走这里，Activity 销毁不影响已派发的清理任务；进度/结果写
 * [AppLog]，进程被杀时最多留下未清完的缓存，不会拖住退出。
 *
 * rc28 新增 [clearData]：把「清除数据」对话框的多选项（[PrivacyCleanOption]）映射成真实清理动作，
 * 顺序固定「先轻量隐私项、后缓存」，避免缓存目录卡住时 Cookie/历史没清掉就报告完成。
 */
object AppPrivacy {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 后台清缓存；[onDone] 回到主线程，参数是清理前统计到的缓存字节数。 */
    fun clearCacheAsync(context: Context, onDone: ((Long) -> Unit)? = null) {
        val app = context.applicationContext
        scope.launch {
            // 目录遍历/删除在 IO。
            val bytes = runCatching { PrivacyCleaner(app).clearCacheFiles() }
                .onFailure { AppLog.w("privacy", "清除缓存文件失败：${it.message ?: it.javaClass.simpleName}") }
                .getOrDefault(0L)
            AppLog.i("privacy", "缓存文件清理完成：${bytes / 1024} KB")
            // WebView 内核缓存必须在主线程清（创建 WebView 需要 Looper）。
            withContext(Dispatchers.Main) {
                runCatching { PrivacyCleaner(app).clearWebViewCache() }
                onDone?.invoke(bytes)
            }
        }
    }

    /**
     * 按勾选项清理数据。
     *
     * 线程分工（与退出清数据保持同一套原则）：
     * - 历史/标签会话/播放断点/最近嗅探要等落盘回执（commit），必须后台；
     * - Cookie/WebStorage/表单/WebView 缓存只允许主线程；
     * - 缓存目录遍历删除最重，放后台且排在隐私项之后。
     *
     * @param onDone 主线程回调，参数是可直接展示的结果文案（成功/部分失败都会说清楚）。
     */
    fun clearData(
        context: Context,
        options: Set<PrivacyCleanOption>,
        onDone: ((String) -> Unit)? = null
    ) {
        if (options.isEmpty()) {
            onDone?.invoke("未选择要清除的项目")
            return
        }
        val app = context.applicationContext
        scope.launch {
            val failed = ArrayList<String>()

            // ---------- 后台：需要落盘回执的项 ----------
            if (PrivacyCleanOption.HISTORY in options) {
                runCatching { HistoryStore.clearNow(app) }
                    .onFailure { failed.add("历史"); AppLog.w("privacy", "清除历史失败：${it.message}") }
            }
            if (PrivacyCleanOption.TABS in options) {
                runCatching { BrowserSession.clearSaved(app) }
                    .onFailure { failed.add("标签会话"); AppLog.w("privacy", "清除标签会话失败：${it.message}") }
            }
            if (PrivacyCleanOption.PLAYBACK in options) {
                runCatching { OlfactServices.playbackHistory?.clearPlaybackHistory() }
                    .onFailure { failed.add("播放断点"); AppLog.w("privacy", "清除播放断点失败：${it.message}") }
            }
            if (PrivacyCleanOption.SNIFF in options) {
                runCatching { SnifferRecentStore.clearPersisted(app) }
                    .onFailure { failed.add("最近嗅探"); AppLog.w("privacy", "清除最近嗅探失败：${it.message}") }
            }

            // ---------- 后台：缓存文件（不碰进行中的下载分片） ----------
            var cacheBytes = 0L
            if (PrivacyCleanOption.CACHE in options) {
                cacheBytes = runCatching { PrivacyCleaner(app).clearCacheFiles() }
                    .onFailure { failed.add("缓存"); AppLog.w("privacy", "清除缓存失败：${it.message}") }
                    .getOrDefault(0L)
            }

            // ---------- 主线程：WebView 相关系统 API ----------
            withContext(Dispatchers.Main) {
                val cleaner = PrivacyCleaner(app)
                if (PrivacyCleanOption.COOKIES in options) {
                    if (!runCatching { cleaner.clearCookies() }.getOrDefault(false)) failed.add("Cookie")
                }
                if (PrivacyCleanOption.WEB_STORAGE in options) {
                    val storage = runCatching { cleaner.clearWebStorage() }.getOrDefault(false)
                    // 表单/HTTP 认证记录与「本地存储」同域，一起清；失败不单独报错（不同 ROM 实现差异大）。
                    runCatching { cleaner.clearFormData() }
                    if (!storage) failed.add("本地存储")
                }
                if (PrivacyCleanOption.CACHE in options) {
                    runCatching { cleaner.clearWebViewCache() }
                }

                val summary = buildString {
                    append("已清除：").append(privacySummary(options))
                    if (cacheBytes > 0) append("（缓存 ${cacheBytes / 1024} KB）")
                    if (failed.isNotEmpty()) append("；以下项失败：").append(failed.joinToString("、"))
                }
                AppLog.i("privacy", summary)
                onDone?.invoke(summary)
            }
        }
    }

    private fun privacySummary(options: Set<PrivacyCleanOption>): String =
        cn.olfact.core.backup.PrivacyCleanPlan.all.filter { it in options }.joinToString("、") { it.label }
}
