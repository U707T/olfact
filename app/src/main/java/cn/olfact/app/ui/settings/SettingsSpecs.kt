package cn.olfact.app.ui.settings

import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.app.data.RuntimeFlags
import cn.olfact.app.data.UaSettings
import cn.olfact.app.link.SearchEngines
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.app.ui.settings.pages.AiFragment
import cn.olfact.app.ui.settings.pages.BackupFragment
import cn.olfact.app.ui.settings.pages.DevFragment
import cn.olfact.app.ui.settings.pages.DownloaderChooserFragment
import cn.olfact.app.ui.settings.pages.PlayerChooserFragment
import cn.olfact.app.ui.settings.pages.SearchEngineFragment
import cn.olfact.app.ui.settings.pages.SiteConfigsFragment
import cn.olfact.app.ui.settings.pages.UaFragment
import cn.olfact.app.ui.theme.ThemeColorFragment
import cn.olfact.app.ui.theme.ThemePalette
import cn.olfact.core.Core
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.api.DownloadState
import cn.olfact.core.backup.PrivacyCleaner

/**
 * 全部「结构性」设置页的数据。文案对齐原版设置文案（见 docs/refs/18、19、17、15、11）。
 *
 * rc28 起设置面按原版 78 项补齐：基本 / 外观手势 / 下载 / 嗅探播放器 / 更多设置 / 帮助。
 * 每条 Row 都必须有真实消费者（键由 B/C/D/E 组按 rc28 计划 §3.1/§3.3 读取），
 * 不再保留「只在设置里存在、没有任何行为」的死键。
 */
object SettingsSpecs {

    fun build(id: String): Spec = when (id) {
        "basic" -> basic()
        "appearance" -> appearance()
        "download" -> download()
        "sniffer" -> sniffer()
        // 「UA 切换」已独立成 UaFragment 面板页；旧 "ua" id 仍可安全构建（内容与页面口径一致）。
        "ua" -> ua()
        "privacy" -> privacy()
        "search" -> search()
        "more" -> more()
        else -> Spec(title = "设置", sections = emptyList())
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
    }

    /** 秒数类选项：0 = 关闭。片头/片尾/定时停止共用。 */
    private fun secondOptions(unit: String = "秒"): List<Pair<Int, String>> = listOf(
        0 to "关闭",
        5 to "5 $unit",
        10 to "10 $unit",
        15 to "15 $unit",
        30 to "30 $unit",
        60 to "60 $unit",
        90 to "90 $unit",
        120 to "120 $unit"
    )

