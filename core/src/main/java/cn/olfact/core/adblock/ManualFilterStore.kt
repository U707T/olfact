package cn.olfact.core.adblock

import android.content.Context
import cn.olfact.core.b4.B4Log
import cn.olfact.core.b4.StoreFiles
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 「网址过滤拦截」手动黑名单（对照原版 16 截图的两行入口 + `FilterListSettingsActivity`）。
 *
 * 用户一行一条规则，可以是：
 * - 完整 URL（`https://ads.example.com/banner.js`）——按**前缀**匹配，够直观；
 * - 带通配的 URL（`*` 代替任意内容，例如 `https:` 加 `//` 加 `*.example.com/ads/`）——`*` 匹配任意内容；
 * - 纯域名（`ads.example.com`）——该域名与其子域的所有请求都拦；
 * - 去掉协议的路径片段（`/adserver/`）——URL 包含即拦；
 * - uBO 风格域名规则（`||ads.example.com^`）。
 *
 * 为什么单独做一个 Store 而不是塞进订阅文本：手动规则是用户资产，必须能单条增删、
 * 不随订阅更新被覆盖；它也不受 3 万条降级上限约束（永远全部生效）。
 */
class ManualFilterStore(
    private val file: File,
    private val json: Json = Json { prettyPrint = true },
    /** 默认原子写盘；单测可注入失败，验证内存回滚。 */
    private val writer: (File, String) -> Unit = { target, text -> StoreFiles.writeAtomic(target, text) }
) {

    private val rules = LinkedHashSet<String>()

    /** 匹配器只读快照：请求链路会并发读，改规则时整体替换。 */
    @Volatile
    private var matcher: ManualFilterRules = ManualFilterRules(emptyList())

    init {
        load()
    }

    @Synchronized
    fun load(): List<String> {
        val text = StoreFiles.readText(file)
        if (text.isNullOrBlank()) {
            rules.clear()
            matcher = ManualFilterRules(emptyList())
            return emptyList()
        }
        val loaded = runCatching {
            json.decodeFromString(ListSerializer(String.serializer()), text)
        }.onFailure { B4Log.w(TAG, "manual_filters.json 解析失败", it) }.getOrNull()
        if (loaded == null) {
            // 坏档归档但不整份覆盖：下一次 add 会把坏档覆盖掉，先留一份原文件。
            val archive = StoreFiles.quarantine(file)
            B4Log.w(TAG, "手动规则损坏，已归档为 ${archive?.name ?: "（归档失败）"}，按空规则继续")
            rules.clear()
            matcher = ManualFilterRules(emptyList())
            return emptyList()
        }
        rules.clear()
        loaded.mapNotNullTo(rules) { normalize(it) }
        rebuild()
        return rules.toList()
    }

    @Synchronized
    fun add(raw: String): Boolean {
        val rule = normalize(raw) ?: return false
        if (rule in rules) return false
        val next = LinkedHashSet(rules)
        next.add(rule)
        return commit(next)
    }

    @Synchronized
    fun addAll(raws: Collection<String>): Int {
        val next = LinkedHashSet(rules)
        raws.forEach { raw -> normalize(raw)?.let { next.add(it) } }
        val added = next.size - rules.size
        if (added == 0) return 0
        return if (commit(next)) added else 0
    }

    @Synchronized
    fun remove(raw: String): Boolean {
        val rule = normalize(raw) ?: return false
        // 用户可能填了与存盘等价但写法不同的规则：按规范化结果删。
        val next = LinkedHashSet(rules)
        if (!next.remove(rule)) return false
        return commit(next)
    }

    @Synchronized
    fun rules(): List<String> = rules.toList()

    /**
     * 用一份新规则整体替换现有规则（批量编辑/备份恢复用）。
     * 写盘失败时保留原规则并返回 false，不会出现「清空了但新规则没写进去」的半截状态。
     */
    @Synchronized
    fun replaceAll(raws: Collection<String>): Boolean {
        val next = LinkedHashSet<String>()
        raws.mapNotNullTo(next) { normalize(it) }
        return commit(next)
    }

    @Synchronized
    fun clear(): Boolean {
        if (rules.isEmpty()) return true
        return commit(LinkedHashSet())
    }

    /** 请求链路热路径：纯内存匹配，不做 IO。 */
    fun matches(url: String): Boolean = matcher.matches(url)

    private fun rebuild() {
        matcher = ManualFilterRules(rules.toList())
    }

    /**
     * 先写盘，成功后才替换内存快照；写盘失败时内存保持原样并返回 false。
     *
     * 旧实现先改内存再吞掉落盘异常：界面显示添加成功、重启后规则却消失，批量编辑
     * （先 clear 再逐条 add）失败时还会留下半截状态。现在要么整份新规则落盘，要么不变。
     */
    private fun commit(next: Set<String>): Boolean {
        return try {
            writer(file, json.encodeToString(ListSerializer(String.serializer()), next.toList()))
            rules.clear()
            rules.addAll(next)
            rebuild()
            true
        } catch (failure: Throwable) {
            B4Log.w(TAG, "手动规则落盘失败，已保持原规则", failure)
            false
        }
    }

    companion object {
        private const val TAG = "ManualFilter"

        /**
         * 与 [AdBlockManager] 同一份数据目录：`filesDir/adblock/manual_filters.json`。
         * 跨组入口（B 组「拦截过滤网址」）只拿得到 Context，所以统一从这里推路径。
         */
        fun fileIn(filesDir: File): File = File(File(filesDir, "adblock"), "manual_filters.json")

        fun load(context: Context): List<String> = forContext(context).rules()

        fun add(context: Context, rule: String): Boolean = forContext(context).add(rule)

        fun remove(context: Context, rule: String) {
            forContext(context).remove(rule)
        }

        /** [url] 可以是完整 URL，也可以是 host：两种都支持。 */
        fun contains(context: Context, url: String): Boolean = forContext(context).matches(url)

        private val cache = HashMap<String, ManualFilterStore>()

        @Synchronized
        fun forContext(context: Context): ManualFilterStore {
            return forFile(fileIn(context.applicationContext.filesDir))
        }

        /**
         * 同一个文件全局只有一个实例。
         *
         * [AdBlockManager] 拿的是 dataDir，B 组/设置页拿的是 Context；两条路径必须落在
         * 同一个实例上，否则 B 组 add 的规则在 manager 的内存快照里看不到（要等重启才生效）。
         */
        @Synchronized
        fun forFile(file: File): ManualFilterStore =
            cache.getOrPut(file.absolutePath) { ManualFilterStore(file) }

        /** 规范化规则：去注释、去首尾空白；拒绝空规则与明显不是 URL 的输入。 */
        fun normalize(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            if (trimmed.startsWith("#") || trimmed.startsWith("!")) return null
            // 规则里不允许换行/制表：会把一条规则拆成两条。
            if (trimmed.any { it == '\n' || it == '\r' || it == '\t' }) return null
            if (trimmed.length > 500) return null
            // 统一小写：匹配本来就是大小写不敏感的（uBO 默认），
            // 存成小写才能让「添加后按同一规则删除」稳定命中。
            return trimmed.lowercase()
        }
    }
}

