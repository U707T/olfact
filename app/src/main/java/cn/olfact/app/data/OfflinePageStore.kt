package cn.olfact.app.data

import android.content.Context
import cn.olfact.core.adblock.UrlTools
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * 一条离线页面（原版二级菜单「保存网页 / 离线页面」，审计 P1-5）。
 *
 * 不是 MHTML / Web Archive：直接把抓到的 `document.documentElement.outerHTML`
 * 存成一份 HTML 快照。页面里的远程图片/CSS 不打包，仍按原始 URL 加载——
 * 断网后只剩文字与内联样式，这是有意的可维护取舍（见 [OfflinePageStore] 注释）。
 */
data class OfflinePage(
    val id: String,
    val title: String,
    val url: String,
    val savedAt: Long,
    /** HTML 文件的字节数（落盘后回读的真实大小，不是字符数）。 */
    val size: Long
)

/**
 * 离线页面存储：`filesDir/offline/<id>.html` + `filesDir/offline/index.json`。
 *
 * 设计口径：
 * - **HTML 快照，不打包资源**：outerHTML 原样落盘，图片/字体/远程 CSS 仍从原 URL 拉。
 *   好处是格式简单、可直接 `adb pull` 查看、不会造出几十 MB 的 MHTML；
 *   代价是断网时只剩文字与内联样式。UI 里必须把这一点讲清楚（不能假装离线完整）。
 * - **上限 [MAX] 条，超出按最旧的淘汰**：同时删 `<id>.html`，索引里也不留记录。
 * - **坏索引 / 坏文件一律跳过，不崩**：索引解析失败按空索引继续（下次保存重建）；
 *   单条记录字段非法、或 `<id>.html` 已丢失时，列表里直接不显示。
 * - 索引/HTML 都先写临时文件再 rename，写到一半被杀不会留下半个 JSON/HTML。
 *
 * 实例只拿目录（`File`），因此核心逻辑可以在纯 JVM / Robolectric 里直接测；
 * 界面层用伴生对象里带 `Context` 的重载。
 */
