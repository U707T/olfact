package cn.olfact.app.data

import android.content.Context
import cn.olfact.core.Core
import cn.olfact.core.api.SettingsKey
import cn.olfact.core.api.SettingsRepository
import cn.olfact.core.storage.DataStoreSettingsRepository
import kotlinx.coroutines.flow.Flow

/**
 * 全部设置项。命名规则 `<模块>.<分组>.<项>`，与各模块共享。
 *
 * 这里只放「界面与通用」的项；DoH/拦截/下载/AI 的专用项放在对应面板里，
 * 但仍然走同一份 [SettingsRepository]，保证备份时能一次性导出。
 */
object K {
    // 外观
    val NIGHT_MODE = SettingsKey("ui.night_mode", 0)            // 0 跟随系统 / 1 开 / 2 关
    /** 主题色 id；默认 default（原版绿），其余色卡可在「外观/手势 → 主题色」自选。 */
    val THEME_COLOR = SettingsKey("ui.theme_color", "default")
    val FONT_SCALE = SettingsKey("ui.font_scale", 100)
    /**
     * 底部栏样式：`via` = Via 7.6.1 五槽（默认）；`pill` / `back` / `tabs_left` = 原版 6.82 三种排列；
     * `icon` = Via 五槽的纯图标写法（历史配置名，行为与 via 相同）。
     */
    val BOTTOM_STYLE = SettingsKey("ui.bottom_style", "via")
    val EYE_CARE = SettingsKey("ui.eye_care", false)

    // 外观（rc28：对齐原版 19-设置-外观手势）
    val ADDRESS_IMMERSIVE = SettingsKey("ui.address_immersive", false)   // 展开地址条时收起底栏
    val SEARCH_SWITCH_BAR = SettingsKey("ui.search_switch_bar", false)   // 搜索引擎切换条
    // 默认开启：主菜单与一级面板（历史/书签/设置首页等）使用 1/8 小图两轮盒式模糊，
    // 常驻约 150KB；可在「外观/手势 → 高斯模糊背景」关闭回到纯色遮罩。
    val GAUSSIAN_BLUR = SettingsKey("ui.gaussian_blur", true)           // 主菜单/一级面板背景模糊
    /**
     * 实时模糊（RenderEffect，API 31+）。默认关闭：静态截图模糊够用且更省电；
     * 开启后一级面板与标签抽屉的模糊背景会随底层内容实时变化（对齐 Via 的材质）。
     */
    val LIVE_BLUR = SettingsKey("ui.live_blur", false)
    val TAB_STYLE = SettingsKey("ui.tab_style", "card")                  // card / compact
    val HOME_WALLPAPER = SettingsKey("ui.home_wallpaper", "default")     // default / custom / random
    val HOME_WALLPAPER_PATH = SettingsKey("ui.home_wallpaper_path", "")  // 自定义壁纸文件路径
    val HOME_ICON_COLOR = SettingsKey("ui.home_icon_color", "")          // "" 默认 / #RRGGBB
    /** 首页是否显示「最近访问」。原版首页没有这一块，默认关闭；开启后显示最近 3 条历史。 */
    val HOME_RECENT = SettingsKey("ui.home_recent", false)
    val BOTTOM_GESTURE = SettingsKey("ui.bottom_gesture", true)          // 底部上滑打开多窗口