/**
 * 手动规则的匹配器（纯 JVM，无 Android 依赖，单测直接构造）。
 *
 * 匹配优先级：域名规则 → 通配 URL → 前缀 URL → 路径片段。
 * 全部按小写比较（uBO 默认也是大小写不敏感）。
 */
class ManualFilterRules(rawRules: List<String>) {

    private data class DomainRule(val domain: String, val subdomainsOnly: Boolean = false)

    private val domainRules = ArrayList<DomainRule>()
    private val wildcardRules = ArrayList<Regex>()
    private val prefixRules = ArrayList<String>()
    private val containsRules = ArrayList<String>()

    init {
        rawRules.forEach(::compile)
    }

    val size: Int get() = domainRules.size + wildcardRules.size + prefixRules.size + containsRules.size

    private fun compile(raw: String) {
        val rule = raw.trim().lowercase()
        if (rule.isEmpty()) return
        when {
            // `||example.com^` / `||example.com`：uBO 域名规则
            rule.startsWith("||") -> {
                val body = rule.removePrefix("||").trimEnd('^', '/', '|')
                if (body.isNotBlank()) domainRules.add(DomainRule(body))
            }
            // `*.example.com`：只有 `*.` 前缀 + 域名的形式按域名规则处理。
            // 必须排在通配分支之前，否则会被编译成 `^.*\.example\.com$`，
            // 而完整 URL 带协议和路径，永远匹配不到。
            rule.startsWith("*.") &&
                rule.indexOf('*', 2) < 0 &&
                !rule.contains('/') &&
                !rule.contains('?') &&
                !rule.contains('#') -> {
                val domain = rule.removePrefix("*.").trim('.')
                // `*.` 明确表示子域：与 uBO 的 `||example.com^`（含 apex）不同，
                // `*.example.com` 不命中 example.com 本身。
                if (domain.isNotBlank() && !domain.contains(' ')) {
                    domainRules.add(DomainRule(domain, subdomainsOnly = true))
                }
            }
            // 通配 URL
            rule.contains('*') -> {
                if (rule.length > 500) return
                val pattern = buildString {
                    append('^')
                    var i = 0
                    while (i < rule.length) {
                        val c = rule[i]
                        when {
                            // 连续星号折叠成一个 .*：旧实现遇到 ** 只跳过不追加，
                            // 编译出的正则缺一段，含 ** 的规则永远匹配不到却提示「已添加」。
                            c == '*' -> {
                                append(".*")
                                while (i + 1 < rule.length && rule[i + 1] == '*') i++
                            }
                            c in "\\.[]{}()+-^$|?" -> {
                                append('\\')
                                append(c)
                            }
                            else -> append(c)
                        }
                        i++
                    }
                    append('$')
                }
                runCatching { wildcardRules.add(Regex(pattern)) }
            }
            rule.contains("://") -> prefixRules.add(rule)
            // 路径片段：以 / 开头且不是域名
            rule.startsWith("/") -> containsRules.add(rule)
            // 纯域名
            !rule.contains('/') -> {
                val domain = rule.removePrefix("*.").trim('.')
                if (domain.isNotBlank() && !domain.contains(' ')) domainRules.add(DomainRule(domain))
            }
            else -> containsRules.add(rule)
        }
    }

    fun matches(url: String): Boolean {
        if (url.isEmpty()) return false
        val lower = url.trim().lowercase()
        if (lower.isEmpty()) return false
        val host = if (lower.contains("://")) UrlTools.hostOf(lower) else lower.substringBefore('/').substringBefore('?')
        // 域名规则：命中 host 及其子域；也允许用户直接填了完整 URL 当域名用。
        for (rule in domainRules) {
            if (rule.subdomainsOnly) {
                if (host.endsWith(".${rule.domain}")) return true
            } else if (UrlTools.hostMatches(host, rule.domain)) {
                return true
            }
        }
        for (regex in wildcardRules) {
            if (regex.containsMatchIn(lower)) return true
        }
        for (prefix in prefixRules) {
            if (lower.startsWith(prefix)) return true
        }
        for (part in containsRules) {
            if (lower.contains(part)) return true
        }
        return false
    }
}
