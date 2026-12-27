package cn.olfact.core.backup

import cn.olfact.core.home.HomeShortcutType
import cn.olfact.core.script.UserScript
import kotlinx.serialization.Serializable

@Serializable
data class BookmarkRecord(
    val id: String,
    val title: String,
    val url: String,
    val folderId: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    /** 原版书签的图标地址或颜色；旧备份缺这个字段时为空，按站点图标显示。 */
    val icon: String = ""
)

@Serializable
data class HistoryRecord(
    val id: String,
    val title: String,
    val url: String,
    val visitedAt: Long = 0L,
    val visitCount: Int = 1
)

/** 播放页收藏的媒体。 */
@Serializable
data class FavoriteRecord(
    val id: String,
    val title: String,
    val url: String,
    val createdAt: Long = 0L,
    val sourcePage: String? = null,
    val mediaType: String? = null,
    val mimeType: String? = null
)

@Serializable
data class ScriptRecord(
    val meta: UserScript,
    val body: String = ""
)

/**
 * v6 新增：某个 UserScript 的 GM 值（`GM_getValue` / `GM_setValue`）。
 *
 * `values` 的 value 是**JSON 文本**（数字/布尔/对象/数组/字符串原样保存），与
 * [cn.olfact.core.script.GmValueStore] 的落盘格式一致。`scriptId` 为空或脚本本机不存在时
 * 恢复会跳过，不重建已删除的脚本，也不会留下无主的 GM 数据。
 */
@Serializable
data class GmValueRecord(
    val scriptId: String = "",
    val values: Map<String, String> = emptyMap()
)

@Serializable
data class SubscriptionRecord(
    val id: String,
    val title: String,
    val url: String = "",
    val enabled: Boolean = true,
    val builtinAsset: String? = null,
    val lastUpdated: Long = 0L,
    val ruleCount: Int = 0
)

/**
 * 首页自定义快捷方式（落盘于 `filesDir/home_shortcuts.json`）。
 *
 * 与 [cn.olfact.core.home.HomeShortcut] 字段一一对应，但不直接复用该模型：
 * 备份格式是跨版本契约，内部模型改字段不能连带改备份格式。
 */
@Serializable
data class HomeShortcutRecord(
    val id: String = "",
    val name: String = "",
    val url: String = "",
    val icon: String = "",
    val type: String = HomeShortcutType.DEFAULT
)

/** 手动「网址过滤」规则（一行一条，落盘于 `adblock/manual_filters.json`）。 */
@Serializable
data class ManualFilterRecord(
    val rule: String = ""
)

/**
 * 手动「网页元素隐藏」规则：一个 host 一组 CSS selector
 * （落盘于 `adblock/cosmetic_rules.json`）。按 host 分组而不是平铺，
 * 才能表达「这个站点的这些元素」这个语义。
 */
@Serializable
data class CosmeticRuleRecord(
    val host: String = "",
    val selectors: List<String> = emptyList()
)

/**
 * 按域名的网站配置（独立 DataStore `olfact_sites` 里的 JSON 映射）。
 *
 * 字段为 null 表示「跟随全局」，与 [cn.olfact.web.browser.SiteConfig] 的语义一致；
 * core 不能依赖 web，所以备份格式用这份独立记录类型，由 web 侧做映射。
 */
@Serializable
data class SiteConfigRecord(
    val host: String = "",
    val javaScriptEnabled: Boolean? = null,
    val imagesEnabled: Boolean? = null,
    val nightMode: Boolean? = null,
    val desktopMode: Boolean? = null,
    val customUa: String? = null,
    val uaPreset: String? = null,
    val dohEnabled: Boolean? = null,
    /**
     * 站点级开关（均 null = 跟随全局）。备份 v5 内的**增量字段**：
     * 旧 v5 备份没有这些键时按 null 读，新备份多出的键旧版本会忽略（ignoreUnknownKeys），
     * 因此不需要升 [BackupManifest.VERSION]。
     */
    val adBlockEnabled: Boolean? = null,
    val userscriptEnabled: Boolean? = null,
    val sniffTipEnabled: Boolean? = null,
    val floatingSniffEnabled: Boolean? = null,
    val webConfirmDownload: Boolean? = null,
    val openApp: Boolean? = null,
    val allowLocation: Boolean? = null,
    val eyeCareEnabled: Boolean? = null,
    /** 站点级自定义 CSS（原文）；null/空白 = 不注入。同属 v5 增量字段。 */
    val customCss: String? = null,
    val backNoReload: Boolean? = null,
    val forceNewWindow: Boolean? = null
)

/**
 * 备份正文。**只放数据，不放实现**：字段名就是格式契约，改动必须升 [BackupManifest.VERSION]。
 */
