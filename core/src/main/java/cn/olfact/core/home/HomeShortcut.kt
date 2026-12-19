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
    /**
     * "" = 默认地球图标；内置图标 key（见 [HomeShortcutCodec.BUILTIN_ICONS]）；
     * `color://AARRGGBB` 纯色圆底；或 http(s) 图标地址。
     */
    val icon: String = "",
    /** 显示样式：默认圆形入口 / 统计卡 / 诗词卡。见 [HomeShortcutType]。 */
    val type: String = HomeShortcutType.DEFAULT
)

/**
 * 原版 `ShortcutTypeEnum` 的三个显示样式。
 *
 * 原版把样式码（DEFAULT/DATA/POETRY）持久化到快捷方式 JSON 中，界面显示“默认 / 统计 / 诗词”。
 * 这里沿用同样的码值：旧版本保存的、没有 `type` 字段的快捷方式一律按 DEFAULT 读取。
 */
object HomeShortcutType {
    const val DEFAULT = "DEFAULT"
    const val DATA = "DATA"
    const val POETRY = "POETRY"

    val ALL: List<String> = listOf(DEFAULT, DATA, POETRY)

    fun normalize(raw: String?): String = when (raw?.trim()?.uppercase()) {
        DATA -> DATA
        POETRY -> POETRY
        else -> DEFAULT
    }

    fun label(type: String): String = when (normalize(type)) {
        DATA -> "统计"
        POETRY -> "诗词"
        else -> "默认"
    }
}

object HomeShortcutCodec {

    /** 书签文件夹快捷方式的内部地址：`olfact://folder/<URL 编码后的目录路径>`。 */
    const val FOLDER_PREFIX = "olfact://folder/"

    /**
     * 自定义入口上限（仅防坏文件/误操作把首页撑爆）。
     *
     * 旧实现照原版截图把首页当成“只能放一个”的固定一行，新增第二个时直接被拒。
     * 原版 6.82 的快捷方式列表是 5 列流式网格，可以一直往下加；这里给一个宽松的硬上限，
     * 首页按 5 列换行，不再用 `MAX_CUSTOM = 1` 卡住用户。
     */
    const val MAX_CUSTOM = 64

