package cn.olfact.core.adblock

import cn.olfact.core.b4.B4Log
import cn.olfact.core.b4.StoreFiles
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 域名级白名单。优先级高于所有订阅（见任务书"白名单：域名级，优先于订阅"）。
 * 支持粘贴整条 URL / `*.example.com`，落盘前统一规范化成纯域名。
 */
class WhitelistStore(
    private val file: File,
    private val json: Json = Json { prettyPrint = true }
) {

    private val domains = LinkedHashSet<String>()

    init {
        load()
    }

    @Synchronized
    fun load() {
        val text = StoreFiles.readText(file)
        if (text.isNullOrBlank()) return
        val loaded = runCatching {
            json.decodeFromString(ListSerializer(String.serializer()), text)
        }.onFailure { B4Log.w("Whitelist", "whitelist.json 解析失败", it) }.getOrNull()
        if (loaded == null) {
            // 坏档不能当空名单用：下一次 add 就是一次整份覆盖，旧白名单会永久丢。
            // 先改名归档再按空名单继续，磁盘上至少留一份原始文件。
            val archive = StoreFiles.quarantine(file)
            B4Log.w("Whitelist", "whitelist.json 损坏，已归档为 ${archive?.name ?: "（归档失败，原文件将被覆盖）"}，白名单按空重建")
            domains.clear()
            return
        }
        domains.clear()
        domains.addAll(loaded.mapNotNull(::normalize))
    }

    @Synchronized
    fun add(raw: String): Boolean = addAll(listOf(raw)) > 0

    @Synchronized
    internal fun addAll(raws: Collection<String>): Int {
        val next = LinkedHashSet(domains)
        raws.mapNotNullTo(next, ::normalize)
        val added = next.size - domains.size
        if (added > 0) replace(next)
        return added
    }

    @Synchronized
    fun remove(raw: String): Boolean {
        val d = normalize(raw) ?: return false
        if (d !in domains) return false
        replace(domains - d)
        return true
    }

    /** host 本身就是白名单域名，或是它的子域。 */
    @Synchronized
    fun contains(host: String): Boolean {
        if (host.isEmpty()) return false
        val h = host.lowercase().trimEnd('.')
        if (domains.isEmpty()) return false
        if (domains.contains(h)) return true
        return domains.any { h.endsWith(".$it") }
    }

    @Synchronized
    fun all(): List<String> = domains.toList()

    @Synchronized
    fun clear() {
        if (domains.isEmpty()) return
        replace(emptySet())
    }

    private fun replace(next: Set<String>) {
        StoreFiles.writeAtomic(file, json.encodeToString(ListSerializer(String.serializer()), next.toList()))
        domains.clear()
        domains.addAll(next)
    }

    companion object {
        fun normalize(raw: String): String? {
            var s = raw.trim().lowercase()
            if (s.isEmpty()) return null
            s = s.replace(" ", "")
            if (s.contains("://")) s = UrlTools.hostOf(s)
            s = s.removePrefix("*.").removePrefix(".").trimEnd('.')
            if (s.any { it == '/' || it == '?' || it == '#' || it == '@' }) return null
            if (!s.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' || it == ':' || it == '[' || it == ']' }) return null
            return s.ifEmpty { null }
        }
    }
}
