package cn.olfact.app.ui.player

import android.content.Context
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.player.PlaybackOptions
import cn.olfact.player.PlaybackQueue
import cn.olfact.player.PlayerAspect
import cn.olfact.player.PlayerLoopMode
import cn.olfact.player.PlayerMath
import cn.olfact.player.PlayerPrefs

/**
 * 播放器设置真接线（P0-6 / P1-11 / P2-11）。
 *
 * 所有键都在 `AppSettings.K` 里（A 组按计划 §3.1 定义），这里只负责「把设置翻译成
 * [PlaybackOptions]」：片头/片尾秒数、默认倍速、长按倍速、双击秒数、画面比例、循环方式、
 * 定时停止、重力横屏、PiP、外部播放器。设置页与播放详情页改的是同一份 DataStore 值。
 */
internal object PlayerSettings {

    private const val MAX_SKIP_SECONDS = 600
    private const val DEFAULT_DOUBLE_TAP_SECONDS = 10
    private const val MAX_DOUBLE_TAP_SECONDS = 60

    fun introSeconds(): Int = AppSettings.get(K.SKIP_INTRO_SEC).coerceIn(0, MAX_SKIP_SECONDS)

    fun outroSeconds(): Int = AppSettings.get(K.SKIP_OUTRO_SEC).coerceIn(0, MAX_SKIP_SECONDS)

    fun setSkipPoints(introSeconds: Int, outroSeconds: Int) {
        AppSettings.set(K.SKIP_INTRO_SEC, introSeconds.coerceIn(0, MAX_SKIP_SECONDS))
        AppSettings.set(K.SKIP_OUTRO_SEC, outroSeconds.coerceIn(0, MAX_SKIP_SECONDS))
    }

    fun sleepMinutes(): Int = AppSettings.get(K.TIMER_STOP_MIN).coerceAtLeast(0)

    fun setSleepMinutes(minutes: Int) {
        AppSettings.set(K.TIMER_STOP_MIN, minutes.coerceIn(0, PlayerMath.MAX_SLEEP_MINUTES))
    }

    /**
     * 起播时取一次「定时停止」并清零。
     * 定时停止是「下一次播放 N 分钟后暂停」的一次性设置，留着不清会让之后每次播放
     * 都在同一时间点被暂停。
     */
    fun consumeSleepMs(@Suppress("UNUSED_PARAMETER") context: Context? = null): Long {
        val minutes = sleepMinutes()
        if (minutes > 0) setSleepMinutes(0)
        return PlayerMath.sleepTimerMs(minutes)
    }

    fun isExternalBackend(): Boolean =
        AppSettings.get(K.PLAYER_BACKEND).trim().equals("external", ignoreCase = true)

    fun externalPackage(): String = AppSettings.get(K.PLAYER_EXTERNAL).trim()

    /**
     * 从设置构造播放参数。播放器与详情页共用，避免两套默认值。
     *
     * @param queue 播放列表（嗅探结果/收藏），null = 单条。
     * @param forcePortrait 「竖屏全屏」入口进来时锁竖屏。
     * @param oneShotSleepMs 详情页「定时停止」选中的毫秒数（优先于设置里的定时停止）。
     */
    fun buildOptions(
        context: Context,
        queue: PlaybackQueue? = null,
        forcePortrait: Boolean = false,
        oneShotSleepMs: Long = 0L,
    ): PlaybackOptions {
        val speed = AppSettings.get(K.PLAYER_SPEED).toFloatOrNull()
            ?.let { PlayerPrefs.clampSpeed(it) } ?: 1f
        val doubleTapSeconds = AppSettings.get(K.DOUBLE_TAP_SEEK)
            .coerceIn(0, MAX_DOUBLE_TAP_SECONDS)
            .takeIf { it > 0 } ?: DEFAULT_DOUBLE_TAP_SECONDS
        val sleepMs = if (oneShotSleepMs > 0L) oneShotSleepMs else consumeSleepMs(context)
        // 「跳片头/片尾」总开关（旧键 player.skip_intro）：关掉后即使填了秒数也不显示按钮。
        val skipEnabled = AppSettings.get(K.PLAYER_SKIP_INTRO)
        val pipEnabled = AppSettings.get(K.PLAYER_PIP)
        return PlaybackOptions(
            speed = speed,
            // rememberSpeed=false：让设置里的「默认倍速」每次都生效；播放器内临时调速仍可用。
            rememberSpeed = false,
            autoPipOnLeave = pipEnabled,
            pipEnabled = pipEnabled,
            skipIntroMs = if (skipEnabled) introSeconds() * 1000L else 0L,
            skipOutroMs = if (skipEnabled) outroSeconds() * 1000L else 0L,
            sleepTimerMs = sleepMs,
            loopMode = PlayerLoopMode.fromKey(AppSettings.get(K.PLAYER_LOOP)),
            aspect = PlayerAspect.fromKey(AppSettings.get(K.PLAYER_ASPECT)),
            longPressSpeed = AppSettings.get(K.LONG_PRESS_SPEED).toFloatOrNull()
                ?.let { PlayerPrefs.clampSpeed(it) } ?: 2f,
            doubleTapSeekMs = doubleTapSeconds * 1000L,
            gravityRotate = AppSettings.get(K.PLAYER_GRAVITY_ROTATE),
            forcePortrait = forcePortrait,
            queue = queue,
        )
    }
}