    // 基本
    val RESTORE_TABS = SettingsKey("ui.restore_tabs", "manual")  // always / manual / never
    val BACK_NO_RELOAD = SettingsKey("ui.back_no_reload", true)
    val SUGGEST_SOURCE = SettingsKey("ui.suggest_source", "baidu")
    val SEARCH_CLIPBOARD = SettingsKey("ui.search_clipboard", true)
    val SEARCH_ENGINE = SettingsKey("ui.search_engine", "baidu")
    val SEARCH_CUSTOM = SettingsKey("ui.search_custom", "")
    /**
     * 搜索引擎列表（JSON 数组，元素 `{id,name,template,color?,group?}`）。
     * 空字符串 = 使用内置 百度/必应/Google；坏档同样回退内置。
     * 由 [cn.olfact.app.link.SearchEngines] 读写，默认引擎仍存 [SEARCH_ENGINE]。
     */
    val SEARCH_ENGINES = SettingsKey("ui.search_engines", "")
    val ALLOW_OPEN_APP = SettingsKey("ui.allow_open_app", true)
    val ALLOW_LOCATION = SettingsKey("ui.allow_location", false)
    val HISTORY_LIMIT = SettingsKey("ui.history_limit", "1000")
    val CONTINUE_PLAY = SettingsKey("ui.continue_play", true)
    val FORCE_NEW_WINDOW = SettingsKey("ui.force_new_window", false)

    // 手势/外观细节
    val FULLSCREEN_SCROLL = SettingsKey("ui.fullscreen_scroll", true)
    val SWIPE_BACK = SettingsKey("ui.swipe_back", true)
    val DOUBLE_TAP_ZOOM = SettingsKey("web.double_tap_zoom", false)
    val TEXT_ZOOM = SettingsKey("web.text_zoom", 100)
    val NIGHT_WEB = SettingsKey("web.night", "auto")
    val NO_IMAGE = SettingsKey("web.no_image", false)
    val DESKTOP_MODE = SettingsKey("web.desktop", false)
    /** 自定义 UA；非空时优先于桌面/移动默认值。 */
    val WEB_CUSTOM_UA = SettingsKey("web.custom_ua", "")
    /**
     * UA 预设（Via 式简洁切换）："" / "system" 跟随系统移动 UA；
     * "android_phone" / "android_tablet" / "iphone" / "ipad" / "desktop" / "custom"。
     * 旧安装没有这个键时按 [DESKTOP_MODE] / [WEB_CUSTOM_UA] 兼容推导（见 UaSettings）。
     */
    val WEB_UA_PRESET = SettingsKey("web.ua_preset", "")
    val PAGE_ZOOM = SettingsKey("web.page_zoom", 100)
    val JS_ENABLED = SettingsKey("web.js", true)

    // 下载：key 与 download 模块共用一份定义，避免设置页与队列各存一套
    val DL_THREADS = cn.olfact.download.DownloadKeys.THREADS
    val DL_CONCURRENT = cn.olfact.download.DownloadKeys.CONCURRENT
    val DL_WIFI_ONLY = cn.olfact.download.DownloadKeys.WIFI_ONLY
    val DL_NOTIFY = cn.olfact.download.DownloadKeys.NOTIFY
    val DL_AUTO_RENAME = cn.olfact.download.DownloadKeys.AUTO_RENAME
    val DL_M3U8_MERGE = cn.olfact.download.DownloadKeys.M3U8_MERGE
    val DL_PREFER_SYSTEM = cn.olfact.download.DownloadKeys.PREFER_SYSTEM
    val DL_CHARGING_ONLY = cn.olfact.download.DownloadKeys.CHARGING_ONLY
    val DL_CHUNK_SIZE = cn.olfact.download.DownloadKeys.CHUNK_SIZE
    val DL_AD_FILTER = cn.olfact.download.DownloadKeys.AD_FILTER

    // 嗅探/播放
    val SNIFF_ENABLED = SettingsKey("sniff.enabled", true)
    val SNIFF_TIP = SettingsKey("sniff.tip", true)
    /** 悬浮嗅探浮球：发现媒体后在页面右侧常驻一个可拖动的「嗅 N」入口。 */
    val SNIFF_FLOATING = SettingsKey("sniff.floating", false)
    val PLAYER_SPEED = SettingsKey("player.speed", "1.0")
    val PLAYER_SKIP_INTRO = SettingsKey("player.skip_intro", true)
    val PLAYER_GRAVITY_ROTATE = SettingsKey("player.gravity_rotate", true)
    val PLAYER_PIP = SettingsKey("player.pip", true)

