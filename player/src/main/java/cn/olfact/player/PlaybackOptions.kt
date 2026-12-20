package cn.olfact.player

/** 循环方式（对应设置 `player.loop_mode`：off / one / all）。 */
enum class PlayerLoopMode(val key: String) {
    OFF("off"),

    /** 单集循环。 */
    ONE("one"),

    /** 列表循环：队列里有下一条就自动连播，播完再从头开始。 */
    ALL("all");

    val loops: Boolean get() = this != OFF

    companion object {
        fun fromKey(raw: String?): PlayerLoopMode =
            entries.firstOrNull { it.key.equals(raw?.trim(), ignoreCase = true) } ?: OFF
    }
}

/** 画面比例（对应设置 `player.aspect`：fit / fill / stretch / 16:9 / 4:3）。 */
enum class PlayerAspect(val key: String) {
    /** 保持比例完整显示（默认）。 */
    FIT("fit"),

    /** 保持比例裁剪铺满。 */
    FILL("fill"),

    /** 拉伸铺满。 */
    STRETCH("stretch"),

    /** 固定 16:9 画框。 */
    RATIO_16_9("16:9"),

    /** 固定 4:3 画框。 */
    RATIO_4_3("4:3");

    /** 固定比例画框的宽高比；null = 跟随视频本身。 */
    val fixedRatio: Float?
        get() = when (this) {
            RATIO_16_9 -> 16f / 9f
            RATIO_4_3 -> 4f / 3f
            else -> null
        }

    companion object {
        /**
         * 控制条「画面比例」的循环顺序（M-P1，与原版播放页 5 档一一对应）。
         *
         * 原版 `custom_exo_playback_top_view` 是「自适应 / 充满屏幕 / 裁剪显示 / 拉伸宽度 / 拉伸高度」，
         * olfact 用「自适应 / 铺满 / 拉伸 / 16:9 / 4:3」表达同样 5 档；设置页
         * `K.PLAYER_ASPECT` 的取值（fit / fill / stretch / 16:9 / 4:3）与这里同序。
         */
        val CYCLE: List<PlayerAspect> = listOf(FIT, FILL, STRETCH, RATIO_16_9, RATIO_4_3)

        fun fromKey(raw: String?): PlayerAspect {
            val value = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.key.lowercase() == value } ?: FIT
        }

        /**
         * 点一次「画面比例」切到下一档；最后一档回到第一档。
         * 传入不在 [CYCLE] 里的值（理论上不存在）时按第一档处理，保证不会 IndexOutOfBounds。
         */
        fun next(current: PlayerAspect): PlayerAspect {
            val index = CYCLE.indexOf(current)
            return CYCLE[if (index < 0) 0 else (index + 1) % CYCLE.size]
        }
    }
}

/** 起播参数：全部可缺省，界面层只在需要时覆盖。 */
data class PlaybackOptions(
    val startPositionMs: Long = 0L,
    val speed: Float = 1f,
    /** 片头秒数：进入后控制条出现"跳片头"，点击 seek 到这里。0 = 不显示按钮。 */
    val skipIntroMs: Long = 0L,
    /** 片尾秒数：剩余时间小于它时出现"跳片尾"。0 = 不显示按钮。 */
    val skipOutroMs: Long = 0L,
    /** 定时停止：播放这么多毫秒后自动暂停，0 = 不定时（详情页「定时停止」传进来）。 */
    val sleepTimerMs: Long = 0L,
    /** 循环方式；[loop] 是旧字段，保留兼容。 */
    val loopMode: PlayerLoopMode = PlayerLoopMode.OFF,
    /** 画面比例。 */
    val aspect: PlayerAspect = PlayerAspect.FIT,
    /** 长按倍速（设置 `player.long_press_speed`）。 */
    val longPressSpeed: Float = 2f,
    /** 双击快进/快退秒数（设置 `player.double_tap_seek`）。 */
    val doubleTapSeekMs: Long = 10_000L,
    /** 重力感应自动横屏（设置 `player.gravity_rotate`）。 */
    val gravityRotate: Boolean = true,
    /** 竖屏全屏：详情页「竖屏全屏」入口进来时锁竖屏，不再自动横屏。 */
    val forcePortrait: Boolean = false,
    /** 是否启用画中画（设置 `player.pip`）；关闭时控制条不显示 PiP 按钮。 */
    val pipEnabled: Boolean = true,
    /** 播放列表；null = 单条播放（详情页「上一个/下一个」仍可用）。 */
    val queue: PlaybackQueue? = null,
    /** 离开页面自动进 PiP（系统支持时）。 */
    val autoPipOnLeave: Boolean = true,
    /** 记住本次播放速度（默认记住）。 */
    val rememberSpeed: Boolean = true,
    /** 记住播放进度（默认记住）。 */
    val rememberPosition: Boolean = true,
    /** 旧字段：true 等价于 [PlayerLoopMode.ONE]；为了二进制/源码兼容保留。 */
    val loop: Boolean = false,
) {
    /** 真正生效的循环方式：`loop=true` 且没单独给 loopMode 时按单集循环处理。 */
    val effectiveLoopMode: PlayerLoopMode
        get() = if (loop && loopMode == PlayerLoopMode.OFF) PlayerLoopMode.ONE else loopMode

    /** 相邻片是否存在（控制条据此显隐上/下一个按钮）。 */
    val hasPrevious: Boolean get() = queue?.hasPrevious == true

    val hasNext: Boolean get() = queue?.hasNext == true

    companion object {
        val DEFAULT = PlaybackOptions()
    }
}
