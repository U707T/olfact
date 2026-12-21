package cn.olfact.app.link

import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder

/**
 * 一条候选链接。[label] 是给人看的主机名，[url] 是补全 scheme 后的可打开地址。
 */
data class LinkCandidate(val url: String, val label: String)

/**
 * 文本提链（N3）。
 *
 * 场景：用户把一段聊天记录/文章粘进地址栏，里面混着 3 个链接。
 * 做法：先抓完整 http(s) URL，再在剩余文本里抓裸域名，去重、去尾标点、最多 5 条。
 *
 * 纯函数，无 Android 依赖，可单测（见 LinkExtractorTest）。
 */
object LinkExtractor {

    private const val TRAIL = "，。；：！？、（）【】「」《》〈〉…—.,;:!?)]}>\"'"

    /** 这些后缀是文件名，不是域名。 */
    private val FILE_EXT = setOf(
        "html", "htm", "php", "jsp", "asp", "aspx", "js", "css", "json", "xml", "txt", "md",
        "png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "ico", "mp4", "m3u8", "mp3", "m4a",
        "pdf", "zip", "rar", "apk", "exe", "dmg", "woff", "ttf", "avi", "mkv", "flv"
    )

    private val FULL_URL = Regex("""(?i)\bhttps?://[^\s<>"'，。；：！？、（）【】「」《》]+""")

    private val BARE_DOMAIN = Regex(
        """(?i)(?<![\w@.\-])(?:[a-z0-9](?:[a-z0-9\-]{0,61}[a-z0-9])?\.)+[a-z]{2,24}(?![\w.])(?::\d{2,5})?(?:/[^\s<>"'，。；：！？、（）【】「」《》]*)?"""
    )

    /** 只判断「整段就是一个 http(s) URL」，与 [FULL_URL] 的「从文本里找」不同。 */
    private val HTTP_URL_ONLY = Regex("""(?i)^https?://\S+$""")

    /** IPv4（可带端口/路径）与 localhost：这类输入是地址，不该扔进搜索引擎。 */
    private val IPV4 = Regex("""^\d{1,3}(\.\d{1,3}){3}(:\d{1,5})?(/\S*)?$""")
    private val LOCALHOST = Regex("""(?i)^localhost(:\d{1,5})?(/\S*)?$""")

    /** 调试用的内网地址：直接访问，不补 https（自建服务通常没有证书）。 */
    private fun isLocalAddress(text: String): Boolean =
        IPV4.matches(text) || LOCALHOST.matches(text)

    /** `scheme://` 前缀，用于 [normalize] 判断是否要补 https。 */
    private val SCHEME = Regex("(?i)^[a-z][a-z0-9+.-]*://")

    /** 从任意文本里抽取链接，按出现顺序去重，最多 [max] 条。 */
    fun extract(text: String, max: Int = 5): List<LinkCandidate> {
        if (text.isBlank() || max <= 0) return emptyList()

        val found = mutableListOf<Pair<Int, LinkCandidate>>()
        val occupied = mutableListOf<IntRange>()

        FULL_URL.findAll(text).forEach { m ->
            val raw = trimTrailing(m.value)
            if (raw.length > "https://".length) {
                found += m.range.first to LinkCandidate(raw, hostOf(raw))
                occupied += m.range
            }
        }

        // 已匹配的完整 URL 用等长空格遮掉，避免裸域名规则二次命中
        val masked = StringBuilder(text)
        occupied.forEach { r -> for (i in r) masked.setCharAt(i, ' ') }

        BARE_DOMAIN.findAll(masked).forEach { m ->
            val raw = trimTrailing(m.value)
            if (raw.isEmpty()) return@forEach
            val tld = raw.substringBefore('/').substringAfterLast('.').substringBefore(':').lowercase()
            if (tld in FILE_EXT) return@forEach
            if (raw.none { it == '.' }) return@forEach
            found += m.range.first to LinkCandidate(normalize(raw), hostOf(raw))
        }

        val seen = HashSet<String>()
        return found.sortedBy { it.first }.map { it.second }
            .filter { candidate ->
                val key = runCatching {
                    val uri = URI(candidate.url)
                    "${uri.scheme?.lowercase()}://${uri.rawAuthority?.lowercase()}${uri.rawPath.orEmpty().ifEmpty { "/" }}" +
                        (uri.rawQuery?.let { "?$it" } ?: "") + (uri.rawFragment?.let { "#$it" } ?: "")
                }.getOrDefault(candidate.url)
                seen.add(key)
            }
            .take(max)
    }

