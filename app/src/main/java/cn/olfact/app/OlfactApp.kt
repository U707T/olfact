package cn.olfact.app

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BookmarkStore
import cn.olfact.app.data.FavoriteStore
import cn.olfact.app.data.HistoryStore
import cn.olfact.app.data.K
import cn.olfact.app.data.ModuleBackends

class OlfactApp : Application() {

    override fun onCreate() {
        super.onCreate()
        installLogSink()
        AppSettings.init(this)
        // 日志级别也当采集阈值用（APP-P2-06）：设成「仅错误」后不再让 INFO/DEBUG 挤占 300 条缓冲。
        cn.olfact.app.data.AppLog.setThreshold(
            cn.olfact.app.data.AppLog.fromSetting(AppSettings.get(K.LOG_LEVEL))
        )
        // 下载设置与设置页共用 DataStore；不绑定的话队列会回退到模块私有 prefs（两套配置源）。
        cn.olfact.download.DownloadSettings.bind(AppSettings.repo)
        BookmarkStore.init(this)
        HistoryStore.init(this)
        FavoriteStore.init(this)
        // 真实模块接到 core/api 契约上：轻的同步、读盘的后台（见 ModuleBackends.install），
        // 备份流水线在后台链路末尾自行安装
        ModuleBackends.install(this)
        applyNightMode()
        // 冷启动时 AppSettings 已从磁盘读到恢复后的值，字体缩放也由 MainActivity
        // attachBaseContext 重新应用；上一次进程留下的“等待重新载入”提示不需要再出现。
        cn.olfact.app.data.PendingReload.clear(this)
        // 「自动检查更新」（P1-14）：只在开关打开且距上次检查超过 22 小时时才发请求，
        // 失败静默；有新版对同一版本只提示一次。放最后：不阻塞启动主链路。
        runCatching { cn.olfact.app.data.UpdateChecker.silentCheckOnStartup(this) }
            .onFailure { cn.olfact.app.data.AppLog.w("update", "启动自动检查更新失败：${it.message}") }
    }

    /**
     * 核心模块（拦截 / 脚本 / 备份 / 网络）只写 [cn.olfact.core.b4.B4Log]；不接管的话
     * 它只打到 stderr，「网络日志」页永远只有 app 层自己写的那几条。
     */
    private fun installLogSink() {
        val defaults = cn.olfact.core.b4.B4Log.sink
        cn.olfact.core.b4.B4Log.sink = { level, tag, message, error ->
            val text = if (error == null) message else "$message：${error.message ?: error.javaClass.simpleName}"
            when (level) {
                0 -> cn.olfact.app.data.AppLog.d(tag, text)
                1 -> cn.olfact.app.data.AppLog.w(tag, text)
                else -> cn.olfact.app.data.AppLog.e(tag, text)
            }
            runCatching { defaults(level, tag, message, error) }
        }
    }

    private fun applyNightMode() {
        val mode = when (AppSettings.get(K.NIGHT_MODE)) {
            1 -> AppCompatDelegate.MODE_NIGHT_YES
            2 -> AppCompatDelegate.MODE_NIGHT_NO
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        AppCompatDelegate.setDefaultNightMode(mode)
    }
}
