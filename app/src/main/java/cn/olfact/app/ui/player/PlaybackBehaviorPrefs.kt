package cn.olfact.app.ui.player

import android.content.Context

/**
 * 播放详情页「更多操作」里的行为参数：片头/片尾跳过与定时停止。
 *
 * rc27 时这些值存在本页私有 SharedPreferences 里，设置页改不到；rc28 起统一落到
 * [PlayerSettings] 的共享设置键（`player.skip_intro_sec` / `player.skip_outro_sec` /
 * `player.timer_stop_min`），这样「播嗅探和播放器」设置页与详情页改的是同一份值。
 * 本对象只保留调用点需要的函数名，不再自己存盘。
 */
internal object PlaybackBehaviorPrefs {

    fun introSeconds(@Suppress("UNUSED_PARAMETER") context: Context): Int =
        PlayerSettings.introSeconds()

    fun outroSeconds(@Suppress("UNUSED_PARAMETER") context: Context): Int =
        PlayerSettings.outroSeconds()

    fun setSkipPoints(
        @Suppress("UNUSED_PARAMETER") context: Context,
        introSeconds: Int,
        outroSeconds: Int,
    ) = PlayerSettings.setSkipPoints(introSeconds, outroSeconds)

    /** 「定时停止」选中的分钟数；0 = 不定时。 */
    fun sleepMinutes(@Suppress("UNUSED_PARAMETER") context: Context): Int =
        PlayerSettings.sleepMinutes()

    fun setSleepMinutes(@Suppress("UNUSED_PARAMETER") context: Context, minutes: Int) =
        PlayerSettings.setSleepMinutes(minutes)

    /** 起播时取一次定时停止并清零（见 [PlayerSettings.consumeSleepMs]）。 */
    fun consumeSleepMs(context: Context): Long = PlayerSettings.consumeSleepMs(context)
}
