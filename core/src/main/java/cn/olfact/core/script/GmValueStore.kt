package cn.olfact.core.script

import cn.olfact.core.b4.B4Log
import cn.olfact.core.b4.StoreFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import java.io.File

/**
 * `GM_setValue` / `GM_getValue` 的落盘实现。
 *
 * 值统一以 **JSON 文本** 存：JS 侧 `JSON.parse` 拿到原类型（数字/布尔/对象/数组都不丢）。
 * 每个脚本一个文件，删脚本即删文件，不会残留。
 *
 * 缓存按目录在进程内共享（页面的 GM 桥与备份恢复各自持有实例，但必须看到同一份值），
 * 每次访问再用文件 mtime + 大小校验，外部写入/换实例写入后下一次读取自动重读。
 */
class GmValueStore(
    private val dir: File,
    private val json: Json = Json { ignoreUnknownKeys = true },
    /** 默认原子写盘；单测可注入失败，验证内存回滚。 */
    private val writer: (File, String) -> Unit = { file, text -> StoreFiles.writeAtomic(file, text) }
) {

    private class Entry(var modified: Long, var length: Long, val map: LinkedHashMap<String, String>)

    private class Shared {
        val lock = Any()
        val cache = HashMap<String, Entry>()
    }

    private val shared: Shared = sharedFor(dir)

    /**
     * 文件名用的 id：与 [ScriptStore] 的 `fileId` 同一规则，只留字母数字与 `-` `_`。
     *
     * scriptId 来自页面上跑的 .user.js（`@name`/`@namespace` 派生的 id），是外部输入。
     * 之前直接 `File(dir, "$scriptId.json")`，id 里带 `../` 就能把 GM 存储写到 gm 目录外面。
     */
    private fun fileId(scriptId: String): String =
        scriptId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifEmpty { "script" }

    private fun fileFor(scriptId: String): File = File(dir, "${fileId(scriptId)}.json")

    /** 调用方必须已持有 [Shared.lock]。 */
    private fun mapFor(scriptId: String): MutableMap<String, String> {
        val file = fileFor(scriptId)
        val exists = file.isFile
        val modified = if (exists) file.lastModified() else 0L
        val length = if (exists) file.length() else 0L
        shared.cache[scriptId]?.let { cached ->
            if (cached.modified == modified && cached.length == length) return cached.map
        }
        val map = LinkedHashMap<String, String>()
        if (exists) {
            val text = StoreFiles.readText(file)
            if (text != null) {
                val parsed = runCatching {
                    json.parseToJsonElement(text).jsonObject.forEach { (k, v) ->
                        map[k] = if (v is JsonPrimitive) v.content else v.toString()
                    }
                }
                parsed.onFailure { failure ->
                    val archive = StoreFiles.quarantine(file)
                    B4Log.w(
                        "GmValue",
                        "GM 存储损坏：$scriptId，${archive?.let { "已归档为 ${it.name}" } ?: "归档失败，拒绝覆盖原文件"}",
                        failure
                    )
                    if (archive == null) throw IllegalStateException("GM 存储损坏且无法归档：$scriptId", failure)
                    map.clear()
                }
            } else {
                val archive = StoreFiles.quarantine(file)
                B4Log.w("GmValue", "GM 存储不可读：$scriptId，${archive?.let { "已归档为 ${it.name}" } ?: "归档失败，拒绝覆盖原文件"}")
                if (archive == null) throw IllegalStateException("GM 存储不可读且无法归档：$scriptId")
                map.clear()
            }
        }
        val entry = Entry(
            modified = if (file.isFile) file.lastModified() else 0L,
            length = if (file.isFile) file.length() else 0L,
            map = map
        )
        shared.cache[scriptId] = entry
        return map
    }

    private inline fun <T> locked(block: () -> T): T = synchronized(shared.lock, block)

    /** 供备份等使用的只读快照（键 → JSON 文本）。 */
    fun snapshot(scriptId: String): Map<String, String> = locked { LinkedHashMap(mapFor(scriptId)) }

    /**
     * 备份恢复：把一批 GM 值合并回指定脚本。
     *
     * 只覆盖备份里出现的键，本机已有但备份未涉及的值保留；值相同计 skipped。
     * 返回 `(added, updated, skipped)`；写盘失败时回滚内存并抛出，由调用方决定如何报告。
     */
    fun merge(scriptId: String, values: Map<String, String>): Triple<Int, Int, Int> = locked {
        if (values.isEmpty()) return@locked Triple(0, 0, 0)
        val map = mapFor(scriptId)
        val before = LinkedHashMap(map)
        var added = 0
        var updated = 0
        var skipped = 0
        for ((key, value) in values) {
            val existing = map[key]
            when {
                existing == null -> {
                    map[key] = value
                    added++
                }
                existing != value -> {
                    map[key] = value
                    updated++
                }
                else -> skipped++
            }
        }
        if (added + updated > 0) {
            try {
                flushLocked(scriptId)
            } catch (failure: Throwable) {
                map.clear()
                map.putAll(before)
                throw failure
            }
        }
        Triple(added, updated, skipped)
    }

    /**
     * 返回 JSON 文本；键不存在时返回 [MISSING]。
     *
     * 不能用 `"null"` 表示没有值：`GM_setValue("k", null)` 存下来的也是 `"null"`，
     * 页面侧就分不清「未设置」与「存了 null」。哨兵不是合法 JSON，页面侧只在收到它时
     * 才回退到调用方的默认值。
     */
    fun get(scriptId: String, key: String): String = locked { mapFor(scriptId)[key] ?: MISSING }

    fun set(scriptId: String, key: String, jsonValue: String) = locked {
        val map = mapFor(scriptId)
        val before = LinkedHashMap(map)
        map[key] = jsonValue
        try {
            flushLocked(scriptId)
        } catch (failure: Throwable) {
            map.clear()
            map.putAll(before)
            throw failure
        }
    }

    fun delete(scriptId: String, key: String) = locked {
        val map = mapFor(scriptId)
        if (!map.containsKey(key)) return@locked
        val before = LinkedHashMap(map)
        map.remove(key)
        try {
            flushLocked(scriptId)
        } catch (failure: Throwable) {
            map.clear()
            map.putAll(before)
            throw failure
        }
    }

    fun keys(scriptId: String): List<String> = locked { mapFor(scriptId).keys.toList() }

    fun clear(scriptId: String) = locked {
        shared.cache.remove(scriptId)
        fileFor(scriptId).delete()
    }

    /** 调用方必须已持有 [Shared.lock]。 */
    private fun flushLocked(scriptId: String) {
        val entry = shared.cache[scriptId] ?: return
        val obj: JsonObject = buildJsonObject {
            for ((k, v) in entry.map) {
                put(k, JsonPrimitive(v))
            }
        }
        try {
            writer(fileFor(scriptId), obj.toString())
        } catch (failure: Throwable) {
            B4Log.w("GmValue", "写入 GM 存储失败：$scriptId", failure)
            throw failure
        }
        // 写盘成功后才刷新缓存签名；注入的 writer 没落盘时保持旧签名，读取仍走内存。
        val file = fileFor(scriptId)
        entry.modified = if (file.isFile) file.lastModified() else 0L
        entry.length = if (file.isFile) file.length() else 0L
    }

    companion object {
        /** `get` 对不存在的键返回的哨兵；不是合法 JSON，不会与存储值混淆。 */
        const val MISSING = "__OLFACT_GM_VALUE_MISSING__"

        private val sharedByDir = HashMap<String, Shared>()

        /**
         * 页面的 GM 桥、脚本删除清理与备份恢复各自持有 [GmValueStore]；
         * 按目录共享同一份缓存与锁，避免恢复写回后旧实例继续用过期内存覆盖磁盘。
         */
        private fun sharedFor(dir: File): Shared = synchronized(sharedByDir) {
            sharedByDir.getOrPut(dir.absoluteFile.normalize().path) { Shared() }
        }
    }
}
