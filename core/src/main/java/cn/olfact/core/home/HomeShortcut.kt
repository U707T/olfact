package cn.olfact.core.home

/**
 * 首页自定义快捷方式（原版 6.82「第 5 个圆形入口」，见 docs/refs/07-首页.jpg / 19-设置-外观手势.jpg）。
 *
 * 数据模型与 JSON 编解码放在 core 里，不依赖 Android：这样纯 JVM 单测能直接覆盖「增删改 + 落盘格式」
 * 而不需要 Robolectric，Android 侧 [cn.olfact.app.data.HomeShortcutStore] 只负责文件读写。
 */
data class HomeShortcut(
    /** 稳定 id：编辑/删除按 id 定位，改名不丢引用。 */
    val id: String,
    val name: String,
    val url: String,
    /** "" = 默认地球图标；内置图标 key（见 [HomeShortcutCodec.BUILTIN_ICONS]）；或 http(s) 图标地址。 */
    val icon: String = ""
)

object HomeShortcutCodec {

    /**
     * 自定义入口上限。
     *
     * 原版首页一行是「4 个固定入口 + 1 个自定义入口」= 5 格（docs/refs/07-首页.jpg）。
     * 首页那一行按等分权重排布，超过 5 格每格就窄到放不下 12sp 文字，所以这里硬性限 1 个；
     * 但落盘结构仍是数组，将来若要放开只需改这个常量。
     */
    const val MAX_CUSTOM = 1

    /** 名称最多 6 个汉字左右的视觉宽度（12sp 单行），超出截断避免把整行顶宽。 */
    const val NAME_MAX = 8

    /** 自定义入口的内置图标候选：key -> 界面文案。绘制资源在 app 侧映射（core 不引用 Android 资源）。 */
    val BUILTIN_ICONS: List<Pair<String, String>> = listOf(
        "globe" to "地球",
        "star" to "星标",
        "download" to "下载",
        "history" to "历史",
        "settings" to "设置",
        "ai" to "AI",
        "code" to "代码",
        "video" to "视频",
        "file" to "文件",
        "cloud" to "云",
        "search" to "搜索",
        "bookmark" to "书签"
    )

    fun encode(list: List<HomeShortcut>): String = buildString {
        append('[')
        list.take(MAX_CUSTOM).forEachIndexed { index, item ->
            if (index > 0) append(',')
            append('{')
            append("\"id\":").append(JsonText.quote(item.id))
            append(",\"name\":").append(JsonText.quote(item.name))
            append(",\"url\":").append(JsonText.quote(item.url))
            append(",\"icon\":").append(JsonText.quote(item.icon))
            append('}')
        }
        append(']')
    }

    fun decode(json: String?): List<HomeShortcut> {
        if (json.isNullOrBlank()) return emptyList()
        val result = ArrayList<HomeShortcut>()
        for (fields in JsonText.objects(json)) {
            val url = normalizeUrl(fields["url"].orEmpty()) ?: continue
            val name = sanitizeName(fields["name"].orEmpty())
            val id = fields["id"]?.trim()?.takeIf { it.isNotEmpty() } ?: "shortcut-${result.size + 1}"
            result.add(HomeShortcut(id = id, name = name, url = url, icon = sanitizeIcon(fields["icon"].orEmpty())))
            if (result.size >= MAX_CUSTOM) break
        }
        return result
    }

    /**
     * 网址规整：用户习惯只输 `example.com`，缺协议时补 `https://`；非 http(s) 一律拒绝。
     * 返回 null 表示不是可用网址（对话框据此提示，不会写进首页）。
     */
    fun normalizeUrl(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val withScheme = if (text.startsWith("http://", true) || text.startsWith("https://", true)) {
            text
        } else {
            // 其它协议（javascript:、file:、intent:）不能进快捷方式：点一下应当只是打开网页。
            if (text.contains(':')) {
                val scheme = text.substringBefore(':')
                if (scheme.isNotEmpty() && scheme.all { it.isLetter() }) return null
            }
            "https://$text"
        }
        val parsed = runCatching { java.net.URI(withScheme) }.getOrNull() ?: return null
        if (parsed.scheme?.lowercase() !in setOf("http", "https")) return null
        val host = parsed.host
        if (host.isNullOrBlank() || !host.contains('.') || host.any { it.isWhitespace() }) return null
        return withScheme
    }

    fun sanitizeName(raw: String): String {
        val cleaned = raw.trim().replace('\n', ' ').replace('\r', ' ')
        if (cleaned.isEmpty()) return "快捷方式"
        return if (cleaned.length > NAME_MAX) cleaned.take(NAME_MAX) else cleaned
    }

    /**
     * 图标字段清洗：只接受内置 key 与 http(s) 地址，其它值退化成默认图标（""）。
     * 这样即使 JSON 被手改成 `javascript:` 之类也不会被当成图片来源。
     */
    fun sanitizeIcon(raw: String): String {
        val text = raw.trim()
        if (text.isEmpty()) return ""
        if (BUILTIN_ICONS.any { it.first == text }) return text
        if (text.startsWith("https://", true) || text.startsWith("http://", true)) return text
        return ""
    }

    fun iconLabel(icon: String): String =
        BUILTIN_ICONS.firstOrNull { it.first == icon }?.second
            ?: if (icon.isEmpty()) "默认" else "网络图片"

    /** 新增一条（自动去重 id）。调用方负责持久化。 */
    fun add(list: List<HomeShortcut>, name: String, url: String, icon: String = ""): List<HomeShortcut> {
        val normalized = normalizeUrl(url) ?: return list
        if (list.size >= MAX_CUSTOM) return list
        val used = list.mapTo(HashSet()) { it.id }
        var candidate = "custom-${used.size + 1}"
        var counter = 1
        while (candidate in used) {
            counter++
            candidate = "custom-$counter"
        }
        return list + HomeShortcut(candidate, sanitizeName(name), normalized, sanitizeIcon(icon))
    }

    /** 编辑已存在的一条；[id] 找不到时原样返回。 */
    fun update(list: List<HomeShortcut>, id: String, name: String, url: String, icon: String): List<HomeShortcut> {
        val normalized = normalizeUrl(url) ?: return list
        return list.map {
            if (it.id == id) it.copy(name = sanitizeName(name), url = normalized, icon = sanitizeIcon(icon)) else it
        }
    }

    /** 删除一条。 */
    fun remove(list: List<HomeShortcut>, id: String): List<HomeShortcut> = list.filterNot { it.id == id }
}
