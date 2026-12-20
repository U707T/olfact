package cn.olfact.core.backup

import cn.olfact.core.adblock.CosmeticRuleStore
import cn.olfact.core.adblock.ManualFilterStore
import cn.olfact.core.adblock.Subscription
import cn.olfact.core.adblock.SubscriptionCatalog
import cn.olfact.core.adblock.SubscriptionStore
import cn.olfact.core.adblock.WhitelistStore
import cn.olfact.core.script.ScriptStore
import cn.olfact.core.script.UserScriptParser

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
    val homeShortcuts: ListSection<HomeShortcutRecord>? = null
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
