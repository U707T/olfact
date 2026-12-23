package cn.olfact.player

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.webkit.WebSettings
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import cn.olfact.core.api.OlfactServices
import cn.olfact.player.external.FallbackPlayer
import cn.olfact.player.gesture.PlayerGestureController
import cn.olfact.player.ui.PlayerControlsView

/**
 * 内置播放页。刻意不继承 AppCompatActivity：player 模块不依赖 appcompat，
 * 主题用平台 Material（见 res/values/themes.xml），这样模块可以单独编译、单独测。
 */
@androidx.annotation.OptIn(UnstableApi::class)
class VideoPlayerActivity : Activity(), PlayerControlsView.Listener, PlayerGestureController.Host {

    private lateinit var playerView: PlayerView
    private lateinit var controls: PlayerControlsView
    private lateinit var buffering: ProgressBar
    private lateinit var errorPanel: View
    private lateinit var errorText: TextView
    private lateinit var externalHint: TextView

    private lateinit var prefs: PlayerPrefs
    private lateinit var gestures: PlayerGestureController
    private lateinit var pip: PipController

    private var player: ExoPlayer? = null
    private lateinit var source: PlaybackSource
    private var options: PlaybackOptions = PlaybackOptions.DEFAULT

    private var speedBeforeBoost = 1f
    private var videoAspect: Pair<Int, Int>? = null
    private var startPositionMs = 0L
    private var lastError: PlaybackException? = null
    /** 播放列表：上一首/下一首/自动连播都走它，换片不重开 Activity。 */
    private var queue: PlaybackQueue? = null
    /** onStop 时释放过播放器：回前台要按进度重建，否则只剩一块黑屏。 */
    private var releasedInBackground = false
    private var session: PlaybackSession? = null

    /** 定时停止（详情页「更多操作 → 定时停止」或控制条「更多」把剩余毫秒数/分钟数带进来）。 */
    private val sleepHandler = Handler(Looper.getMainLooper())
    /**
     * 本次播放会话的绝对截止时间（elapsedRealtime），连播换集不重置。
     * 0 = 没有定时停止；设置/取消同时反映到 [options.sleepTimerMs] 与顶栏提示。
     */
    private var sleepDeadlineMs = 0L
    private val sleepStopRunnable = Runnable { fireSleepStop() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val parsed = PlaybackIntents.readSource(intent)
        if (parsed == null) {
            finish()
            return
        }
        source = parsed
        options = PlaybackIntents.readOptions(intent)
        // 系统重建可能仍带着首次启动的 Intent；只保存下标，不在 Bundle 里重复塞整份队列。
        val restoredQueue = options.queue?.select(savedInstanceState?.getInt(STATE_INDEX, -1) ?: -1)
        if (restoredQueue != null) {
            if (restoredQueue.current?.url != parsed.url) source = restoredQueue.current?.toSource() ?: parsed
            options = options.copy(queue = restoredQueue, startPositionMs = 0L)
        }

        setContentView(R.layout.activity_video_player)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()

        prefs = PlayerPrefs(this)
        pip = PipController(this)
        gestures = PlayerGestureController(this, this)
        applyGestureOptions()

        playerView = findViewById(R.id.player_view)
        controls = findViewById(R.id.controls)
        buffering = findViewById(R.id.buffering)
        errorPanel = findViewById(R.id.error_panel)
        errorText = findViewById(R.id.error_text)
        externalHint = findViewById(R.id.external_hint)

        playerView.useController = false
        applyAspect()
        playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
        playerView.setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
        playerView.keepScreenOn = true

        findViewById<View>(R.id.gesture_layer).setOnTouchListener(gestures)
        controls.listener = this
        controls.setSkipPoints(options.skipIntroMs, options.skipOutroMs)
        controls.setPipEnabled(options.pipEnabled)
        queue = options.queue
        updateQueueControls()
        applyOrientation()

        findViewById<View>(R.id.btn_external).setOnClickListener { openExternal() }
        findViewById<View>(R.id.btn_retry).setOnClickListener { retry() }

        startPositionMs = savedInstanceState?.getLong(STATE_POSITION, -1L)?.takeIf { it >= 0L }
            ?: resolveStartPosition()
        session = PlaybackSession(startPositionMs, savedInstanceState?.getFloat(STATE_SPEED, initialSpeed()) ?: initialSpeed())
        // 定时停止：起播参数里给的是「从现在起的毫秒数」，先折成绝对截止时间；
        // 之后换集只沿用这个时间点，不会每集重新计时（审计 M-P4）。
        sleepDeadlineMs = savedInstanceState?.getLong(STATE_DEADLINE, -1L)?.takeIf { it >= 0L }
            ?: PlayerMath.sleepDeadline(SystemClock.elapsedRealtime(), options.sleepTimerMs)
        preparePlayer(startPositionMs, autoPlay = savedInstanceState?.getBoolean(STATE_PLAY, true) ?: true)
    }

