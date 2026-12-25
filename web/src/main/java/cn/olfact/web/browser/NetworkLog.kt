package cn.olfact.web.browser

import java.util.ArrayDeque

/**
 * 网页请求日志（原版主菜单第 8 格「网络日志」，对照 parity matrix C11）。
 *
 * 为什么独立于 `AppLog`：`AppLog` 记的是应用事件（启动/模块/异常），每条网页资源请求
 * 都往里塞会把 300 条环形缓冲瞬间刷掉；网络日志需要的是「这个页面加载了哪些请求、
 * 哪些被拦截、各自拦截回调处理了多久」，两者生命周期和查看入口都不同。
 *
 * 本文件刻意不 import 任何 Android 类：请求日志的裁剪/查询逻辑要能在纯 JVM 单测里跑
 * （`web/tools/test-web.ps1` 排除带 Android 依赖的 DataStore 类）。
 */
enum class ResourceKind(val label: String) {
    DOCUMENT("文档"),
    STYLESHEET("样式"),
    SCRIPT("脚本"),
    IMAGE("图片"),
    FONT("字体"),
    MEDIA("媒体"),
    XHR("接口"),
    OTHER("其它");

    companion object {
        /**
         * 从 URL + 请求头推断资源类型。
         *
         * Chromium 在 `shouldInterceptRequest` 里不给资源类型，只能靠 `Sec-Fetch-Dest`
         * （现代内核都会带）兜底到扩展名。主框架请求一定是文档。
         */
        fun of(url: String, headers: Map<String, String>, isMainFrame: Boolean): ResourceKind {
            if (isMainFrame) return DOCUMENT
            val dest = headerOf(headers, "sec-fetch-dest")?.lowercase()
            when (dest) {
                "document" -> return DOCUMENT
                "image" -> return IMAGE
                "script" -> return SCRIPT
                "style" -> return STYLESHEET
                "font" -> return FONT
                "audio", "video", "track" -> return MEDIA
                "empty", "xhr", "fetch" -> return XHR
            }
            val path = url.substringBefore('#').substringBefore('?').lowercase()
            val ext = path.substringAfterLast('.', "")
            return when (ext) {
                "css" -> STYLESHEET
                "js", "mjs" -> SCRIPT
                "png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "ico", "avif" -> IMAGE
                "woff", "woff2", "ttf", "otf", "eot" -> FONT
                "mp4", "m3u8", "mpd", "webm", "m4a", "mp3", "aac", "flac", "ts", "flv", "mkv" -> MEDIA
                "json", "xml", "txt" -> XHR
                else -> if (path.endsWith("/") || ext.isEmpty()) DOCUMENT else OTHER
            }
        }

        /** 请求头的大小写不固定（WebView 给的是服务端原样），比较时统一小写。 */
        fun headerOf(headers: Map<String, String>, name: String): String? {
            headers[name]?.let { return it }
            val lower = name.lowercase()
            headers.forEach { (key, value) -> if (key.lowercase() == lower) return value }
            return null
        }
    }
}

/** 一条请求记录。[status] 为 0 表示内核没回报状态码（大多数成功请求拿不到）。 */
data class NetworkLogEntry(
    val method: String,
    val url: String,
    val host: String,
    val kind: ResourceKind,
    val status: Int = 0,
    val blocked: Boolean = false,
    /** `shouldInterceptRequest` 回调内的同步处理耗时（毫秒），**不是**网络请求耗时。 */
    val elapsedMs: Long = 0L,
    val atMillis: Long = 0L
) {
    /** 日志行展示用：路径 + 查询串，去掉协议与域名（域名单列，避免长 URL 看不到重点）。 */
    val path: String
        get() {
            val rest = url.substringAfter("://", url)
            val slash = rest.indexOf('/')
            return if (slash >= 0) rest.substring(slash) else "/"
        }

    /** 失败/拦截优先用状态码表达，没有状态码就是空串。 */
    val statusLabel: String
        get() = when {
            blocked -> "拦截"
            status > 0 -> status.toString()
            else -> ""
        }
}

/**
 * 固定容量环形缓冲：请求日志只保留最近 [capacity] 条。
 *
 * 线程模型：`shouldInterceptRequest` 在 WebView 的 IO 线程回调，界面在主线程序列化，
 * 所以所有方法都 `@Synchronized`；`snapshot()` 返回副本，界面遍历时不会被写入打断。
 */
class NetworkLogBuffer(val capacity: Int = DEFAULT_CAPACITY) {

    private val entries = ArrayDeque<NetworkLogEntry>()

    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    @Synchronized
    fun record(entry: NetworkLogEntry): NetworkLogEntry {
        entries.addLast(entry)
        while (entries.size > capacity) entries.removeFirst()
        return entry
    }

    /** 时间顺序（最早 → 最新）；界面自己倒序展示，避免多处各自反转。 */
    @Synchronized
    fun snapshot(): List<NetworkLogEntry> = entries.toList()

    @Synchronized
    fun size(): Int = entries.size

    @Synchronized
    fun clear() = entries.clear()

    /**
     * 回填状态码：`onReceivedHttpError` 才知道 4xx/5xx，而记录发生在更早的拦截回调里。
     *
     * 只回填「最新一条同 URL 且状态未知」的记录，避免把重定向链里旧请求的状态改错。
     * @return 是否命中并更新
     */
    @Synchronized
    fun updateStatus(url: String, status: Int): Boolean {
        if (url.isEmpty() || status <= 0) return false
        // ArrayDeque 的迭代器不支持 set：转成列表定位后再整体重建（容量 300，成本可忽略）。
        val items = entries.toMutableList()
        for (index in items.indices.reversed()) {
            val item = items[index]
            if (item.url == url && item.status == 0) {
                items[index] = item.copy(status = status)
                entries.clear()
                entries.addAll(items)
                return true
            }
        }
        return false
    }

    companion object {
        /** 原版思路一致：够看当前页面一轮加载，又不至于把内存吃掉。 */
        const val DEFAULT_CAPACITY = 300
    }
}

/**
 * 进程级网络日志单例：`BrowserClient` 往里写，`NetworkLogActivity` 从这里读。
 *
 * 不做「按标签页分组」：原版网络日志也是一份全局流水，用户排查的是
 * 「刚才那个页面发了什么请求」，分标签反而增加切换成本。
 */
object WebRequestLog {

    private val buffer = NetworkLogBuffer()

    fun buffer(): NetworkLogBuffer = buffer

    fun record(
        method: String,
        url: String,
        headers: Map<String, String>,
        isMainFrame: Boolean,
        elapsedMs: Long,
        blocked: Boolean = false,
        status: Int = 0,
        atMillis: Long = System.currentTimeMillis()
    ): NetworkLogEntry = buffer.record(
        NetworkLogEntry(
            method = method.ifBlank { "GET" }.uppercase(),
            url = url,
            host = runCatching { java.net.URI(url).host }.getOrNull().orEmpty(),
            kind = ResourceKind.of(url, headers, isMainFrame),
            status = status,
            blocked = blocked,
            elapsedMs = elapsedMs.coerceAtLeast(0L),
            atMillis = atMillis
        )
    )

    fun snapshot(): List<NetworkLogEntry> = buffer.snapshot()

    fun size(): Int = buffer.size()

    fun clear() = buffer.clear()

    fun updateStatus(url: String, status: Int): Boolean = buffer.updateStatus(url, status)
}
