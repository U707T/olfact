package cn.olfact.core.adblock

import cn.olfact.core.b4.B4Log
import cn.olfact.core.b4.StoreFiles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 订阅清单的持久化：`subscriptions.json`（元数据）+ `lists/<id>.txt`（规则文本）。
 * 不依赖 Room——Room 单库归 B1，这里只碰自己的目录，避免跨批建表冲突。
 */
class SubscriptionStore(
    private val dir: File,
    private val json: Json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
) {

    /**
     * 索引文件。version=1 是旧格式（旧代码 `encodeDefaults = true`，所以旧文件一定显式带
     * `"version": 1`）；version=2 起 EasyList China 默认启用，旧安装需要在加载时迁移一次。
     *
     * 默认值取 [CURRENT_VERSION]：`saveLocked` 用 `StoreFile(items = ...)` 落盘时不会因为漏传
     * version 又写成 1，否则每次重启都会再次触发迁移、复活用户关闭的订阅。
     * 旧版没有 version 字段的文件不在历史范围内（旧编码器总会写出它），按当前版本处理。
     */
    @Serializable
    private data class StoreFile(val version: Int = CURRENT_VERSION, val items: List<Subscription> = emptyList())

    private val indexFile = File(dir, "subscriptions.json")
    private val listsDir = File(dir, "lists")

    private val _items = MutableStateFlow<List<Subscription>>(emptyList())
    val items: StateFlow<List<Subscription>> = _items.asStateFlow()

    init {
        StoreFiles.ensureDir(dir)
        StoreFiles.ensureDir(listsDir)
        load()
    }

    @Synchronized
    fun load(): List<Subscription> {
        // Only a confirmed missing index is initialized with built-ins. StoreFiles.readText
        // returns null for both absence and I/O failure, so read an existing file directly.
        if (!indexFile.exists()) {
            val defaults = SubscriptionCatalog.builtins().sortedBy { it.order }
            _items.value = defaults
            runCatching { saveLocked(defaults) }
                .onFailure { B4Log.w("SubStore", "写入默认订阅失败", it) }
            return defaults
        }

        val text = try {
            indexFile.readText(Charsets.UTF_8)
        } catch (failure: Throwable) {
            B4Log.w("SubStore", "读取 subscriptions.json 失败，保留当前订阅", failure)
            return _items.value
        }
        if (text.isBlank()) {
            B4Log.w("SubStore", "subscriptions.json 为空，保留当前订阅")
            return _items.value
        }

        val decoded = try {
            json.decodeFromString(StoreFile.serializer(), text)
        } catch (failure: Throwable) {
            // 坏档不能只「保留当前订阅」：首次启动就坏档时「当前」就是空表，
            // ensureBuiltinsInstalled() 遍历的正是这份列表，内置订阅再也没有初始化入口，
            // 拦截静默变成 0 条规则。先把原文件改名归档，再按内存里的订阅或内置订阅重建索引。
            val archive = StoreFiles.quarantine(indexFile)
            val recovered = if (_items.value.isEmpty()) {
                SubscriptionCatalog.builtins().sortedBy { it.order }
            } else {
                _items.value
            }
            B4Log.w(
                "SubStore",
                "subscriptions.json 损坏，已归档为 ${archive?.name ?: "（归档失败，原文件将被覆盖）"}，按 ${recovered.size} 条订阅重建",
                failure
            )
            runCatching { saveLocked(recovered) }
                .onFailure { B4Log.w("SubStore", "重建 subscriptions.json 失败", it) }
            _items.value = recovered
            return recovered
        }
        val valid = decoded.items.filter { isValidId(it.id) }
        val legacy = decoded.version < CURRENT_VERSION
        // v1 → v2：旧安装的 subscriptions.json 里 EasyList China 是 enabled=false（旧默认），
        // 新建索引的默认值帮不到老用户，所以升级时对已存在的这一条一次性设为启用。
        // 取舍：旧版无法区分「默认没开」与「用户自己关了」，因此旧版刻意关闭的也会被重新启用一次；
        // 迁移后立即以 version=2 落盘，之后用户再关闭不会复活。旧版手动删除的不重建（尊重删除）。
        val migrated = if (legacy) {
            valid.map { sub ->
                if (sub.id == EASYLIST_CHINA_ID && !sub.enabled) sub.copy(enabled = true) else sub
            }
        } else {
            valid
        }
        val sorted = migrated.sortedBy { it.order }
        _items.value = sorted
        if (legacy || sorted != decoded.items) {
            runCatching { saveLocked(sorted) }
                .onFailure { B4Log.w("SubStore", "保存迁移/整理后的订阅索引失败", it) }
        }
        return sorted
    }

    @Synchronized
    fun save(items: List<Subscription>) {
        require(items.all { isValidId(it.id) }) { "非法的订阅标识" }
        val sorted = items.sortedBy { it.order }
        saveLocked(sorted)
        _items.value = sorted
    }

    private fun saveLocked(items: List<Subscription>) {
        StoreFiles.writeAtomic(
            indexFile,
            json.encodeToString(StoreFile.serializer(), StoreFile(version = CURRENT_VERSION, items = items))
        )
    }

    @Synchronized
    fun upsert(sub: Subscription) {
        val current = _items.value.toMutableList()
        val idx = current.indexOfFirst { it.id == sub.id }
        if (idx >= 0) current[idx] = sub else current.add(sub)
        save(current)
    }

    @Synchronized
    fun update(id: String, transform: (Subscription) -> Subscription): Subscription? {
        val current = _items.value.toMutableList()
        val idx = current.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val updated = transform(current[idx])
        current[idx] = updated
        save(current)
        return updated
    }

    @Synchronized
    fun remove(id: String): Boolean {
        val current = _items.value.toMutableList()
        val removed = current.removeAll { it.id == id }
        if (removed) {
            save(current)
            rulesFile(id).delete()
        }
        return removed
    }

    fun rulesFile(id: String): File {
        require(isValidId(id)) { "非法的订阅标识" }
        return File(listsDir, "$id.txt")
    }

    fun readRules(id: String): String? = StoreFiles.readText(rulesFile(id))

    fun writeRules(id: String, text: String) {
        StoreFiles.writeAtomic(rulesFile(id), text)
    }

    fun hasRules(id: String): Boolean = StoreFiles.sizeOf(rulesFile(id)) > 0

    fun totalRuleCount(): Int = _items.value.sumOf { it.ruleCount }

    companion object {
        /** 当前索引格式版本：2 = EasyList China 一次性启用迁移。 */
        const val CURRENT_VERSION = 2
        private const val EASYLIST_CHINA_ID = "easylist-china"
        private val ID = Regex("[A-Za-z0-9_-]{1,128}")
        internal fun isValidId(id: String): Boolean = ID.matches(id)
    }
}
