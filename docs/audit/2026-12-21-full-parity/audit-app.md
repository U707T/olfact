# olfact 应用壳 / 设置 / 数据层审计（rc35）

> **审计角色**：只读审计（`audit-app`），未修改任何源码、未操作真机、未跑 Gradle。
> **代码基线**：`olfact` 工作树干净，HEAD `fe01c08`（tag `v1.0.0-rc35` 之后一个文档提交），
> `versionName=1.0.0-rc35` / `versionCode=35`。
> **原版基线**：嗅觉浏览器 6.82（`com.hiker.youtoo` / 业务包 `com.example.hikerview`）。
> 原版证据来自 `.audit/olfact-parity-20261219/orig/`（`res_layout/*`、`layout_texts.tsv`、
> `menu_items.tsv`、DEX 中文字面量、manifest 组件清单）与 `docs/refs/` 19 张实机截图。
> **证据等级**：`E1` = 反编译资源/manifest/DEX 直接可证；`E2` = 截图可证；`E3` = olfact 源码静态阅读；
> `E4` = 推断（单列）。**本报告全部 olfact 结论均为静态代码证据（E3），未经真机验证。**

---

## 1. 结论摘要

| 项 | 结果 |
|---|---|
| 设置项对账 | 共 **101 条**对账条目 = 设置项 **91**（8 个设置页 73 + 关于 9 + 备份 9）+ 页面级入口 10（设置首页）<br>设置项：**已实现 69 / 部分 9 / 未实现 4 / 裁剪 9**（已实现 76%，含「部分」86%）<br>页面级入口：已实现 8 / 部分 1 / 裁剪 1 |
| 死设置键 | **2 个**（`more.notify`、`ad.count_day`）；上轮 21 个已清到 2 个 |
| 假入口 / 零调用 | **1 处**（Room 三表零访问，实际持久化走 SharedPreferences JSON）；设置页无空壳行 |
| P0 | **1**（APP-P0-01：NSConfig 全局信任随仓库分发的代理 CA，私钥已进 Git） |
| P1 | **4**（APP-P1-01…04：备份缺 4 类数据、恢复默认越界清空、恢复后 WebDAV 静默失效、协议文案与权限不符） |
| P2 | **10**（APP-P2-01…10） |
| 确认已修 / 已过时 | 17 条（见 §7），包括上轮 P0-1、P0-2、P0-3、P0-6 与 5 个死键接线 |

**一句话结论**：应用壳、设置面与数据层的**接线质量已明显高于上轮**（死键 21 → 2，设置页不再有空壳行，
主菜单 15 格语义全部真实），剩余风险集中在**安全边界**（NSConfig 信任的 CA）、**备份/恢复的数据完整性**
（4 类手工数据完全不在备份内）与**破坏性动作的边界**（恢复默认设置清空了不该清的键）。

---

## 2. 设置项对账表

口径：
- **已实现** = 有可信入口 + 有生产消费者 + 逻辑闭环（E3）；
- **部分** = 有入口/底层能力，但字段、流程或覆盖与原版有可见差异；
- **未实现** = 原版有，olfact 无入口或入口是空壳；
- **裁剪** = TECH-PLAN §1.2 明确去掉，本轮复核后**仍不主张取消**（理由列在备注）。
- 证据列中 `键` 指 `app/src/main/java/cn/olfact/app/data/AppSettings.kt` 里的 `SettingsKey`，
  行号为 rc35 HEAD。

### 2.1 设置首页（原版 10 入口，`docs/refs/08`）

| # | 原版入口 | olfact | 状态 | 证据 | 优先级 |
|---|---|---|---|---|---|
| S1 | 基本设置 | 同名 → `SettingsPageFragment("basic")` | 已实现 | `SettingsFragment.kt:274` | — |
| S2 | 外观/手势 | 同名 → `("appearance")` | 已实现 | `:275` | — |
| S3 | 下载相关 | 同名 → `("download")` | 已实现 | `:276` | — |
| S4 | 广告拦截 | 同名 → `AdBlockFragment` | 已实现 | `:277` | — |
| S5 | 嗅探和播放器 | 同名 → `("sniffer")` | 已实现 | `:278` | — |
| S6 | 奇妙工具箱 | 同名 → `ToolsFragment`（扫一扫／二维码／运行日志 3 项） | 部分 | `:282`、`ToolsFragment.kt:112-124` | P2 |
| S7 | 网页小程序 | 无入口 | 裁剪 | TECH-PLAN §1.2；依赖规则引擎 | — |
| S8 | 数据备份 | 同名 → `BackupFragment` | 已实现 | `:283` | — |
| S9 | 更多设置 | 同名 → `("more")` | 已实现 | `:292` | — |
| S10 | 关于 | 同名 → `AboutFragment` | 已实现 | `:293` | — |
| S11 | —（原版无） | 加密 DNS／脚本管理／AI 供应商／UA 管理／隐私与安全／帮助中心 6 条自有入口 | 新增 | `:296-309` | — |

> 说明：`SettingsFragment` 自己注明「原版 10 条，这里 15 条」（`:47`），前 3 卡只放原版项，
> 自有入口单独第 4 卡——取舍合理，但**「奇妙工具箱」是语义替换**（原版是网页小程序集合），
> 应在 UI 或帮助里明示，否则用户按原版预期点进去会看到 3 个工具。

### 2.2 基本设置（原版 10 项，`docs/refs/18`）

| # | 原版项 | olfact 项 / 键 | 状态 | 证据 | 优先级 |
|---|---|---|---|---|---|
| B1 | 启动时恢复标签 | `ui.restore_tabs` always/manual/never | 已实现 | `SettingsSpecs.kt:66`；`BrowserSession.kt:158-201` | — |
| B2 | 返回不重载 | `ui.back_no_reload` | 已实现 | `SettingsSpecs.kt:69`；`BrowserFragment.kt:535` | — |
| B3 | 搜索建议来源 | `ui.suggest_source` baidu/bing/google/off | 已实现 | `:74`；`BrowserFragment.kt:926`、`UrlSuggestPopup.kt:141` | — |
| B4 | 搜索自动提取剪贴板 | `ui.search_clipboard` | 已实现 | `:85`；`HomeFragment.kt:273` | — |
| B5 | 允许网页打开应用 | `ui.allow_open_app` | 已实现 | `:96`；`ExternalIntents.kt:10` | — |
| B6 | 允许网页获取位置 | `ui.allow_location` + 运行时权限 | 已实现 | `:97`；`WebBrowserSurface.kt:523`、`SettingsPageFragment.kt:369-388` | — |
| B7 | 历史记录限制 | `ui.history_limit`（含「不限」=100000） | 已实现 | `:107`；`BookmarkStore.kt:229-233,258-261,340-347` | — |
| B8 | 历史继续播放提示 | `ui.continue_play` | 已实现 | `:112`；`BrowserFragment.kt:761-800` | — |
| B9 | 强制新窗口打开 | `ui.force_new_window` | 已实现 | `:117`；`WebBrowserSurface.kt:524` | — |
| B10 | 搜索引擎管理 | 子页 `("search")`：默认引擎 + 自定义模板 | **部分** | `SettingsSpecs.kt:555-574`；`LinkExtractor.kt:125-172` | P2 |
| B11 | — | 恢复默认设置（olfact 新增） | 新增 | `:126-155` | **P1**（见 §6 APP-P1-02） |

> B10 差异：原版 `SearchEngineMagActivity` 支持**引擎增删改、分组、颜色、搜索模式**（E1 组件清单），
> olfact 只有 3 内置 + 1 条自定义模板，无增删/排序/分组。上轮 rc29 已按「部分」修正口径，本轮维持。