    // 嗅探/播放（rc28：对齐原版 15-设置-嗅探和播放器 / 04-播放页）
    val SKIP_INTRO_SEC = SettingsKey("player.skip_intro_sec", 0)     // 0 = 关
    val SKIP_OUTRO_SEC = SettingsKey("player.skip_outro_sec", 0)
    val LONG_PRESS_SPEED = SettingsKey("player.long_press_speed", "2.0")
    val DOUBLE_TAP_SEEK = SettingsKey("player.double_tap_seek", 10)
    val PLAYER_ASPECT = SettingsKey("player.aspect", "fit")          // fit/fill/stretch/16:9/4:3
    val PLAYER_LOOP = SettingsKey("player.loop_mode", "off")         // off/one/all
    val TIMER_STOP_MIN = SettingsKey("player.timer_stop_min", 0)
    val PLAYER_BACKEND = SettingsKey("player.backend", "builtin")    // builtin / external
    val PLAYER_EXTERNAL = SettingsKey("player.external_pkg", "")

    // 下载（rc28）：定义在 download 模块的 DownloadKeys（计划 §3.1），这里只转发，
    // 保证设置页与下载队列读的是同一份定义（照现有 DL_* 模式）。
    val DL_DOWNLOADER = cn.olfact.download.DownloadKeys.DOWNLOADER      // builtin / system / external
    val DL_EXTERNAL_PKG = cn.olfact.download.DownloadKeys.EXTERNAL_PKG
    val DL_M3U8_THREADS = cn.olfact.download.DownloadKeys.M3U8_THREADS
    val DL_NO_CONFIRM = cn.olfact.download.DownloadKeys.NO_CONFIRM
    val DL_STRONG_TIP = cn.olfact.download.DownloadKeys.STRONG_TIP
    val DL_TRANSFER_PUBLIC = cn.olfact.download.DownloadKeys.TRANSFER_PUBLIC
    val DL_TRANSFER_TREE_URI = cn.olfact.download.DownloadKeys.TRANSFER_TREE_URI
    val DL_APK_CLEANUP = cn.olfact.download.DownloadKeys.APK_CLEANUP

    // 广告拦截
    val AD_ENABLED = SettingsKey("ad.enabled", true)
    val AD_COSMETIC = SettingsKey("ad.cosmetic", true)
    val AD_COUNT_TOTAL = SettingsKey("ad.count_total", 0L)
    val AD_COUNT_TODAY = SettingsKey("ad.count_today", 0L)

    // 脚本
    val SCRIPT_ENABLED = SettingsKey("script.enabled", true)
    val SCRIPT_GM_BRIDGE = SettingsKey("script.gm_bridge", true)

    // DoH
    /**
     * DoH 总开关：默认开启，保证默认设置下 Linux.do 加速（默认开启）能真正生效；
     * 用户可以在「加密 DNS」里随时关掉（关掉后普通域名与加速都停止）。
     */
    val DOH_ENABLED = SettingsKey("doh.enabled", true)
    val DOH_MODE = SettingsKey("doh.mode", "smart")
    /** "auto" = 内置五路竞速；否则是内置上游的 URL 或自定义 URL。 */
    val DOH_UPSTREAM = SettingsKey("doh.upstream", "auto")

    /** 自定义 DoH 上游（用户自己填的 URL），与 DOH_UPSTREAM 分开存，便于一键切回内置。 */
    val DOH_UPSTREAM_CUSTOM = SettingsKey("doh.upstream_custom", "")
    val DOH_RULES = SettingsKey("doh.rules", DEFAULT_DOH_RULES)
    val DOH_STICKY = SettingsKey("doh.sticky", true)
    /** Linux.do 加速默认开启；只接管 linux.do 主域及子域，可随时关闭回普通分流。 */
    val DOH_LINUX_ACCEL = SettingsKey("doh.linux_accel", true)

