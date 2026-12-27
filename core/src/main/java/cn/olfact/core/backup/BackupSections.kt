package cn.olfact.core.backup

import cn.olfact.core.adblock.CosmeticRuleStore
import cn.olfact.core.adblock.ManualFilterStore
import cn.olfact.core.adblock.Subscription
import cn.olfact.core.adblock.SubscriptionCatalog
import cn.olfact.core.adblock.SubscriptionStore
import cn.olfact.core.adblock.WhitelistStore
import cn.olfact.core.b4.B4Log
import cn.olfact.core.script.GmValueStore
import cn.olfact.core.script.ScriptStore
import cn.olfact.core.script.UserScriptParser
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json

/**
 * 备份的"数据源"边界。
 *
 * 为什么要这层：书签/历史/设置分别归 B1（Room/DataStore）和 B5（app），B4 不能直接读别人的表。
 * 各自实现一个接口、在 Application 启动时注册即可；B4 只负责串联、打包、校验、合并。
 */
interface SettingsSection {
    fun exportSettings(): Map<String, String>
    suspend fun importSettings(values: Map<String, String>, overwrite: Boolean): MergeReport
}

interface ListSection<T> {
    fun exportItems(): List<T>
    fun importItems(items: List<T>, options: MergeOptions): MergeReport
}

interface WhitelistSection {
    fun exportWhitelist(): List<String>
    fun importWhitelist(items: List<String>): MergeReport
}

class BackupProviders(
    val settings: SettingsSection? = null,
    val bookmarks: ListSection<BookmarkRecord>? = null,
    val history: ListSection<HistoryRecord>? = null,
    val favorites: ListSection<FavoriteRecord>? = null,
    val scripts: ListSection<ScriptRecord>? = null,
    val subscriptions: ListSection<SubscriptionRecord>? = null,
    val whitelist: WhitelistSection? = null,
    /** v5：手动网址过滤规则。 */
    val manualFilters: ListSection<ManualFilterRecord>? = null,
    /** v5：手动网页元素隐藏规则。 */
    val cosmeticRules: ListSection<CosmeticRuleRecord>? = null,
    /** v5：按域名网站配置。 */
    val siteConfigs: ListSection<SiteConfigRecord>? = null,
    /** v5：首页自定义快捷方式。 */
    val homeShortcuts: ListSection<HomeShortcutRecord>? = null,
    /** v6：UserScript 的 GM 值。 */
    val gmValues: ListSection<GmValueRecord>? = null
)

// ---------------------------------------------------------------- B4 自带实现

/** 脚本：导出元数据 + 脚本体；导入按 id 合并，不删已有脚本。 */
class ScriptBackupSection(private val store: ScriptStore) : ListSection<ScriptRecord> {

    override fun exportItems(): List<ScriptRecord> = synchronized(store) {
        store.list().map { script ->
            val body = store.body(script.id) ?: throw java.io.IOException("无法读取脚本 ${script.name}")
            ScriptRecord(meta = script, body = body)
        }
    }

    override fun importItems(items: List<ScriptRecord>, options: MergeOptions): MergeReport {
        var added = 0
        var updated = 0
        var skipped = 0
        for (record in items) {
            val existing = store.find(record.meta.id)
            if (existing == null) {
                // 直接写「元数据 + 脚本体」，不要走 install()：
                // install 需要 ==UserScript== 头，而内置编辑器保存的脚本可以没有头，
                // 解析失败会让恢复「看起来成功、脚本却不在」。
                store.restoreOne(record.meta, record.body)
                added++
            } else if (options.preferIncoming && record.meta.updatedAt > existing.updatedAt) {
                store.restoreOne(record.meta, record.body)
                updated++
            } else {
                skipped++
            }
        }
        return MergeReport("scripts", added, updated, skipped)
    }
}

/** 订阅：只存配置，不存规则文本（规则可重新下载，塞进备份会让包体积爆掉）。 */
class SubscriptionBackupSection(private val store: SubscriptionStore) : ListSection<SubscriptionRecord> {

    override fun exportItems(): List<SubscriptionRecord> = store.items.value.map {
        SubscriptionRecord(
            id = it.id,
            title = it.title,
            url = it.url,
            enabled = it.enabled,
            builtinAsset = it.builtinAsset,
            lastUpdated = it.lastUpdated,
            ruleCount = it.ruleCount
        )
    }