@Serializable
data class BackupData(
    val settings: Map<String, String> = emptyMap(),
    val bookmarks: List<BookmarkRecord> = emptyList(),
    val history: List<HistoryRecord> = emptyList(),
    val favorites: List<FavoriteRecord> = emptyList(),
    val scripts: List<ScriptRecord> = emptyList(),
    val subscriptions: List<SubscriptionRecord> = emptyList(),
    val adblockWhitelist: List<String> = emptyList(),
    /** v5 新增：首页自定义快捷方式。旧 v4 备份没有这一段，按空列表读取。 */
    val homeShortcuts: List<HomeShortcutRecord> = emptyList(),
    /** v5 新增：手动网址过滤规则。 */
    val manualFilters: List<ManualFilterRecord> = emptyList(),
    /** v5 新增：手动网页元素隐藏规则。 */
    val cosmeticRules: List<CosmeticRuleRecord> = emptyList(),
    /** v5 新增：按域名网站配置。 */
    val siteConfigs: List<SiteConfigRecord> = emptyList(),
    /** v6 新增：UserScript 的 GM 值。旧 v5 及更早备份没有这一段，按空列表读取。 */
    val gmValues: List<GmValueRecord> = emptyList()
) {
    val isEmpty: Boolean
        get() = settings.isEmpty() && bookmarks.isEmpty() && history.isEmpty() &&
            favorites.isEmpty() && scripts.isEmpty() && subscriptions.isEmpty() && adblockWhitelist.isEmpty() &&
            homeShortcuts.isEmpty() && manualFilters.isEmpty() && cosmeticRules.isEmpty() && siteConfigs.isEmpty() &&
            gmValues.isEmpty()
}

@Serializable
data class BackupManifest(
    val format: String = FORMAT,
    val version: Int = VERSION,
    val createdAt: Long = 0L,
    val appVersion: String = "",
    val sha256: String = "",
    val counts: Map<String, Int> = emptyMap()
) {
    companion object {
        const val FORMAT = "olfact-backup"
        /**
         * v6：新增 UserScript 的 GM 值段（[GmValueRecord]）。旧 v5 及更早备份缺这一段时
         * 按空列表读取；恢复不会重建备份里存在但本机已删除的脚本，也不会改动未涉及的 GM 键。
         * v5：新增首页快捷方式 / 手动网址过滤 / 元素隐藏规则 / 网站配置四段；
         * 旧 v4 及更早备份缺这四段时按空处理，仍可正常恢复。
         * v5 内的增量字段（如 [SiteConfigRecord] 的站点级开关）只加可选字段、默认 null，
         * 缺键按「跟随全局」读取，因此**不需要**再升版本号。
         * v4：书签增加可选图标字段；v1-v3 仍按默认空图标恢复。
         */
        const val VERSION = 6

        /** 仍能读取的最旧版本。v1 没有 favorites，按空列表处理。 */
        const val MIN_SUPPORTED = 1
    }
}

@Serializable
data class MergeOptions(
    /** 同一条记录冲突时，是否用备份里的（更新时间更新的才生效） */
    val preferIncoming: Boolean = true,
    /** 设置项是否允许覆盖已有值；默认 false = 只补缺 */
    val overwriteSettings: Boolean = false
)

@Serializable
data class MergeReport(
    val section: String = "",
    val added: Int = 0,
    val updated: Int = 0,
    val skipped: Int = 0
) {
    val changed: Int get() = added + updated

    operator fun plus(other: MergeReport): MergeReport = MergeReport(
        section = if (section.isEmpty()) other.section else section,
        added = added + other.added,
        updated = updated + other.updated,
        skipped = skipped + other.skipped
    )
}

@Serializable
data class ImportResult(
    val merged: List<MergeReport> = emptyList(),
    val error: String? = null,
    /** 恢复前自动生成的本地快照文件名；null 表示没有生成（非恢复入口或目录不可用）。 */
    val preRestoreBackup: String? = null
) {
    val changed: Int get() = merged.sumOf { it.changed }
}

@Serializable
data class BackupResult(
    val success: Boolean = false,
    val bytes: Long = 0L,
    val location: String = "",
    val trigger: String = "",
    val at: Long = 0L,
    val error: String? = null
)

@Serializable
data class BackupState(
    val lastRunAt: Long = 0L,
    val lastSuccess: Boolean = false,
    val lastBytes: Long = 0L,
    val lastLocation: String = "",
    val lastTrigger: String = "",
    val lastError: String? = null
)

class BackupFormatException(message: String, cause: Throwable? = null) : java.io.IOException(message, cause)