### 2.3 外观/手势（原版 11 项 + DEX 新确认 2 项，`docs/refs/19`）

| # | 原版项 | olfact 项 / 键 | 状态 | 证据 | 优先级 |
|---|---|---|---|---|---|
| A1 | 夜间模式 | `ui.night_mode` 0/1/2 | 已实现 | `SettingsSpecs.kt:181`；`OlfactApp.kt:54`、`SettingsPageFragment.kt:337-346` | — |
| A2 | 护眼模式 | `ui.eye_care` | 已实现 | `:182`；`MainActivity.kt:407-427` | — |
| A3 | 网页字体大小 | `web.text_zoom` 80–130% | 已实现 | `:230`；`WebBrowserSurface.kt:517` | — |
| A4 | 界面字体大小 | `ui.font_scale` 90–120% | **部分** | `:183`；`MainActivity.kt:58-67`（仅 MainActivity 生效） | P2 |
| A5 | 底部导航定制 | `ui.bottom_style` pill/back/tabs_left/icon（4 变体） | **部分** | `:189-197`；`BottomBarSlots.kt:58-66` | P2 |
| A6 | 底部地址栏沉浸 | `ui.address_immersive` | 已实现 | `:198`；`BrowserFragment.kt:422-424,444-446` | — |
| A7 | 底部上滑手势 | `ui.bottom_gesture` | 已实现 | `:208`；`MainActivity.kt:662-697` | — |
| A8 | 标签栏样式设置 | `ui.tab_style` card/compact | 已实现 | `:220`；`TabsFragment.kt:92` | — |
| A9 | 主页壁纸（默认/自定义/随机） | `ui.home_wallpaper` + `HomeWallpaperStore` | 已实现 | `WallpaperFragment.kt:33`；`HomeWallpaperStore.kt:34-132` | — |
| A10 | 主页图标颜色 | `ui.home_icon_color` | 已实现 | `HomeWallpaperStore.kt:136-146` | — |
| A11 | 主页壁纸管理（多张/清除/随机） | `WallpaperFragment` | 已实现 | `WallpaperFragment.kt`（导入/清除/随机三件套） | — |
| A12 | **全局底部进度条**（DEX 新增确认） | 无 | 未实现 | 原版 DEX 短串 `全局底部进度条` 精确命中（E1）；olfact 全仓无对应设置/控件 | P2 |
| A13 | 强制页面缩放 | `web.page_zoom` 50–150% | 已实现 | `:247-252`；`WebBrowserSurface.kt:521` | — |
| A14 | 搜索切换条 | `ui.search_switch_bar` + 地址条上方 chip 行 | **部分**（有实现但位置错，见 APP-P2-03） | `:203`；`BrowserFragment.kt:450-505` | P2 |
| A15 | 双指捏合缩放 | `web.double_tap_zoom`（只有双击） | **部分** | `:246`；`WebBrowserSurface.kt:522` | P2 |
| A16 | 高斯模糊背景 | `ui.gaussian_blur`（olfact 新增，原版有模糊材质但无此设置项） | 新增 | `:215`；`MainMenuSheet.kt:79`、`Nav.kt:91` | — |
| A17 | 主题壁纸 / 换肤 | 无 | 裁剪 | TECH-PLAN §1.2；rc28 只补了「主页壁纸」 | — |

### 2.4 下载相关（原版 10 项，`docs/refs/17`）

| # | 原版项 | olfact 项 / 键 | 状态 | 证据 | 优先级 |
|---|---|---|---|---|---|
| D1 | 默认下载器 | `dl.downloader` + `DownloaderChooserFragment` | 已实现 | `SettingsSpecs.kt:265-273`；`DownloadSettings.kt:65-69`、`ExternalDownloaders.kt:35` | — |
| D2 | 同时下载任务数 | `dl.concurrent` | 已实现 | `:280`；`DownloadSettings.kt:25-28` | — |
| D3 | 普通下载线程数 | `dl.threads` | 已实现 | `:279`；`DownloadSettings.kt:32-35` | — |
| D4 | M3U8 下载线程数 | `dl.m3u8_threads`（上限 8，与 coerceIn 对齐） | 已实现 | `:281-288`；`DownloadSettings.kt:82-86` | — |
| D5 | 下载完自动合并 | `dl.m3u8_merge` | 已实现 | `:289`；`DownloadSettings.kt:127`、`DownloadPolicy` | — |
| D6 | 自动转存公开目录 | `dl.transfer_public` + SAF `dl.transfer_tree_uri` | 已实现 | `:339-348`；`FileManagerFragment.kt:63-65,170-186` | — |
| D7 | 自定义下载分块大小 | `dl.chunk_size` 0–12MB | 已实现 | `:299-313`；`DownloadSettings.kt:40-45` | — |
| D8 | 安装包自动清理 | `dl.apk_cleanup` | 已实现 | `:321`；`DownloadSettings.kt:114-115`、`FileManagerFragment.kt:188-194` | — |
| D9 | 下载免确认 | `dl.no_confirm` | 已实现 | `:319`；`WebDownloadConfirm.kt:162` | — |
| D10 | 下载完成强提示 | `dl.strong_tip` | 已实现 | `:320`；`DownloadSettings.kt:96-97`、`DownloadTips.kt:14` | — |
| D11 | — | 优先系统下载器／仅 Wi-Fi／仅充电／通知／M3U8 广告过滤／清除已完成 | 新增（6 项） | `:294-333,354-357` | — |

### 2.5 广告拦截（原版 8 项 + 订阅，`docs/refs/16`）

| # | 原版项 | olfact | 状态 | 证据 | 优先级 |
|---|---|---|---|---|---|
| F1 | 广告拦截总开关 | `ad.enabled` | 已实现 | `AdBlockFragment.kt:95-101` | — |
| F2 | 广告拦截订阅（添加/启停/删除/规则数/更新） | 订阅列表 + 立即更新 | 已实现 | `:134-201`；`SubscriptionStore.kt`、`SubscriptionUpdater.kt` | — |
| F3 | 广告网址拦截（手动 URL 规则） | `ManualFilterStore` + 子页 | 已实现 | `:108-115`、`AdBlockFragment` 子页 `URL_FILTER` | — |
| F4 | 广告元素拦截（点选/管理） | `CosmeticRuleStore` + `ElementPicker` | 已实现 | `:116-125`、子页 `COSMETIC` | — |
| F5 | 白名单（新增白名单域名） | `WhitelistStore` 一行一个 | 已实现 | `:205-215` | — |
| F6 | 拦截计数（今日/累计/生效规则/引擎） | `BlockStats` | 已实现 | `:126-131`；降级时才读 `ad.count_total/today`（`:81-88`） | — |
| F7 | 强力拦截模式 / 移除悬浮广告 | 无 | 未实现 | 全仓无对应键/逻辑 | P2 |
| F8 | 广告拦截器 Pro / AdblockPlus 白名单 | 无 | 裁剪 | TECH-PLAN §1.2；订阅机制保留 | — |

### 2.6 嗅探和播放器（原版 11 项 + 播放页配置项，`docs/refs/15`）

