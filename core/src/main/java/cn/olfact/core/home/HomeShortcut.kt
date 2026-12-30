package cn.olfact.core.home

/**
 * 首页自定义快捷方式（原版 6.82「第 5 个圆形入口」，见 docs/refs/07-首页.jpg / 19-设置-外观手势.jpg）。
 *
 * 数据模型与 JSON 编解码放在 core 里，不依赖 Android：这样纯 JVM 单测能直接覆盖「增删改 + 落盘格式」
 * 而不需要 Robolectric，Android 侧 [cn.olfact.app.data.HomeShortcutStore] 只负责文件读写。
 *
 * 原版还有一个「显示样式：默认 / 统计 / 诗词」字段。实际使用中统计/诗词只是重复首页已有卡片，
 * 对日常快捷入口没有帮助，反而让新增弹窗多一个难以理解的选择；这里统一成普通圆形快捷方式，
 * 旧版本 JSON / 备份里的 `type` 字段在读取时直接忽略（诗词/统计的纯文本地址不是合法网址，会被跳过）。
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
    val icon: String = ""
)

object HomeShortcutCodec {

    /** 书签文件夹快捷方式的内部地址：`olfact://folder/<URL 编码后的目录路径>`。 */
    const val FOLDER_PREFIX = "olfact://folder/"

    /**
     * 自定义入口上限（仅防坏文件/误操作把首页撑爆）。
     *
     * 原版 6.82 的快捷方式列表是流式网格，可以一直往下加；这里给一个宽松的硬上限，
     * 首页按 4 列换行，不再用 `MAX_CUSTOM = 1` 卡住用户。
     */
    const val MAX_CUSTOM = 64

    /** 名称长度上限；圆形入口单行省略。 */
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
            append('}')
        }
        append(']')
    }

    fun decode(json: String?): List<HomeShortcut> {
        if (json.isNullOrBlank()) return emptyList()
        val result = ArrayList<HomeShortcut>()
        for (fields in JsonText.objects(json)) {
            val rawUrl = fields["url"].orEmpty().trim()
            // 旧版「统计/诗词」样式的地址是作者名或空串，不是网址，会被这里跳过；
            // 旧版「默认」样式里的网页与书签文件夹地址照常保留。
            val url = normalizeShortcutUrl(rawUrl) ?: continue
            val name = sanitizeName(fields["name"].orEmpty())
            val id = fields["id"]?.trim()?.takeIf { it.isNotEmpty() } ?: "shortcut-${result.size + 1}"
            result.add(
                HomeShortcut(
                    id = id,
                    name = name,
                    url = url,
                    icon = sanitizeIcon(fields["icon"].orEmpty())
                )
            )
            if (result.size >= MAX_CUSTOM) break
        }
        return result
    }

    /**
     * 网址规整：用户习惯只输 `example.com`，缺协议时补 `https://`；非 http(s) 一律拒绝。
     * 返回 null 表示不是可用网址（对话框据此提示，不会写进首页）。
     *
     * 路径/查询里的空格与中文按 UTF-8 做百分号编码，避免复制粘贴来的中文链接或带空格链接
     * 直接判成无效；域名部分做 IDN 转 ASCII。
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
        val schemeEnd = withScheme.indexOf("://")
        if (schemeEnd < 0) return null
        val rest = withScheme.substring(schemeEnd + 3)
        val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
            .let { if (it < 0) rest.length else it }
        val authority = rest.substring(0, authorityEnd)
        if (authority.isEmpty() || authority.any { it.isWhitespace() }) return null
        val userInfo = if (authority.contains('@')) authority.substringBeforeLast('@') + "@" else ""
        val hostPort = authority.substringAfterLast('@')
        val host: String
        val portSuffix: String
        if (hostPort.startsWith("[")) {
            val close = hostPort.indexOf(']')
            if (close <= 1) return null
            host = hostPort.substring(0, close + 1)
            portSuffix = hostPort.substring(close + 1).takeIf { it.startsWith(":") && it.length > 1 } ?: ""
            if (portSuffix.isEmpty() && hostPort.length > close + 1) return null
        } else {
            host = hostPort.substringBefore(':')
            portSuffix = if (hostPort.contains(':')) ":" + hostPort.substringAfter(':') else ""
            if (portSuffix == ":") return null
        }
        if (host.isBlank() || host.any { it.isWhitespace() }) return null
        val asciiHost = if (host.startsWith("[")) {
            host
        } else {
            runCatching { java.net.IDN.toASCII(host) }.getOrDefault(host)
        }
        if (portSuffix.isNotEmpty() && !portSuffix.substring(1).all { it.isDigit() }) return null
        // 只接受带点的域名 / IPv4 / IPv6；localhost 等内网短主机在手机浏览器里没有意义，
        // 同时避免把「foo」这种随手输入当成有效网址写进首页。
        val hostLooksValid = if (asciiHost.startsWith("[")) {
            asciiHost.length > 2
        } else {
            asciiHost.contains('.')
        }
        if (!hostLooksValid) return null
        val tail = rest.substring(authorityEnd)
        return withScheme.substring(0, schemeEnd + 3) +
            userInfo + asciiHost + portSuffix + UrlEncoding.encodeLoose(tail)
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
        if (text.startsWith("https://", true) || text.startsWith("http://", true)) {
            return normalizeUrl(text) ?: ""
        }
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
        icon: String = ""
    ): List<HomeShortcut> {
        val normalized = normalizeShortcutUrl(url) ?: return list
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
    fun update(
        list: List<HomeShortcut>,
        id: String,
        name: String,
        url: String,
        icon: String
    ): List<HomeShortcut> {
        if (list.none { it.id == id }) return list
        val normalized = normalizeShortcutUrl(url) ?: return list
        return list.map {
            if (it.id == id) {
                it.copy(name = sanitizeName(name), url = normalized, icon = sanitizeIcon(icon))
            } else {
                it
            }
        }
    }

    /** 默认样式必须是合法 http(s) 地址或书签文件夹地址。 */
    fun normalizeShortcutUrl(raw: String): String? {
        if (isFolderUrl(raw)) return raw.trim()
        return normalizeUrl(raw)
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
        return list.any { it.url == normalized }
    }
}

/**
 * 只对 URL 路径/查询里不合法的字符做百分号编码：保留已有的 `%XX`、协议分隔符与常见保留字符，
 * 把空格、中文、引号等按 UTF-8 编码。纯 JVM 实现，core 的解析与 app 的展示共用同一规则。
 */
internal object UrlEncoding {
    private const val SAFE = "-._~:/?#[]@!$&'()*+,;="

    fun encodeLoose(value: String): String {
        if (value.isEmpty()) return value
        val out = StringBuilder(value.length + 8)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '%' && i + 2 < value.length && isHex(value[i + 1]) && isHex(value[i + 2])) {
                out.append(c)
                i++
                continue
            }
            if (c.code < 0x80 && (c.isLetterOrDigit() || SAFE.indexOf(c) >= 0)) {
                out.append(c)
                i++
                continue
            }
            val codePoint = value.codePointAt(i)
            val bytes = String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8)
            for (byte in bytes) {
                out.append('%')
                out.append("0123456789ABCDEF"[((byte.toInt() shr 4) and 0xF)])
                out.append("0123456789ABCDEF"[byte.toInt() and 0xF])
            }
            i += Character.charCount(codePoint)
        }
        return out.toString()
    }

    private fun isHex(c: Char): Boolean = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'
}