    /** 双击秒数与长按倍速来自设置（P2-11：不再硬编码 10s / 2x）。 */
    private fun applyGestureOptions() {
        if (!::gestures.isInitialized) return
        val seek = options.doubleTapSeekMs.takeIf { it > 0L } ?: DEFAULT_DOUBLE_TAP_SEEK_MS
        gestures.forwardMs = seek
        gestures.backwardMs = seek
        gestures.boostSpeed = PlayerPrefs.clampSpeed(options.longPressSpeed)
    }

    /**
     * 画面比例来自设置或控制条「更多 → 画面比例」（fit / fill / stretch / 16:9 / 4:3）。
     *
     * 固定比例档（16:9 / 4:3）按「能放进屏幕的最大画框」算：竖屏受宽度限制、横屏受高度限制，
     * 避免横屏 16:9 时画框比屏幕还高被裁掉。取消固定比例时要把画框还原成 MATCH_PARENT，
     * 否则循环回「自适应」还会停在上一档的小画框里。
     */
    private fun applyAspect() {
        if (!::playerView.isInitialized) return
        val ratio = options.aspect.fixedRatio
        if (ratio != null) {
            // 固定比例：整块画框按屏幕算高度并居中，左右/上下留黑边。
            val screenWidth = resources.displayMetrics.widthPixels.coerceAtLeast(1)
            val screenHeight = resources.displayMetrics.heightPixels.coerceAtLeast(1)
            val width = minOf(screenWidth, (screenHeight * ratio).toInt()).coerceAtLeast(1)
            val height = (width / ratio).toInt().coerceAtLeast(1)
            playerView.layoutParams = FrameLayout.LayoutParams(width, height).apply {
                gravity = android.view.Gravity.CENTER
            }
            playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        } else {
            val lp = playerView.layoutParams
            if (lp !is FrameLayout.LayoutParams ||
                lp.width != FrameLayout.LayoutParams.MATCH_PARENT ||
                lp.height != FrameLayout.LayoutParams.MATCH_PARENT
            ) {
                playerView.layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
            playerView.resizeMode = when (options.aspect) {
                PlayerAspect.FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                PlayerAspect.STRETCH -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
            }
        }
    }

    /**
     * 重力感应横屏（设置 `player.gravity_rotate`）：
     * 开启时允许传感器把画面转横屏，关闭时交回系统默认；
     * 详情页「竖屏全屏」进来（[PlaybackOptions.forcePortrait]）则锁竖屏。
     */
    private fun applyOrientation() {
        requestedOrientation = when {
            options.forcePortrait -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            options.gravityRotate -> ActivityInfo.SCREEN_ORIENTATION_SENSOR
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    private fun resolveStartPosition(): Long {
        if (options.startPositionMs > 0L) return options.startPositionMs
        if (!options.rememberPosition || source.isPrivate || source.live) return 0L
        return prefs.positionOf(source.resumeKey)
    }

    private fun preparePlayer(startMs: Long, autoPlay: Boolean = true) {
        releasePlayer()
        errorPanel.visibility = View.GONE
        lastError = null

        val factory = MediaItemFactory(defaultUserAgent())
        val exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(factory.mediaSourceFactory(source))
            .build()
            .apply {
                setAudioAttributes(AudioAttributes.DEFAULT, true)
                setHandleAudioBecomingNoisy(true)
                // 队列里有多条时不用 REPEAT_MODE_ALL（那只会单曲重复），改由 onEnded 手动连播。
                repeatMode = when (options.effectiveLoopMode) {
                    PlayerLoopMode.ONE -> Player.REPEAT_MODE_ONE
                    PlayerLoopMode.ALL ->
                        if (PlayerMath.queueAvailable(queue?.size ?: 0)) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ONE
                    PlayerLoopMode.OFF -> Player.REPEAT_MODE_OFF
                }
                // 回前台重建时沿用离开前的播放状态：暂停着切出去再回来，不该自己播起来。
                playWhenReady = autoPlay
            }
        player = exo
        playerView.player = exo
        exo.addListener(playerListener)
        exo.setMediaItem(factory.build(source), startMs.coerceAtLeast(0L))
        exo.prepare()
        exo.setPlaybackSpeed(currentSpeed())

        controls.attach(exo, displayTitle())
        controls.setSpeedLabel(currentSpeed())
        controls.setSkipPoints(options.skipIntroMs, options.skipOutroMs)
        updateQueueControls()
        scheduleSleepTimer()
        updatePipParams()
    }

    /**
     * 按 [sleepDeadlineMs] 重新安排定时停止。
     *
     * 唯一状态是绝对截止时间：`preparePlayer()` 在连播换集/回前台重建时也会调用这里，
     * 只要截止时间没到就顺着剩余时间继续排，不会每换一集重新计 N 分钟（审计 M-P4）。
     * [sleepDeadlineMs] <= 0 表示没有定时（或已执行完），只把顶栏提示清掉。
     */
    private fun scheduleSleepTimer() {
        sleepHandler.removeCallbacks(sleepStopRunnable)
        if (::controls.isInitialized) controls.setSleepDeadline(sleepDeadlineMs)
        if (sleepDeadlineMs <= 0L) return
        val remaining = PlayerMath.sleepRemainingUntil(sleepDeadlineMs, SystemClock.elapsedRealtime())
        if (remaining <= 0L) fireSleepStop() else sleepHandler.postDelayed(sleepStopRunnable, remaining)
    }

    /** 定时到点：暂停播放、清掉定时状态（再换集不会重复触发），并提示。 */
    private fun fireSleepStop() {
        sleepDeadlineMs = 0L
        options = options.copy(sleepTimerMs = 0L)
        if (::controls.isInitialized) {
            controls.setSleepDeadline(0L)
            controls.flashFeedback(getString(R.string.player_sleep_stop))
        }
        // 缓冲和回前台重建时 isPlaying 为 false，也必须清掉待播放意图。
        player?.pause()
    }

    /** 控制条「更多 → 定时停止」选了 N 分钟：从现在起算，覆盖上一次的截止时间。 */
    private fun setSleepTimer(minutes: Int) {
        val duration = PlayerMath.sleepTimerMs(minutes)
        sleepDeadlineMs = PlayerMath.sleepDeadline(SystemClock.elapsedRealtime(), duration)
        options = options.copy(sleepTimerMs = duration)
        scheduleSleepTimer()
        controls.flashFeedback(getString(R.string.player_sleep_set, minutes))
    }

    /** 控制条「更多 → 定时停止 → 取消定时」。 */
    private fun cancelSleepTimer() {
        sleepDeadlineMs = 0L
        options = options.copy(sleepTimerMs = 0L)
        sleepHandler.removeCallbacks(sleepStopRunnable)
        controls.setSleepDeadline(0L)
        controls.flashFeedback(getString(R.string.player_sleep_canceled))
    }

    private fun currentSpeed(): Float = session?.snapshot?.speed ?: initialSpeed()

    /**
     * 换集时沿用的倍速：优先取本次会话记录的速度（用户在倍速弹层选的值），
     * 会话还没建立时用播放器当前速度，最后才回落到设置默认值——只有冷启动/首次起播才该读设置。
     * 不用 player.playbackParameters 打头：长按临时倍速只改播放器，不该被换集固化成默认倍速。
     */
    private fun ongoingSpeed(): Float =
        session?.snapshot?.speed ?: player?.playbackParameters?.speed ?: initialSpeed()

    private fun initialSpeed(): Float =
        if (options.rememberSpeed) prefs.playbackSpeed else PlayerPrefs.clampSpeed(options.speed)

    private fun displayTitle(): String =
        source.title?.takeIf { it.isNotBlank() }
            ?: source.pageTitle?.takeIf { it.isNotBlank() }
            ?: runCatching { java.net.URI(source.url).host }.getOrNull()
            ?: getString(R.string.player_error)

    private fun defaultUserAgent(): String = runCatching { WebSettings.getDefaultUserAgent(this) }
        .getOrDefault("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            buffering.visibility =
                if (playbackState == Player.STATE_BUFFERING && player?.playWhenReady == true) View.VISIBLE
                else View.GONE
            if (playbackState == Player.STATE_ENDED) {
                savePosition()
                autoPlayNextIfNeeded()
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) updatePipParams()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            buffering.visibility =
                if (!isPlaying && player?.playbackState == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) updatePipParams()
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            videoAspect = PlayerMath.safeAspect(videoSize.width, videoSize.height)
            updatePipParams()
        }

        override fun onPlayerError(error: PlaybackException) {
            lastError = error
            buffering.visibility = View.GONE
            errorText.text = describeError(error)
            // 内置播放失败常见原因是防盗链/鉴权；外部播放器拿不到请求头，先讲清楚再让用户点。
            externalHint.visibility =
                if (source.hasHeadersExternalPlayersCannotInherit) View.VISIBLE else View.GONE
            errorPanel.visibility = View.VISIBLE
            controls.setControlsVisible(true)
        }
    }

    private fun describeError(error: PlaybackException): String = when (error.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> getString(R.string.player_error_network)

        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> getString(R.string.player_error_unsupported)

        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED -> getString(R.string.player_error_source)

        else -> getString(R.string.player_error)
    }

    private fun updatePipParams() {
        val autoEnter = options.autoPipOnLeave && (player?.isPlaying == true) && pip.isSupported
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            pip.updateParams(videoAspect, autoEnter = autoEnter)
        } else if (videoAspect != null) {
            pip.updateParams(videoAspect)
        }
    }

    // ---------- PlayerControlsView.Listener ----------

    override fun onPlayPauseClick() {
        val p = player ?: return
        val replayPosition = PlayerMath.replayPositionIfEnded(p.playbackState == Player.STATE_ENDED)
        if (replayPosition != null) {
            p.seekTo(replayPosition)
            p.play()
        } else if (p.playWhenReady) p.pause() else p.play()
    }

    override fun onSeekTo(positionMs: Long, fromUser: Boolean) {
        player?.seekTo(positionMs.coerceAtLeast(0L))
    }

    override fun onBackClick() {
        finish()
    }

    /** 控制条顶栏的常驻入口（按钮在 `view_player_controls.xml` 里，由 [PlayerControlsView] 上报）。 */
    override fun onOpenExternalClick() {
        chooseExternalPlayer()
    }

    override fun onPipClick() {
        if (!options.pipEnabled) return
        if (!pip.isSupported) {
            Toast.makeText(this, R.string.player_pip_unsupported, Toast.LENGTH_SHORT).show()
            return
        }
        updatePipParams()
        pip.enter()
    }

    override fun onSpeedClick(anchor: View) {
        val labels = PlayerPrefs.SPEED_STEPS.map { PlayerPrefs.speedLabel(it) }.toTypedArray()
        val current = currentSpeed()
        val checked = PlayerPrefs.SPEED_STEPS.indexOfFirst { PlayerMath.nearlyEquals(it, current) }
        AlertDialog.Builder(this)
            .setTitle(R.string.player_speed_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                applySpeed(PlayerPrefs.SPEED_STEPS[which])
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun applySpeed(speed: Float) {
        val v = PlayerPrefs.clampSpeed(speed)
        session?.setSpeed(v)
        player?.setPlaybackSpeed(v)
        controls.setSpeedLabel(v)
        if (options.rememberSpeed) prefs.playbackSpeed = v
    }

    override fun onFullscreenClick() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        requestedOrientation = if (landscape) {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    override fun onSkipIntroClick() {
        val duration = player?.duration ?: 0L
        player?.seekTo(PlayerMath.skipIntroTarget(duration, options.skipIntroMs))
        controls.flashFeedback(getString(R.string.player_skip_intro))
    }

    override fun onSkipOutroClick() {
        val duration = player?.duration ?: return
        if (duration > 0) {
            player?.seekTo(duration)
            controls.flashFeedback(getString(R.string.player_skip_outro))
        }
    }

    override fun onLockChanged(locked: Boolean) {
        if (locked) {
            hideSystemBars()
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // ---------- 播放列表（P0-4） ----------

    override fun onPreviousClick() {
        val current = queue ?: return
        val target = current.previous(loop = options.effectiveLoopMode == PlayerLoopMode.ALL)
            ?: run {
                Toast.makeText(this, R.string.player_no_previous, Toast.LENGTH_SHORT).show()
                return
            }
        switchToQueue(target, autoPlay = true)
    }

    override fun onNextClick() {
        val current = queue ?: return
        val target = current.next(loop = options.effectiveLoopMode == PlayerLoopMode.ALL)
            ?: run {
                Toast.makeText(this, R.string.player_no_next, Toast.LENGTH_SHORT).show()
                return
            }
        switchToQueue(target, autoPlay = true)
    }

    override fun onPlaylistClick() {
        openQueuePicker()
    }

    /** 「选集/列表」：控制条右侧「列表」与「更多 → 选集」共用同一个弹层与同一套切集判断。 */
    private fun openQueuePicker() {
        val current = queue
        if (current == null || !PlayerMath.queueAvailable(current.size)) {
            Toast.makeText(this, R.string.player_playlist_single, Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.player_playlist_title)
            .setItems(QueuePicker.labels(current).toTypedArray()) { dialog, which ->
                dialog.dismiss()
                QueuePicker.select(current, which)?.let { switchToQueue(it, autoPlay = true) }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ---------- 控制条「更多」：下载 / 投屏 / 选集 / 定时停止 / 画面比例（M-P1） ----------

    /**
     * 原版 `custom_exo_playback_top_view` 的 5 个常驻入口。
     *
     * 控制条放不下 5 个图标（原版是展开式「更多功能」面板），这里收成顶栏一个「更多」按钮 +
     * 5 项弹层；每一项都带当前状态（选集 2/5、定时剩余、当前比例），点进去都是真实动作，
     * 缺前置条件时给明确原因，不做假成功。
     */
    override fun onMoreClick() {
        val items = listOf(
            getString(R.string.player_action_download),
            getString(R.string.player_action_cast),
            queueMenuLabel(),
            sleepMenuLabel(),
            getString(R.string.player_action_aspect, aspectLabel(options.aspect)),
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.player_more_title)
            .setItems(items.toTypedArray()) { dialog, which ->
                dialog.dismiss()
                when (which) {
                    0 -> downloadCurrentMedia()
                    1 -> castCurrentMedia()
                    2 -> openQueuePicker()
                    3 -> showSleepTimerDialog()
                    4 -> cycleAspect()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 「选集/列表（2/5）」；没有队列/只有一条时给「单集」，不假装有列表。 */
    private fun queueMenuLabel(): String {
        val position = queue?.positionLabel
            ?: return getString(R.string.player_action_playlist_none)
        return getString(R.string.player_action_playlist, position)
    }

    /** 「定时停止（剩余 12:34）」/「定时停止（未设置）」。 */
    private fun sleepMenuLabel(): String {
        val now = SystemClock.elapsedRealtime()
        if (!PlayerMath.sleepTimerActive(sleepDeadlineMs, now)) {
            return getString(R.string.player_action_sleep_off)
        }
        val remaining = PlayerMath.formatSleepRemaining(
            PlayerMath.sleepRemainingUntil(sleepDeadlineMs, now)
        )
        return getString(R.string.player_action_sleep_remaining, remaining)
    }

    /**
     * 下载当前媒体：复用 `OlfactServices.downloads`（本来给下载中心用），
     * 把嗅探到的请求头/来源页/UA 一起透传，防盗链站点才下得动。
     *
     * 下载模块未注册、DASH、直播流这三种「必然失败」的情况提前拦下并说明原因；
     * 其余失败（网络、防盗链）由下载中心如实报错。
     */
    private fun downloadCurrentMedia() {
        when (source.downloadBlock(player?.isCurrentMediaItemLive == true)) {
            PlaybackDownloadBlock.NO_URL -> {
                Toast.makeText(this, R.string.player_download_no_url, Toast.LENGTH_SHORT).show()
                return
            }
            PlaybackDownloadBlock.LIVE -> {
                Toast.makeText(this, R.string.player_download_live, Toast.LENGTH_SHORT).show()
                return
            }
            PlaybackDownloadBlock.DASH -> {
                Toast.makeText(this, R.string.player_download_dash, Toast.LENGTH_SHORT).show()
                return
            }
            null -> Unit
        }
        val center = OlfactServices.downloads ?: run {
            Toast.makeText(this, R.string.player_download_not_ready, Toast.LENGTH_SHORT).show()
            return
        }
        val request = source.toDownloadRequest()
        runCatching {
            center.enqueue(
                url = request.url,
                name = request.name,
                pageUrl = request.pageUrl,
                referer = request.referer,
                userAgent = request.userAgent,
                mimeType = request.mimeType,
                headers = request.headers,
            )
        }.onSuccess {
            controls.flashFeedback(getString(R.string.player_download_queued))
        }.onFailure { error ->
            Toast.makeText(
                this,
                getString(R.string.player_download_failed, error.message.orEmpty()),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    /**
     * 投屏当前媒体：复用 app 已有的 DLNA 弹层（`CastDialog`：SsdpDiscovery + AVTransport）。
     * player 模块不能反向依赖 app，所以走 [PlayerHost] 注册的实现；没注册时明确提示。
     */
    private fun castCurrentMedia() {
        val url = source.url
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) {
            Toast.makeText(this, R.string.player_cast_invalid_url, Toast.LENGTH_SHORT).show()
            return
        }
        val host = PlayerHost.actions ?: run {
            Toast.makeText(this, R.string.player_cast_not_ready, Toast.LENGTH_SHORT).show()
            return
        }
        if (source.hasHeadersExternalPlayersCannotInherit) {
            // 电视端拿不到手机端的 Cookie/Referer，先讲清楚，避免被当成投屏坏了。
            Toast.makeText(this, R.string.player_cast_headers_hint, Toast.LENGTH_LONG).show()
        }
        val opened = runCatching { host.openCast(this, source) }.getOrDefault(false)
        if (!opened) {
            Toast.makeText(this, R.string.player_cast_not_ready, Toast.LENGTH_SHORT).show()
            return
        }
        // 投屏后电视端会自己起播；手机继续本地播放就成了双声道。
        // 在打开投屏弹层后立即暂停本地播放，且不论投屏成功/取消都不自动恢复，由用户决定。
        player?.pause()
    }

    /** 定时停止：15/30/45/60/90 分钟；已设置时第一项变成「取消定时（剩余 …）」。 */
    private fun showSleepTimerDialog() {
        val now = SystemClock.elapsedRealtime()
        val active = PlayerMath.sleepTimerActive(sleepDeadlineMs, now)
        val labels = buildList {
            add(
                if (active) {
                    getString(
                        R.string.player_sleep_cancel_remaining,
                        PlayerMath.formatSleepRemaining(PlayerMath.sleepRemainingUntil(sleepDeadlineMs, now))
                    )
                } else {
                    getString(R.string.player_sleep_off)
                }
            )
            PlayerMath.SLEEP_MINUTE_OPTIONS.forEach { add(getString(R.string.player_sleep_minutes, it)) }
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.player_action_sleep)
            .setItems(labels.toTypedArray()) { dialog, which ->
                dialog.dismiss()
                if (which == 0) {
                    if (active) {
                        cancelSleepTimer()
                    } else {
                        Toast.makeText(this, R.string.player_sleep_none, Toast.LENGTH_SHORT).show()
                    }
                    return@setItems
                }
                setSleepTimer(PlayerMath.SLEEP_MINUTE_OPTIONS[which - 1])
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * 画面比例：点一次切到下一档（自适应 → 铺满 → 拉伸 → 16:9 → 4:3 → 自适应）。
     *
     * 复用 [applyAspect]；同时把新值写回设置（`player.aspect`），设置页与下次起播保持一致。
     * app 没注册 [PlayerHost] 时只在本次会话生效。
     */
    private fun cycleAspect() {
        val next = PlayerAspect.next(options.aspect)
        options = options.copy(aspect = next)
        applyAspect()
        val label = aspectLabel(next)
        controls.flashFeedback(getString(R.string.player_aspect_changed, label))
        PlayerHost.actions?.rememberAspect(next.key)
    }

    private fun aspectLabel(aspect: PlayerAspect): String = getString(
        when (aspect) {
            PlayerAspect.FIT -> R.string.player_aspect_fit
            PlayerAspect.FILL -> R.string.player_aspect_fill
            PlayerAspect.STRETCH -> R.string.player_aspect_stretch
            PlayerAspect.RATIO_16_9 -> R.string.player_aspect_16_9
            PlayerAspect.RATIO_4_3 -> R.string.player_aspect_4_3
        }
    )

    /** 换到队列里的某一条：保留当前 Activity / 窗口，只重建播放器（连播不回退）。 */
    private fun switchToQueue(target: PlaybackQueue, autoPlay: Boolean) {
        val item = target.current ?: return
        savePosition()
        // 换片前的进度要落盘；新片从自己的断点开始。
        queue = target
        options = options.copy(queue = target, startPositionMs = 0L)
        source = item.toSource()
        startPositionMs = resolveStartPosition()
        // 连播/「上一个/下一个」换集沿用正在用的倍速，不回到设置里的默认值。
        session = PlaybackSession(startPositionMs, ongoingSpeed())
        videoAspect = null
        lastError = null
        releasedInBackground = false
        // 同步本地 Intent；系统重建另由 onSaveInstanceState 保存下标。
        setIntent(PlaybackIntents.intent(this, source, options))
        applyGestureOptions()
        preparePlayer(startPositionMs, autoPlay = autoPlay)
        controls.setControlsVisible(true)
    }

    /** 循环方式为「列表循环」时，一集播完自动播下一条。 */
    private fun autoPlayNextIfNeeded() {
        // 单集循环由 ExoPlayer 的 REPEAT_MODE_ONE 负责，不再自动换集。
        // 「不循环」只表示播到列表末尾就停，不等于「每集播完都停」：
        // 从嗅探结果进入的队列默认是 OFF，之前这里直接 return，导致连播默认不成立。
        if (options.effectiveLoopMode == PlayerLoopMode.ONE || player?.playWhenReady != true) return
        val current = queue ?: return
        val target = current.next(loop = options.effectiveLoopMode == PlayerLoopMode.ALL) ?: return
        if (target.size <= 1) return
        switchToQueue(target, autoPlay = true)
    }

    private fun updateQueueControls() {
        if (!::controls.isInitialized) return
        val current = queue
        val wrap = options.effectiveLoopMode == PlayerLoopMode.ALL && PlayerMath.queueAvailable(current?.size ?: 0)
        controls.setQueueState(
            hasPrevious = wrap || current?.hasPrevious == true,
            hasNext = wrap || current?.hasNext == true,
            positionLabel = current?.positionLabel
        )
    }

    // ---------- PlayerGestureController.Host ----------

    override fun isLocked(): Boolean = controls.isLocked

    override fun onSingleTap() {
        controls.toggle()
    }

    override fun onSeekBy(deltaMs: Long) {
        val p = player ?: return
        val duration = p.duration.takeIf { it > 0 && it != C.TIME_UNSET } ?: 0L
        val target = PlayerMath.seekTarget(p.currentPosition, duration, deltaMs)
        p.seekTo(target)
        val seconds = (kotlin.math.abs(deltaMs) / 1000).toInt()
        controls.flashFeedback(
            if (deltaMs >= 0) getString(R.string.player_forward, seconds)
            else getString(R.string.player_backward, seconds)
        )
    }

    override fun onSpeedBoostStart() {
        speedBeforeBoost = player?.playbackParameters?.speed ?: currentSpeed()
        player?.setPlaybackSpeed(gestures.boostSpeed)
        controls.setSpeedLabel(gestures.boostSpeed)
        controls.flashFeedback(
            getString(R.string.player_speed_boost, PlayerPrefs.speedLabel(gestures.boostSpeed))
        )
    }

    override fun onSpeedBoostEnd() {
        player?.setPlaybackSpeed(PlayerMath.restoreSpeed(speedBeforeBoost))
        controls.setSpeedLabel(speedBeforeBoost)
    }

    // ---------- life cycle ----------

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!::pip.isInitialized || !options.autoPipOnLeave || !pip.isSupported || player?.isPlaying != true) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return // 系统已自动进入
        updatePipParams()
        pip.enter()
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            controls.setAutoHideEnabled(false)
            controls.setControlsVisible(false)
        } else {
            controls.setAutoHideEnabled(true)
            controls.setControlsVisible(true)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val newSource = PlaybackIntents.readSource(intent) ?: return
        val newOptions = PlaybackIntents.readOptions(intent)
        setIntent(intent)
        if (newSource == source && newOptions == options) return
        // 换片之前先把当前片的进度落盘，否则「看到一半点另一个视频」会丢进度。
        savePosition()
        source = newSource
        options = newOptions
        // 用户明确打开另一个视频：定时停止按新会话重新计时。
        sleepDeadlineMs = PlayerMath.sleepDeadline(SystemClock.elapsedRealtime(), newOptions.sleepTimerMs)
        queue = newOptions.queue
        startPositionMs = resolveStartPosition()
        session = PlaybackSession(startPositionMs, initialSpeed())
        videoAspect = null
        releasedInBackground = false
        applyGestureOptions()
        applyAspect()
        applyOrientation()
        controls.setSkipPoints(options.skipIntroMs, options.skipOutroMs)
        controls.setPipEnabled(options.pipEnabled)
        preparePlayer(startPositionMs)
    }

    /** Activity 已声明处理旋转，配置变化不会重建：固定比例画框要按新宽度重算。 */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::playerView.isInitialized) applyAspect()
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
    }

    override fun onStart() {
        super.onStart()
        // 之前 onStop 把播放器释放了（切后台、打开外部播放器…）：
        // 回前台必须按上次进度重建，不能留一个没有 player 的 PlayerView。
        if (releasedInBackground) {
            releasedInBackground = false
            val snapshot = session?.snapshot ?: return
            preparePlayer(snapshot.positionMs, autoPlay = snapshot.playWhenReady)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val snapshot = session?.snapshot ?: return
        outState.putInt(STATE_INDEX, queue?.index ?: -1)
        outState.putLong(STATE_DEADLINE, sleepDeadlineMs)
        outState.putFloat(STATE_SPEED, snapshot.speed)
        outState.putBoolean(STATE_PLAY, player?.playWhenReady ?: snapshot.playWhenReady)
        if (!source.live && player?.isCurrentMediaItemLive != true && !source.isPrivate) {
            outState.putLong(STATE_POSITION, player?.currentPosition ?: snapshot.positionMs)
        }
    }

    override fun onStop() {
        if (::gestures.isInitialized) gestures.cancel()
        player?.let { session?.capture(if (it.isCurrentMediaItemLive || source.live) 0L else it.currentPosition, currentSpeed(), it.playWhenReady) }
        savePosition()
        if (player != null && !isInPictureInPictureModeCompat()) {
            releasePlayer()
            releasedInBackground = true
        }
        super.onStop()
    }

    override fun onDestroy() {
        releasePlayer()
        if (::controls.isInitialized) controls.detach()
        super.onDestroy()
    }

    private fun isInPictureInPictureModeCompat(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPictureInPictureMode

    private fun savePosition() {
        val p = player ?: return
        if (!options.rememberPosition || source.isPrivate || source.live || p.isCurrentMediaItemLive) return
        val duration = p.duration
        val position = p.currentPosition
        if (duration > 0 && position >= duration - END_THRESHOLD_MS) {
            prefs.clearPosition(source.resumeKey)
        } else if (position > 0) {
            prefs.savePosition(source.resumeKey, position)
        }
    }

    private fun releasePlayer() {
        sleepHandler.removeCallbacks(sleepStopRunnable)
        if (::controls.isInitialized) controls.detach()
        player?.removeListener(playerListener)
        player?.release()
        player = null
        if (::playerView.isInitialized) playerView.player = null
    }

    private fun retry() {
        val position = player?.currentPosition ?: startPositionMs
        preparePlayer(position)
    }

    private fun openExternal() {
        // 先提示再拉起 chooser：外部播放器没有本页的 Cookie/Referer（见 ExternalPlayerTarget.passHeaders
        // 现状为全部 false），缺头时多半还是播不了，避免用户把「两个播放器都坏了」当成播放器问题。
        if (source.hasHeadersExternalPlayersCannotInherit) {
            Toast.makeText(this, R.string.player_external_headers_hint, Toast.LENGTH_LONG).show()
        }
        if (!FallbackPlayer.open(this, source)) {
            Toast.makeText(this, R.string.player_no_external, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * 控制条常驻的「用其他应用打开」：优先列出设备上真实安装的播放器（[FallbackPlayer.availableTargets]），
     * 没有安装目标时退回系统选择器；有请求头时先提示外部播放器无法继承。
     */
    private fun chooseExternalPlayer() {
        if (source.hasHeadersExternalPlayersCannotInherit) {
            Toast.makeText(this, R.string.player_external_headers_hint, Toast.LENGTH_LONG).show()
        }
        val targets = FallbackPlayer.availableTargets(this)
        if (targets.isEmpty()) {
            if (!FallbackPlayer.open(this, source)) {
                Toast.makeText(this, R.string.player_no_external, Toast.LENGTH_SHORT).show()
            }
            return
        }
        val labels = targets.map { FallbackPlayer.chooserLabel(it) } + getString(R.string.player_external_chooser)
        AlertDialog.Builder(this)
            .setTitle(R.string.player_open_external)
            .setItems(labels.toTypedArray()) { _, which ->
                val target = targets.getOrNull(which)
                if (!FallbackPlayer.open(this, source, target)) {
                    Toast.makeText(this, R.string.player_no_external, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun hideSystemBars() {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::controls.isInitialized && !controls.isLocked) hideSystemBars()
    }

    companion object {
        private const val STATE_INDEX = "player.index"
        private const val STATE_POSITION = "player.position"
        private const val STATE_DEADLINE = "player.deadline"
        private const val STATE_SPEED = "player.speed"
        private const val STATE_PLAY = "player.play"
        /** 设置里没给有效值时的兜底：双击 ±10s、长按 2x。 */
        private const val DEFAULT_DOUBLE_TAP_SEEK_MS = 10_000L
        private const val END_THRESHOLD_MS = 3_000L
    }
}