| # | 原版项 | olfact 项 / 键 | 状态 | 证据 | 优先级 |
|---|---|---|---|---|---|
| P1 | 启用媒体嗅探 | `sniff.enabled` | 已实现 | `SettingsSpecs.kt:371`；`SnifferSink.kt:22`、`WebBrowserSurface.kt:530` | — |
| P2 | 音视频嗅探提示 | `sniff.tip` | 已实现 | `:372-376`；`SnifferTip.kt:34,109` | — |
| P3 | 悬浮嗅探（悬浮窗播放） | 无悬浮窗；主菜单「悬浮嗅探」= 嗅探结果面板 | **部分**（语义替换） | `MainMenuSheet.kt:143`；`SnifferSheet.kt` | P2 |
| P4 | 极速播放 2.0 | 无 | 裁剪 | TECH-PLAN §1.2 | — |
| P5 | 嗅探规则管理 | 无 | 裁剪 | 依赖规则引擎 | — |
| P6 | 自定义播放器 | `player.backend` + `player.external_pkg` | 已实现 | `:382-390`；`PlayerSettings.kt:52-55`、`PlayerChooserFragment.kt` | — |
| P7 | 备用播放器 | `FallbackPlayer` + 选择页 | 已实现 | `player/external/FallbackPlayer.kt`；`PlayerChooserFragment.kt` | — |
| P8 | 重力感应自动横屏 | `player.gravity_rotate` | 已实现 | `:420`；`PlayerSettings.kt:93` → `VideoPlayerActivity.kt:168` | — |
| P9 | 长按倍速设置 | `player.long_press_speed` | 已实现 | `:394-398`；`PlayerSettings.kt:90` → `VideoPlayerActivity.kt:130` | — |
| P10 | 双击快进快退 | `player.double_tap_seek` | 已实现 | `:399-403`；`PlayerSettings.kt:72` → `VideoPlayerActivity.kt:127` | — |
| P11 | 双指捏合缩放（播放器） | 无 | 未实现 | 全仓无 pinch 缩放设置/手势 | P2 |
| P12 | 默认倍速 | `player.speed` | 已实现 | `:391-393`；`PlayerSettings.kt:70` | — |
| P13 | 画中画 | `player.pip` | 已实现 | `:421`；`PlaybackIntents.kt:81` → `VideoPlayerActivity.kt:292,506` | — |
| P14 | 定时停止 | `player.timer_stop_min` | 已实现 | `:444-449`；`PlayerSettings.kt:35-50` → `VideoPlayerActivity.kt:218-219` | — |
| P15 | 片头片尾（跳片头/跳片尾） | `player.skip_intro` + `skip_intro_sec` + `skip_outro_sec` | 已实现 | `:427-443`；`PlayerSettings.kt:26-33,85-86` → `PlayerControlsView.kt:186-187,326-328` | — |
| P16 | 画面比例 / 循环方式 | `player.aspect` / `player.loop_mode` | 已实现 | `:404-419`；`PlayerSettings.kt:88-89` → `VideoPlayerActivity.kt:136-196` | — |
| P17 | 后台播放 / 音乐 / 耳机按键 | 无 | 裁剪 | TECH-PLAN §1.2 | — |
| P18 | 播放器手势 亮度/音量 | 无 | 裁剪 | `PlayerGestureController` 注释「已按方案砍掉」 | — |

### 2.7 更多设置（原版 11 项，`docs/refs/11`）

| # | 原版项 | olfact 项 | 状态 | 证据 | 优先级 |
|---|---|---|---|---|---|
| M1 | 内部文件管理 | `FileManagerFragment` | 已实现 | `SettingsSpecs.kt:613-617`；`FileManagerFragment.kt:110-260` | — |
| M2 | 网站配置管理 | `SiteConfigsFragment`（JS/图片/夜间/UA 预设/自定义 UA/DoH） | 已实现 | `:601-605`；`SiteConfigsFragment.kt:292-361` | — |
| M3 | 网站密码（自动保存） | 无，靠系统密码管理器 | 裁剪 | `README.md:27`；TECH-PLAN §1.2 | — |
| M4 | 磁力种子引擎 | 无 | 裁剪 | TECH-PLAN §1.2 | — |
| M5 | 秘密空间 | 无 | 裁剪 | TECH-PLAN §1.2 | — |
| M6 | 清除数据（多选） | `ClearDataDialog` 7 项 | 已实现 | `:623-630`；`ClearDataDialog.kt:141-147` | — |
| M7 | 网页翻译接口 | `AiFragment`（OpenAI 兼容供应商） | **部分** | `:606-610` | P2 |
| M8 | 自定义 UA 管理 | `UaFragment`（8 预设 + 自定义 + 按站点） | 已实现 | `SettingsFragment.kt:302`；`UaFragment.kt` | — |
| M9 | 强制页面缩放 | 已搬到「外观/手势」页（`web.page_zoom`） | 已实现（位置不同） | `SettingsSpecs.kt:247-252` | — |
| M10 | 语言切换 | 只有「界面语言」展示行 + toast「仅内置简体中文」 | 未实现 | `:582-587`；`SettingsSurface.kt:30-34` | P2 |
| M11 | 开发者模式 / 日志级别 | `DevFragment`：开发者模式、日志级别、网页请求日志、运行日志 | 已实现（日志级别只作显示过滤，见 APP-P2-06） | `:588-595`；`DevFragment.kt:46-99` | — |

### 2.8 关于与帮助（原版 8 项，`docs/refs/10`）

| # | 原版项 | olfact | 状态 | 证据 | 优先级 |
|---|---|---|---|---|---|
| G1 | 当前版本 + 更新日志 | `当前版本：x.y.z` → `UpdateLogFragment` | 已实现 | `AboutFragment.kt:67`；`UpdateLogFragment.kt` | — |
| G2 | 检查更新 | GitHub Releases API | 已实现 | `:70-88`；`UpdateChecker.kt:53` | — |
| G3 | 自动检查更新 | `about.auto_update`（22h 节流） | 已实现 | `:77-83`；`UpdateChecker.kt:60-79` | — |
| G4 | 新版地址 | `about.update_url` → 发布页 | 已实现 | `:89`；`UpdateLogFragment.kt:83` | — |
| G5 | 开源地址 | GitHub 仓库 | 已实现 | `:95` | — |
| G6 | 使用协议 | `ProtocolFragment("terms")` | 已实现 | `:96` | — |
| G7 | 隐私政策 | `ProtocolFragment("privacy")` | 已实现 | `:97` | — |
| G8 | 使用帮助 / 新手引导 | `HelpFragment`（新手引导/使用说明/常见问题 + 搜索） | 已实现 | `:104`；`HelpFragment.kt:118-146` | — |
| G9 | 关于我们 / 联系方式 | 无「关于我们」页，无联系方式；只有构建信息 | **部分** | `:121-134`（`note("minSdk 24 · targetSdk 37 · 仅内置简体中文")`） | P2 |

### 2.9 数据备份 / WebDAV（原版 9 项，`docs/refs/12/14`）

| # | 原版项 | olfact | 状态 | 证据 | 优先级 |
|---|---|---|---|---|---|
| K1 | 备份到本地 | 导出 ZIP（SAF 另存） | 已实现 | `BackupFragment.kt:98`；`AppBackup.kt:292` | — |
| K2 | 从本地恢复 | 选择 ZIP / 最近本地备份 / 恢复前快照 | 已实现 | `:101-118`；`AppBackup.kt:354-382` | — |
| K3 | WebDAV 服务器 / 账号 / 密码 | 3 行输入；密码 Keystore 加密 | 已实现 | `:136-159`；`AppBackup.kt:539-572` | — |
| K4 | 备份文件标识 | `backup.ident` | 已实现 | `:160-181`；`AppBackup.kt:126` | — |
| K5 | 测试连接 | `testRemote()` | 已实现 | `:182-184`；`AppBackup.kt:352` | — |
| K6 | 从 WebDAV 恢复最近备份 | 已实现 | 已实现 | `:185-187`；`AppBackup.kt:342` | — |
| K7 | 自动备份间隔（永不/12h/每天/每周） | `backup.auto` four 档 | 已实现 | `:195-217`；`AppBackup.kt:154-167` | — |
| K8 | WebDav 使用说明 | `WebDavHelpFragment` | 已实现 | `:188-190` | — |
| K9 | **备份内容完整性**（原版备份「小程序规则、书签、收藏、历史记录、网页插件等」） | 只覆盖 settings/bookmarks/history/favorites/scripts/subscriptions/whitelist | **部分** | `BackupModels.kt:60-72`；`AppBackup.kt:113-121`（详见 §4） | **P1** |