    override fun importItems(items: List<SubscriptionRecord>, options: MergeOptions): MergeReport = synchronized(store) {
        val current = store.items.value.associateByTo(LinkedHashMap()) { it.id }
        var added = 0
        var updated = 0
        var skipped = 0
        for (record in items) {
            val existing = current[record.id]
            if (existing == null) {
                val builtin = SubscriptionCatalog.builtins().firstOrNull { it.id == record.id }
                current[record.id] = Subscription(
                    id = record.id,
                    title = record.title,
                    url = record.url,
                    enabled = record.enabled,
                    builtinAsset = builtin?.builtinAsset,
                    order = builtin?.order ?: 100
                )
                added++
            } else if (options.preferIncoming && record.lastUpdated > existing.lastUpdated) {
                // Do not restore validators/counts for a rule file that was never backed up.
                current[record.id] = existing.copy(enabled = record.enabled, title = record.title)
                updated++
            } else {
                skipped++
            }
        }
        if (added + updated > 0) store.save(current.values.toList())
        MergeReport("subscriptions", added, updated, skipped)
    }
}

/**
 * v6：UserScript 的 GM 值。
 *
 * - 导出只包含**当前仍存在的脚本**；已删除脚本残留在 gm 目录里的孤儿文件不导出。
 * - 恢复**只合并**：按脚本 id 写回仍存在的脚本，备份里没有的键保留，同键以备份值覆盖；
 *   本机已删除的脚本不会被复活，其 GM 值只计 skipped。
 * - 坏数据逐条跳过：脚本 id 为空/脚本不存在、键为空/过长、值不是合法 JSON 或过大，
 *   都不写盘，也不影响同批其它脚本。
 */
class GmValueBackupSection(
    private val scripts: ScriptStore,
    private val values: GmValueStore
) : ListSection<GmValueRecord> {

    override fun exportItems(): List<GmValueRecord> = synchronized(scripts) {
        scripts.list().mapNotNull { script ->
            val stored = values.snapshot(script.id)
            if (stored.isEmpty()) null else GmValueRecord(scriptId = script.id, values = stored)
        }
    }

    override fun importItems(items: List<GmValueRecord>, options: MergeOptions): MergeReport {
        var added = 0
        var updated = 0
        var skipped = 0
        for (record in items) {
            val id = record.scriptId
            // 脚本本身不在这里重建：恢复已删除脚本是脚本段的事，GM 值只跟着存在的脚本走。
            if (id.isBlank() || id.length > MAX_SCRIPT_ID_CHARS || scripts.find(id) == null) {
                skipped += maxOf(1, record.values.size)
                continue
            }
            if (record.values.size > MAX_KEYS_PER_SCRIPT) {
                skipped += record.values.size
                continue
            }
            val valid = LinkedHashMap<String, String>()
            for ((key, value) in record.values) {
                if (!isValidKey(key) || !isValidValue(value)) {
                    skipped++
                    continue
                }
                valid[key] = value
            }
            if (valid.isEmpty()) continue
            try {
                val (a, u, s) = values.merge(id, valid)
                added += a
                updated += u
                skipped += s
            } catch (failure: Exception) {
                // 单个脚本写盘失败只跳过它，不能拖垮同一批其它脚本的恢复。
                B4Log.w("Backup", "恢复脚本 $id 的 GM 值失败，已跳过", failure)
                skipped += valid.size
            }
        }
        return MergeReport("gmValues", added, updated, skipped)
    }

    private fun isValidKey(key: String): Boolean =
        key.isNotEmpty() && key.length <= MAX_KEY_CHARS

    /** GM 值必须是合法 JSON 文本（数字/布尔/字符串/对象/数组/null）；哨兵或残缺 JSON 一律当坏数据。 */
    private fun isValidValue(value: String): Boolean {
        if (value.length > MAX_VALUE_CHARS) return false
        // 注意：Json.parseToJsonElement 对裸词很宽松（`not-json` 会被当成字面量收下），
        // 所以按 JSON 值类型逐类校验，而不是只看解析不抛异常。
        return when (val trimmed = value.trim()) {
            "true", "false", "null" -> true
            "" -> false
            else -> when (trimmed.first()) {
                '{' -> runCatching { Json.parseToJsonElement(trimmed) }.getOrNull() is JsonObject
                '[' -> runCatching { Json.parseToJsonElement(trimmed) }.getOrNull() is JsonArray
                '"' -> (runCatching { Json.parseToJsonElement(trimmed) }.getOrNull() as? JsonPrimitive)?.isString == true
                else -> JSON_NUMBER.matches(trimmed)
            }
        }
    }

    private companion object {
        const val MAX_SCRIPT_ID_CHARS = 256
        const val MAX_KEY_CHARS = 1024
        const val MAX_KEYS_PER_SCRIPT = 10_000
        const val MAX_VALUE_CHARS = 1_000_000
        val JSON_NUMBER = Regex("""-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?""")
    }
}

