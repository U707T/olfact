package cn.olfact.app.data

import android.content.Context

/**
 * 恢复备份后需要重建 Activity 才能生效的设置（夜间模式 / 字体缩放）是否仍在等待重新载入。
 *
 * 以前这个状态只存在备份页 Fragment 的字段里：离开页面或 Fragment 重建就丢失提示，
 * 恢复的夜间模式和字体缩放便一直不生效。这里放进独立的 SharedPreferences（不进入
 * 设置导出与备份包）；应用进程真正冷启动时会重新应用这些设置，因此由 OlfactApp 清除。
 */
object PendingReload {
    private const val PREFS = "olfact_runtime_flags"
    private const val KEY = "pending_reload_after_restore"

    fun mark(context: Context) {
        prefs(context).edit().putString(KEY, "1").commit()
    }

    fun isPending(context: Context): Boolean = prefs(context).getString(KEY, null) == "1"

    fun clear(context: Context) {
        prefs(context).edit().remove(KEY).commit()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