### 2.10 主菜单 15 格（`docs/refs/09`）

| 格 | 原版 | olfact rc35 | 状态 | 证据 |
|---|---|---|---|---|
| 1 | 加书签 | 同（先按 URL 判重更新） | 已实现 | `MainMenuSheet.kt:137`；`BookmarkStore.kt:103` |
| 2 | 书签 | 同 | 已实现 | `:138` |
| 3 | 历史 | 同 | 已实现 | `:139` |
| 4 | 下载 | 同 | 已实现 | `:140` |
| 5 | 插件 | 脚本管理 | 已实现 | `:141` |
| 6 | 悬浮嗅探 | 嗅探结果面板（非悬浮窗） | **部分** | `:143` |
| 7 | UA标识 | Via 式 UA 切换面板 | 已实现 | `:145-147` |
| 8 | 网络日志 | 网页请求日志（`NetworkLogFragment`） | 已实现 | `:149-151` |
| 9 | 刷新 | 同 | 已实现 | `:152` |
| 10 | 工具箱 | 扫一扫/二维码/运行日志 | **部分** | `:153`；`ToolsFragment.kt:112-124` |
| 11 | 无痕模式 | 同（标签级无痕） | 已实现 | `:155` |
| 12 | 阅读模式 | `ReaderActivity`（Readability） | 已实现 | `:158-166` |
| 13 | 全屏 | 同 | 已实现 | `:167` |
| 14 | 夜间模式 | 同 | 已实现 | `:168` |
| 15 | 网站配置 | `SiteConfigsFragment` | 已实现 | `:171-173` |
| 底 | 退出 / 收起 / 设置 | 同 | 已实现 | `:112-118` |

### 2.11 首页 / 底栏 / 列表壳

| # | 原版 | olfact | 状态 | 证据 |
|---|---|---|---|---|
| H1 | 首页 5 圆格（书签/下载/历史/设置/小程序） | 4 内置 + 自定义快捷方式 + 「添加」格（5 列流式） | **部分**（第 5 格语义替换为「添加」） | `HomeFragment.kt:346-472` |
| H2 | 自定义快捷方式（新增/编辑/删除、图标地址、颜色、统计/诗词样式） | 全支持，最多 `MAX_CUSTOM` | 已实现 | `HomeFragment.kt:374-415,646-671`；`HomeShortcutStore.kt` |
| H3 | 统计卡（收藏书签/文件下载/网页插件） | 同结构三行 | 已实现 | `HomeFragment.kt:726-769` |
| H4 | 首页壁纸卡 | 1:1 卡随壁纸模式切换 | 已实现 | `HomeFragment.kt:679-712` |
| H5 | 诗词卡（联网诗句） | 内置静态语录/自定义诗词快捷方式 | **部分** | `HomeFragment.kt:502-548` |
| H6 | 底栏 5 槽 × 4 套布局 | `BottomBarSlots` 4 变体 + 5 槽 | 已实现 | `BottomBarSlots.kt:38-66` |
| H7 | 底栏长按（回到主页/复制链接/分享/二维码/粘贴前往） | 同 + 「本站加密 DNS/本站直连」「翻译选中」 | 已实现 | `MainMenuSheet.kt:176-219`；`MainActivity.kt:372-385` |
| H8 | 标签数 → 多窗口覆盖层（清空/新增/完成/恢复上次） | 同 + 2 种标签栏样式 | 已实现 | `TabsFragment.kt:86-124` |
| H9 | 书签/历史/下载/收藏 列表壳 | 4 个列表 + 搜索/多选/排序/清空 | 已实现 | `BookmarksFragment.kt`、`HistoryFragment.kt`、`DownloadListFragment.kt`、`FavoritesFragment.kt` |
| H10 | 文件管理（内置文件浏览器） | 目录浏览 / 打开 / 分享 / 重命名 / 删除 / 复制路径 / 解压 ZIP | 已实现 | `FileManagerFragment.kt:110-260` |
| H11 | 扫一扫 + 当前页二维码 | CameraX + ZXing / `QrShareFragment` | 已实现 | `ScanActivity.kt`、`QrShareFragment.kt` |
| H12 | 桌面搜索小部件 | `SearchWidgetProvider` + `widget_search` | 已实现（静态通过/待真机） | `SearchWidgetProvider.kt`；`AndroidManifest.xml:243-251` |

---

## 3. 死键与假入口（rc35 实测）

用脚本对 104 个 `SettingsKey` 逐个统计「定义文件之外的生产消费者」（脚本：
`.audit/olfact-full-20261221/tools/keymap.py`，结果 `keymap.json`）：

| 键 | 定义 | 状态 | 结论 |
|---|---|---|---|
| `more.notify`（`K.NOTIFY`） | `AppSettings.kt:162` | **0 消费者** | 唯一同名常量 `NOTIFY` 属于 `DownloadKeys`（`dl.notify`），下载通知走的是后者；本键是纯死键 |
| `ad.count_day` | `AppSettings.kt:114` | **0 消费者** | 拦截计数真实数据在 `BlockStats`，此键自 rc28 起无用 |

其余 102 个键均有至少一处生产消费者；其中 31 个键的唯一消费者是设置页/播放器门面
（`SettingsSpecs` / `PlayerSettings`），已逐条人工复核其二级调用（例如 `player.*` 8 个键
经 `PlayerSettings.buildOptions` → `PlaybackIntents` → `VideoPlayerActivity` 全部落地，
`ui.tab_style` → `TabsFragment.kt:92` 生效）。

**零调用模块（假入口）**：

| 能力 | 位置 | 现状 |
|---|---|---|
| Room 单库（3 表 / 3 DAO） | `core/storage/db/{Entities,Daos,OlfactDatabase}.kt`；`Core.kt:34` | `Core.database` 从未被访问；书签/历史/下载的真实持久化是 `JsonStore`（SharedPreferences JSON） |

**键重复定义（易漂移，非缺陷但应清理）**：`K.HOME_WALLPAPER`/`HOME_WALLPAPER_PATH`/`HOME_ICON_COLOR`/
`AUTO_UPDATE`/`UPDATE_URL`/`UPDATE_CHECK_AT`/`PROTOCOL_AGREED`/`BACKUP_IDENT` 在
`AppSettings.K` 与 `HomeKeys.HomeK` 各定义一份（同名字 → 同一存储，靠 `SettingsKey` 按 name 存取，
所以行为正确），但类型/默认值一旦改动就会分叉。

---

## 4. 备份 / 恢复覆盖矩阵

`BackupData`（`BackupModels.kt:60-72`，`VERSION=4`）实际只含 7 个数据段。