    /** 段文本里是否有可打开的东西（用于决定「打开」还是「搜索」）。 */
    fun looksLikeUrl(input: String): Boolean {
        val s = input.trim()
        if (s.isEmpty() || s.contains(' ')) return false
        if (HTTP_URL_ONLY.matches(s)) return true
        // `192.168.1.1:8080` / `localhost:3000` 是地址，不是关键词。
        if (isLocalAddress(s)) return true
        return BARE_DOMAIN.matches(s) &&
            s.substringAfterLast('.').substringBefore('/').substringBefore(':').lowercase() !in FILE_EXT
    }

    /** 补 scheme；`www.x.com` → `https://www.x.com`，IP / localhost 用 http。 */
    fun normalize(raw: String): String {
        val trimmed = raw.trim()
        // 地址栏中整段输入的合法 URL 必须保留其路径、查询和片段尾部字符；
        // 提链场景仍由 extract() 对包裹句子的标点单独清理。
        if (HTTP_URL_ONLY.matches(trimmed)) return trimmed
        val s = trimTrailing(trimmed)
        if (SCHEME.containsMatchIn(s)) return s
        return if (isLocalAddress(s)) "http://$s" else "https://$s"
    }

    fun hostOf(url: String): String = runCatching {
        URI(normalize(url)).host ?: url
    }.getOrElse { url }

    private fun trimTrailing(s: String): String {
        var end = s.length
        while (end > 0 && s[end - 1] in TRAIL) end--
        return s.substring(0, end)
    }
}

/**
 * 搜索引擎管理（rc36，审计 P2-15 / 原版 `SearchEngineMagActivity`）。
 *
 * 存储：`ui.search_engines` 存一份 JSON 数组（[Engine] 列表），默认引擎 id 仍存
 * `ui.search_engine`，与旧设置页/备份兼容。
 *
 * - [all] 动态读取：空 JSON / 坏档 → 回退内置 百度/必应/Google，且保证至少 1 条；
 * - 旧版 `ui.search_custom`（单条自定义模板）在列表为空时迁移成一条「自定义」引擎，
 *   不再作为独立的内置项占位；
 * - [add]/[update]/[delete]/[move]/[save] 等为纯逻辑，便于 JVM 单测。
 *
 * 所有读取设置的入口都做了 `runCatching`：JVM 单测里没有初始化 DataStore 时
 * 自动退化为内置列表，不影响纯函数的测试。
 */
object SearchEngines {

    /** 一条搜索引擎。[color]/[group] 可选，仅用于管理页展示，可留空。 */
    data class Engine(
        val id: String,
        val name: String,
        val template: String,
        val color: String = "",
        val group: String = ""
    )

    /** 内置三家：设置里没有自定义列表（或 JSON 坏档）时使用。 */
    val builtIn: List<Engine> = listOf(
        Engine("baidu", "百度", "https://www.baidu.com/s?wd=%s"),
        Engine("bing", "必应", "https://www.bing.com/search?q=%s"),
        Engine("google", "Google", "https://www.google.com/search?q=%s")
    )

    /** 旧版 `ui.search_custom` 迁移出来的引擎 id（保留兼容旧默认值 `ui.search_engine=custom`）。 */
    const val LEGACY_CUSTOM_ID = "custom"

    private const val LEGACY_CUSTOM_NAME = "自定义"

    /**
     * 当前生效列表：[K.SEARCH_ENGINES] 的 JSON；空/坏档回退 [builtIn]，保证至少 1 条。
     * 列表为空时把旧的 `ui.search_custom` 作为一条「自定义」引擎附加在后面（迁移兼容）。
     */
    val all: List<Engine>
        get() = runCatching {
            normalize(
                resolveList(
                    decode(runCatching { AppSettings.get(K.SEARCH_ENGINES) }.getOrDefault("")),
                    runCatching { AppSettings.get(K.SEARCH_CUSTOM) }.getOrDefault("")
                )
            )
        }.getOrElse { builtIn }

    /** 当前默认引擎 id：设置里的值不存在时回退列表第一条。 */
    fun defaultId(): String = resolveDefaultId(all, storedDefaultId())