/** 白名单：纯字符串，去重后并入。 */
class WhitelistBackupSection(private val store: WhitelistStore) : WhitelistSection {

    override fun exportWhitelist(): List<String> = store.all()

    override fun importWhitelist(items: List<String>): MergeReport {
        val added = store.addAll(items)
        return MergeReport("whitelist", added, 0, items.size - added)
    }
}

/**
 * 手动网址过滤规则：导出当前全部规则，恢复时**合并**。
 *
 * 恢复不删除本机已有规则；同一规则（规范化后相同）已存在时计入 skipped。
 * 取消/新增规则本身没有“更新时间”，所以 updated 恒为 0。
 */
class ManualFilterBackupSection(private val store: ManualFilterStore) : ListSection<ManualFilterRecord> {

    override fun exportItems(): List<ManualFilterRecord> =
        store.rules().map { ManualFilterRecord(rule = it) }

    override fun importItems(items: List<ManualFilterRecord>, options: MergeOptions): MergeReport {
        if (items.isEmpty()) return MergeReport("manualFilters")
        // 走 store.addAll：规则会按 ManualFilterStore 的同一套规则规范化并去重，
        // 非法/重复规则不会写盘；added 只统计真正新增的条数。
        val added = store.addAll(items.map { it.rule })
        return MergeReport("manualFilters", added = added, updated = 0, skipped = items.size - added)
    }
}

/**
 * 手动网页元素隐藏规则：每个 host 一组选择器，恢复时**按 (host, selector) 合并**。
 *
 * 本机没有的 host 新增，已有 host 只追加缺少的 selector；本机已有的规则不会被删除。
 * 元素规则同样是「有/无」关系，所以 updated 恒为 0。
 */
class CosmeticRuleBackupSection(private val store: CosmeticRuleStore) : ListSection<CosmeticRuleRecord> {

    override fun exportItems(): List<CosmeticRuleRecord> = store.hosts().mapNotNull { host ->
        val selectors = store.list(host)
        if (selectors.isEmpty()) null else CosmeticRuleRecord(host = host, selectors = selectors)
    }

    override fun importItems(items: List<CosmeticRuleRecord>, options: MergeOptions): MergeReport {
        if (items.isEmpty()) return MergeReport("cosmeticRules")
        var added = 0
        var skipped = 0
        for (record in items) {
            val host = CosmeticRuleStore.normalizeHost(record.host)
            val candidates = record.selectors.mapNotNull { CosmeticRuleStore.normalizeSelector(it) }
            // 非法 host / 非法 selector 计入 skipped，不写盘也不影响其它站点。
            skipped += record.selectors.size - candidates.size
            if (host == null) {
                skipped += candidates.size
                continue
            }
            if (candidates.isEmpty()) continue
            val hostAdded = store.addAll(host, candidates)
            added += hostAdded
            skipped += candidates.size - hostAdded
        }
        return MergeReport("cosmeticRules", added = added, updated = 0, skipped = skipped)
    }
}

/** 便捷工厂：B4 自己的三块一次装好。 */
fun defaultB4Providers(
    scripts: ScriptStore,
    subscriptions: SubscriptionStore,
    whitelist: WhitelistStore
): BackupProviders = BackupProviders(
    scripts = ScriptBackupSection(scripts),
    subscriptions = SubscriptionBackupSection(subscriptions),
    whitelist = WhitelistBackupSection(whitelist)
)

/** 供脚本导入时保持 id 稳定（备份里 body 为空时也能重建元数据）。 */
internal fun normalizeScriptId(meta: cn.olfact.core.script.UserScript): String =
    meta.id.ifBlank { UserScriptParser.hashId(meta.namespace, meta.name) }
