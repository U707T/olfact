package cn.olfact.core.backup

/**
 * 测试替身：真实定义在 `core/src/main/java/cn/olfact/core/backup/BackupModels.kt`。
 *
 * 那份文件带 `@Serializable`，纯 JVM 轻量编译（`web/tools/test-web.ps1`）没有引入
 * kotlinx-serialization 编译器插件，编不过去；这里只镜像 `SiteConfigBackup` 与
 * `SiteConfigBackupTest` 用到的两份纯数据契约。
 *
 * 字段与真实定义一一对应；改真实定义时这里必须同步（否则测试会掩盖字段漂移）。
 */
data class SiteConfigRecord(
    val host: String = "",
    val javaScriptEnabled: Boolean? = null,
    val imagesEnabled: Boolean? = null,
    val nightMode: Boolean? = null,
    val desktopMode: Boolean? = null,
    val customUa: String? = null,
    val uaPreset: String? = null,
    val dohEnabled: Boolean? = null,
    val adBlockEnabled: Boolean? = null,
    val userscriptEnabled: Boolean? = null,
    val sniffTipEnabled: Boolean? = null,
    val floatingSniffEnabled: Boolean? = null,
    val webConfirmDownload: Boolean? = null,
    val openApp: Boolean? = null,
    val allowLocation: Boolean? = null,
    val eyeCareEnabled: Boolean? = null,
    val customCss: String? = null,
    val backNoReload: Boolean? = null,
    val forceNewWindow: Boolean? = null
)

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