    // AI
    val AI_SUMMARY = SettingsKey("ai.summary", true)
    // 默认开启：此前默认 false 导致「AI 翻译本页」在长按菜单里根本不出现，
    // 用户看到的就是“翻译入口不见了”。关闭开关仍可在 AI 设置里关闭。
    val AI_TRANSLATE = SettingsKey("ai.translate", true)
    val AI_SELECTION = SettingsKey("ai.selection", true)
    /**
     * 浏览器右下角 AI 悬浮入口。默认显示，保留现有行为；关闭后网页右下角不再出现按钮，
     * AI 仍可从主菜单、工具箱、长按菜单和设置进入。键名与 AI 功能开关放在同一组，随备份迁移。
     */
    val AI_FAB_VISIBLE = SettingsKey("ai.fab_visible", true)
    /**
     * AI 设置页「测试连通性」发送的提示词；留空/缺省时用 [cn.olfact.ai.net.ModelProbe.DEFAULT_PROMPT]（「你好」）。
     * 只影响连通性测试，不进入正常总结/翻译/会话请求。
     */
    val AI_TEST_PROMPT = SettingsKey("ai.test_prompt", "你好")

    // 备份
    val BACKUP_WEBDAV_URL = SettingsKey("backup.webdav_url", "")
    val BACKUP_WEBDAV_USER = SettingsKey("backup.webdav_user", "")
    val BACKUP_WEBDAV_PASS = SettingsKey("backup.webdav_pass", "")
    val BACKUP_AUTO = SettingsKey("backup.auto", "off")           // off / daily / weekly
    val BACKUP_LAST_AT = SettingsKey("backup.last_at", 0L)
    /** WebDAV 备份文件标识：同一账号下区分不同设备/用途（E 组备份页与 A 组设置页共用）。 */
    val BACKUP_IDENT = SettingsKey("backup.ident", "")

    // 隐私
    val PRIVACY_CLEAR_ON_EXIT = SettingsKey("privacy.clear_on_exit", false)
    val PRIVACY_DO_NOT_TRACK = SettingsKey("privacy.dnt", true)
    val PRIVACY_BLOCK_THIRD_PARTY = SettingsKey("privacy.block_third_party", false)
    /**
     * 是否允许 WebRTC。默认 false（关闭）：document-start 移除页面里的 RTCPeerConnection /
     * RTCSessionDescription / RTCIceCandidate（含 iframe 递归），并拒绝页面音视频采集请求。
     * 对齐 Via 7.6.1 的「Disable WebRTC」隐私项；开启后恢复接口。
     */
    val PRIVACY_WEBRTC_ENABLED = SettingsKey("privacy.webrtc_enabled", false)

    // 更多
    val LANGUAGE = SettingsKey("more.language", "zh")
    val DEV_MODE = SettingsKey("more.dev_mode", false)
    val LOG_LEVEL = SettingsKey("more.log_level", "info")
    val WEB_LOG = SettingsKey("more.web_log", false)
    /** 首启协议门禁是否已同意（E 组 ProtocolGate 写，本组不直接改）。 */
    val PROTOCOL_AGREED = SettingsKey("more.protocol_agreed", false)

    // 关于/更新（rc28：E 组关于页消费，A 只提供键与「更多设置」入口）
    val AUTO_UPDATE = SettingsKey("about.auto_update", false)
    val UPDATE_URL = SettingsKey(
        "about.update_url",
        "https://api.github.com/repos/U707T/olfact/releases/latest"
    )
    val UPDATE_CHECK_AT = SettingsKey("about.check_at", 0L)
    /** 已经提示过新版本的版本号：同一个版本只弹一次，避免每次启动都骚扰。 */
    val UPDATE_NOTIFIED = SettingsKey("about.notified_version", "")
}

private const val DEFAULT_DOH_RULES = """# 一行一条，支持 example.com / *.google.com / +.blogspot.com / re:^ads?\..*\.cn$
# 默认保障站点（始终走 DoH）：linux.do 及子域 / hb.unsnow.org / hb.lafi.sh
+.linux.do
+.hb.unsnow.org
+.hb.lafi.sh
google.com
youtube.com
twitter.com
github.com
+.blogspot.com
*.wikipedia.org"""