    private fun basic() = Spec(
        title = "基本设置",
        sections = listOf(
            Section(
                listOf(
                    Row.Choice(K.RESTORE_TABS, "启动时恢复标签", listOf(
                        "always" to "自动恢复", "manual" to "手动恢复", "never" to "不恢复"
                    )),
                    Row.Toggle(
                        K.BACK_NO_RELOAD,
                        "返回不重载",
                        "站点内返回直接走历史栈，不重新请求上一页（原版默认开启）"
                    ),
                    Row.Choice(
                        K.SUGGEST_SOURCE,
                        "搜索建议来源",
                        listOf(
                            "baidu" to "百度",
                            "bing" to "必应",
                            "google" to "Google",
                            "off" to "关闭（只用本地历史与链接）"
                        ),
                        summary = "地址栏输入时下拉候选的在线建议来源；关闭后只用本地历史/书签/链接"
                    ),
                    Row.Toggle(
                        K.SEARCH_CLIPBOARD,
                        "搜索自动提取剪贴板",
                        "打开首页搜索框且内容为空时，从剪贴板显示一条可打开的候选"
                    ),
                    // 原版 18-基本设置首卡第 5 行就是「搜索引擎管理」，不再挪到第二卡。
                    Row.Nav("搜索引擎管理", target = { SettingsPageFragment.newInstance("search") })
                )
            ),
            Section(
                listOf(
                    Row.Toggle(K.ALLOW_OPEN_APP, "允许网页打开应用"),
                    Row.Toggle(
                        K.ALLOW_LOCATION,
                        "允许网页获取位置",
                        "关闭时网页无法调用定位；开启后由系统权限弹窗决定是否授权"
                    )
                )
            ),
            Section(
                listOf(
                    // 原版第三卡顺序：历史记录限制 → 历史继续播放提示 → 强制新窗口打开。
                    Row.Choice(K.HISTORY_LIMIT, "历史记录限制", listOf(
                        "100" to "100 条", "300" to "300 条", "500" to "500 条", "1000" to "1000 条",
                        "5000" to "5000 条", "10000" to "1 万条",
                        "100000" to "不限"
                    )),
                    Row.Toggle(
                        K.CONTINUE_PLAY,
                        "历史记录继续播放提示",
                        "从历史打开看过的视频页时，提示上次播放位置"
                    ),
                    Row.Toggle(
                        K.FORCE_NEW_WINDOW,
                        "强制新窗口打开",
                        "网页里的 target=_blank / window.open 一律开新标签，而不是在当前标签跳转"
                    )
                )
            ),
            Section(
                listOf(
                    Row.Action("恢复默认设置", summary = "所有设置回到初始值；书签/历史/脚本不受影响") {
                        val ctx = Nav.context()
                        if (ctx != null) {
                            Dialogs.confirm(
                                ctx,
                                "恢复默认设置",
                                "夜间模式、字号、下载线程、嗅探等设置项将回到初始值；" +
                                    "WebDAV 地址/账号/密码与自动备份、转存目录授权、首启协议同意、" +
                                    "插件排序、阅读器字号/主题、朗读语速会保留。" +
                                    "书签、历史、脚本与下载不受影响。继续？",
                                danger = true,
                                positiveLabel = "恢复"
                            ) {
                                AppSettings.resetExcept(AppSettings.RESET_KEEP)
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
                title = "主页",
                rows = listOf(
                    // 壁纸四件套（主页壁纸 / 图标颜色 / 导入壁纸 / 壁纸管理）统一由 E 组的
                    // WallpaperFragment 提供，设置页只做入口，避免两处各写一套选择弹窗。
                    Row.Nav(
                        "主页壁纸与图标颜色",
                        summary = "主页壁纸（默认/自定义/随机）、图标颜色、导入壁纸与壁纸管理",
                        // 用无参构造而不是 newInstance()：E 组的 WallpaperFragment 目前没有
                        // companion 工厂，直接构造对两边都稳定（Fragment 无参构造是唯一要求）。
                        target = { cn.olfact.app.ui.tools.WallpaperFragment() }
                    ),
                    Row.Toggle(
                        K.HOME_RECENT,
                        "首页显示最近访问",
                        "原版首页没有这一块；开启后在统计卡下方显示最近 3 条历史"
                    )
                )
            ),
            Section(
                title = "主题",
                rows = listOf(
                    Row.Nav(
                        "主题色",
                        summaryProvider = { "当前：${ThemePalette.current().label} · 9 款可选主题色" },
                        target = { ThemeColorFragment() }
                    ),
                    Row.IntChoice(K.NIGHT_MODE, "夜间模式", listOf(0 to "跟随系统", 1 to "开启", 2 to "关闭")),
                    Row.Toggle(K.EYE_CARE, "护眼模式"),
                    Row.IntChoice(K.FONT_SCALE, "字体缩放", listOf(90 to "90%", 100 to "100%", 110 to "110%", 120 to "120%"))
                )
            ),
            Section(
                title = "底部栏与手势",
                rows = listOf(
                    Row.Choice(
                        K.BOTTOM_STYLE, "底部栏样式", listOf(
                            "via" to "Via 五槽（默认：后退/前进/新建/标签/菜单）",
                            "pill" to "标题胶囊（6.82 默认）",
                            "back" to "后退/前进/胶囊（6.82 第 3 套）",
                            "tabs_left" to "标签在左（6.82 第 4 套）"
                        ),
                        summary = "Via 五槽长按：后退回页顶、前进到页底、新建输网址、标签新建、菜单关标签；改完立即生效"
                    ),
                    Row.Toggle(
                        K.ADDRESS_IMMERSIVE,
                        "底部地址栏沉浸",
                        "滚动页面时半透明地址栏，减少遮挡"
                    ),
                    Row.Toggle(
                        K.SEARCH_SWITCH_BAR,
                        "搜索引擎切换条",
                        "地址栏上方显示一行搜索引擎，点一下切换"
                    ),
                    Row.Toggle(
                        K.BOTTOM_GESTURE,
                        "底部上滑手势",
                        "在底栏上滑打开多窗口（原版 19 的「底部上滑手势」）"
                    ),
                    Row.Toggle(K.SWIPE_BACK, "边缘右滑返回"),
                    Row.Toggle(K.FULLSCREEN_SCROLL, "全屏滚动隐藏工具栏"),
                    Row.Toggle(
                        K.GAUSSIAN_BLUR,
                        "高斯模糊背景",
                        "主菜单与一级面板（历史/书签/设置首页等）背景做轻量模糊；关闭退回纯色遮罩"
                    ),
                    Row.Toggle(
                        K.LIVE_BLUR,
                        "实时模糊（实验）",
                        "默认关闭：静态截图模糊已够用且省电；开启后一级面板与标签抽屉的模糊会随底层内容实时变化（Android 12+，对齐 Via）"
                    ),
                    Row.Choice(
                        K.TAB_STYLE,
                        "标签栏样式",
                        listOf("card" to "图文卡片（原版）", "compact" to "紧凑列表")
                    )
                )
            ),
            Section(
                title = "网页",
                rows = listOf(
                    Row.IntChoice(K.TEXT_ZOOM, "网页字号", listOf(80 to "80%", 90 to "90%", 100 to "100%", 110 to "110%", 130 to "130%")),
                    Row.Choice(K.NIGHT_WEB, "夜间网页", listOf("auto" to "跟随系统", "on" to "强制开启", "off" to "关闭")),
                    Row.Toggle(K.NO_IMAGE, "无图模式"),
                    // 旧版「桌面模式」开关保留：读写 web.desktop，和「UA 切换」的 Windows 桌面预设是同一个状态。
                    // 在 UA 页选 iPhone 后这里会显示关闭；再打开它即切回 Windows 桌面 UA（见 UaSettings）。
                    Row.Toggle(
                        K.DESKTOP_MODE,
                        "桌面模式（默认 UA）",
                        "等同「UA 切换」里的 Windows 桌面预设；更细的 UA 请在 UA 切换页选择"
                    ),
                    Row.Nav(
                        "UA 切换（预设 / 自定义）",
                        summaryProvider = { "当前：${UaSettings.currentLabel()} · 按站点 UA 优先于全局预设" },
                        target = { UaFragment() }
                    ),
                    Row.Toggle(K.JS_ENABLED, "启用 JavaScript"),
                    Row.Toggle(K.DOUBLE_TAP_ZOOM, "双击缩放页面"),
                    Row.IntChoice(
                        K.PAGE_ZOOM,
                        "强制页面缩放",
                        listOf(50 to "50%", 75 to "75%", 100 to "100%（不缩放）", 125 to "125%", 150 to "150%"),
                        summary = "原版「强制缩放」：对不支持响应式的网页按比例缩放"
                    )
                ),
                footer = "以上是全局网页开关。UA 请在「UA 切换」里选择预设或自定义；「桌面模式」等同其中的 Windows 桌面预设，网站配置可按域名覆盖。"
            )
        )
    )

    private fun download() = Spec(
        title = "下载相关",
        sections = listOf(
            Section(
                title = "下载器",
                rows = listOf(
                    Row.Nav(
                        "选择下载器",
                        summaryProvider = {
                            val backend = SettingsSurface.downloaderLabel(AppSettings.get(K.DL_DOWNLOADER))
                            val pkg = AppSettings.get(K.DL_EXTERNAL_PKG)
                            if (pkg.isBlank()) backend else "$backend · $pkg"
                        },
                        target = { DownloaderChooserFragment.newInstance() }
                    )
                )
            ),
            Section(
                title = "引擎",
                rows = listOf(
                    Row.IntChoice(K.DL_THREADS, "单任务线程数", listOf(1 to "1", 2 to "2", 4 to "4", 8 to "8")),
                    Row.IntChoice(K.DL_CONCURRENT, "同时下载任务数", listOf(1 to "1", 2 to "2", 3 to "3", 5 to "5")),
                    Row.IntChoice(
                        K.DL_M3U8_THREADS,
                        "M3U8 下载线程数",
                        // 上限 8 与 DownloadSettings.m3u8Threads 的 coerceIn(1, 8) 对齐，
                        // 否则选了 16 会被静默改成 8，用户以为设置没生效。
                        listOf(1 to "1", 2 to "2", 4 to "4", 6 to "6", 8 to "8"),
                        summary = "分片并发数；站点限速或频繁 403 时调低更稳"
                    ),
                    Row.Toggle(
                        K.DL_M3U8_MERGE,
                        "下载完自动合并",
                        "TS 分片合并为单个 MP4；失败时保留分片目录"
                    ),
                    Row.Toggle(
                        K.DL_PREFER_SYSTEM,
                        "优先使用系统下载器",
                        "关闭后普通文件走内置多线程引擎（线程数/分块大小才生效）"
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
                        "只在内置多线程引擎下载普通文件时生效"
                    )
                )
            ),
            Section(
                title = "行为",
                rows = listOf(
                    Row.Toggle(K.DL_NO_CONFIRM, "下载免确认", "网页里的下载请求不再弹确认框，直接入队"),
                    Row.Toggle(K.DL_STRONG_TIP, "完成强提示", "下载完成后弹窗提醒，而不是只发一条通知"),
                    Row.Toggle(K.DL_APK_CLEANUP, "安装包自动清理", "安装完成后自动删除安装包文件"),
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
                    )
                )
            ),
            Section(
                title = "目录",
                rows = listOf(
                    Row.Toggle(
                        K.DL_TRANSFER_PUBLIC,
                        "转存公开目录",
                        "下载完成后复制到公开目录；默认系统「下载/olfact」，也可用 SAF 选其它目录"
                    ),
                    Row.Action(
                        "选择转存目录",
                        summary = AppSettings.get(K.DL_TRANSFER_TREE_URI).ifBlank {
                            "未选择（默认复制到系统「下载/olfact」）"
                        },
                        pickTree = true
                    ) { Nav.toast("已授权转存目录") },
                    Row.Value(
                        "下载目录",
                        value = { "应用专属目录" },
                        summary = "Android/data/${Core.context.packageName}/files/Download/olfact"
                    ),
                    Row.Action("清除已完成任务", summary = "只删记录，不删文件；会先确认") {
                        val center = OlfactServices.downloads
                        val count = center?.tasks()?.count {
                            it.state == DownloadState.DONE || it.state == DownloadState.FAILED
                        } ?: 0
                        when {
                            center == null -> Nav.toast("下载模块未就绪")
                            count <= 0 -> Nav.toast("没有可清除的记录")
                            else -> Dialogs.confirm(
                                Core.context,
                                "清除已完成任务",
                                "将清除 $count 条已完成/失败记录（不删除文件）。",
                                danger = true,
                                positiveLabel = "清除"
                            ) {
                                center.clearFinished()
                                Nav.toast("已清除 $count 条记录")
                            }
                        }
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
                title = "嗅探",
                rows = listOf(
                    Row.Toggle(
                        K.SNIFF_ENABLED,
                        "嗅探总开关",
                        "关闭后停止记录任何嗅探结果，同时隐藏悬浮嗅探浮球与底部提示；开启后立即恢复（与嗅探结果页右上角开关同步）"
                    ),
                    Row.Toggle(
                        K.SNIFF_TIP,
                        "嗅探提示",
                        "发现可播放的音视频时给一次可见提示；同地址 30 秒内不重复"
                    ),
                    Row.Toggle(
                        K.SNIFF_FLOATING,
                        "悬浮嗅探浮球",
                        "发现媒体后在页面右侧显示可拖动的「嗅 N」入口；点击打开嗅探结果"
                    )
                )
            ),
            Section(
                title = "播放器",
                rows = listOf(
                    Row.Nav(
                        "选择播放器",
                        summaryProvider = {
                            val backend = SettingsSurface.playerBackendLabel(AppSettings.get(K.PLAYER_BACKEND))
                            val pkg = AppSettings.get(K.PLAYER_EXTERNAL)
                            if (pkg.isBlank()) backend else "$backend · $pkg"
                        },
                        target = { PlayerChooserFragment.newInstance() }
                    ),
                    Row.Choice(K.PLAYER_SPEED, "默认倍速", listOf(
                        "0.75" to "0.75x", "1.0" to "1.0x", "1.25" to "1.25x", "1.5" to "1.5x", "2.0" to "2.0x"
                    )),
                    Row.Choice(
                        K.LONG_PRESS_SPEED,
                        "长按倍速",
                        listOf("1.5" to "1.5x", "2.0" to "2.0x", "3.0" to "3.0x")
                    ),
                    Row.IntChoice(
                        K.DOUBLE_TAP_SEEK,
                        "双击快进/快退",
                        listOf(5 to "5 秒", 10 to "10 秒", 15 to "15 秒", 30 to "30 秒")
                    ),
                    Row.Choice(
                        K.PLAYER_ASPECT,
                        "画面比例",
                        listOf(
                            "fit" to "自适应（保持比例）",
                            "fill" to "铺满（裁切）",
                            "stretch" to "拉伸",
                            "16:9" to "16:9",
                            "4:3" to "4:3"
                        )
                    ),
                    Row.Choice(
                        K.PLAYER_LOOP,
                        "循环方式",
                        listOf("off" to "不循环", "one" to "单个循环", "all" to "列表循环")
                    ),
                    Row.Toggle(K.PLAYER_GRAVITY_ROTATE, "重力感应自动横屏"),
                    Row.Toggle(K.PLAYER_PIP, "允许画中画")
                )
            ),
            Section(
                title = "播放",
                rows = listOf(
                    Row.Toggle(
                        K.PLAYER_SKIP_INTRO,
                        "显示跳片头/片尾按钮",
                        "总开关：关闭后即使填了秒数也不显示按钮（C 组起播时读它）"
                    ),
                    Row.IntChoice(
                        K.SKIP_INTRO_SEC,
                        "片头秒数",
                        secondOptions(),
                        summary = "起播后这段时间内显示「跳片头」按钮；0 = 关闭"
                    ),
                    Row.IntChoice(
                        K.SKIP_OUTRO_SEC,
                        "片尾秒数",
                        secondOptions(),
                        summary = "距离结尾这段时间内显示「跳片尾」按钮；0 = 关闭"
                    ),
                    Row.IntChoice(
                        K.TIMER_STOP_MIN,
                        "定时停止",
                        listOf(0 to "关闭", 15 to "15 分钟", 30 to "30 分钟", 45 to "45 分钟", 60 to "60 分钟", 90 to "90 分钟"),
                        summary = "到点自动暂停播放；下一次播放重新计时"
                    )
                )
            )
        ),
        footer = "只显示当前标签页的结果：页面发出的所有 http(s) 请求都会按 MIME / 文件名 / 用途分类，" +
            "无扩展名地址会用响应头异步探测类型与大小；blob:（MSE/直播流）只列出、无法直接下载，" +
            "DRM 加密内容不保证可播；「最近嗅探」只留最近 30 条且不含请求头。"
    )

    /**
     * 旧「UA 管理」规格的兼容壳：UA 现在由 [UaFragment] 面板页承担（预设 / 自定义 / 按站点）。
     * 保留 build("ua") 安全，内容与 UaFragment 同源（[UaSettings]），不再直接写旧键。
     */
    private fun ua() = Spec(
        title = "UA 切换",
        sections = listOf(
            Section(
                listOf(
                    Row.Value("当前预设", value = { UaSettings.currentLabel() }),
                    Row.Value("当前 UA", value = { "在「UA 切换」页可查看并选中复制完整 UA" })
                )
            ),
            Section(
                listOf(
                    Row.Nav(
                        "打开 UA 切换",
                        summary = "系统 / Android 手机 / Android 平板 / iPhone / iPad / Windows / macOS / 自定义",
                        target = { UaFragment() }
                    ),
                    Row.Nav(
                        "按站点设置",
                        summary = "网站配置里可给单个域名指定 UA 预设或自定义 UA（优先于全局预设）",
                        target = { SiteConfigsFragment.newInstance() }
                    )
                )
            )
        ),
        footer = "选择预设后立即生效，返回浏览器时当前页面会自动刷新；旧版「桌面模式」与 Windows 桌面预设同步。"
    )

    private fun privacy() = Spec(
        title = "隐私与安全",
        sections = listOf(
            Section(
                listOf(
                    Row.Toggle(
                        K.PRIVACY_WEBRTC_ENABLED,
                        "允许 WebRTC",
                        "默认关闭：移除页面 RTCPeerConnection 等接口并拒绝摄像头/麦克风采集请求；开启后需刷新页面并授予系统采集权限"
                    ),
                    Row.Toggle(
                        K.PRIVACY_DO_NOT_TRACK,
                        "请勿跟踪（DNT）",
                        "向网页声明 navigator.doNotTrack = '1'；不影响站点是否遵守"
                    ),
                    Row.Toggle(
                        K.PRIVACY_CLEAR_ON_EXIT,
                        "返回键退出时清除数据",
                        // 说明压到一行能读完：完整清单（历史/缓存/Cookie/本地存储/标签会话/最近嗅探、
                        // 划掉任务不触发）放进点击后的确认弹窗，避免被 maxLines=2 截在半句上。
                        summary = "仅返回键退出时生效，会退出所有网站登录"
                    ),
                    Row.Toggle(K.PRIVACY_BLOCK_THIRD_PARTY, "阻止第三方 Cookie")
                )
            ),
            Section(
                buildList {
                    add(Row.Action(
                        "清除数据（可多选）",
                        summary = "缓存 / 历史 / Cookie / 本地存储 / 标签会话 / 最近嗅探，可勾选后一次清除",
                        // 与「更多设置 → 数据」里同一条保持一致的危险色（UI 复核：这里漏了 danger）。
                        danger = true
                    ) {
                        val ctx = Nav.context()
                        if (ctx != null) cn.olfact.app.ui.tools.ClearDataDialog.show(ctx)
                    })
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
                    // 原版「搜索引擎管理」（SearchEngineMagActivity）：增删改 / 排序 / 设默认。
                    // Row.Choice 只接受静态选项，动态默认引擎改用列表页统一管理，避免假选项。
                    Row.Nav(
                        "搜索引擎列表（增删改 / 排序 / 默认）",
                        summaryProvider = { SearchEngines.summary() },
                        target = { SearchEngineFragment() }
                    ),
                    Row.Nav(
                        "默认引擎",
                        summaryProvider = {
                            "当前：${SearchEngines.defaultEngine().name}（在列表页切换 / 排序）"
                        },
                        target = { SearchEngineFragment() }
                    ),
                    Row.TextInput(
                        "自定义模板",
                        value = { AppSettings.get(K.SEARCH_CUSTOM) },
                        hint = "https://example.com/search?q=%s",
                        summary = "旧版兼容：列表为空时作为一条「自定义」引擎兜底；推荐在「搜索引擎列表」里管理",
                        validate = { template ->
                            if (template.isEmpty() || SearchEngines.isCustomTemplateValid(template)) null
                            else "请输入包含 %s 的 HTTP 或 HTTPS 搜索网址"
                        }
                    ) {
                        AppSettings.set(K.SEARCH_CUSTOM, it)
                        // 列表非空时这条键会被忽略：同步进列表里的「自定义」引擎，
                        // 让「已更新自定义模板」名副其实（审计 2026-12-22）。
                        SearchEngines.syncLegacyCustomTemplate(it)
                    }
                ),
                footer = "模板里的 %s 会被替换成 URL 编码后的关键词。" +
                    "列表为空、或旧版只填过「自定义模板」时，回退内置的 百度 / 必应 / Google。"
            )
        )
    )

    private fun more() = Spec(
        title = "更多设置",
        sections = listOf(
            Section(
                title = "通用",
                rows = listOf(
                    Row.Value(
                        "界面语言",
                        value = { SettingsSurface.languageLabel(AppSettings.get(K.LANGUAGE)) },
                        summary = "当前版本仅内置简体中文；多语言资源补齐后在这里切换",
                        onClick = { Nav.toast("当前版本仅内置简体中文资源") }
                    ),
                    Row.Nav(
                        "开发者选项",
                        summaryProvider = {
                            val dev = AppSettings.get(K.DEV_MODE)
                            if (dev) "已开启 · 日志级别 / 网页日志 / 运行日志" else "未开启 · 日志级别与网页请求日志"
                        },
                        target = { DevFragment.newInstance() }
                    )
                )
            ),
            Section(
                title = "网站与工具",
                rows = listOf(
                    Row.Nav(
                        "网站配置",
                        summary = "按域名配置 JS / 图片 / 夜间 / 桌面 UA / 自定义 UA / 加密 DNS",
                        target = { SiteConfigsFragment.newInstance() }
                    ),
                    Row.Nav(
                        "网页翻译接口",
                        summary = "AI 供应商与翻译接口，网页翻译/划词翻译都用它",
                        target = { AiFragment() }
                    ),
                    // 文件浏览由 D 组的 FileManagerFragment 提供（打开/分享/删除/改名），
                    // 设置页只做入口；下载列表的「文件管理」也指向同一页。
                    Row.Nav(
                        "内部文件管理",
                        summary = "浏览应用下载目录（Android/data 下，系统文件管理器看不到）",
                        target = { cn.olfact.app.ui.download.FileManagerFragment() }
                    )
                )
            ),
            Section(
                title = "数据",
                rows = listOf(
                    Row.Action(
                        "清除数据（可多选）",
                        summary = "缓存 / 历史 / Cookie / 本地存储 / 标签会话 / 最近嗅探",
                        danger = true
                    ) {
                        val ctx = Nav.context()
                        if (ctx != null) cn.olfact.app.ui.tools.ClearDataDialog.show(ctx)
                    },
                    Row.Nav("数据备份与恢复", summary = "本地 ZIP / WebDAV", target = { BackupFragment() })
                )
            )
        ),
        footer = "「秘密空间 / 网站密码 / 磁力引擎」属于原版里依赖规则引擎与外部 SDK 的能力，" +
            "本项目不提供；对应说明见 README 的「已知限制」。"
    )

}
