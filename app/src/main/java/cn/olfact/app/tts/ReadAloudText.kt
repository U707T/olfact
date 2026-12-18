package cn.olfact.app.tts

import java.util.Locale

/**
 * 一段待朗读的文本。
 *
 * [paragraphIndex] 是它在正文段落里的下标：朗读时用它把当前段高亮出来。
 * 一段长正文会被切成多段（见 [ReadAloudText.segments]），同一段落的多段共用同一下标，
 * 这样引擎一段一段读、界面一段一段高亮，暂停也能从当前段继续。
 */
data class ReadSegment(val paragraphIndex: Int, val text: String)

/**
 * 朗读的纯逻辑：切段、推进、语速与文案。**不依赖 Android**，可直接跑 JVM 单测。
 *
 * 为什么必须自己切段：
 * - Android `TextToSpeech.getMaxSpeechInputLength()` 只有 4000 字符，整篇丢进去会被截断；
 * - 一句话太长时引擎的停顿会很怪，按句末标点切开听起来更像「朗读」而不是一口气念完；
 * - 切段后才能实现「读到哪里高亮哪里」以及暂停后从当前段继续。
 */
object ReadAloudText {

    /** 单段上限：远小于引擎的 4000 字符上限，长句切碎后引擎停顿也更自然。 */
    const val MAX_SEGMENT_CHARS = 280

    /** 语速默认值与可用区间（与原版「朗读语速」一致：0.5x ~ 2.5x，默认 1.0x）。 */
    const val DEFAULT_SPEED = 1.0f
    const val MIN_SPEED = 0.5f
    const val MAX_SPEED = 2.5f

    /** 界面点「语速」时循环的档位。 */
    val SPEED_PRESETS = listOf(0.8f, 1.0f, 1.2f, 1.5f, 2.0f)

    /** 正文为空时的提示。 */
    const val EMPTY_MESSAGE = "没有可朗读的正文"

    /** 设备没有 TTS 引擎时的提示（原版「朗读引擎」裁剪项）。 */
    const val NO_ENGINE_MESSAGE = "未检测到系统朗读引擎，请先安装「Google 文字转语音」等 TTS 引擎"

    /** 引擎在但没装中文语音包时的提示。 */
    const val NO_CHINESE_MESSAGE = "当前朗读引擎缺少中文语音包，请在系统「文字转语音」设置中安装"

    private val SENTENCE_END = Regex("(?<=[。！？!?；;])")
    private val INLINE_SPACE = Regex("[ \\t\\u00A0]+")

    /**
     * 把正文段落切成朗读段：短段落合并成一段，超长段落按句末标点再按长度硬切。
     *
     * @param paragraphs 正文段落（[cn.olfact.app.ui.reader.ReaderParagraphs.split] 的结果）
     * @param limit 单段上限，<= 0 时用 [MAX_SEGMENT_CHARS]
     */
    fun segments(paragraphs: List<String>, limit: Int = MAX_SEGMENT_CHARS): List<ReadSegment> {
        val safeLimit = if (limit <= 0) MAX_SEGMENT_CHARS else limit
        val out = ArrayList<ReadSegment>()
        paragraphs.forEachIndexed { index, paragraph ->
            val text = normalize(paragraph)
            if (text.isEmpty()) return@forEachIndexed
            chunks(text, safeLimit).forEach { out += ReadSegment(index, it) }
        }
        return out
    }

    /** 单段文本切分（[segments] 的内部步骤，单测直接覆盖）。 */
    fun chunks(text: String, limit: Int = MAX_SEGMENT_CHARS): List<String> {
        val normalized = normalize(text)
        if (normalized.isEmpty()) return emptyList()
        val safeLimit = if (limit <= 0) MAX_SEGMENT_CHARS else limit
        if (normalized.length <= safeLimit) return listOf(normalized)

        val out = ArrayList<String>()
        val builder = StringBuilder()
        normalized.split(SENTENCE_END).forEach { sentence ->
            hardSplit(sentence, safeLimit).forEach { piece ->
                if (piece.isEmpty()) return@forEach
                // 拼得下一句就继续拼，拼不下就把已拼的收尾
                if (builder.isEmpty() || builder.length + piece.length <= safeLimit) {
                    builder.append(piece)
                } else {
                    out += builder.toString()
                    builder.setLength(0)
                    builder.append(piece)
                }
            }
        }
        if (builder.isNotEmpty()) out += builder.toString()
        return out.filter { it.isNotBlank() }
    }

    /**
     * 从哪一段开始读：取第一个「段落下标 >= 目标」的朗读段。
     *
     * 用户滚到第 8 段才点「朗读全文」时，从第 8 段开始比从第 1 段开始更符合直觉；
     * 目标越界时退回最后一段，不越界崩溃。
     */
    fun segmentIndexForParagraph(segments: List<ReadSegment>, paragraphIndex: Int): Int {
        if (segments.isEmpty()) return -1
        val index = segments.indexOfFirst { it.paragraphIndex >= paragraphIndex }
        return if (index >= 0) index else segments.lastIndex
    }

    /** 下一段下标；读完返回 -1（界面据此收尾并清高亮）。 */
    fun advance(current: Int, count: Int): Int {
        val next = current + 1
        return if (next in 0 until count) next else -1
    }

    /** 读设置里的字符串语速（"1.0"），解析失败或非法值退回默认 1.0。 */
    fun parseSpeed(raw: String?): Float {
        val value = raw?.trim()?.toFloatOrNull() ?: return DEFAULT_SPEED
        return clampSpeed(value)
    }

    /** 语速钳制：NaN / 非正数回默认，超出区间取边界。 */
    fun clampSpeed(value: Float): Float {
        if (value.isNaN() || value <= 0f) return DEFAULT_SPEED
        return value.coerceIn(MIN_SPEED, MAX_SPEED)
    }

    /** 下一个语速档位（2.0 之后回到 0.8）。 */
    fun nextSpeed(current: Float): Float {
        val clamped = clampSpeed(current)
        return SPEED_PRESETS.firstOrNull { it > clamped + 0.01f } ?: SPEED_PRESETS.first()
    }

    /** 按钮文案，例如 "1.0x"。 */
    fun formatSpeed(speed: Float): String =
        String.format(Locale.US, "%.1fx", clampSpeed(speed))

    /** 写回设置 `more.tts_speed` 的字符串形式，固定一位小数，例如 "1.0"。 */
    fun storeSpeed(speed: Float): String =
        String.format(Locale.US, "%.1f", clampSpeed(speed))

    /** 归一化：换行/全角空格折叠掉，避免引擎把空白念成停顿。 */
    fun normalize(text: String): String = text
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .replace(INLINE_SPACE, " ")
        .replace('\n', ' ')
        .trim()

    /** 超长句硬切：优先在空格处断，避免把英文单词劈成两半。 */
    private fun hardSplit(text: String, limit: Int): List<String> {
        if (text.length <= limit) return listOf(text)
        val out = ArrayList<String>()
        var start = 0
        while (start < text.length) {
            var end = (start + limit).coerceAtMost(text.length)
            if (end < text.length) {
                val space = text.lastIndexOf(' ', end - 1)
                if (space > start + limit / 2) end = space + 1
            }
            out += text.substring(start, end)
            start = end
        }
        return out
    }
}
