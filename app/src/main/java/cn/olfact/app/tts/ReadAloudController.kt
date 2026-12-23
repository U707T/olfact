package cn.olfact.app.tts

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * 朗读控制器：包一层系统 [TextToSpeech]，做「正文分段顺序朗读 + 暂停/继续/停止 + 语速」。
 *
 * 与原版的边界（rc28 Wave-2 W2）：
 * - **不做后台常驻服务**：原版是 `ReadAloudService` + 通知栏常驻；本工程只在 **前台 Activity**
 *   生命周期内朗读，Activity 一停就 [stop]，返回桌面不再出声；
 * - 无引擎 / 缺中文语音包时通过 [Callbacks] 明确提示安装，不静默失败；
 * - 语速只对「之后提交的朗读」生效，所以调速时会重播当前段（否则用户听不出区别）。
 *
 * 线程约定：所有 [Callbacks] 都在主线程回调（`TextToSpeech` 的进度回调来自 Binder 线程，
 * 这里统一 post 到主线程），界面层可以直接改 View。
 */
class ReadAloudController(
    private val context: Context,
    private val callbacks: Callbacks,
) {

    /** 朗读状态：空闲 / 正在读 / 已暂停（暂停后可继续）。 */
    enum class State { IDLE, SPEAKING, PAUSED }

    interface Callbacks {
        fun onStateChanged(state: State)

        /** 开始读某一段（[paragraphIndex] 是正文段落下标，界面据此高亮）。 */
        fun onSegment(paragraphIndex: Int)

        /** 全文读完（不是用户主动停）。 */
        fun onFinished()

        /** 设备没有 TTS 引擎。 */
        fun onEngineMissing()

        /** 朗读失败 / 缺中文语音包 / 没有正文。 */
        fun onError(message: String)
    }

    private val main = Handler(Looper.getMainLooper())

    private var engine: TextToSpeech? = null
    /** 引擎实例代号：重试时旧引擎可能晚到 onInit，用代号把过期回调丢掉。 */
    private var engineToken = 0
    private var ready = false
    private var unavailable = false
    private var released = false
    private var languageOk = true

    /** 引擎初始化完成前点了「朗读全文」时，记住从哪一段开始。 */
    private var pendingSegment = -1
    private var speechRequested = false

    private var segments: List<ReadSegment> = emptyList()
    private var index = -1

    /** 每次 stop/pause/重播都自增：旧 utterance 的 onDone 回调直接丢弃，避免「停了又自己读」。 */
    private var generation = 0

    private var speed = ReadAloudText.DEFAULT_SPEED

    var state: State = State.IDLE
        private set

    /** 正在读的正文段落下标；未在读时 -1。 */
    val currentParagraph: Int
        get() = segments.getOrNull(index)?.paragraphIndex ?: -1

    val isActive: Boolean
        get() = state != State.IDLE

    /**
     * 预初始化引擎（约几百毫秒）。进阅读页就调用，用户点「朗读全文」时才不用等。
     * 失败不弹窗：等用户真的点了朗读，再通过 [Callbacks.onEngineMissing] 提示安装。
     */
    fun prepare() {
        if (released || engine != null || unavailable) return
        // 不先做「系统里有没有 TTS 服务」的包查询：Android 11+ 的包可见性会让 queryIntentServices
        // 在没声明 <queries> 时返回空，误判成「没有引擎」。这里直接初始化，由 onInit 的返回值定论。
        engineToken += 1
        val token = engineToken
        engine = TextToSpeech(context.applicationContext) { status -> onEngineInit(token, status) }
    }

    /**
     * 开始朗读。
     *
     * @param paragraphs 正文段落（界面里按段渲染的文本）
     * @param fromParagraph 从哪一段开始（默认 0；阅读页默认从当前可见段开始）
     */
    fun start(paragraphs: List<String>, fromParagraph: Int = 0) {
        if (released) return
        speechRequested = true
        val list = ReadAloudText.segments(paragraphs)
        if (list.isEmpty()) {
            callbacks.onError(ReadAloudText.EMPTY_MESSAGE)
            return
        }
        if (unavailable) {
            // 用户可能刚去系统设置装完引擎回来：丢掉旧引擎重试一次，
            // 真装上了就能直接读；还是没有引擎时由 prepare() 统一提示，避免弹两次窗。
            resetEngine()
            if (unavailable) return
        }
        segments = list
        index = -1
        generation += 1
        speakAt(ReadAloudText.segmentIndexForParagraph(list, fromParagraph))
    }

    /** 暂停：引擎没有真正的暂停，这里停掉当前 utterance，继续时从当前段开头重读。 */
    fun pause() {
        if (state != State.SPEAKING) return
        generation += 1
        runCatching { engine?.stop() }
        setState(State.PAUSED)
    }

    /** 继续：从当前段开头重读（因为暂停时已经 stop，无法从句子中间接上）。 */
    fun resume() {
        if (state != State.PAUSED) return
        generation += 1
        speakAt(index.coerceAtLeast(0))
    }

    /** 停止：回到空闲并丢弃在途回调；Activity 的 onStop 也调它。 */
    fun stop() {
        generation += 1
        pendingSegment = -1
        speechRequested = false
        runCatching { engine?.stop() }
        index = -1
        if (state != State.IDLE) setState(State.IDLE)
    }

    /**
     * 设置语速（0.5x ~ 2.5x）。正在朗读时重播当前段，让用户立刻听到变化。
     */
    fun setSpeed(value: Float) {
        speed = ReadAloudText.clampSpeed(value)
        engine?.let { applySpeed(it) }
        if (state == State.SPEAKING && index in segments.indices) {
            generation += 1
            speakAt(index)
        }
    }

    /** Activity 销毁时释放引擎（必须调，否则 TextToSpeech 会持有 Activity）。 */
    fun release() {
        released = true
        generation += 1
        engineToken += 1
        ready = false
        pendingSegment = -1
        index = -1
        segments = emptyList()
        speechRequested = false
        state = State.IDLE
        val engine = this.engine
        this.engine = null
        if (engine != null) {
            runCatching { engine.stop() }
            runCatching { engine.shutdown() }
        }
    }

    // ---------------- 内部实现 ----------------

    private fun speakAt(target: Int) {
        if (released) return
        if (unavailable) {
            callbacks.onEngineMissing()
            return
        }
        val engine = this.engine
        if (!ready || engine == null) {
            // 引擎还在初始化：记住起点，初始化完成后自动开读
            pendingSegment = target
            prepare()
            return
        }
        if (target !in segments.indices) {
            finishSpeaking()
            return
        }
        if (!languageOk) {
            // 语音包可能刚装好：每次开读前重试一次设置语言
            languageOk = applyLanguage(engine)
            if (!languageOk) {
                setState(State.IDLE)
                callbacks.onError(ReadAloudText.NO_CHINESE_MESSAGE)
                return
            }
        }
        index = target
        pendingSegment = -1
        setState(State.SPEAKING)
        callbacks.onSegment(segments[target].paragraphIndex)
        val utteranceId = utteranceId(generation, target)
        val result = runCatching {
            // QUEUE_FLUSH：一次只读一段，下一段由 onDone 推进；暂停/停止用 generation 作废在途回调
            engine.speak(segments[target].text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        }.getOrDefault(TextToSpeech.ERROR)
        if (result != TextToSpeech.SUCCESS) {
            setState(State.IDLE)
            callbacks.onError("朗读启动失败，请检查系统「文字转语音」设置")
        }
    }

    private fun onEngineInit(token: Int, status: Int) {
        main.post {
            // 旧引擎（重试前创建的那个）的 onInit 晚到：状态不属于当前引擎，直接丢
            if (released || token != engineToken) return@post
            val engine = this.engine
            if (status != TextToSpeech.SUCCESS || engine == null) {
                unavailable = true
                ready = false
                if (speechRequested) callbacks.onEngineMissing()
                return@post
            }
            ready = true
            languageOk = applyLanguage(engine)
            applySpeed(engine)
            runCatching { engine.setOnUtteranceProgressListener(progressListener) }
            val pending = pendingSegment
            pendingSegment = -1
            if (pending >= 0) speakAt(pending)
        }
    }

    /** 优先简体中文；引擎不支持中文时退回系统语言（英文文章仍能读，中文会提示装语音包）。 */
    private fun applyLanguage(engine: TextToSpeech): Boolean {
        val chinese = runCatching { engine.setLanguage(Locale.SIMPLIFIED_CHINESE) }
            .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (chinese >= TextToSpeech.LANG_AVAILABLE) return true
        val fallback = runCatching { engine.setLanguage(Locale.getDefault()) }
            .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        return fallback >= TextToSpeech.LANG_AVAILABLE
    }

    private fun applySpeed(engine: TextToSpeech) {
        runCatching { engine.setSpeechRate(speed) }
    }

    /** 丢掉当前引擎重新初始化（装完引擎/语音包回来重试）。 */
    private fun resetEngine() {
        unavailable = false
        ready = false
        pendingSegment = -1
        val old = engine
        engine = null
        if (old != null) {
            runCatching { old.stop() }
            runCatching { old.shutdown() }
        }
        prepare()
    }

    private fun handleDone(gen: Int, target: Int) {
        if (released || gen != generation || target != index || state != State.SPEAKING) return
        val next = ReadAloudText.advance(target, segments.size)
        if (next < 0) finishSpeaking() else speakAt(next)
    }

    private fun finishSpeaking() {
        index = -1
        generation += 1
        setState(State.IDLE)
        callbacks.onFinished()
    }

    private fun postError(id: String?) {
        val (gen, target) = parseUtteranceId(id) ?: return
        main.post {
            if (released || gen != generation || target != index || state != State.SPEAKING) return@post
            index = -1
            generation += 1
            setState(State.IDLE)
            callbacks.onError("朗读失败，请检查系统「文字转语音」引擎")
        }
    }

    private fun setState(value: State) {
        if (state == value) return
        state = value
        callbacks.onStateChanged(value)
    }

    private fun utteranceId(gen: Int, target: Int): String = "$UTTERANCE_PREFIX$gen:$target"

    private fun parseUtteranceId(id: String?): Pair<Int, Int>? {
        if (id == null || !id.startsWith(UTTERANCE_PREFIX)) return null
        val parts = id.substring(UTTERANCE_PREFIX.length).split(':')
        if (parts.size != 2) return null
        val gen = parts[0].toIntOrNull() ?: return null
        val target = parts[1].toIntOrNull() ?: return null
        return gen to target
    }

    private val progressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit

        override fun onDone(utteranceId: String?) {
            val parsed = parseUtteranceId(utteranceId) ?: return
            main.post { handleDone(parsed.first, parsed.second) }
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) = Unit

        @Deprecated("基类里已弃用，但旧引擎仍只回调这个版本，必须覆盖")
        override fun onError(utteranceId: String?) {
            postError(utteranceId)
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            postError(utteranceId)
        }
    }

    private companion object {
        const val UTTERANCE_PREFIX = "olfact-read:"
    }
}
