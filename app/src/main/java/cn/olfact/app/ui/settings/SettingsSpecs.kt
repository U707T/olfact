package cn.olfact.app.ui.settings

import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.app.data.RuntimeFlags
import cn.olfact.app.link.SearchEngines
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.app.ui.settings.pages.AdBlockFragment
import cn.olfact.app.ui.settings.pages.AiFragment
import cn.olfact.app.ui.settings.pages.BackupFragment
import cn.olfact.app.ui.settings.pages.DohFragment
import cn.olfact.app.ui.settings.pages.ScriptFragment
import cn.olfact.core.Core
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.backup.PrivacyCleaner

/**
 * 全部「结构性」设置页的数据。文案对齐原版设置文案（见 docs/refs/18、19、17、15）。
 */
object SettingsSpecs {

    fun build(id: String): Spec = when (id) {
        "basic" -> basic()
        "appearance" -> appearance()
        "download" -> download()
        "sniffer" -> sniffer()
        "ua" -> ua()
        "privacy" -> privacy()
        "search" -> search()
        else -> Spec(title = "设置", sections = emptyList())
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
    }

    private fun basic() = Spec(
        title = "基本设置",
        sections = listOf(
            Section(
                listOf(
                    Row.Choice(K.RESTORE_TABS, "启动时恢复标签", listOf(
                        "always" to "自动恢复", "manual" to "手动恢复", "never" to "不恢复"
                    )),
                    Row.Nav("搜索引擎管理", target = { SettingsPageFragment.newInstance("search") }),
                    Row.Toggle(
                        K.SEARCH_CLIPBOARD,
                        "搜索自动提取剪贴板",
                        "打开首页搜索框且内容为空时，从剪贴板显示一条可打开的候选"
                    )
                )
            ),
            Section(
                listOf(
                    Row.Toggle(K.ALLOW_OPEN_APP, "允许网页打开应用")
                )
            ),
            Section(
                listOf(
                    Row.Choice(K.HISTORY_LIMIT, "历史记录限制", listOf(
                        "100" to "100 条", "300" to "300 条", "500" to "500 条", "1000" to "1000 条",
                        "5000" to "5000 条", "10000" to "1 万条",
                        "100000" to "不限"
                    )),
                    Row.Action("恢复默认设置", summary = "所有设置回到初始值；书签/历史/脚本不受影响") {
                        val ctx = Nav.context()
                        if (ctx != null) {
                            Dialogs.confirm(
                                ctx,
                                "恢复默认设置",
                                "所有设置项将回到初始值，书签、历史、脚本与下载不受影响。继续？",
                                danger = true,
                                positiveLabel = "恢复"
                            ) {
                                AppSettings.reset()
                                RuntimeFlags.reloadPagesOnResume = true
                                // DataStore 回到默认值只是第一步：模块里还有缓存状态。
                                // 广告拦截的 enabled、DoH 引擎是否在跑、定时备份的排程
                                // 不跟着复位的话，用户会看到「已恢复默认」但行为没变。
                                cn.olfact.app.data.ModuleBackends.adBlockManager
                                    ?.setEnabled(AppSettings.get(K.AD_ENABLED))
                                val doh = OlfactServices.doh as? cn.olfact.app.data.DohAdapter
                                kotlin.concurrent.thread(isDaemon = true, name = "olfact-reset-defaults") {
                                    runCatching { doh?.applySettings() }
                                    runCatching { cn.olfact.app.data.AppBackup.syncSchedule(ctx) }
                                }
                                // 夜间模式也要回到「跟随系统」，否则 delegate 还停留在旧值
                                androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
                                    androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                                )
                                (ctx as? android.app.Activity)?.recreate()
                            }
                        }
                    }
                )
            )
        )
    )

    private fun appearance() = Spec(
        title = "外观/手势",
        sections = listOf(
            Section(
                listOf(
                    Row.IntChoice(K.NIGHT_MODE, "夜间模式", listOf(0 to "跟随系统", 1 to "开启", 2 to "关闭")),
                    Row.Toggle(K.EYE_CARE, "护眼模式"),
                    Row.Choice(
                        K.BOTTOM_STYLE, "底部栏样式", listOf(
                            "pill" to "标题胶囊（原版默认）",
                            "back" to "前进后退（原版第 3 套）",
                            "tabs_left" to "标签在左（原版第 4 套）",
                            "icon" to "纯图标（本项目新增）"
                        ),
                        summary = "前三项对应原版 view_stub_browser_bottom 的 1/3/4 号布局；改完立即生效"
                    ),
                    Row.IntChoice(K.FONT_SCALE, "字体缩放", listOf(90 to "90%", 100 to "100%", 110 to "110%", 120 to "120%"))
                )
            ),
            Section(
                listOf(
                    Row.IntChoice(K.TEXT_ZOOM, "网页字号", listOf(80 to "80%", 90 to "90%", 100 to "100%", 110 to "110%", 130 to "130%"))
                )
            ),
            Section(
                listOf(
                    Row.Choice(K.NIGHT_WEB, "夜间网页", listOf("auto" to "跟随系统", "on" to "强制开启", "off" to "关闭")),
                    Row.Toggle(K.NO_IMAGE, "无图模式"),
                    Row.Toggle(K.DESKTOP_MODE, "桌面模式（默认 UA）"),
                    Row.Toggle(K.JS_ENABLED, "启用 JavaScript")
                ),
                footer = "以上是全局网页开关。「UA 管理」的自定义 UA 优先于桌面模式。"
            )
        )
    )

    private fun download() = Spec(
        title = "下载相关",
        sections = listOf(
            Section(
                listOf(
                    Row.IntChoice(K.DL_THREADS, "单任务线程数", listOf(1 to "1", 2 to "2", 4 to "4", 8 to "8")),
                    Row.IntChoice(K.DL_CONCURRENT, "同时下载任务数", listOf(1 to "1", 2 to "2", 3 to "3", 5 to "5")),
                    Row.Toggle(
                        K.DL_PREFER_SYSTEM,
                        "优先使用系统下载器",
                        "关闭后普通文件走内置多线程引擎（线程数/分块大小才生效）"
                    ),
                    Row.Toggle(K.DL_WIFI_ONLY, "仅 Wi-Fi 下载"),
                    Row.Toggle(K.DL_NOTIFY, "下载通知（进度/完成/失败）"),
                    Row.Toggle(
                        K.DL_CHARGING_ONLY,
                        "仅充电时下载",
                        "之后入队或继续的任务，后台队列要等接通电源再开始；已开始的任务与系统兜底不受影响"
                    ),
                    Row.Toggle(
                        K.DL_AD_FILTER,
                        "M3U8 广告分片过滤",
                        "原版「M3U8 广告清除」：只剔除播放列表里明确标记的广告区间，误删时回退完整列表"
                    ),
                    Row.LongChoice(
                        K.DL_CHUNK_SIZE,
                        "自定义下载分块大小",
                        listOf(
                            0L to "默认（4 MB）",
                            262_144L to "256 KB",
                            524_288L to "512 KB",
                            1_048_576L to "1 MB",
                            2_097_152L to "2 MB",
                            4_194_304L to "4 MB",
                            8_388_608L to "8 MB",
                            12_582_912L to "12 MB"
                        ),
                        "原版「自定义下载分块大小」：只在内置多线程引擎下载普通文件时生效"
                    )
                )
            ),
            Section(
                listOf(
                    Row.Value(
                        "下载目录",
                        value = { "应用专属目录" },
                        summary = "Android/data/${Core.context.packageName}/files/Download/olfact"
                    ),
                    Row.Action("清除已完成任务", summary = "只删记录，不删文件") {
                        OlfactServices.downloads?.clearFinished()
                        Nav.toast("已清除")
                    }
                )
            )
        ),
        footer = "M3U8 合并用 media3-muxer 做 TS→MP4 重封装；失败时自动降级为「仅拼接分片」，文件仍可播放。" +
            "分块大小与线程数只对内置下载引擎生效；系统下载器由系统托管。"
    )

    private fun sniffer() = Spec(
        title = "嗅探和播放器",
        sections = listOf(
            Section(
                listOf(
                    Row.Toggle(K.SNIFF_ENABLED, "启用媒体嗅探")
                )
            ),
            Section(
                listOf(
                    Row.Choice(K.PLAYER_SPEED, "默认倍速", listOf(
                        "0.75" to "0.75x", "1.0" to "1.0x", "1.25" to "1.25x", "1.5" to "1.5x", "2.0" to "2.0x"
                    )),
                    Row.Toggle(K.PLAYER_PIP, "允许画中画")
                )
            )
        ),
        footer = "只显示当前标签页的结果。可识别带常见媒体文件扩展名的网页请求；无扩展名、blob URL 和 DRM 不保证可识别或下载。"
    )

    private fun ua() = Spec(
        title = "UA 管理",
        sections = listOf(
            Section(
                listOf(
                    Row.Toggle(K.DESKTOP_MODE, "默认使用桌面 UA", "关闭 = Android 移动 UA")
                )
            ),
            Section(
                listOf(
                    Row.Value("当前 UA", value = {
                        AppSettings.get(K.WEB_CUSTOM_UA).ifBlank {
                            if (AppSettings.get(K.DESKTOP_MODE)) DESKTOP_UA else MOBILE_UA
                        }
                    })
                )
            ),
            Section(
                listOf(
                    Row.TextInput("自定义 UA", value = { AppSettings.get(K.WEB_CUSTOM_UA) },
                        hint = "留空恢复默认", summary = "保存后刷新页面生效") { ua ->
                        AppSettings.set(K.WEB_CUSTOM_UA, ua)
                        RuntimeFlags.reloadPagesOnResume = true
                    }
                )
            )
        )
    )

    private fun privacy() = Spec(
        title = "隐私与安全",
        sections = listOf(
            Section(
                listOf(
                    Row.Toggle(
                        K.PRIVACY_CLEAR_ON_EXIT,
                        "返回键退出时清除数据",
                        summary = "仅在返回键真正退出应用时清除历史、缓存、Cookie、本地存储、标签会话与最近嗅探；会退出全部网站登录。从最近任务划掉或系统杀进程不触发此清理"
                    ),
                    Row.Toggle(K.PRIVACY_BLOCK_THIRD_PARTY, "阻止第三方 Cookie")
                )
            ),
            Section(
                buildList {
                    add(Row.Action("清除缓存", summary = "只清网页缓存，不影响书签/历史") {
                        // 缓存目录统计/删除可能涉及上千文件：派到应用级 IO scope，
                        // 完成后再回主线程提示，不再阻塞设置页点击（审计 🟡-4）。
                        Nav.toast("正在清除缓存…")
                        cn.olfact.app.data.AppPrivacy.clearCacheAsync(Core.context) { bytes ->
                            Nav.toast(if (bytes > 0) "已处理 ${formatBytes(bytes)} 缓存" else "已请求清理网页缓存")
                        }
                    })
                    add(Row.Action("清除 Cookie") {
                        val ctx = Nav.context()
                        if (ctx != null) {
                            Dialogs.confirm(
                                ctx,
                                "清除 Cookie",
                                "所有网站都会退出登录，需要重新登录。继续？",
                                danger = true,
                                positiveLabel = "清除"
                            ) {
                                val ok = runCatching { PrivacyCleaner(Core.context).clearCookies() }.getOrDefault(false)
                                Nav.toast(if (ok) "Cookie 已清除，已打开的网页需刷新" else "清除失败，请稍后重试")
                            }
                        }
                    })
                    add(Row.Action("系统权限管理") {
                        val intent = android.content.Intent(
                            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.parse("package:${Core.context.packageName}")
                        ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { Core.context.startActivity(intent) }
                            .onFailure { Nav.toast("打不开系统设置，请手动到「设置 → 应用」里管理") }
                    })
                }
            )
        )
    )

    private fun search() = Spec(
        title = "搜索引擎",
        sections = listOf(
            Section(
                listOf(
                    Row.Choice(K.SEARCH_ENGINE, "默认引擎", listOf(
                        "baidu" to "百度", "bing" to "必应", "google" to "Google", "custom" to "自定义"
                    )),
                    Row.TextInput("自定义模板", value = { AppSettings.get(K.SEARCH_CUSTOM) },
                        hint = "https://example.com/search?q=%s",
                        validate = { template ->
                            if (template.isEmpty() || SearchEngines.isCustomTemplateValid(template)) null
                            else "请输入包含 %s 的 HTTP 或 HTTPS 搜索网址"
                        }
                    ) { AppSettings.set(K.SEARCH_CUSTOM, it) }
                ),
                footer = "模板里的 %s 会被替换成 URL 编码后的关键词。"
            )
        )
    )

    private const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
}
