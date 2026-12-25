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
 */
class GmValueStore(
    private val dir: File,
    private val json: Json = Json { ignoreUnknownKeys = true },
    /** 默认原子写盘；单测可注入失败，验证内存回滚。 */
    private val writer: (File, String) -> Unit = { file, text -> StoreFiles.writeAtomic(file, text) }
) {

    private val cache = HashMap<String, MutableMap<String, String>>()

    /**
     * 文件名用的 id：与 [ScriptStore] 的 `fileId` 同一规则，只留字母数字与 `-` `_`。
     *
     * scriptId 来自页面上跑的 .user.js（`@name`/`@namespace` 派生的 id），是外部输入。
     * 之前直接 `File(dir, "$scriptId.json")`，id 里带 `../` 就能把 GM 存储写到 gm 目录外面。
     */
    private fun fileId(scriptId: String): String =
        scriptId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifEmpty { "script" }

    private fun fileFor(scriptId: String): File = File(dir, "${fileId(scriptId)}.json")

    @Synchronized
    private fun mapFor(scriptId: String): MutableMap<String, String> = cache.getOrPut(scriptId) {
        val file = fileFor(scriptId)
        if (!file.exists()) return@getOrPut LinkedHashMap()
        val text = StoreFiles.readText(file)
        val map = LinkedHashMap<String, String>()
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
        map
    }

    /**
     * 返回 JSON 文本；键不存在时返回 [MISSING]。
     *
     * 不能用 `"null"` 表示没有值：`GM_setValue("k", null)` 存下来的也是 `"null"`，
     * 页面侧就分不清「未设置」与「存了 null」。哨兵不是合法 JSON，页面侧只在收到它时
     * 才回退到调用方的默认值。
     */
    @Synchronized
    fun get(scriptId: String, key: String): String = mapFor(scriptId)[key] ?: MISSING

    @Synchronized
    fun set(scriptId: String, key: String, jsonValue: String) {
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

    @Synchronized
    fun delete(scriptId: String, key: String) {
        val map = mapFor(scriptId)
        if (!map.containsKey(key)) return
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

    @Synchronized
    fun keys(scriptId: String): List<String> = mapFor(scriptId).keys.toList()

    @Synchronized
    fun clear(scriptId: String) {
        cache.remove(scriptId)
        fileFor(scriptId).delete()
    }

    private fun flushLocked(scriptId: String) {
        val map = cache[scriptId] ?: return
        val obj: JsonObject = buildJsonObject {
            for ((k, v) in map) {
                put(k, JsonPrimitive(v))
            }
        }
        try {
            writer(fileFor(scriptId), obj.toString())
        } catch (failure: Throwable) {
            B4Log.w("GmValue", "写入 GM 存储失败：$scriptId", failure)
            throw failure
        }
    }

    companion object {
        /** `get` 对不存在的键返回的哨兵；不是合法 JSON，不会与存储值混淆。 */
        const val MISSING = "__OLFACT_GM_VALUE_MISSING__"
    }
}