| 数据 | 落盘位置 | 在备份里 | 影响 |
|---|---|---|---|
| 设置（含壁纸模式/图标色/UA/下载/AI 开关/拦截开关/DoH 规则） | DataStore `olfact_settings` | ✅ `settings: Map<String,String>` | — |
| 书签 | SP `olfact_data/bookmarks` | ✅ | — |
| 历史 | SP `olfact_data/history` | ✅（按 url 去重） | — |
| 收藏（媒体） | SP `olfact_data/favorites` | ✅ | — |
| 脚本（元数据 + 脚本体） | `files/userscripts/` | ✅ | — |
| 广告订阅配置 / 白名单 | `files/adblock/subscriptions.json`、`whitelist.json` | ✅（规则文本不备份，按设计） | — |
| **首页自定义快捷方式** | `files/home_shortcuts.json` | ❌ | **换机/恢复后全部丢失**，且无导出入口 |
| **手动网址过滤规则** | `files/adblock/manual_filters.json` | ❌ | 手工规则丢失（订阅可重下，手工不可重建） |
| **网页元素拦截规则** | `files/adblock/cosmetic_rules.json` | ❌ | 同上 |
| **网站配置（按域名 JS/图片/夜间/UA/DoH）** | 独立 DataStore `olfact_sites` | ❌ | 逐站点手工配置丢失 |
| AI 供应商（baseUrl/model/当前选择/密钥） | `files/ai/providers.json` + SecretBox | ❌ | 需全部重配（密钥不可迁移属合理，但名字/模型应可导） |
| 播放续播断点/倍速 | SP `player_prefs`（`PlayerPrefs.kt:13`） | ❌ | 续播全部失效（可接受） |
| 自定义壁纸图片、壁纸路径 | `files/wallpapers/` + `ui.home_wallpaper_path` | 路径 ✅ / 图片 ❌ | 恢复后路径指向不存在的文件 → 首页静默回到默认插画（`HomeFragment.kt:698-705` 有兜底，不崩） |
| WebDAV 密码 | DataStore（Keystore 密文） | ❌（`AppBackup.kt:411-420` 显式排除） | **新设备恢复后密码为空**，但 `backup.auto` 会被还原 → 定时备份每次都失败（见 APP-P1-03） |
| 下载队列 / 拦截计数 / 运行日志 | `files/download/queue.json`、`stats.json`、内存 | ❌ | 可接受 |

---

## 5. 持久化层的真实形态（与文档不符）

| 文档声称 | 实际 |
|---|---|
| `README.md:42` / `TECH-PLAN §7`「Room 单库（书签/历史/下载）+ DataStore（设置）」 | Room 建了库、表、DAO，但**没有任何调用点**；三类数据实际是 SharedPreferences 里的整表 JSON（`JsonStore`），设置为 DataStore，站点配置为第二个 DataStore，其余为散落 JSON 文件 |

影响：体积（Room runtime + 注解处理器）、构建时间、以及「改表要写 Migration」的约束落在一个空库上。
真实持久化的代价是**整表重写**（1000 条历史约 100 KB 每次序列化）与**无事务**。

---

## 6. 问题清单

### P0

#### APP-P0-01 网络安全配置在 `base-config` 信任随仓库分发的代理 CA（私钥已进 Git）

- **位置**：`app/src/main/res/xml/network_security_config.xml:5-13`；
  `app/src/main/res/raw/proxy_ca.der`；`native/doh-proxy/certs/{ca.crt,ca.der,ca.key}`；
  `Native/doh-proxy` 说明见 `docs/audit/2026-12-18-linuxdo-acceleration.md:57-62`。
- **现状**：`<base-config>` 的 `trust-anchors` 同时信任 `system` 与 `@raw/proxy_ca`。也就是说，
  **本应用对任意 HTTPS 站点都接受由该 CA 签发的证书**。而该 CA 的私钥
  （`native/doh-proxy/certs/ca.key`，ECDSA P-256，241 B）**已被 git 跟踪**并编译进
  `libdoh_proxy.so`（`git ls-files` 可证）。
- **原版行为**：不内嵌任何 CA，HTTPS 只信任系统根；MITM 需用户手动装证书。
- **影响**：任何拿到 APK（公开 Release）的人都能提取该 CA 私钥，进而对**任意域名**签发证书；
  配合 Wi-Fi/DNS 劫持即可解密本应用内全部 HTTPS 流量（含网银、邮箱、登录）。设计意图是
  「只让本地回环代理为 linux.do 等少数域名签叶子证书」，但信任范围写成了全局。
- **修复**：
  1. 把代理 CA 从 `base-config` 移到只覆盖被加速域名的 `<domain-config>`：
     ```xml
     <base-config cleartextTrafficPermitted="true">
       <trust-anchors><certificates src="system" /></trust-anchors>
     </base-config>
     <domain-config>
       <domain includeSubdomains="true">linux.do</domain>
       <domain includeSubdomains="true">ldstatic.com</domain>
       <domain includeSubdomains="true">challenges.cloudflare.com</domain>
       <trust-anchors>
         <certificates src="system" />
         <certificates src="@raw/proxy_ca" />
       </trust-anchors>
     </domain-config>
     ```
  2. `ca.key` 不再入库（改由 CI 生成并只注入构建，或改为每次安装生成）；
     至少在 `certs/README` 与 `docs` 里标注「该私钥等同公开值，不得作为信任边界」。
  3. 增加一条 lint/自检：NSConfig 中除 `base-config` 外不得出现非 system trust-anchor。
- **验收**：用 `proxy_ca.key` 为 `example.com` 签一张叶子证书并本地起 TLS → 应用内访问报证书错误；
  访问 `https://linux.do` 仍走加速且不报错；`git ls-files | grep ca.key` 为空（或 CI 侧生成）。

### P1

#### APP-P1-01 备份不覆盖 4 类「用户手工积累」数据

- **位置**：`core/backup/BackupModels.kt:60-72`（`BackupData` 7 段）；
  `app/data/AppBackup.kt:113-121`（providers 装配）；
  缺失源：`app/data/HomeShortcutStore.kt:20`（`home_shortcuts.json`）、
  `core/adblock/ManualFilterStore.kt:126`、`core/adblock/CosmeticRuleStore.kt:156`、
  `web/browser/SiteConfigStore.kt:16`（独立 DataStore `olfact_sites`）。
- **现状**：备份/恢复只搬 settings/bookmarks/history/favorites/scripts/subscriptions/whitelist。
- **原版行为**：WebDav 备份明确包含「小程序规则、书签、收藏、历史记录、网页插件等」
  （DEX：`WebDav功能可以用来备份小程序规则、书签、收藏、历史记录、网页插件等内容`）。
- **影响**：换机或「清除数据后恢复」时，首页自定义快捷方式、手动网址过滤、元素隐藏规则、
  按域名网站配置**全部静默消失**，且这四类都无法从订阅/云端重建；用户会以为「恢复成功」。
- **修复**：`BackupManifest.VERSION` 升到 5，`BackupData` 增
  `shortcuts: List<HomeShortcut>`、`manualFilters: List<String>`、
  `cosmeticRules: ...`、`siteConfigs: List<SiteConfig>`、`aiProviders: List<AiProviderMeta>`（**不含密钥**）；
  `AppBackup.install` 注册对应 `ListSection`；旧 v4 包按空段读取（向后兼容）。
  恢复时对四类做「合并而非覆盖」，并在恢复结果里显示每段 added/updated/skipped。
- **验收**：配置 2 个快捷方式 + 3 条手动 URL 规则 + 2 条元素规则 + 1 个站点配置 → 导出 ZIP →
  清除数据 → 导入 → 四类逐项回来；`BackupData.isEmpty` 对空数据仍为 true；v4 旧包仍能导入。

