package cn.olfact.app.ui.settings

import cn.olfact.app.data.AppLog

/**
 * 设置面用到的纯函数：日志级别、下载器/播放器显示名、语言名。
 *
 * 这里刻意不依赖任何 Android 类型，纯 JVM 单测（app/tools/test-app-data.ps1 里的
 * `SettingsSurfaceTest`）可以直接覆盖，避免「界面上显示错、只有真机才看得出来」。
 */
object SettingsSurface {

    /** 日志级别 key ↔ [AppLog.Level]。非法值按 info 处理，旧备份里的脏值不会把日志页过滤空。 */
    fun parseLogLevel(raw: String): AppLog.Level = when (raw.trim().lowercase()) {
        "debug" -> AppLog.Level.DEBUG
        "warn" -> AppLog.Level.WARN
        "error" -> AppLog.Level.ERROR
        else -> AppLog.Level.INFO
    }

    /** 「开发者选项」里的日志级别选项（key to 文案）。 */
    fun logLevelOptions(): List<Pair<String, String>> = listOf(
        "debug" to "全部（含调试）",
        "info" to "常规",
        "warn" to "仅警告与错误",
        "error" to "仅错误"
    )

    /** 语言 key 的显示名：当前版本只内置简体中文，其它值也显示中文并标注未提供。 */
    fun languageLabel(raw: String): String = when (raw.trim().lowercase()) {
        "", "zh", "zh-cn", "zh_cn", "zh-hans" -> "简体中文"
        "en", "en-us", "en_us" -> "English（暂未提供）"
        else -> "简体中文"
    }

    /** `dl.downloader` → 显示名；未知值按内置下载器处理（D 组兜底同一口径）。 */
    fun downloaderLabel(raw: String): String = when (raw.trim().lowercase()) {
        "system" -> "系统下载器"
        "external" -> "外部下载器"
        else -> "内置下载器"
    }

    /** `player.backend` → 显示名；未知值按内置播放器处理（C 组兜底同一口径）。 */
    fun playerBackendLabel(raw: String): String =
        if (raw.trim().lowercase() == "external") "外部播放器" else "内置播放器"
}