    /** 名称长度上限；圆形入口单行省略，诗词卡可显示完整的一句诗。 */
    const val NAME_MAX = 32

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
            append(",\"type\":").append(JsonText.quote(HomeShortcutType.normalize(item.type)))
            append('}')
        }
        append(']')
    }

    fun decode(json: String?): List<HomeShortcut> {
        if (json.isNullOrBlank()) return emptyList()
        val result = ArrayList<HomeShortcut>()
        for (fields in JsonText.objects(json)) {
            val type = HomeShortcutType.normalize(fields["type"])
            val rawUrl = fields["url"].orEmpty().trim()
            // DEFAULT 既可以是网页，也可以是书签文件夹的 olfact://folder/ 地址；
            // 必须在重启/重读文件时同样保留文件夹项，不能只校验普通 http(s)。
            val url = normalizeShortcutUrl(rawUrl, type) ?: continue
            val name = sanitizeName(fields["name"].orEmpty())
            val id = fields["id"]?.trim()?.takeIf { it.isNotEmpty() } ?: "shortcut-${result.size + 1}"
            result.add(
                HomeShortcut(
                    id = id,
                    name = name,
                    url = url,
                    icon = sanitizeIcon(fields["icon"].orEmpty()),
                    type = type
                )
            )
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
     * 图标字段清洗：只接受内置 key、http(s) 地址、纯色值，其它值退化成默认图标（""）。
     * 这样即使 JSON 被手改成 `javascript:` 之类也不会被当成图片来源。
     */
    fun sanitizeIcon(raw: String): String {
        val text = raw.trim()
        if (text.isEmpty()) return ""
        if (BUILTIN_ICONS.any { it.first == text }) return text
        if (text.startsWith("https://", true) || text.startsWith("http://", true)) return text
        val color = parseColor(text)
        if (color != null) return canonicalColor(color)
        return ""
    }

    fun iconLabel(icon: String): String =
        BUILTIN_ICONS.firstOrNull { it.first == icon }?.second
            ?: when {
                icon.isEmpty() -> "默认"
                colorArgb(icon) != null -> "纯色"
                else -> "网络图片"
            }

    /** 纯色图标规范化为 `color://AARRGGBB`，空/非法返回 null。 */
    fun canonicalColor(argb: Int): String = "color://" + String.format("%08X", argb)

    /**
     * 解析 `color://AARRGGBB`、`color://-123456`、`#RRGGBB`、`#AARRGGBB` 三种输入。
     * 这是原版 `color://` 图标地址与 `#RRGGBB` 展示值之间的桥；不依赖 Android 的 Color。
     */
    fun colorArgb(raw: String?): Int? = raw?.trim()?.takeIf { it.isNotEmpty() }?.let(::parseColor)

    /** 编辑弹窗里把 `color://` 还原成 `#RRGGBB`（与原版 ShortcutInputPopup 的展示一致）。 */
    fun iconDisplay(raw: String): String {
        val argb = colorArgb(raw) ?: return raw
        return String.format("#%06X", argb and 0x00FFFFFF)
    }

    /**
     * 原版把颜色图标存成 `color://` + 整数。这里同时兼容十进制（含负数）与十六进制，
     * 方便旧备份/直接粘贴原版数据。
     */
    private fun parseColor(raw: String): Int? {
        val text = raw.trim()
        val isHexLiteral = text.startsWith("#")
        val value = when {
            text.startsWith("color://", true) -> text.substring(8).trim()
            isHexLiteral -> text.substring(1).trim()
            else -> return null
        }
        if (value.isEmpty()) return null
        if (isHexLiteral && !value.all { it in "0123456789abcdefABCDEF" }) return null
        val isDecimal = !isHexLiteral && (value.startsWith("-") || value.all { it.isDigit() })
        if (!isDecimal && value.length > 8) return null
        val parsed = if (isDecimal) {
            value.toLongOrNull()?.takeIf { it >= Int.MIN_VALUE && it <= 0xFFFFFFFFL }?.toInt()
        } else {
            value.toLongOrNull(16)?.takeIf { it <= 0xFFFFFFFFL }?.toInt()
        } ?: return null
        if (isHexLiteral) {
            if (value.length != 6 && value.length != 8) return null
            return if (value.length == 6) parsed or 0xFF000000.toInt() else parsed
        }
        // 原版 color:// 存的是不透明颜色；alpha 为 0 的数据按不透明处理，避免图标完全看不见。
        return if ((parsed ushr 24) == 0) parsed or 0xFF000000.toInt() else parsed
    }

    /** 新增一条（自动去重 id）。调用方负责持久化。 */
    fun add(
        list: List<HomeShortcut>,
        name: String,
        url: String,
        icon: String = "",
        type: String = HomeShortcutType.DEFAULT
    ): List<HomeShortcut> {
        val kind = HomeShortcutType.normalize(type)
        val normalized = normalizeShortcutUrl(url, kind) ?: return list
        if (list.size >= MAX_CUSTOM) return list
        val used = list.mapTo(HashSet()) { it.id }
        var candidate = "custom-${used.size + 1}"
        var counter = 1
        while (candidate in used) {
            counter++
            candidate = "custom-$counter"
        }
        return list + HomeShortcut(candidate, sanitizeName(name), normalized, sanitizeIcon(icon), kind)
    }

    /** 编辑已存在的一条；[id] 找不到时原样返回。 */
    fun update(
        list: List<HomeShortcut>,
        id: String,
        name: String,
        url: String,
        icon: String,
        type: String? = null
    ): List<HomeShortcut> {
        val existing = list.firstOrNull { it.id == id } ?: return list
        val kind = HomeShortcutType.normalize(type ?: existing.type)
        val normalized = normalizeShortcutUrl(url, kind) ?: return list
        return list.map {
            if (it.id == id) {
                it.copy(name = sanitizeName(name), url = normalized, icon = sanitizeIcon(icon), type = kind)
            } else {
                it
            }
        }
    }

    /** 默认样式必须是合法 http(s) 地址；统计/诗词卡的“地址”栏是文案（作者），允许自由文本。 */
    fun normalizeShortcutUrl(raw: String, type: String): String? {
        if (HomeShortcutType.normalize(type) == HomeShortcutType.DEFAULT) {
            if (isFolderUrl(raw)) return raw.trim()
            return normalizeUrl(raw)
        }
        return raw.trim().replace('\n', ' ').replace('\r', ' ')
    }

    fun folderUrl(path: String): String =
        FOLDER_PREFIX + java.net.URLEncoder.encode(path.trim('/'), "UTF-8").replace("+", "%20")

    fun isFolderUrl(url: String): Boolean = url.trim().startsWith(FOLDER_PREFIX, ignoreCase = true)

    /** 解析文件夹快捷方式地址；不是这类地址返回 null。 */
    fun folderPath(url: String): String? {
        val text = url.trim()
        if (!text.startsWith(FOLDER_PREFIX, ignoreCase = true)) return null
        return runCatching {
            java.net.URLDecoder.decode(text.substring(FOLDER_PREFIX.length), "UTF-8")
        }.getOrNull()
    }

    /** 删除一条。 */
    fun remove(list: List<HomeShortcut>, id: String): List<HomeShortcut> = list.filterNot { it.id == id }

    /** 已存在同 URL 的快捷方式？用于“加到主页”时给原版同款提示并避免重复项。 */
    fun hasUrl(list: List<HomeShortcut>, url: String): Boolean {
        val normalized = normalizeUrl(url) ?: url.trim()
        return list.any { it.type == HomeShortcutType.DEFAULT && it.url == normalized }
    }
}
