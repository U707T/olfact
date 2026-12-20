package cn.olfact.app.ui.common

import android.content.Context
import android.content.res.Configuration
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K

/**
 * 全局界面字体缩放。
 *
 * 原版「字体大小」对所有页面生效；此前只有 MainActivity 覆写 attachBaseContext，
 * 阅读模式/图片查看/源码/网络日志/扫码页仍用系统字体（审计 APP-P2-04）。
 *
 * 用法：Activity 的 `attachBaseContext(newBase)` 里 `super.attachBaseContext(FontScale.wrap(newBase))`。
 * 各页面自己的字号设置（例如阅读器字号）在此基础上再叠加。
 */
object FontScale {

    fun wrap(base: Context): Context {
        val scale = runCatching { AppSettings.get(K.FONT_SCALE).coerceIn(90, 120) / 100f }
            .getOrDefault(1f)
        if (scale == 1f) return base
        val config = Configuration(base.resources.configuration)
        config.fontScale *= scale
        return base.createConfigurationContext(config)
    }
}
