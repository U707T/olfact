package cn.olfact.app.link

/**
 * 「搜索自动提取剪贴板」的纯 JVM 规则：只给一条候选，点按才打开或搜索。
 *
 * 不在取焦点时改写输入框，也不在后台读取剪贴板。
 */
object ClipboardSearch {
    const val MAX_INPUT_CHARS = 4_000
    const val MAX_TITLE_CHARS = 80
    const val MAX_DETAIL_CHARS = 300

    sealed class Target {
        data class Open(val url: String) : Target()
        data class Search(val query: String) : Target()
    }

    /** 去掉剪贴板首尾空白；空白内容不产生候选，过长内容只保留前 4000 字符。 */
    fun normalize(raw: CharSequence?): String? =
        raw?.toString()?.trim()?.take(MAX_INPUT_CHARS)?.takeIf { it.isNotEmpty() }

    fun target(clipboard: String): Target? {
        val text = normalize(clipboard) ?: return null
        val url = LinkExtractor.extract(text, 1).firstOrNull()?.url
        return if (url != null) Target.Open(url) else Target.Search(text)
    }

    /** 候选标题只展示首行；完整内容另作详情，不把多行剪贴板铺满整个弹层。 */
    fun title(clipboard: String): String =
        clipboard.trim().lineSequence().firstOrNull()?.take(MAX_TITLE_CHARS).orEmpty()

    fun detail(clipboard: String): String = clipboard.trim().take(MAX_DETAIL_CHARS)
}