#### APP-P1-02 「恢复默认设置」清空整个 DataStore，越过「设置项」边界

- **位置**：`app/ui/settings/SettingsSpecs.kt:126-155`（对话框文案与 `AppSettings.reset()`）；
  `app/data/AppSettings.kt:213`；`core/storage/Settings.kt:207-209`（`reset()` → `prefs.clear()`）。
- **现状**：`reset()` 对所有 key 做 `prefs.clear()`，被一起清掉的包括：
  `backup.webdav_pass`（Keystore 密文）、`backup.webdav_url/user`、`backup.auto`、
  `dl.transfer_tree_uri`（SAF 持久化授权 URI，**未 releasePersistableUriPermission**）、
  `more.protocol_agreed`（下次冷启动重新弹协议门禁）、
  `script.list_order`、`reader.font_size/theme`、`more.tts_speed`、`about.notified_version`。
  对话框只写「所有设置项将回到初始值，书签、历史、脚本与下载不受影响」。
- **原版行为**：原版「恢复默认」在设置页里只复位可枚举的设置项，不动账号/授权类凭据。
- **影响**：① WebDAV 凭据与自动备份排程一起消失 → 用户以为备份还在跑，实际从下次起再也不备份；
  ② SAF 目录授权被丢弃且未释放 → 后续「转存公开目录」写失败；③ 无端重新弹首启协议，容易被误判为
  「应用被重置/数据丢了」。
- **修复**：在 `SettingsRepository` 增加 `resetExcept(keep: Set<String>)`，
  保留 `backup.webdav_*`、`backup.auto`、`backup.ident`、`dl.transfer_tree_uri`、
  `more.protocol_agreed`、`script.list_order`、`reader.*`、`more.tts_speed`；
  如需清凭据，单独提供「清除 WebDAV 凭据」动作并在执行前 `releasePersistableUriPermission(treeUri)`。
  同步把对话框文案改成逐项列出会被复位的内容。
- **验收**：配置 WebDAV + 选转存目录 → 「恢复默认设置」→ 夜间/字号/下载线程回到默认；
  WebDAV 地址/账号/密码与 `backup.auto` 保持；转存目录仍可用；重启后不再弹协议；
  `dumpsys uri_grants` 无悬挂授权。

#### APP-P1-03 恢复后 WebDAV 密码必然为空，但自动备份仍被还原为开启

- **位置**：`app/data/AppBackup.kt:411-420`（导出/导入都排除密码）；
  `:154-167`（`syncSchedule` 只看 `BACKUP_AUTO` 与 URL）；
  `BackupFragment.kt:195-217`。
- **现状**：密码永不随备份迁移（正确的安全选择），但 `backup.auto` 与 `backup.webdav_url/user`
  会被 `importMap` 还原。新设备上密码为空 → `runCatching` 里失败，只在「备份状态」里留一条
  `lastError`。
- **原版行为**：原版 WebDav 在新设备上需要重新填密码，但**自动备份开关是本地设置**，不会随备份回来。
- **影响**：用户恢复后看到「自动备份：每 12 小时」以为已生效，实际每次都失败，且失败只显示在
  备份页的一行状态里（通知/首页均无提示）。
- **修复**：`SettingsSectionImpl.importSettings` 在导入后检查
  「`BACKUP_AUTO != off` 且 `BACKUP_WEBDAV_URL` 非空且密码为空」→ 自动把 `BACKUP_AUTO` 置 `off`
  并在恢复结果里加一条 `MergeReport("backup", skipped=1)` 说明「WebDAV 密码需重新输入，
  已暂停自动备份」；`syncSchedule` 在 URL 有值但密码为空时直接不排程并记录原因。
- **验收**：在设备 A 配好自动备份并导出；设备 B 导入 → 自动备份为「永不」，恢复结果里出现
  「WebDAV 密码需重新输入」提示；填入密码并重开自动备份后按间隔正常跑。

#### APP-P1-04 首启协议摘要与真实权限/行为不一致

- **位置**：`app/ui/tools/ProtocolGate.kt:165-177`（`AGREEMENT` 第 5 条
  「相机权限仅用于扫码，**不申请网页定位权限**」）。
- **现状**：应用已声明并在「允许网页获取位置」开启时申请
  `ACCESS_FINE_LOCATION`/`ACCESS_COARSE_LOCATION`（`AndroidManifest.xml:11-13`、
  `SettingsPageFragment.kt:369-388`），另外还使用麦克风（WebRTC）、通知、DLNA 多播；
  协议摘要既说「不申请定位」，也未列麦克风/通知/多播。rc32 已把完整协议页（`ProtocolFragment`）
  补齐，但门禁摘要没同步。
- **原版行为**：原版首启协议与隐私政策逐项列出权限用途（DEX 隐私政策里有「位置权限/相机/麦克风/
  通知/网络状态/加速度传感器」清单）。
- **影响**：合规文本与实际行为相反，属用户可见的错误承诺；一旦被对照就是信任问题。
- **修复**：把 `AGREEMENT` 改成与 `ProtocolFragment("privacy")` 同一份权限清单来源（抽成常量），
  第 5 条改为「相机仅用于扫码；开启「允许网页获取位置」后会申请定位权限；默认关闭 WebRTC，
  开启后才会申请摄像头/麦克风；通知权限仅用于下载进度与播放保活」。
- **验收**：门禁文案与 `ProtocolFragment` 的权限段逐条一致（可用单测断言两处引用同一常量）；
  文案里不再出现「不申请定位」。

### P2

#### APP-P2-01 两个死设置键（`more.notify`、`ad.count_day`）

- **位置**：`app/data/AppSettings.kt:162`、`:114`。
- **现状**：全仓零消费者（脚本统计，见 §3）。`more.notify` 与 `DownloadKeys.NOTIFY` 同名，
  容易被误读成「通知总开关」，实际不生效；`ad.count_day` 自 rc28 起被 `BlockStats` 取代。
- **原版行为**：原版没有「通知总开关」设置项，也没有「拦截计数的日期键」。
- **影响**：死键会让下一位维护者以为通知/计数有第二套通路；本轮之前它们曾被算进「已接线」。
- **修复**：删除两个键（`ad.count_day` 直接删；`more.notify` 若要保留语义，就在「更多设置 → 通用」
  加一行「通知」读取 `POST_NOTIFICATIONS` 授权状态并跳系统设置）；同时在
  `AppSettings` 顶部加注释说明「通知开关只有 `dl.notify`」。
- **验收**：`keymap.py` 输出无 0 消费者键；`grep -r "more.notify\|ad.count_day" 无命中`。

#### APP-P2-02 Room 三表零调用，真实持久化是 SharedPreferences 整表 JSON

- **位置**：`core/storage/db/{Entities,Daos,OlfactDatabase}.kt`、`core/Core.kt:34`；
  真实实现：`app/data/Json.kt`（`JsonStore`/`JsonPersist`）、`app/data/BookmarkStore.kt:165-185,364-366`。
- **现状**：`Core.database` 从未被访问；`BookmarkDao/HistoryDao/DownloadDao` 无调用方。
- **原版行为**：原版用 LitePal/SQLite 存书签/历史，支持索引与增量更新。
- **影响**：多带一套 Room（体积 + 构建时间）；真实存储无 schema、无事务、每次改动整表序列化
  （1000 条历史约 100 KB）；README/CHANGELOG 与实现不一致，会误导后续审计与迁移设计。
