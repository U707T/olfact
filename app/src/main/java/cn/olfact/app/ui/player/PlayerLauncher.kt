package cn.olfact.app.ui.player

import android.content.Context
import cn.olfact.app.data.AppLog
import cn.olfact.player.PlaybackIntents
import cn.olfact.player.PlaybackOptions
import cn.olfact.player.PlaybackSource
import cn.olfact.player.external.ExternalPlayerTarget
import cn.olfact.player.external.FallbackPlayer

/**
 * 统一的起播入口（P0-5 / D10）。
 *
 * 设置 `player.backend=external` 时优先把地址交给 [PlayerSettings.externalPackage] 指定的
 * 外部播放器（[FallbackPlayer]，没指定就用系统 chooser）；拉起失败（没装/被卸载/不认该
 * 协议）一律回退内置 [PlaybackIntents]，保证「选了外部播放器也能播」。
 */
internal object PlayerLauncher {

    /** true = 已用外部播放器起播；false = 走内置播放器（返回值仅供日志/提示用）。 */
    fun start(context: Context, source: PlaybackSource, options: PlaybackOptions): Boolean {
        if (PlayerSettings.isExternalBackend()) {
            val target = externalTarget(context, PlayerSettings.externalPackage())
            val opened = runCatching { FallbackPlayer.open(context, source, target) }
                .getOrElse { error ->
                    AppLog.w("player", "外部播放器启动失败：${error.message}")
                    false
                }
            if (opened) {
                AppLog.i("player", "用外部播放器起播：${target?.packageName ?: "系统选择器"}")
                return true
            }
            AppLog.w("player", "外部播放器不可用，回退内置播放器：${source.url}")
        }
        // 内置播放器是最终兜底：起不来（没装 Activity 等）只提示，不抛给调用方崩掉页面。
        runCatching { PlaybackIntents.play(context, source, options) }
            .onFailure { AppLog.e("player", "内置播放器启动失败：${it.message}") }
        return false
    }

    /** 指定包名优先用已装的同名目标（拿它声明的 Activity/extra），没装就返回 null 让 chooser 兜底。 */
    private fun externalTarget(context: Context, packageName: String): ExternalPlayerTarget? {
        if (packageName.isBlank()) return null
        val installed = FallbackPlayer.availableTargets(context)
            .firstOrNull { it.packageName == packageName }
        if (installed != null) return installed
        if (!FallbackPlayer.installed(context, packageName)) {
            AppLog.w("player", "设置的外部播放器未安装：$packageName")
            return null
        }
        return ExternalPlayerTarget(packageName, appLabel(context, packageName))
    }

    private fun appLabel(context: Context, packageName: String): String = runCatching {
        val info = context.packageManager.getApplicationInfo(packageName, 0)
        context.packageManager.getApplicationLabel(info).toString()
    }.getOrDefault(packageName)
}
