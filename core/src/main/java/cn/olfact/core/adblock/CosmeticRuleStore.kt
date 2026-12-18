package cn.olfact.core.adblock

import android.content.Context
import cn.olfact.core.b4.B4Log
import cn.olfact.core.b4.StoreFiles
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 「网页元素拦截」的手动隐藏规则（对照原版 16 截图的「网页元素拦截」与 `FilterListSettingsActivity`）。
 *
 * 一条规则 = 站点 host + CSS 选择器。浏览器里长按选元素后由 B 组调用
 * [add] 写入，注入时由 [AdBlockManager.cosmeticCss] 合并订阅里的 `##selector`。
 *
 * 为什么按 host 分组存：元素规则天然是「这个站点的这类元素」，
 * 平铺成一个列表既难管理（几百条选不出来）也没法按站点开关。
 */
class CosmeticRuleStore(
    private val file: File,
    private val json: Json = Json { prettyPrint = true }
) {

    private val byHost = LinkedHashMap<String, LinkedHashSet<String>>()

    init {
        load()
    }

    @Synchronized
    fun load(): Map<String, List<String>> {
        val text = StoreFiles.readText(file)
        if (text.isNullOrBlank()) {
            byHost.clear()
            return emptyMap()
        }
        val loaded = runCatching {
            json.decodeFromString(SERIALIZER, text)
        }.onFailure { B4Log.w(TAG, "cosmetic_rules.json 解析失败", it) }.getOrNull()
        if (loaded == null) {
            val archive = StoreFiles.quarantine(file)
            B4Log.w(TAG, "元素隐藏规则损坏，已归档为 ${archive?.name ?: "（归档失败）"}，按空规则继续")
            byHost.clear()
            return emptyMap()
        }
        byHost.clear()
        loaded.forEach { (rawHost, selectors) ->
            val host = normalizeHost(rawHost) ?: return@forEach
            val bucket = byHost.getOrPut(host) { LinkedHashSet() }
            selectors.mapNotNullTo(bucket) { normalizeSelector(it) }
        }
        byHost.entries.removeAll { it.value.isEmpty() }
        return snapshot()
    }

    /** 精确 host 的规则（管理页展示用）。 */
    @Synchronized
    fun list(host: String): List<String> {
        val h = normalizeHost(host) ?: return emptyList()
        return byHost[h]?.toList() ?: emptyList()
    }

    /** 该 host 及其父域命中的全部选择器（注入用，顺序：先精确后父域）。 */
    @Synchronized
    fun selectorsFor(host: String): List<String> {
        val h = normalizeHost(host) ?: return emptyList()
        val out = ArrayList<String>()
        val seen = HashSet<String>()
        for (suffix in UrlTools.suffixesOf(h)) {
            val bucket = byHost[suffix] ?: continue
            for (selector in bucket) {
                if (seen.add(selector)) out.add(selector)
                if (out.size >= MAX_SELECTORS) return out
            }
        }
        return out
    }

    @Synchronized
    fun add(host: String, selector: String): Boolean {
        val h = normalizeHost(host) ?: return false
        val sel = normalizeSelector(selector) ?: return false
        val bucket = byHost.getOrPut(h) { LinkedHashSet() }
        if (!bucket.add(sel)) return false
        persist()
        return true
    }

    @Synchronized
    fun addAll(host: String, selectors: Collection<String>): Int {
        val h = normalizeHost(host) ?: return 0
        val bucket = byHost.getOrPut(h) { LinkedHashSet() }
        val before = bucket.size
        selectors.mapNotNullTo(bucket) { normalizeSelector(it) }
        val added = bucket.size - before
        if (added > 0) persist()
        if (bucket.isEmpty()) byHost.remove(h)
        return added
    }

    @Synchronized
    fun remove(host: String, selector: String): Boolean {
        val h = normalizeHost(host) ?: return false
        val bucket = byHost[h] ?: return false
        val sel = normalizeSelector(selector) ?: return false
        if (!bucket.remove(sel)) return false
        if (bucket.isEmpty()) byHost.remove(h)
        persist()
        return true
    }

    @Synchronized
    fun clearHost(host: String): Boolean {
        val h = normalizeHost(host) ?: return false
        if (byHost.remove(h) == null) return false
        persist()
        return true
    }

    @Synchronized
    fun clear() {
        if (byHost.isEmpty()) return
        byHost.clear()
        persist()
    }

    @Synchronized
    fun hosts(): List<String> = byHost.keys.toList()

    /** 该 host 的注入样式；无规则返回 null（调用方据此跳过 insertCSS）。 */
    @Synchronized
    fun injectCss(host: String): String? {
        val selectors = selectorsFor(host)
        if (selectors.isEmpty()) return null
        return selectors.joinToString(",") + "{display:none!important}"
    }

    private fun persist() {
        runCatching {
            StoreFiles.writeAtomic(file, json.encodeToString(SERIALIZER, snapshot()))
        }.onFailure { B4Log.w(TAG, "元素隐藏规则落盘失败", it) }
    }

    private fun snapshot(): Map<String, List<String>> =
        byHost.entries.associateTo(LinkedHashMap()) { it.key to it.value.toList() }

    companion object {
        private const val TAG = "CosmeticRules"
        private const val MAX_SELECTORS = 800
        private const val MAX_SELECTOR_LENGTH = 400

        private val SERIALIZER = MapSerializer(String.serializer(), ListSerializer(String.serializer()))

        fun fileIn(filesDir: File): File = File(File(filesDir, "adblock"), "cosmetic_rules.json")

        fun list(context: Context, host: String): List<String> = forContext(context).list(host)

        fun add(context: Context, host: String, selector: String): Boolean =
            forContext(context).add(host, selector)

        fun remove(context: Context, host: String, selector: String) {
            forContext(context).remove(host, selector)
        }

        fun injectCss(context: Context, host: String): String? = forContext(context).injectCss(host)

        private val cache = HashMap<String, CosmeticRuleStore>()

        @Synchronized
        fun forContext(context: Context): CosmeticRuleStore {
            return forFile(fileIn(context.applicationContext.filesDir))
        }

        /** 与 [ManualFilterStore.forFile] 同理：Context 入口与管理器必须共享同一个实例。 */
        @Synchronized
        fun forFile(file: File): CosmeticRuleStore =
            cache.getOrPut(file.absolutePath) { CosmeticRuleStore(file) }

        /** host 去端口、去通配前缀、小写；完整 URL 也接受。 */
        fun normalizeHost(raw: String): String? {
            var s = raw.trim().lowercase()
            if (s.isEmpty()) return null
            if (s.contains("://")) s = UrlTools.hostOf(s)
            s = s.removePrefix("*.").removePrefix(".").trimEnd('.')
            if (s.isEmpty() || s.length > 253) return null
            if (s.any { it == '/' || it == '?' || it == '#' || it == ' ' || it == '@' }) return null
            return s
        }

        /**
         * 选择器校验：拒绝会破坏 style 文本的字符。
         * 不做完整 CSS 解析——浏览器自己会忽略非法选择器，但 `{}` 能注入额外声明，
         * 这条边界必须把住。
         */
        fun normalizeSelector(raw: String): String? {
            val s = raw.trim()
            if (s.isEmpty() || s.length > MAX_SELECTOR_LENGTH) return null
            if (s.any { it == '{' || it == '}' || it == '\n' || it == '\r' }) return null
            return s
        }
    }
}
