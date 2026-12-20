package cn.olfact.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 一条「网页小程序」。
 *
 * 原版 6.82 的网页小程序是 hiker 规则运行时（`小程序订阅` / `开发助手` / `剪贴板口令导入`），
 * olfact 不移植该运行时；本版本提供的是**真实可用**的等价物：把常用网页收藏成小程序入口，
 * 点按直接用浏览器打开。字段对齐任务书：id / name / url / iconColor。
 */
data class MiniProgram(
    val id: String,
    val name: String,
    val url: String,
    /** 圆底颜色 `#RRGGBB`；为空时由 [MiniProgramStore.colorFor] 按顺序给一个原版色板色。 */
    val iconColor: String = ""
)

/**
 * 网页小程序列表的落盘（任务书：filesDir JSON，字段 id/name/url/iconColor，上限 50）。
 *
 * 与其他首页数据一致用文件而不是 SharedPreferences：整段 JSON 可以直接 `adb pull` 排查/备份。
 * 读取失败（文件被改坏、磁盘异常）一律退回空列表，页面照常可用，不会因为一条坏记录崩首页。
 * 所有写入先写临时文件再 rename，写到一半被杀不会留下半个 JSON。
 */
object MiniProgramStore {

    const val MAX = 50

    private const val FILE_NAME = "mini_programs.json"
    private const val NAME_MAX = 32

    /** 原版首页 5 个圆入口的配色；新增小程序按顺序轮换，保证每个圆都能区分。 */
    val PALETTE: List<String> = listOf(
        "#62A6FB", // 蓝
        "#2FC99D", // 绿
        "#B48CF2", // 紫
        "#F58E8E", // 粉
        "#F5A85B", // 橙
        "#6BC5D9", // 青
        "#9CA8B8"  // 灰蓝
    )

    private val lock = Any()

    @Volatile
    private var cached: List<MiniProgram>? = null