    /** 当前默认引擎。[defaultId] 已保证落在列表内。 */
    fun defaultEngine(): Engine = byId(defaultId())

    /** 按 id 取引擎；id 为空或不在列表里时回退列表第一条（永远有可用引擎）。 */
    fun byId(id: String?, engines: List<Engine> = all): Engine {
        val list = normalize(engines)
        return list.firstOrNull { it.id == id } ?: list.first()
    }

    /** 管理页/设置页副标题：「共 N 个 · 默认：X」。 */
    fun summary(): String {
        val engines = all
        return "共 ${engines.size} 个 · 默认：${byId(resolveDefaultId(engines, storedDefaultId()), engines).name}"
    }

    /**
     * 落盘：列表 + 默认引擎 id。列表为空时回退内置，默认 id 不存在时回退第一条。
     *
     * 一次写两个键（`ui.search_engines` / `ui.search_engine`），保证「列表里看到的默认」
     * 与地址栏实际使用的引擎一致。
     */
    fun save(engines: List<Engine>, defaultId: String) {
        val list = normalize(engines)
        val default = resolveDefaultId(list, defaultId)
        runCatching {
            AppSettings.set(K.SEARCH_ENGINES, encode(list))
            AppSettings.set(K.SEARCH_ENGINE, default)
        }
    }

    /**
     * 首次打开管理页时把旧 `ui.search_custom` 落成引擎列表（只迁移一次）：
     * JSON 非空说明用户已经管理过列表，此时不再追加快照。
     */
    fun ensureMigrated() {
        runCatching {
            if (AppSettings.get(K.SEARCH_ENGINES).isNotBlank()) return
            val legacy = AppSettings.get(K.SEARCH_CUSTOM)
            if (legacyEngine(legacy) == null) return
            save(resolveList(null, legacy), AppSettings.get(K.SEARCH_ENGINE))
        }
    }

    /**
     * 「更多设置 → 自定义模板」写入时同步到引擎列表。
     *
     * [K.SEARCH_CUSTOM] 只在列表为空时作旧版兜底；用户一旦在列表页保存过（排序/设默认/增删），
     * 这条设置就再也不生效，但设置页仍提示「已更新」（审计 2026-12-22）。
     * 列表非空时把模板写进列表里的「自定义」引擎（没有就补一条），让改动真的落到搜索上。
     */
    fun syncLegacyCustomTemplate(template: String) {
        val trimmed = template.trim()
        if (!isCustomTemplateValid(trimmed)) return
        val stored = runCatching {
            decode(runCatching { AppSettings.get(K.SEARCH_ENGINES) }.getOrDefault(""))
        }.getOrNull().orEmpty()
        if (stored.isEmpty()) return // 走旧版兜底路径，本身就是生效的
        val updated = if (stored.any { it.id == LEGACY_CUSTOM_ID }) {
            stored.map { if (it.id == LEGACY_CUSTOM_ID) it.copy(template = trimmed) else it }
        } else {
            stored + Engine(LEGACY_CUSTOM_ID, LEGACY_CUSTOM_NAME, trimmed)
        }
        save(updated, resolveDefaultId(updated, storedDefaultId()))
    }

    // ---------------------------------------------------------------- URL 生成

    /** 输入框内容 → 可打开地址：像网址就直接开，否则走搜索。 */
    fun urlFor(
        input: String,
        engineId: String? = null,
        customTemplate: String? = null,
        engines: List<Engine> = all
    ): String {
        val text = input.trim()
        if (text.isEmpty()) return "about:blank"
        if (LinkExtractor.looksLikeUrl(text)) return LinkExtractor.normalize(text)
        return searchUrlFor(text, engineId, customTemplate, engines)
    }

    /** 显式点「搜索」或使用系统搜索入口时，网址样式的关键词也应被搜索。 */
    fun searchUrlFor(
        input: String,
        engineId: String? = null,
        customTemplate: String? = null,
        engines: List<Engine> = all
    ): String {
        val text = input.trim()
        if (text.isEmpty()) return "about:blank"
        val encoded = URLEncoder.encode(text, "UTF-8")
        return templateFor(engineId, customTemplate, engines).replace("%s", encoded)
    }

