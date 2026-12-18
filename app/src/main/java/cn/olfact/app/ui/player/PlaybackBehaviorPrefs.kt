package cn.olfact.app.ui.player

import android.content.Context

/**
 * 播放详情页「更多操作」里的本地行为参数：片头/片尾跳过与定时停止。
 *
 * 这三个值只影响下一次起播（传给 player 模块的 [cn.olfact.player.PlaybackOptions]），
 * 属于界面侧的临时播放偏好，所以放在本页私有 SharedPreferences 里，
 * 不写进共享的 AppSettings / 设置页。
 */
internal object PlaybackBehaviorPrefs {

    private const val PREFS = "olfact_ui"
    private const val KEY_INTRO_SEC = "player_skip_intro_sec"
    private const val KEY_OUTRO_SEC = "player_skip_outro_sec"
    private const val KEY_SLEEP_MIN = "player_sleep_min"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun introSeconds(context: Context): Int = prefs(context).getInt(KEY_INTRO_SEC, 0).coerceAtLeast(0)

    fun outroSeconds(context: Context): Int = prefs(context).getInt(KEY_OUTRO_SEC, 0).coerceAtLeast(0)

    fun setSkipPoints(context: Context, introSeconds: Int, outroSeconds: Int) {
        prefs(context).edit()
            .putInt(KEY_INTRO_SEC, introSeconds.coerceIn(0, 600))
            .putInt(KEY_OUTRO_SEC, outroSeconds.coerceIn(0, 600))
            .apply()
    }

    /** 「定时停止」选中的分钟数；0 = 不定时。 */
    fun sleepMinutes(context: Context): Int = prefs(context).getInt(KEY_SLEEP_MIN, 0).coerceAtLeast(0)

    fun setSleepMinutes(context: Context, minutes: Int) {
        prefs(context).edit().putInt(KEY_SLEEP_MIN, minutes.coerceIn(0, 600)).apply()
    }

    /**
     * 起播时取一次定时停止并清零。
     *
     * 定时停止是「下一次播放 N 分钟后暂停」的一次性设置；留着不清会让之后的每次播放
     * 都在同一时间点被暂停。
     */
    fun consumeSleepMs(context: Context): Long {
        val minutes = sleepMinutes(context)
        if (minutes > 0) setSleepMinutes(context, 0)
        return minutes * 60_000L
    }
}
