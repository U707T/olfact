package cn.olfact.app.ui.reader

/**
 * 阅读页字号三档。原版阅读模式底部工具栏只有「小 / 标准 / 大」三档，
 * 这里把三档对应的字号、行距一起定义，避免界面层散落魔法数字。
 */
enum class ReaderFontSize(val label: String, val sp: Float, val titleSp: Float, val lineSpacing: Float) {
    SMALL("小", 16f, 21f, 1.55f),
    NORMAL("标准", 18f, 24f, 1.6f),
    LARGE("大", 21f, 28f, 1.65f),
    ;

    /** 点一下循环到下一档（大 → 小）。 */
    fun next(): ReaderFontSize = entries[(ordinal + 1) % entries.size]

    companion object {
        /** 设置里存的是下标；越界（脏值）钳到合法区间，不崩。 */
        fun fromIndex(index: Int): ReaderFontSize = entries[index.coerceIn(0, entries.lastIndex)]
    }
}

/**
 * 阅读页背景两档（亮 / 夜间）。
 *
 * 颜色写死在这里而不是走主题资源：原版阅读模式的亮/暗是**页面内部**的独立选择，
 * 与全站 DayNight 开关无关；写死 ARGB 才能保证用户点「夜间」立刻变暗、不被系统主题覆盖。
 */
enum class ReaderTheme(
    val label: String,
    val background: Int,
    val surface: Int,
    val text: Int,
    val secondary: Int,
    val chip: Int,
    val highlight: Int,
) {
    LIGHT(
        "亮色",
        0xFFF6F4F0.toInt(),
        0xFFFFFDFA.toInt(),
        0xFF1F1F1F.toInt(),
        0xFF7C7A76.toInt(),
        0x12000000,
        0x2E7C4DFF,
    ),
    DARK(
        "夜间",
        0xFF15161A.toInt(),
        0xFF1E2026.toInt(),
        0xFFE6E6E6.toInt(),
        0xFF9A9A9A.toInt(),
        0x1FFFFFFF,
        0x3880B4FF,
    ),
    ;

    val isDark: Boolean get() = this == DARK

    /** 亮 ↔ 暗。 */
    fun toggled(): ReaderTheme = if (this == LIGHT) DARK else LIGHT

    /** 写设置用的稳定名字（小写），与 [fromName] 对称。 */
    fun storeName(): String = name.lowercase()

    companion object {
        fun fromName(name: String?): ReaderTheme =
            if (name?.trim().equals(DARK.name, ignoreCase = true)) DARK else LIGHT
    }
}

/**
 * 阅读进度换算（纯函数，单测覆盖边界）。
 *
 * 进度定义：已滚过的距离 / 可滚距离。内容不足一屏时视为「已读完」（100%），
 * 这样短文章的进度条不会永远停在 0%。
 */
object ReaderProgress {

    fun percent(scrollY: Int, contentHeight: Int, viewportHeight: Int): Int {
        val scrollable = contentHeight - viewportHeight
        if (scrollable <= 0) return 100
        val y = scrollY.coerceAtLeast(0)
        return ((y.toLong() * 100L) / scrollable).toInt().coerceIn(0, 100)
    }

    /** 顶栏展示的百分比文案。 */
    fun label(percent: Int): String = "${percent.coerceIn(0, 100)}%"
}

/**
 * 正文段落拆分与「能不能进阅读模式」的判定（纯逻辑，单测覆盖）。
 *
 * 抽取器（[cn.olfact.ai.summarize.ReadabilityExtractor]）输出的段落之间用空行分隔，
 * 段内允许有单个换行；这里把单换行折成空格，保证一个屏幕段落就是一整句话。
 */
object ReaderParagraphs {

    /** 少于这么多字符视为「抽不到正文」，明确提示失败而不是给一个空页面。 */
    const val MIN_READABLE_CHARS = 80

    private val BLANK_LINE = Regex("\n[ \t\u00A0]*\n+")
    private val INLINE_SPACE = Regex("[ \t\u00A0]+")
    private val LINE_BREAK = Regex("[ \t]*\n[ \t]*")

    fun split(text: String): List<String> = text
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .split(BLANK_LINE)
        .map { normalizeParagraph(it) }
        .filter { it.isNotEmpty() }

    fun isReadable(text: String, paragraphs: List<String> = split(text)): Boolean =
        text.trim().length >= MIN_READABLE_CHARS && paragraphs.isNotEmpty()

    private fun normalizeParagraph(paragraph: String): String =
        paragraph.replace(INLINE_SPACE, " ").replace(LINE_BREAK, " ").trim()
}

/**
 * 阅读页的固定文案。
 *
 * 「本页无法进入阅读模式」是 rc28 计划 W1 明确要求的那句话（抽取失败必须明确提示），
 * 单测把它当契约锁住，避免以后被改成「跳协议页」或静默返回。
 */
object ReaderTexts {

    const val EXTRACT_FAILED = "本页无法进入阅读模式"
    const val NO_CONTENT = "没有可阅读的网址或正文"
    const val FETCH_FAILED = "正文加载失败，请检查网络后重试"

    private const val EXTRACT_HINT =
        "该页面可能是视频、图片或需要登录的页面，正文太少无法重排。可以返回浏览器继续浏览，或换一篇以文字为主的文章再试。"
    private const val FETCH_HINT =
        "网络不可用、超时或页面拒绝访问。可以返回浏览器刷新后再进入阅读模式。"
    private const val NO_CONTENT_HINT =
        "当前页面没有可提取的地址。请先在浏览器里打开一篇文章，再从菜单进入阅读模式。"

    /** 失败提示的补充说明（按失败原因给不同的下一步建议）。 */
    fun hintFor(message: String): String = when (message) {
        FETCH_FAILED -> FETCH_HINT
        NO_CONTENT -> NO_CONTENT_HINT
        else -> EXTRACT_HINT
    }

    /** 顶栏/正文标题：没抽到标题时退回「阅读模式」，不留空白。 */
    fun titleOrFallback(raw: String?): String =
        raw?.trim()?.takeIf { it.isNotEmpty() } ?: "阅读模式"

    /** 正文说明行：站点 · 段数 · 字数（缺项自动省略，不留「null」）。 */
    fun statsLabel(paragraphCount: Int, charCount: Int, siteName: String?): String {
        val parts = ArrayList<String>(3)
        siteName?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
        if (paragraphCount > 0) parts += "$paragraphCount 段"
        if (charCount > 0) parts += "$charCount 字"
        if (parts.isEmpty()) parts += "$paragraphCount 段"
        return parts.joinToString(" · ")
    }
}