/** 全局设置门面：初始化一次，其余代码只读。 */
object AppSettings {

    lateinit var repo: SettingsRepository
        private set

    fun init(context: Context) {
        if (::repo.isInitialized) return
        // 统一走 core 的 DataStore 单例：备份、各模块、界面读的是同一份设置，
        // 不再维护第二套 SharedPreferences（会分裂数据源）。
        Core.init(context)
        val store = Core.settings
        repo = store
        cn.olfact.core.api.OlfactServices.settings = store
        // DataStore 的首次读取是异步的：不在这里等一下，Application.onCreate / attachBaseContext
        // 里读到的全是默认值——「强制夜间」会变回跟随系统、字体缩放不生效、
        // 关掉的广告拦截又会自己打开。等一次（通常几十毫秒，上限 1s）。
        (store as? DataStoreSettingsRepository)?.let {
            kotlinx.coroutines.runBlocking { it.awaitLoaded(1_000) }
        }
    }

    fun <T> get(key: SettingsKey<T>): T = repo.get(key)

    fun <T> set(key: SettingsKey<T>, value: T) {
        repo.set(key, value)
        // 日志级别的「采集阈值」必须跟着设置走：设置页、备份恢复、测试都走这一个入口，
        // 只在 Application/DevFragment 里挂钩会漏掉后两条路径（发版复核）。
        if (key.name == K.LOG_LEVEL.name) {
            AppLog.setThreshold(AppLog.fromSetting(value as? String ?: "info"))
        }
    }

    /**
     * 尽力把设置写盘队列刷空（进程即将被划掉时调用）。
     *
     * `set()` 只是入队：改完开关立刻从最近任务划掉应用，改动可能停在队列里丢了。
     * 超时就放弃，不能为设置卡住生命周期。返回是否已写完。
     */
    /** 退出路径上的阻塞上限：只值一次设置写入，200ms 足够；给太长会让「退出应用」明显卡顿。 */
    fun flushBlocking(timeoutMs: Long = 200): Boolean = runCatching {
        kotlinx.coroutines.runBlocking {
            (repo as? cn.olfact.core.storage.DataStoreSettingsRepository)?.flush(timeoutMs) ?: true
        }
    }.getOrDefault(false)

    /** 清空设置回到默认值；书签/历史/脚本不动。 */
    fun reset() = repo.reset()

    /** 恢复默认设置，但保留账号/授权/协议等不属于「可复位设置」的键。 */
    fun resetExcept(keep: Set<String>) {
        repo.resetExcept(keep)
        // resetExcept 直清 DataStore，绕过了 [set] 里同步日志采集阈值的派生钩子：不补这一步，
        // 设置页显示「常规」但 AppLog 仍按旧档丢弃 INFO（H1-d）。写法与 AppBackup.importSettings 一致。
        runCatching { AppLog.setThreshold(AppLog.fromSetting(get(K.LOG_LEVEL))) }
    }

    /**
     * [resetExcept] 的保留清单：WebDAV 凭据与排程、SAF 转存授权、首启协议同意、
     * 插件排序、阅读器字号/主题、朗读语速。这些是账号/授权/个人偏好，不是「设置项」。
     */
    val RESET_KEEP: Set<String> = setOf(
        K.BACKUP_WEBDAV_URL.name,
        K.BACKUP_WEBDAV_USER.name,
        K.BACKUP_WEBDAV_PASS.name,
        K.BACKUP_AUTO.name,
        K.BACKUP_IDENT.name,
        K.BACKUP_LAST_AT.name,
        K.DL_TRANSFER_TREE_URI.name,
        K.PROTOCOL_AGREED.name,
        "script.list_order",
        "reader.font_size",
        "reader.theme",
        "more.tts_speed"
    )

    val changes: Flow<String> get() = repo.changes
}