    /**
     * 实际使用的模板：[engineId] 优先；不存在/模板失效时回退当前默认引擎，再回退第一条。
     * [LEGACY_CUSTOM_ID] 保持旧语义：显式 [customTemplate] > 列表里的同名引擎 > 第一条。
     */
    fun templateFor(engineId: String?, customTemplate: String?, engines: List<Engine>): String {
        val list = normalize(engines)
        if (engineId == LEGACY_CUSTOM_ID) {
            customTemplate?.trim()?.takeIf(::isCustomTemplateValid)?.let { return it }
            list.firstOrNull { it.id == LEGACY_CUSTOM_ID }?.template
                ?.takeIf(::isCustomTemplateValid)
                ?.let { return it }
            return fallbackTemplate(list)
        }
        val id = engineId ?: resolveDefaultId(list, storedDefaultId())
        val hit = list.firstOrNull { it.id == id }
        return hit?.template?.takeIf(::isCustomTemplateValid) ?: fallbackTemplate(list)
    }

    /** 兜底模板：列表里第一条合法模板，再不行用内置第一条（永远能拼出可打开的搜索地址）。 */
    private fun fallbackTemplate(list: List<Engine>): String =
        list.firstOrNull { isCustomTemplateValid(it.template) }?.template ?: builtIn.first().template

    /**
     * 「搜索建议来源」（`ui.suggest_source`）→ 地址栏搜索行实际使用的引擎。
     * 来源引擎被删除时回退当前默认引擎，避免搜索行文案与实际跳转不一致；off 返回 null。
     */
    fun suggestionEngine(source: String, engines: List<Engine> = all): Engine? {
        if (source == "off") return null
        val list = normalize(engines)
        val preferred = when (source) {
            "bing" -> "bing"
            "google" -> "google"
            else -> "baidu"
        }
        return list.firstOrNull { it.id == preferred }
            ?: byId(resolveDefaultId(list, storedDefaultId()), list)
    }

    fun suggestionEngineId(source: String, engines: List<Engine> = all): String? =
        suggestionEngine(source, engines)?.id

    /** 模板必须含 `%s`，且替换后是 http/https 且有主机名。 */
    fun isCustomTemplateValid(template: String): Boolean {
        if (!template.contains("%s")) return false
        return runCatching {
            val uri = URI(template.replace("%s", "olfact"))
            (uri.scheme.equals("https", ignoreCase = true) || uri.scheme.equals("http", ignoreCase = true)) &&
                !uri.host.isNullOrBlank()
        }.getOrDefault(false)
    }

    // ---------------------------------------------------------------- 纯列表逻辑

    /** 追加一条引擎（id 自动生成，默认加到末尾）。 */
    fun add(
        engines: List<Engine>,
        name: String,
        template: String,
        color: String = "",
        group: String = "",
        idSeed: Long = System.currentTimeMillis()
    ): List<Engine> {
        val list = normalize(engines)
        return list + Engine(
            id = nextId(list, idSeed),
            name = name.trim(),
            template = template.trim(),
            color = color.trim(),
            group = group.trim()
        )
    }

    /** 按 id 替换一条引擎（保持顺序与 id 不变）；id 不存在时原样返回。 */
    fun update(
        engines: List<Engine>,
        id: String,
        name: String,
        template: String,
        color: String = "",
        group: String = ""
    ): List<Engine> {
        val list = normalize(engines)
        var found = false
        val next = list.map { engine ->
            if (engine.id != id) {
                engine
            } else {
                found = true
                engine.copy(
                    name = name.trim(),
                    template = template.trim(),
                    color = color.trim(),
                    group = group.trim()
                )
            }
        }
        return if (found) next else list
    }

    /**
     * 删除一条引擎；只剩一条时拒绝删除并返回 null（调用方提示「至少保留一个搜索引擎」）。
     * 默认引擎是否被删由 [save] 统一处理：默认 id 失效时自动回退第一条。
     */
    fun delete(engines: List<Engine>, id: String): List<Engine>? {
        val list = normalize(engines)
        if (list.size <= 1 || list.none { it.id == id }) return null
        return list.filterNot { it.id == id }
    }

    /** 上移/下移：[from] / [to] 越界或相同则原样返回。 */
    fun move(engines: List<Engine>, from: Int, to: Int): List<Engine> {
        val list = normalize(engines)
        if (from == to || from !in list.indices || to !in list.indices) return list
        val mutable = list.toMutableList()
        mutable.add(to, mutable.removeAt(from))
        return mutable
    }

