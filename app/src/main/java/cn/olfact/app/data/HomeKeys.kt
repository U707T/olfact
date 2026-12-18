package cn.olfact.app.data

import cn.olfact.core.api.SettingsKey

/**
 * 首页 / 关于 / 备份标识这几组设置的键。
 *
 * 为什么这里再定义一次（A 组会按计划 §3.1 写进 `AppSettings.K`）：
 * rc28 是 5 组并行施工，`AppSettings.kt` 归 A 组独占，E 组不能改；但首页壁纸要在 A 的键落地前就能
 * 编译、能读写。`SettingsRepository` 只按 **key 名字** 存取（见 DataStoreSettingsRepository.get/set），
 * 所以同名、同类型、同默认值的两个 `SettingsKey` 实例指向的是同一份存储——A 组的界面写入后
 * HomeFragment 立刻能读到，反之亦然。等 A 组把 `K.HOME_*` 加进来后，这些常量可以删掉换成 `K.xxx`，
 * 不需要迁移数据。
 *
 * 新增键（已报 lead 批准）：`more.protocol_agreed`（首启协议已同意）、`backup.ident`（WebDAV 备份文件标识）。
 */
object HomeK {

    // 外观：首页壁纸四件套（计划 §3.1）
    val HOME_WALLPAPER = SettingsKey("ui.home_wallpaper", "default")        // default / custom / random
    val HOME_WALLPAPER_PATH = SettingsKey("ui.home_wallpaper_path", "")     // 自定义壁纸绝对路径
    val HOME_ICON_COLOR = SettingsKey("ui.home_icon_color", "")             // "" 默认 / light / dark / #RRGGBB

    // 关于与更新（计划 §3.1）
    val AUTO_UPDATE = SettingsKey("about.auto_update", false)
    val UPDATE_URL = SettingsKey("about.update_url", "https://api.github.com/repos/U707T/olfact/releases/latest")
    val UPDATE_CHECK_AT = SettingsKey("about.check_at", 0L)
    /** 已经提示过新版本的版本号：同一个版本只弹一次，避免每次启动都骚扰。 */
    val UPDATE_NOTIFIED = SettingsKey("about.notified_version", "")

    // 首启协议门禁（新增键，lead 已批准）
    val PROTOCOL_AGREED = SettingsKey("more.protocol_agreed", false)

    // 数据备份：WebDAV 备份文件标识（新增键，lead 已批准）
    val BACKUP_IDENT = SettingsKey("backup.ident", "")
}
