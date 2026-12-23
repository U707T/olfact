package cn.olfact.app.data

import android.content.Context
import cn.olfact.core.api.ScriptStore
import cn.olfact.core.api.UserScript
import cn.olfact.core.script.GmBridge
import cn.olfact.core.script.GmValueStore
import cn.olfact.core.script.RunAt
import cn.olfact.core.script.ScriptMenuStore
import cn.olfact.core.script.UrlPatterns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** `core/api` 脚本面板 → B4 的 `core.script.ScriptStore`。 */
class ScriptAdapter(
    private val store: cn.olfact.core.script.ScriptStore,
    /** 删除脚本时一并清掉它的 GM_* 存储，避免残留（重装同名脚本会读到旧值）。 */
    private val gmValues: GmValueStore? = null
) : ScriptStore {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val snapshots = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override fun all(): List<UserScript> = store.list().map { meta ->
        UserScript(
            id = meta.id,
            name = meta.name,
            version = meta.version.ifBlank { "1.0" },
            matches = meta.matches,
            includes = meta.includes,
            excludes = meta.excludes,
            runAt = meta.runAt.metaName,
            enabled = meta.enabled,
            description = meta.description,
            grants = meta.grants,
            requires = meta.requires,
            resources = meta.resources.map { it.url },
            sourceUrl = meta.sourceUrl.orEmpty(),
            // 列表只用元数据：之前每个脚本都 store.body() 一次，装十个 200KB 脚本
            // 进一次脚本页就要读 2MB。编辑器/撤销走 code(id)。
            code = "",
            runAtStart = meta.runAt == RunAt.DOCUMENT_START,
            coreSnapshot = snapshots.encodeToString(cn.olfact.core.script.UserScript.serializer(), meta)
        )
    }

    override fun code(id: String): String? = store.body(id)

    override fun count(): Int = store.count()

    override fun save(script: UserScript) {
        val existing = store.find(script.id)
        val base = existing ?: decodeSnapshot(script)?.takeIf { it.id == script.id }
        val matches = when {
            script.matches.isNotEmpty() -> script.matches
            base == null -> listOf("*://*/*")
            base.matches.isNotEmpty() || base.includes.isNotEmpty() -> base.matches
            else -> emptyList()
        }
        val runAt = when {
            script.runAtStart -> RunAt.DOCUMENT_START
            script.runAt.isNotBlank() -> RunAt.parse(script.runAt)
            else -> base?.runAt?.takeIf { it != RunAt.DOCUMENT_START } ?: RunAt.DOCUMENT_END
        }
        val meta = (base ?: cn.olfact.core.script.UserScript(
            id = script.id,
            name = script.name,
            includes = script.includes,
            excludes = script.excludes
        )).copy(
            name = script.name,
            version = script.version,
            matches = matches,
            runAt = runAt,
            enabled = script.enabled
        )
        // 列表页 / 删除撤销拿到的对象可能没有正文：空即「保持原样」，不能拿空串覆盖已有脚本。
        // 正文里带 ==UserScript== 头时，名称/匹配/调度以头为准（由 ScriptStore.save 处理）。
        val body = script.code.ifBlank { store.body(script.id).orEmpty() }
        store.save(meta, body)
    }

    private fun decodeSnapshot(script: UserScript): cn.olfact.core.script.UserScript? {
        if (script.coreSnapshot.isBlank()) return null
        return runCatching {
            snapshots.decodeFromString(cn.olfact.core.script.UserScript.serializer(), script.coreSnapshot)
        }.getOrNull()
    }

    override fun restore(snapshot: UserScript) {
        val meta = decodeSnapshot(snapshot)?.takeIf { it.id == snapshot.id }
        // 撤销时脚本正文可能已经删除；优先用调用方交回的正文，空白正文也要原样保留。
        val body = snapshot.code.ifEmpty { store.body(snapshot.id).orEmpty() }
        if (meta == null) {
            // 旧版本没有 coreSnapshot：按 API 当时可见的字段恢复。不能走 save() 的
            // “空 matches 补 *://*/*”规则，那会把原本 includes 匹配或全站匹配的脚本放宽。
            val legacy = cn.olfact.core.script.UserScript(
                id = snapshot.id,
                name = snapshot.name,
                version = snapshot.version,
                matches = snapshot.matches,
                includes = snapshot.includes,
                excludes = snapshot.excludes,
                // 无快照对象是旧模型：旧模型只有 runAtStart 这一位，不能拿新加的展示字段
                // 推翻它（旧调用方把 runAtStart 置 false 就表示 document-end）。
                runAt = if (snapshot.runAtStart) RunAt.DOCUMENT_START else RunAt.DOCUMENT_END,
                enabled = snapshot.enabled
            )
            store.save(legacy, body)
            return
        }
        store.restoreOne(meta, body)
    }

    override fun remove(id: String) {
        store.delete(id)
        gmValues?.clear(id)
        // 脚本删了，它注册的菜单命令也必须一起失效，否则脚本页还会列出点不动的命令。
        ScriptMenuStore.shared.clear(id)
    }

    override fun setEnabled(id: String, enabled: Boolean) {
        if (store.setEnabled(id, enabled) && !enabled) ScriptMenuStore.shared.clear(id)
    }

    override fun installFromUrl(url: String, onDone: (Boolean, String) -> Unit) {
        scope.launch {
            val parsed = store.installFromUrl(url, GmBridge.defaultClient())
            withContext(Dispatchers.Main) {
                if (parsed != null) {
                    val invalid = parsed.matches.count { !UrlPatterns.isValidMatchPattern(it) }
                    onDone(true, if (invalid > 0) "${parsed.name}，$invalid 条 @match 无效，不会命中" else parsed.name)
                } else onDone(false, "下载或解析失败，请确认链接指向 .user.js")
            }
        }
    }
}
