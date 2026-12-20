package cn.olfact.core.uikit

import android.content.Context

/**
 * 日/夜两套颜色的统一入口（给那些必须在代码里画背景/文字的视图用）。
 *
 * 资源里能用 `values-night` 的尽量用资源；但历史/书签/收藏/下载等行视图是纯代码构建的
 * `GradientDrawable` / `RippleDrawable`，过去把原版浅色取样写死在 companion 里，夜间不会跟随。
 * 这里按 `uiMode` 选值，与 `values/uikit_colors.xml` 和 `values-night/uikit_colors.xml` 的语义色一致。
 */
object NightPalette {
    fun isNight(context: Context): Boolean =
        (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    fun pick(context: Context, day: Int, night: Int): Int = if (isNight(context)) night else day
}