- **修复**：二选一并同步文档——① 删 `core/storage/db` 与 Room 依赖；② 把三张表迁到 Room
  （书签/历史一次性迁移 + 保留 JSON 导入以兼容旧备份）。短期建议①并把 `README.md:42`
  的「Room 单库」改成「DataStore + JSON 表」，避免继续维护死代码。
- **验收**：`grep -r "OlfactDatabase\|BookmarkDao"` 只剩单一实现路径；README 与实现一致；
  APK 体积较当前减少（若选①）。

#### APP-P2-03 「搜索引擎切换条」被加到网页容器顶部而不是地址条上方

- **位置**：`app/ui/browser/BrowserFragment.kt:467-478`。
- **现状**：`LinearLayout(...).apply { ... container.addView(this, ...); (layoutParams as? FrameLayout.LayoutParams)?.gravity = Gravity.BOTTOM }`
  ——`layoutParams` 在 `addView` 之后才被赋值，apply 块里读到的仍是 `null`，所以
  `gravity = BOTTOM` **从未执行**；`surfaceContainer` 是 `FrameLayout`，默认 `TOP|START`，
  chip 行会贴在**网页区顶部**（压住页面），而设计意图是「地址条上方」。
- **原版行为**：原版切换条贴在地址栏上方、随地址栏一起显隐。
- **影响**：打开该开关后每次聚焦地址栏都会在页面顶部盖一条 chip，遮挡网页且触控区域被占。
- **修复**：改成先构造 `FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)` 并设
  `gravity = Gravity.BOTTOM`，再 `container.addView(row, lp)`；或把它挂到 `b.addressBar` 的父容器
  而不是 `surfaceContainer`。
- **验收**：开启「搜索引擎切换条」→ 点胶囊 → chip 行出现在地址条正上方、不覆盖网页；
  收起地址条后同时消失；屏幕旋转后位置不变。

#### APP-P2-04 「字体缩放」只作用于 MainActivity

- **位置**：`app/MainActivity.kt:58-67`（只有 MainActivity 覆写 `attachBaseContext`）。
- **现状**：`ui.font_scale` 生效于主界面；`ReaderActivity`、`ImageViewerActivity`、
  `SourceViewActivity`、`NetworkLogActivity`、`ScanActivity` 与播放器 Activity 仍用系统字体比例。
- **原版行为**：「字体大小」是全局设置，所有页面（含阅读模式/播放器控制条）同步。
- **影响**：设 120% 后进阅读模式/播放器/图片查看，字号突然变小，观感不一致。
- **修复**：把 `attachBaseContext` 的缩放逻辑抽成 `FontScale.wrap(base)`，在上述 6 个 Activity
  （以及 `ThemeOlfactPlayer` 生效的页面）统一调用；Reader 自己的字号设置在其之上叠加。
- **验收**：设 120% → 首页、设置页、阅读模式、播放器控制条、源码页字体同步放大；
  90% 同理；`ReaderActivity` 内调字号仍可独立变化。

#### APP-P2-05 分享只支持 `text/plain`，不支持图片/媒体 stream

- **位置**：`app/src/main/AndroidManifest.xml:139-145`（只有 `SEND text/plain`）；
  `app/MainActivity.kt:571-574`（`ACTION_SEND` 只读 `EXTRA_TEXT`）。
- **现状**：从相册/文件管理器「分享图片给浏览器」时本应用不出现在候选里；即使被显式调用也
  只处理文本。
- **原版行为**：原版可接收图片/媒体分享并打开或下载（`SEND image/*`、`SEND video/*`）。
- **影响**：`docs/audit/2026-12-19-parity-matrix.md` 的 P2-14 自 rc28 起一直未收口。
  用户从系统相册分享到浏览器（常见于「用浏览器打开这张图/这个视频」）不可用。
- **修复**：manifest 增 `SEND image/*`、`SEND video/*` 过滤器；`handleIntent` 增
  `EXTRA_STREAM` 分支：把 `content://` 拷到 `cacheDir/share/`，`file://`/`http(s)` 直接开，
  本地媒体用 `ImageViewerActivity` 或内置播放器打开；`ClipData` 多图时逐张入列表。
- **验收**：相册选 1 张图「分享 → 嗅觉浏览器」→ 应用内以图片查看器打开；分享 2 张图可左右切换；
  分享一个视频文件能进播放器；`text/plain` 行为不变。

#### APP-P2-06 「日志级别」只影响日志页默认过滤，不控制采集

- **位置**：`app/ui/settings/pages/DevFragment.kt:78-90`；`app/ui/settings/SettingsSurface.kt:14-27`；
  `app/ui/settings/pages/LogFragment.kt:50`；`app/data/AppLog.kt`（无级别过滤）。
- **现状**：`K.LOG_LEVEL` 仅作为日志页初始过滤阈值；`AppLog.d/i/w/e` 一律入环形缓冲。
- **原版行为**：原版日志级别控制写入量（debug 才写详细日志）。
- **影响**：设「仅错误」后仍会记录全部 300 条，`AppLog` 缓冲被 DEBUG 占满，错误反而被挤出。
- **修复**：`AppLog.log` 增加一个 `@Volatile var threshold`（由 `K.LOG_LEVEL` 更新），低于阈值的
  直接丢弃；日志页过滤仍然保留。
- **验收**：设「仅错误」→ 触发若干 info 日志后 `AppLog.all()` 只剩 warn/error；改回「全部」后
  新日志恢复；环形缓冲不再被 debug 挤占。

#### APP-P2-07 设置首页搜索命中子页项但不定位

- **位置**：`app/ui/settings/SettingsFragment.kt:172-176,239-250`。
- **现状**：搜索命中子页里的设置项时，入口行副标题显示「包含：xxx」，点击进入子页后是从顶部开始，
  不会滚动/高亮到该项。
- **原版行为**：原版没有设置搜索（这是 olfact 新增能力）。
- **影响**：设置项多（子页最长 16 行）时，用户被「包含：xx」带到页首仍需自己找，属新增功能的
  半成品体验。
- **修复**：给 `SettingsPageFragment` 增加 `ARG_HIGHLIGHT: String`，`onViewCreated` 渲染后
  `scrollTo` 命中行并做一次 300ms 高亮底色；`SettingsFragment` 跳转时带上命中的行标题。
- **验收**：搜「片头秒数」→ 点「嗅探和播放器」→ 该行居中显示并短暂高亮。

#### APP-P2-08 设置键重复定义（`AppSettings.K` 与 `HomeKeys.HomeK`）

- **位置**：`app/data/AppSettings.kt:30-32,167,170-175` 与 `app/data/HomeKeys.kt:20-35`。
- **现状**：8 个同名键在两处各定义一次（`ui.home_wallpaper`、`ui.home_wallpaper_path`、
  `ui.home_icon_color`、`about.auto_update`、`about.update_url`、`about.check_at`、
  `more.protocol_agreed`、`backup.ident`）。因为 `SettingsKey` 按 name 存取，当前行为正确。
- **原版行为**：不适用。
- **影响**：默认值/类型一旦只改一处就会分叉（例如 `HOME_ICON_COLOR` 注释里一处写
  `light / dark`、另一处写 `#RRGGBB`），且容易误判「有两个壁纸设置」。
- **修复**：删掉 `HomeKeys.kt`，全部改用 `K.*`（该文件注释里本来就写着「等 A 组加进来后可以删掉」）；
  或反过来把 `AppSettings` 的 8 项改成引用 `HomeK`。
- **验收**：全仓只剩一处定义；`grep -c "ui.home_wallpaper"` == 1；单测通过。

#### APP-P2-09 `FileProvider` 暴露范围大于实际需要