class OfflinePageStore(
    private val dir: File,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {

    private val indexFile = File(dir, INDEX_NAME)
    private val lock = Any()

    /** 全部可打开的离线页面，新的在前。坏记录/文件缺失的记录会被跳过。 */
    @Synchronized
    fun all(): List<OfflinePage> = readIndex()
        .filter { htmlFile(it.id).isFile }
        .sortedWith(compareByDescending<OfflinePage> { it.savedAt }.thenByDescending { it.id })

    /**
     * 保存一份 HTML 快照。
     *
     * @return 落盘成功返回记录（含真实文件大小）；URL/HTML 非法或写盘失败返回 null。
     *         调用方应先用 [validate] 拿到具体原因，再提示用户。
     */
    @Synchronized
    fun save(title: String?, url: String, html: String): OfflinePage? {
        val cleanUrl = normalizeUrl(url) ?: return null
        val cleanHtml = prepareHtml(html) ?: return null
        ensureDir()
        val now = clock()
        val target = htmlFile(nextId(now))
        if (!writeAtomic(target, cleanHtml)) return null
        val record = OfflinePage(
            id = target.nameWithoutExtension,
            title = sanitizeTitle(title, cleanUrl),
            url = cleanUrl,
            savedAt = now,
            size = target.length()
        )
        val pages = (readIndex() + record)
            .sortedWith(compareBy<OfflinePage> { it.savedAt }.thenBy { it.id })
        // 超出上限：从最旧的一端淘汰，索引与 HTML 文件一起删。
        val evicted = if (pages.size > MAX) pages.subList(0, pages.size - MAX).toList() else emptyList()
        val kept = if (evicted.isEmpty()) pages else pages.subList(evicted.size, pages.size).toList()
        if (!writeIndex(kept)) {
            // 索引没写成功：本次新文件也不留，避免目录里出现无人认领的孤儿页面。
            runCatching { target.delete() }
            return null
        }
        evicted.forEach { runCatching { htmlFile(it.id).delete() } }
        return record
    }

    /** 删除一页（索引 + HTML 文件）。返回 true 表示索引里确实有这一条。 */
    @Synchronized
    fun delete(id: String): Boolean {
        if (!isValidId(id)) return false
        val pages = readIndex()
        if (pages.none { it.id == id }) return false
        runCatching { htmlFile(id).delete() }
        writeIndex(pages.filterNot { it.id == id })
        return true
    }

    /** 读取 HTML 快照；记录不存在、文件丢失或读取失败返回 null。 */
    @Synchronized
    fun read(id: String): String? {
        if (!isValidId(id)) return null
        if (readIndex().none { it.id == id }) return null
        val file = htmlFile(id)
        if (!file.isFile) return null
        return runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /** 按 id 取一条记录（文件必须存在）。 */
    @Synchronized
    fun find(id: String): OfflinePage? =
        if (isValidId(id)) all().firstOrNull { it.id == id } else null

    // ---------------------------------------------------------------- 文件读写

    private fun ensureDir() {
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
            AppLog.w(TAG, "无法创建离线页面目录：$dir")
        }
    }

    private fun htmlFile(id: String) = File(dir, "$id.html")

    private fun readIndex(): List<OfflinePage> {
        val text = runCatching { if (indexFile.isFile) indexFile.readText(StandardCharsets.UTF_8) else "" }
            .getOrElse {
                AppLog.w(TAG, "读取离线页面索引失败：${it.message}")
                return emptyList()
            }
        if (text.isBlank()) return emptyList()
        return decode(text)
    }

    private fun writeIndex(pages: List<OfflinePage>): Boolean =
        writeAtomic(indexFile, encode(pages))

    private fun writeAtomic(target: File, text: String): Boolean = runCatching {
        ensureDir()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(text, StandardCharsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(text, StandardCharsets.UTF_8)
            tmp.delete()
        }
        true
    }.getOrElse {
        AppLog.w(TAG, "写入失败 ${target.name}：${it.message}")
        false
    }

    private fun nextId(now: Long): String {
        val taken = readIndex().mapTo(HashSet()) { it.id }
        var candidate = "op-$now"
        var seq = 1
        while (candidate in taken || htmlFile(candidate).exists()) {
            candidate = "op-$now-${seq++}"
        }
        return candidate
    }

    companion object {
        private const val TAG = "OfflinePage"

        /** 与任务书一致：最多 100 页，超出淘汰最旧。 */
        const val MAX = 100

        /** 单页 HTML 上限（字符数）：outerHTML 再大就不适合 loadDataWithBaseURL 了。 */
        const val MAX_HTML_CHARS = 8 * 1024 * 1024

        private const val INDEX_NAME = "index.json"
        private const val TITLE_MAX = 120

        private val ID_PATTERN = Regex("[A-Za-z0-9._-]{1,80}")

        private val cache = HashMap<String, OfflinePageStore>()

        /** `filesDir/offline/`：与其它用户数据一样走应用私有目录，不申请存储权限。 */
        fun dirIn(filesDir: File): File = File(filesDir, "offline")

        @Synchronized
        fun forContext(context: Context): OfflinePageStore {
            val directory = dirIn(context.applicationContext.filesDir)
            return cache.getOrPut(directory.absolutePath) { OfflinePageStore(directory) }
        }

        /** 保存当前页快照（界面层入口）。 */
        fun save(context: Context, title: String?, url: String, html: String): OfflinePage? =
            runCatching { forContext(context).save(title, url, html) }.getOrNull()

        fun all(context: Context): List<OfflinePage> =
            runCatching { forContext(context).all() }.getOrDefault(emptyList())

        fun delete(context: Context, id: String): Boolean =
            runCatching { forContext(context).delete(id) }.getOrDefault(false)

        fun read(context: Context, id: String): String? =
            runCatching { forContext(context).read(id) }.getOrNull()

        fun find(context: Context, id: String): OfflinePage? =
            runCatching { forContext(context).find(id) }.getOrNull()

        /**
         * 保存前校验，返回给用户看的原因；null 表示可以保存。
         *
         * 界面层拿它区分「没开页面 / 地址不支持 / 内容为空 / 页面太大」，
         * 而不是统一提示「保存失败」。
         */
        fun validate(url: String, html: String): String? {
            if (normalizeUrl(url) == null) return "只支持保存 http/https 网页"
            if (html.isBlank()) return "页面内容为空，无法保存"
            if (html.length > MAX_HTML_CHARS) {
                return "页面超过 ${MAX_HTML_CHARS / 1024 / 1024} MB，无法保存为 HTML 快照"
            }
            return null
        }

        /**
         * URL 校验：只接受 http/https，host 必须能取到；控制字符/空白直接拒绝
         * （outerHTML 抓到 about:blank、javascript: 之类不该进离线列表）。
         */
        fun normalizeUrl(raw: String): String? {
            val text = raw.trim()
            if (text.isEmpty()) return null
            if (!text.startsWith("http://", ignoreCase = true) &&
                !text.startsWith("https://", ignoreCase = true)
            ) {
                return null
            }
            if (text.any { it.isWhitespace() || it.isISOControl() }) return null
            if (UrlTools.hostOf(text).isEmpty()) return null
            return text
        }

        /** HTML 校验：空白 / 超出上限直接拒绝；原样保存（不重排、不注入）。 */
        fun prepareHtml(raw: String): String? {
            if (raw.isBlank()) return null
            if (raw.length > MAX_HTML_CHARS) return null
            return raw
        }

        /** 标题清洗：去换行/控制字符、压空白、最长 [TITLE_MAX]；空标题回退成 host。 */
        fun sanitizeTitle(raw: String?, url: String): String {
            val cleaned = raw.orEmpty()
                .replace(Regex("[\\r\\n\\t]+"), " ")
                .filterNot { it.isISOControl() }
                .trim()
            if (cleaned.isNotEmpty()) {
                return if (cleaned.length > TITLE_MAX) cleaned.substring(0, TITLE_MAX) else cleaned
            }
            return UrlTools.hostOf(url).ifBlank { url }
        }

        /** 相对时间展示：刚刚 / N 分钟前 / N 小时前 / 昨天 / yyyy-MM-dd HH:mm。 */
        fun formatSavedAt(savedAt: Long, now: Long = System.currentTimeMillis()): String {
            val delta = now - savedAt
            return when {
                delta < 0L -> formatClock(savedAt)
                delta < 60_000L -> "刚刚"
                delta < 60 * 60_000L -> "${delta / 60_000L} 分钟前"
                delta < 24 * 60 * 60_000L -> "${delta / (60 * 60_000L)} 小时前"
                delta < 48 * 60 * 60_000L -> "昨天"
                else -> formatClock(savedAt)
            }
        }

        /** 文件大小展示：`12.3 KB` / `1.4 MB` / `860 B`。 */
        fun formatSize(bytes: Long): String {
            if (bytes < 1024L) return "$bytes B"
            val kb = bytes / 1024.0
            if (kb < 1024.0) return String.format(java.util.Locale.CHINA, "%.1f KB", kb)
            return String.format(java.util.Locale.CHINA, "%.1f MB", kb / 1024.0)
        }

        // ------------------------------------------------------------ 纯逻辑（可单测）

        /** 解析索引；单条坏记录跳过，整份 JSON 坏掉返回空列表（不崩）。 */
        fun decode(json: String): List<OfflinePage> {
            if (json.isBlank()) return emptyList()
            val array = runCatching { JSONArray(json) }.getOrElse { return emptyList() }
            val result = ArrayList<OfflinePage>(array.length())
            val used = HashSet<String>()
            for (index in 0 until array.length()) {
                val obj = array.optJSONObject(index) ?: continue
                val rawId = obj.optString("id").trim()
                if (!isValidId(rawId) || !used.add(rawId)) continue
                val url = normalizeUrl(obj.optString("url")) ?: continue
                val savedAt = obj.optLong("savedAt", 0L)
                if (savedAt <= 0L) continue
                val size = obj.optLong("size", -1L)
                if (size < 0L) continue
                result.add(
                    OfflinePage(
                        id = rawId,
                        title = sanitizeTitle(obj.optString("title"), url),
                        url = url,
                        savedAt = savedAt,
                        size = size
                    )
                )
            }
            return result
        }

        /** 编码索引：字段固定为 id/title/url/savedAt/size（方便 adb pull 排查）。 */
        fun encode(pages: List<OfflinePage>): String {
            val array = JSONArray()
            pages.forEach { page ->
                array.put(
                    JSONObject().apply {
                        put("id", page.id)
                        put("title", page.title)
                        put("url", page.url)
                        put("savedAt", page.savedAt)
                        put("size", page.size)
                    }
                )
            }
            return array.toString()
        }

        /** id 会拼进文件名，必须挡掉路径穿越（`../`）与非法字符。 */
        fun isValidId(id: String): Boolean =
            ID_PATTERN.matches(id) && !id.contains("..") && !id.startsWith(".")

        /** Robolectric 每个用例可能换目录：清掉按目录缓存的 Store 实例。 */
        internal fun clearCacheForTests() {
            synchronized(cache) { cache.clear() }
        }

        private fun formatClock(epochMs: Long): String =
            java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA)
                .format(java.util.Date(epochMs))
    }
}