    /** 新引擎 id：`engine_<seed>`，与现有 id 冲突时追加序号。 */
    fun nextId(engines: List<Engine>, seed: Long = System.currentTimeMillis()): String {
        val ids = engines.mapTo(HashSet()) { it.id }
        var candidate = "engine_$seed"
        var suffix = 1
        while (candidate in ids) candidate = "engine_${seed}_${suffix++}"
        return candidate
    }

    /** 默认 id 解析：存在即用，否则列表第一条。 */
    fun resolveDefaultId(engines: List<Engine>, storedId: String?): String {
        val list = normalize(engines)
        return list.firstOrNull { it.id == storedId }?.id ?: list.first().id
    }

    /**
     * 列表解析：[stored] 为 null（空/坏 JSON）时才把旧 [legacyCustom] 附加成一条「自定义」引擎。
     * 用户已经管理过列表（stored 非空）时不再注入旧模板，避免删了又自己冒出来。
     */
    fun resolveList(stored: List<Engine>?, legacyCustom: String): List<Engine> {
        if (stored != null && stored.isNotEmpty()) return stored
        val base = builtIn
        val legacy = legacyEngine(legacyCustom) ?: return base
        return if (base.none { it.id == LEGACY_CUSTOM_ID }) base + legacy else base
    }

    /** 可选颜色：空 = 未设置；否则 #RGB / #RRGGBB / #AARRGGBB，统一大写；非法返回 null。 */
    fun normalizeColor(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return ""
        if (!text.startsWith("#")) return null
        val hex = text.substring(1)
        if (hex.length != 3 && hex.length != 6 && hex.length != 8) return null
        if (hex.any { it !in "0123456789abcdefABCDEF" }) return null
        return "#" + hex.uppercase()
    }

    // ---------------------------------------------------------------- JSON 编解码

    /** 列表 → `ui.search_engines` 的 JSON 字符串。 */
    fun encode(engines: List<Engine>): String {
        val array = JSONArray()
        normalize(engines).forEach { engine ->
            array.put(JSONObject().apply {
                put("id", engine.id)
                put("name", engine.name)
                put("template", engine.template)
                if (engine.color.isNotBlank()) put("color", engine.color)
                if (engine.group.isNotBlank()) put("group", engine.group)
            })
        }
        return array.toString()
    }

    /**
     * JSON → 列表。空字符串返回 null（「未设置 → 用内置」）；坏 JSON / 空数组 / 字段缺失
     * 全部返回 null，由 [resolveList] 回退内置列表。
     */
    fun decode(raw: String): List<Engine>? {
        if (raw.isBlank()) return null
        return runCatching {
            val array = JSONArray(raw)
            val byId = LinkedHashMap<String, Engine>()
            for (index in 0 until array.length()) {
                val obj = array.optJSONObject(index) ?: continue
                val id = obj.optString("id").trim()
                val name = obj.optString("name").trim()
                val template = obj.optString("template").trim()
                if (id.isEmpty() || name.isEmpty() || template.isEmpty()) continue
                if (byId.containsKey(id)) continue
                byId[id] = Engine(
                    id = id,
                    name = name,
                    template = template,
                    color = obj.optString("color").trim(),
                    group = obj.optString("group").trim()
                )
            }
            byId.values.toList().takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    // ---------------------------------------------------------------- 内部

    private fun storedDefaultId(): String? =
        runCatching { AppSettings.get(K.SEARCH_ENGINE) }.getOrNull()

    private fun legacyEngine(template: String): Engine? {
        val trimmed = template.trim()
        if (!isCustomTemplateValid(trimmed)) return null
        return Engine(LEGACY_CUSTOM_ID, LEGACY_CUSTOM_NAME, trimmed)
    }

    /** 规整列表：去空白字段/重复 id，空列表回退内置（保证至少 1 条）。 */
    private fun normalize(engines: List<Engine>): List<Engine> {
        val cleaned = engines.mapNotNull { engine ->
            val id = engine.id.trim()
            val name = engine.name.trim()
            val template = engine.template.trim()
            if (id.isEmpty() || name.isEmpty() || template.isEmpty()) {
                null
            } else {
                engine.copy(id = id, name = name, template = template, color = engine.color.trim(), group = engine.group.trim())
            }
        }.distinctBy { it.id }
        return cleaned.ifEmpty { builtIn }
    }
}