    @Volatile
    private var cachedFor: String? = null

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE_NAME)

    fun all(context: Context): List<MiniProgram> {
        val path = file(context).absolutePath
        cached?.let { if (cachedFor == path) return it }
        return synchronized(lock) {
            val hit = cached
            if (hit != null && cachedFor == path) {
                hit
            } else {
                read(context).also {
                    cached = it
                    cachedFor = path
                }
            }
        }
    }

    fun find(context: Context, id: String): MiniProgram? = all(context).firstOrNull { it.id == id }

    /** 新增；名称/网址非法或已达 [MAX] 时返回 null（调用方提示原因，不静默丢）。 */
    fun add(
        context: Context,
        name: String,
        url: String,
        iconColor: String = ""
    ): MiniProgram? {
        val normalizedUrl = normalizeUrl(url) ?: return null
        val cleanName = sanitizeName(name) ?: return null
        val app = context.applicationContext
        return synchronized(lock) {
            val current = readLocked(app)
            if (current.size >= MAX) return@synchronized null
            val item = MiniProgram(
                id = nextId(current),
                name = cleanName,
                url = normalizedUrl,
                iconColor = sanitizeColor(iconColor) ?: colorFor(current.size)
            )
            val next = current + item
            if (writeLocked(app, next)) {
                cached = next
                cachedFor = file(app).absolutePath
                AppLog.i("home", "新增网页小程序「${item.name}」${item.url}")
                item
            } else {
                null
            }
        }
    }

    /** 编辑；返回 false 表示 id 不存在、名称/网址非法或写盘失败。 */
    fun update(
        context: Context,
        id: String,
        name: String,
        url: String,
        iconColor: String = ""
    ): Boolean {
        val normalizedUrl = normalizeUrl(url) ?: return false
        val cleanName = sanitizeName(name) ?: return false
        val app = context.applicationContext
        return synchronized(lock) {
            val current = readLocked(app)
            val index = current.indexOfFirst { it.id == id }
            if (index < 0) return@synchronized false
            val old = current[index]
            val item = old.copy(
                name = cleanName,
                url = normalizedUrl,
                iconColor = sanitizeColor(iconColor) ?: old.iconColor.ifBlank { colorFor(index) }
            )
            if (item == old) return@synchronized false
            val next = current.toMutableList().apply { this[index] = item }
            val ok = writeLocked(app, next)
            if (ok) {
                cached = next
                cachedFor = file(app).absolutePath
            }
            ok
        }
    }

    fun remove(context: Context, id: String): Boolean {
        val app = context.applicationContext
        return synchronized(lock) {
            val current = readLocked(app)
            val next = current.filterNot { it.id == id }
            if (next.size == current.size) return@synchronized false
            val ok = writeLocked(app, next)
            if (ok) {
                cached = next
                cachedFor = file(app).absolutePath
            }
            ok
        }
    }

    fun count(context: Context): Int = all(context).size

    // ---------------------------------------------------------------- 纯逻辑（供单测）

    /**
     * 网址规范化：
     * - 只接受 http / https（`javascript:` / `data:` / `file:` 一律拒绝，避免列表里塞脚本地址）；
     * - 省略协议时补 `https://`（原版新增小程序也是这个直觉行为）；
     * - 域名必须带点、不能有空格，避免把一句搜索词存成小程序。
     */
    fun normalizeUrl(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty() || text.any { it.isWhitespace() }) return null
        val withScheme = when {
            text.startsWith("http://", ignoreCase = true) -> text
            text.startsWith("https://", ignoreCase = true) -> text
            text.contains("://") -> return null
            else -> "https://$text"
        }
        val rest = withScheme.substringAfter("://").trim()
        if (rest.isEmpty()) return null
        val host = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        if (host.isEmpty() || !host.contains('.')) return null
        // URL 里出现空白/控制字符说明粘贴内容不是干净网址。
        if (withScheme.any { it.isISOControl() }) return null
        return withScheme
    }

    /** 名称清洗：去掉换行/首尾空白，最长 [NAME_MAX]；全空返回 null。 */
    fun sanitizeName(raw: String): String? {
        val text = raw.replace(Regex("[\\r\\n\\t]+"), " ").trim()
        if (text.isEmpty()) return null
        return if (text.length > NAME_MAX) text.substring(0, NAME_MAX) else text
    }

    /** `#RRGGBB` 校验；不合格返回 null 由调用方退回色板。 */
    fun sanitizeColor(raw: String): String? {
        val text = raw.trim()
        if (text.length != 7 || !text.startsWith("#")) return null
        val rgb = text.substring(1)
        if (rgb.any { it !in "0123456789abcdefABCDEF" }) return null
        return "#${rgb.uppercase()}"
    }

    fun colorFor(index: Int): String = PALETTE[Math.floorMod(index, PALETTE.size)]

    /** 解析 JSON；单条坏记录跳过，不让一条脏数据毁掉整个列表。 */
    fun decode(json: String): List<MiniProgram> {
        if (json.isBlank()) return emptyList()
        val array = runCatching { JSONArray(json) }.getOrElse { return emptyList() }
        val result = ArrayList<MiniProgram>(array.length())
        val usedIds = HashSet<String>(array.length())
        for (index in 0 until array.length()) {
            if (result.size >= MAX) break
            val obj = array.optJSONObject(index) ?: continue
            val url = normalizeUrl(obj.optString("url")) ?: continue
            val name = sanitizeName(obj.optString("name")) ?: continue
            val rawId = obj.optString("id").trim()
            val id = when {
                rawId.isNotEmpty() && usedIds.add(rawId) -> rawId
                else -> {
                    var candidate = "mp-restored-$index"
                    var counter = index
                    while (!usedIds.add(candidate)) candidate = "mp-restored-${++counter}"
                    candidate
                }
            }
            result.add(
                MiniProgram(
                    id = id,
                    name = name,
                    url = url,
                    // 空颜色表示“未指定”，由 UI 按位置取色；解码阶段不要把它固化成某个色值，
                    // 否则 encode/decode 不再可逆（测试会抓到）。
                    iconColor = sanitizeColor(obj.optString("iconColor")) ?: ""
                )
            )
        }
        return result
    }

    fun encode(items: List<MiniProgram>): String {
        val array = JSONArray()
        items.take(MAX).forEach { item ->
            array.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("name", item.name)
                    put("url", item.url)
                    put("iconColor", item.iconColor)
                }
            )
        }
        return array.toString()
    }

    /** Robolectric 每个用例会换文件目录；清掉按路径缓存的列表，避免跨用例串数据。 */
    internal fun clearCacheForTests() {
        synchronized(lock) {
            cached = null
            cachedFor = null
        }
    }

    // ---------------------------------------------------------------- 文件读写

    private fun nextId(current: List<MiniProgram>): String {
        val taken = current.mapTo(HashSet()) { it.id }
        var candidate = "mp-${System.currentTimeMillis()}"
        var counter = 1
        while (candidate in taken) candidate = "mp-${System.currentTimeMillis()}-${counter++}"
        return candidate
    }

    private fun readLocked(context: Context): List<MiniProgram> {
        val path = file(context).absolutePath
        cached?.let { if (cachedFor == path) return it }
        return read(context).also {
            cached = it
            cachedFor = path
        }
    }

    private fun read(context: Context): List<MiniProgram> = runCatching {
        val file = file(context)
        if (!file.isFile) return emptyList()
        decode(file.readText())
    }.getOrElse {
        AppLog.w("home", "读取网页小程序失败：${it.message}")
        emptyList()
    }

    private fun writeLocked(context: Context, next: List<MiniProgram>): Boolean = runCatching {
        val target = file(context)
        val temp = File(target.parentFile, "${target.name}.tmp")
        temp.writeText(encode(next))
        if (!temp.renameTo(target)) {
            target.writeText(temp.readText())
            temp.delete()
        }
        true
    }.getOrElse {
        AppLog.w("home", "保存网页小程序失败：${it.message}")
        false
    }
}
