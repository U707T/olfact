package cn.olfact.player

import kotlin.math.abs

/** 纯计算，便于单元测试；不碰任何 Android 类。 */
object PlayerMath {

    /** A completed single-item session should replay from the beginning on the next play action. */
    fun replayPositionIfEnded(isEnded: Boolean): Long? = if (isEnded) 0L else null

    fun formatDuration(positionMs: Long): String {
        if (positionMs <= 0L) return "00:00"
        val totalSeconds = positionMs / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%02d:%02d".format(minutes, seconds)
        }
    }

    /** 双击快进/快退后的目标位置，夹在 [0, duration] 内。 */
    fun seekTarget(positionMs: Long, durationMs: Long, deltaMs: Long): Long {
        val raw = positionMs + deltaMs
        val upper = if (durationMs > 0) durationMs else Long.MAX_VALUE
        return raw.coerceIn(0L, upper)
    }

    /**
     * 是否显示"跳片头"：离片头还有一段距离才有意义。
     *
     * 片头秒数不小于总时长时（例如给 60 秒短视频配了 90 秒片头）一律不显示：
     * 否则按钮全程常在，误点会把视频直接 seek 到结尾，看起来像"播完了"。
     * 时长未知（durationMs <= 0，直播/未就绪）不做这项判断。
     */
    fun shouldShowSkipIntro(positionMs: Long, durationMs: Long, skipIntroMs: Long): Boolean =
        skipIntroMs > 0 &&
            !(durationMs > 0L && skipIntroMs >= durationMs) &&
            positionMs in 0 until skipIntroTarget(durationMs, skipIntroMs)

    /** 是否显示"跳片尾"：剩余时间小于片尾长度。 */
    fun shouldShowSkipOutro(positionMs: Long, durationMs: Long, skipOutroMs: Long): Boolean =
        skipOutroMs in 1 until durationMs && durationMs - positionMs in 1 until skipOutroMs

    fun progressPercent(positionMs: Long, durationMs: Long): Int {
        if (durationMs <= 0L) return 0
        return ((positionMs.coerceAtLeast(0L) * 100) / durationMs).toInt().coerceIn(0, 100)
    }

    /** 跳片头的目标位置：最多停在结尾前 1 秒，避免短视频 seek 到末尾直接结束。 */
    fun skipIntroTarget(durationMs: Long, skipIntroMs: Long): Long {
        val target = skipIntroMs.coerceAtLeast(0L)
        return when {
            durationMs > 1_000L -> target.coerceAtMost(durationMs - 1_000L)
            durationMs > 0L -> target.coerceAtMost(durationMs)
            else -> target
        }
    }

    /** 定时停止：分钟 → 毫秒。0 或负数 = 不定时。 */
    fun sleepTimerMs(minutes: Int): Long =
        minutes.coerceIn(0, MAX_SLEEP_MINUTES) * 60_000L

    /** 定时停止是否到点（从起播开始计时）。 */
    fun shouldStopBySleepTimer(elapsedMs: Long, timerMs: Long): Boolean =
        timerMs > 0L && elapsedMs >= timerMs

    /** 定时停止的剩余毫秒数；未设置返回 0。 */
    fun sleepRemainingMs(elapsedMs: Long, timerMs: Long): Long =
        if (timerMs <= 0L) 0L else (timerMs - elapsedMs).coerceAtLeast(0L)

    /**
     * 定时停止可选的分钟档（播放页「更多 → 定时停止」，M-P1）。
     *
     * 原版是 1/5/10/20/30/45/60/90，olfact 详情页沿用 15/30/45/60/90 五档，播放器内保持一致，
     * 避免两个入口给出不同选项。
     */
    val SLEEP_MINUTE_OPTIONS: List<Int> = listOf(15, 30, 45, 60, 90)

    /**
     * 定时停止的绝对截止时间（elapsedRealtime 口径）；[durationMs] <= 0 表示取消，返回 0。
     *
     * 存绝对时间而不是「从起播开始的偏移」：连播换集时 [cn.olfact.player.VideoPlayerActivity]
     * 会重建播放器，如果每次重新计 N 分钟，连播看剧永远不会停（审计 M-P4）。
     */
    fun sleepDeadline(nowMs: Long, durationMs: Long): Long =
        if (durationMs <= 0L) 0L else nowMs + durationMs

    /** 截止时间还剩多少毫秒：未设置（<=0）或已到点都返回 0。 */
    fun sleepRemainingUntil(deadlineMs: Long, nowMs: Long): Long =
        if (deadlineMs <= 0L) 0L else (deadlineMs - nowMs).coerceAtLeast(0L)

    /** 定时停止是否仍然有效（已设置且未到点）。 */
    fun sleepTimerActive(deadlineMs: Long, nowMs: Long): Boolean =
        deadlineMs > 0L && nowMs < deadlineMs

    /** 剩余时间文案：与进度条同一套格式（「12:34」「1:02:03」）。 */
    fun formatSleepRemaining(remainingMs: Long): String = formatDuration(remainingMs.coerceAtLeast(0L))

    /** 「上一个/下一个」越界提示用：队列只有一条时也算到头。 */
    fun queueAvailable(size: Int): Boolean = size > 1

    /** 长按倍速结束后恢复到哪个速度：取进入前记录的值。 */
    fun restoreSpeed(remembered: Float): Float = PlayerPrefs.clampSpeed(remembered)

    fun nearlyEquals(a: Float, b: Float, epsilon: Float = 0.01f): Boolean = abs(a - b) <= epsilon

    /** 播放器上报的 aspect；异常值直接丢弃，避免 PiP 崩溃。 */
    fun safeAspect(width: Int, height: Int): Pair<Int, Int>? =
        if (width > 0 && height > 0) width to height else null

    /** 定时停止最长 10 小时，防止设置里输错一个巨大的数把 Handler 排到下辈子。 */
    const val MAX_SLEEP_MINUTES = 600
}