- **位置**：`app/src/main/res/xml/file_paths.xml:4-8`。
- **现状**：`<external-path name="public_downloads" path="Download/" />`（整个公共下载目录）与
  `<cache-path name="cache" path="." />`（整个 cache 目录）都可被本应用构造 content URI 并授权给外部应用。
- **原版行为**：原版用 `provider_paths` 只映射自己的下载目录。
- **影响**：Provider 未导出、只能由本应用授权，风险有限；但一旦分享逻辑被注入/误用，
  可授权范围是整个 `/sdcard/Download`，会读到其它应用的文件。
- **修复**：`public_downloads` 收窄到 `Download/olfact/`（系统 `DownloadManager` 落盘路径可控时
  改为 `external-files-path`）；`cache` 收窄到 `share/` 与 `backup-work/` 两个子目录。
- **验收**：`content://…/public_downloads/` 只能取到 `Download/olfact/` 下的文件；
  下载完成「打开/分享」仍可用；备份导入导出仍可用。

#### APP-P2-10 首次启动协议弹窗未在 Activity 销毁时收尾

- **位置**：`app/ui/tools/ProtocolGate.kt:118-149`（`dialogRef` 只在两个按钮里 dismiss，无 `onDestroy` 清理）。
- **现状**：门禁 `Dialog` 持有 Activity；若 Activity 在弹窗显示期间被销毁（进程回收、任务被划掉），
  没有 dismiss 路径，真机上会出现 `WindowLeaked` 日志（不崩溃）。
- **原版行为**：不适用（原版是 Activity 页面而不是 Dialog）。
- **影响**：日志噪音 + 极端情况下窗口泄漏；也缺少「已弹过」的标记，配置变更（如切深色）后可能重弹。
- **修复**：把门禁改成 `DialogFragment` 或用 `activity.lifecycle` 观察者在 `ON_DESTROY` 时 dismiss；
  用 `savedInstanceState`/进程内标记避免配置变更重复弹。
- **验收**：显示门禁时旋转/切深色不重复弹、不泄漏；按返回仍能退出应用。

---

## 7. 已修 / 已过时（不要重复报）

| 上轮编号 | 上轮问题 | rc35 状态 | 证据 |
|---|---|---|---|
| P0-1 | 网页下载无确认、文件名不可改 | **已修** | `WebDownloadConfirm.kt`；`dl.no_confirm` 开关 |
| P0-2 | 图片长按缺 4 项 | **已修** | `LongPressSheet.kt`（全屏查看/看图/元素拦截/URL 过滤） |
| P0-3 | `sniff.tip` 死键、无嗅探提示 | **已修** | `SnifferTip.kt:34,109` |
| P0-4 | 播放页无上一个/下一个/列表/竖屏全屏 | **已修** | `PlaybackQueue`、`PlayerFragment.kt` |
| P0-5 | 外部下载器/播放器零入口 | **已修** | `DownloaderChooserFragment`、`PlayerChooserFragment`、`ExternalDownloaders.kt:35` |
| P0-6 | 片头片尾恒 0、按钮永不出现 | **已修** | `PlayerSettings.kt:26-33`、`PlayerControlsView.kt:326-328` |
| P1-1 | 主菜单 3 格语义替换 + 第 15 格错指 | **已修** | `MainMenuSheet.kt:143-173`（现为 15 格全真实） |
| P1-2 | 阅读模式无后端 | **已修**（rc28 W1） | `ReaderActivity.kt`、`ReaderRender.kt` |
| P1-3 | 站点配置零调用、无管理页 | **已修** | `SiteConfigsFragment.kt:292-361`、`SiteConfigStore.kt:63` |
| P1-4 | 5 个死键（返回不重载/建议来源/定位/继续播放/强制新窗口） | **已修** | 5 键均有生产消费者（§3） |
| P1-7 / P1-17 | 下载缺 M3U8 线程/自动合并/转存/安装包清理/免确认/强提示 | **已修** | `SettingsSpecs.kt:281-333` |
| P1-9 | 文件管理只有复制路径 | **已修** | `FileManagerFragment.kt:110-260`（含 ZIP 解压） |
| P1-10 | 无手动网址过滤/元素拦截管理 | **已修** | `ManualFilterStore`、`CosmeticRuleStore`、`AdBlockFragment` 子页 |
| P1-11 | 只有应用运行日志 | **已修** | `NetworkLogFragment`、`SourceViewActivity` |
| P1-14 | 关于页缺更新日志/检查更新 | **已修** | `AboutFragment.kt:67-88`、`UpdateChecker.kt` |
| P1-15 | 无桌面小部件 | **已修**（待真机） | `SearchWidgetProvider.kt`、manifest `:243-251` |
| H13 | `more.language` 死键 | **已降级为「未实现」** | 现在是有意保留的展示行 + toast（`SettingsSpecs.kt:582-587`），不再是死键，但功能仍未实现 |
| 旧 §7.1 | 21 个死键 | **19 个已接线** | 仅剩 `more.notify`、`ad.count_day`（本轮 APP-P2-01） |
| 旧 §7.2 | 「能力已写但零入口」6 处 | **5 处已接线** | 外部下载器/站点配置/按站点 UA/跳片头尾/外部播放器均已有入口；仅 Room 仍是零调用（APP-P2-02） |
| rc32 | WebRTC 默认关闭、UA 预设页、Autofill | **已修/不再重报** | `WebRtcGuard.kt`、`UaFragment.kt`、`WebBrowserSurface.withHostContext` |
| rc35 | 嗅探分类 chip 高亮、AI 总结正文抽取 | **已修/不再重报** | 见 `docs/audit/2026-12-20-rc35-device-verification.md` |

---

## 8. 未覆盖 / 需要真机或其它组

1. **全部结果均为静态代码证据**：本机未操作真机，WebView、`DownloadManager`、WorkManager、
   CameraX、Media3、AppWidget、SAF、系统密码管理器均未运行验证。
2. **桌面小部件**：manifest 里 `SearchWidgetProvider` 是 `android:exported="false"`（`AndroidManifest.xml:245`）。
   系统 `AppWidgetService` 以 system uid 投递广播通常可送达非导出 receiver，但部分 OEM 启动器依赖
   `exported=true`；**需真机确认「能否添加到桌面 + 点击是否跳首页搜索」**，未验证前不记为缺陷。
3. **屏幕方向**：MainActivity 未声明 `screenOrientation`，原版为竖屏；olfact 允许旋转（`configChanges`
   已声明），属产品选择，未计入差距。
4. **`hiker://` 深链与 `intent://`**：`handleIntent` 只接受 http(s)/WEB_SEARCH/SEND/PROCESS_TEXT，
   其它 scheme 一律 toast。原版支持 `hiker://`（规则引擎，已裁剪）与 `intent://`（未复刻）。
   `intent://` 属可复刻项，但影响面小，归入浏览器组（`audit-browser`）判定。
5. **本报告未复核**：网页渲染、嗅探、下载引擎、播放器、广告拦截引擎内部（属 `audit-browser` /
   `audit-media` 范围），只在「设置项是否有真实消费者」这一层做交叉验证。

---

## 9. 复现方式

```powershell
cd 'D:\Documents\deepseek-harness\default-workspace'
# 设置键 → 消费者映射（输出 keymap.json，并打印死键/仅 UI 引用/单消费者键）
python .audit\olfact-full-20261221\tools\keymap.py
# 原版文案核对（DEX 短串精确命中）
#   文件：.audit\olfact-parity-20261219\orig\dex_cn_strings.txt
```
