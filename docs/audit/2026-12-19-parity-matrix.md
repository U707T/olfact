# olfact 对嗅觉浏览器 6.82 全量对标矩阵（界面 / 功能 / 逻辑）

> **审计角色**：只读对标审计（`parity-audit`），不改任何源码/资源。
> **代码基线**：`main@60c0e38`（2026-12-19 02:12 起）。被并行组修改过的文件在下文标注 **(HEAD)**，行号按 `git show 60c0e38:<path>` 计；其余文件行号即当前工作树内容。
> **原版基线**：`D:\Downloads\嗅觉浏览器_6.82.apk`（versionName 6.82 / versionCode 2332 / 包名 `com.hiker.youtoo`，实际业务包 `com.example.hikerview`，4501 个类、508 个 layout、567+ 条 strings、3275 条中文 DEX 字面量）+ `docs/refs/` 19 张实机截图。
> **证据等级**：`E1` = 反编译资源/manifest/layout 直接可证；`E2` = 截图直接可证；`E3` = 源码静态阅读（未真机运行）；`E4` = 推断（已单列“不确定项”）。本机无 adb/Android SDK 完整环境，**所有 olfact 结论均为静态代码证据，未经真机验证**。
> **并行说明**：审计期间 `via-ai / home-ui / settings-ui / browser-menu / media-download` 五组正在同一工作区改代码（截至 03:05 有 45 个改动文件 + 40 个新增文件，含 `WebDownloadConfirm.kt`、`PlaybackBehaviorPrefs.kt`、`AiAssistantFragment.kt` 等未提交改动）。矩阵按 **HEAD 已提交状态**判定；对已在进行中的修复标注「本轮」，不代表最终状态。

---

## 0. 结论先行

1. **主干已对齐，长尾未对齐**：首页/底栏/多窗口/主菜单/下载列表/设置分区/播放器控制条这些“看图就能比对”的界面结构对齐度较高（矩阵 102 条中已实现 30 条，占 29.4%），但原版 6.82 的功能密度远高于当前骨架——**设置项覆盖约 55%（olfact 已接 43 项 / 原版可数 78 项）**。
2. **存在 21 个“死设置键”**：`SettingsKey` 定义了、但没有任何消费者、也没有任何界面入口（详见 §7.1）。其中 `ui.back_no_reload`、`ui.force_new_window`、`ui.continue_play`、`ui.allow_location`、`ui.suggest_source`、`ui.fullscreen_scroll`、`ui.swipe_back`、`web.page_zoom` 8 个直接对应**原版可见设置**——用户会认为“设置项被吞了”。
3. **6 处“能力已写但零入口/半实现”**（最容易被当成已完成，其中 4 处是完整实现）：`ExternalDownloaders`（11 种外部下载器，无调用方）、`SiteConfigStore`/`UaManager` 站点配置（`configFor` 零调用、UA 站点恒为 null）、播放器「跳片头/跳片尾」按钮（`PlaybackOptions.skipIntroMs` 恒 0，永远不显示）、`FallbackPlayer` 外部播放器兜底（只能自动触发）、拦截计数双轨降级字段。详见 §7.2。
4. **主菜单 15 格已有 3 格语义被替换**：`悬浮嗅探→嗅探结果`、`网络日志→运行日志`、`阅读模式→AI 总结`，第 15 格 `网站配置→网页设置`（打开全局外观设置，不是本站配置）。标签一致、行为不同，属于“看起来对标了”的陷阱。
5. **“看剧”主链仍有结构性缺口**：嗅探只认带扩展名 GET（README 已承认）、无嗅探提示、嗅探结果无时长/大小、播放页无“上一个/下一个/列表/选集/竖屏全屏”、无投屏协议、片头片尾不可配。这是原版最核心的使用场景。
6. **本轮 5 组并行改动已覆盖 4 个 P0 + 2 个 P1**：网页下载确认（`WebDownloadConfirm.kt`，P0-1）、图片长按部分项（保存图片/识别二维码，P0-2）、播放器控制条重做 + 行为设置（`PlaybackBehaviorPrefs.kt`，P0-4/P0-6）、首页视觉（P1-13）、设置页视觉（P2-12）、AI 助手会话（新增能力）。矩阵中标注「本轮」的条目建议按 §6 的验收点复核，不要重复劳动。
7. **规则引擎/小程序/磁力/迅雷/投屏协议/秘密空间等是 TECH-PLAN 明确裁剪项**（§4），本轮不算缺陷；但若用户要求“全面复刻所有功能”，需先确认这些裁剪是否仍然有效——这是本轮唯一需要用户决策的范围问题。

---

## 1. 统计

| 分区 | 条目 | 已实现 | 部分 | 未实现 | 裁剪 |
|---|---|---|---|---|---|
| 2.1 首页与启动 | 9 | 3 | 2 | 3 | 0 |
| 2.2 底栏·标签·主菜单 | 10 | 4 | 3 | 3 | 0 |
| 2.3 浏览与页面交互 | 22 | 8 | 4 | 9 | 1 |
| 2.4 嗅探与播放器 | 16 | 2 | 9 | 3 | 2 |
| 2.5 下载 | 13 | 4 | 4 | 5 | 0 |
| 2.6 广告拦截 | 7 | 3 | 1 | 2 | 1 |
| 2.7 脚本/搜索/工具 | 7 | 1 | 2 | 4 | 0 |
| 2.8 设置与数据·关于 | 15 | 2 | 8 | 3 | 0 |
| 2.9 系统集成 | 6 | 3 | 0 | 3 | 0 |
| **合计（不含 3 条 olfact 新增）** | **102** | **30** | **33** | **35** | **4** |
| 占比 | 100% | 29.4% | 32.4% | 34.3% | 3.9% |

另有：**P0 6 条 / P1 20 条 / P2 14 条**（§3）；**明确裁剪 17 组**（§4，单列不计入上表）；**不确定 11 项**（§5）。

口径：
- **已实现** = 原版行为在 olfact 有可信入口且逻辑闭环（静态代码可证）；
- **部分** = 有入口/有底层能力，但字段、流程、覆盖或反馈与原版存在可见差异；
- **未实现** = 原版有、olfact 无入口或入口是空壳/死代码；
- **裁剪** = `docs/TECH-PLAN.md §1.2` 明确去掉，且实现方在注释中留有说明；
- 主菜单里的 AI 总结/翻译、AI 供应商、DoH、明文提链、恢复默认设置等**olfact 新增**内容不计入分母。

---

## 2. 差距矩阵

### 2.1 首页与启动（9）

| # | 原版行为（证据） | olfact 现状（证据） | 状态 | 优先级 |
|---|---|---|---|---|
| A1 | 首页插画 + 空白搜索框 + 右侧扫码（E2 `07-首页.jpg`） | 插画 + 真输入框 + 扫码，`orig_home_scan`（E3 `HomeFragment.kt:75-88`） | 已实现 | — |
| A2 | 5 个圆形入口：书签/下载/历史/设置/小程序（E2） | 仅 4 个，小程序按裁剪去掉（E3 `HomeFragment.kt:252-257`） | 部分 | P2 |
| A3 | 用户可新增/编辑自定义快捷方式（图标地址、名称、网址，`item_shortcut3`/新增快捷方式 E1） | 无自定义快捷方式能力（全仓无 `快捷方式`/`shortcut` 代码） | 未实现 | P2 |
| A4 | 诗词卡联网取诗句（`PoetryService`，E1 类清单） | 内置 5 条静态语录轮换（E3 `HomeFragment.kt:53-59,116-126`） | 部分 | P2 |
| A5 | 统计卡：收藏书签/文件下载/网页插件（E2） | 三行同结构（E3 `HomeFragment.kt:289-324`）；「网页插件」= 已装脚本数 | 已实现 | P2 |
| A6 | 主页背景壁纸/主页图标颜色/壁纸管理/随机壁纸（E2 `19`） | 首页壁纸卡是静态图，无任何壁纸设置（E3 `fragment_home.xml`、`bg_home_wallpaper.xml`） | 未实现 | P1 |
| A7 | 启动恢复标签：自动/手动/不恢复（E2 `18`） | 三档齐全 + 多窗口覆盖层「恢复上次的 N 个标签」（E3 `BrowserSession.kt:158-201`、`TabsFragment.kt:105-123`） | 已实现 | — |
| A8 | 首次启动协议同意页（“欢迎使用嗅觉浏览器…同意/不同意”，E1 `activity_protocol`、DEX 文案） | 无首次启动门禁，仅设置内有协议页（E3 `AboutFragment.kt:81-83`） | 未实现 | P2 |
| A9 | 首页「最近访问」不在原版（原版是统计卡+壁纸卡） | olfact 新增最近访问 3 条（E3 `HomeFragment.kt:326-348`） | 新增 | — |

### 2.2 底栏 · 标签 · 主菜单（10）

| # | 原版行为（证据） | olfact 现状（证据） | 状态 | 优先级 |
|---|---|---|---|---|
| B1 | 底栏 5 槽 + 4 套布局（`view_stub_browser_bottom1..4`，E1/E2） | 槽位表 4 变体（pill/back/tabs_left/icon），间距按原版（E3 `BottomBarSlots.kt:49-65`、`SettingsSpecs.kt:110-118`） | 已实现 | — |
| B2 | 底部导航定制：可选“主页｜刷新”等槽位内容（E2 `19`） | 只有 4 个预设样式，无自定义槽位/顺序（E3 `BottomBarSlots.ORDERS`） | 部分 | P2 |
| B3 | 底部地址栏沉浸（E2 `19`） | 无该设置、无沉浸逻辑 | 未实现 | P2 |
| B4 | 底部上滑手势（E2 `19`） | 无手势代码；`ui.swipe_back`/`ui.fullscreen_scroll` 为死键 | 未实现 | P1 |
| B5 | 标签数 → 多窗口覆盖层（清空/新增/完成 + 恢复上次） | 覆盖层三分动作 + 恢复入口（E3 `TabsFragment.kt:36-124`） | 已实现 | — |
| B6 | 标签栏样式设置（图文卡片，E2 `19`） | 仅一种卡片样式，无设置项（E3 `fragment_tabs.xml`） | 部分 | P2 |
| B7 | 胶囊长按：回到主页/复制链接/分享链接/二维码分享/粘贴前往（E1 `initBottomBar`） | 全部实现，另加「本站启用加密 DNS/本站直连」「翻译选中文字」（E3 `MainMenuSheet.kt:176-219`） | 已实现 | — |
| B8 | 标签数长按：新建窗口/清除其它/清除全部 | 三项齐全（E3 `MainMenuSheet.kt:230-257`） | 已实现 | — |
| B9 | 主菜单 5×3 十五格 + 底部 退出/收起/设置（E1 `view_browser_menu_popup.xml`，E2 `09`） | 15 格 + 3 动作齐全，但 3 格语义替换、第 15 格换成全局网页设置（E3 **(HEAD)** `MainMenuSheet.kt:74-105`） | 部分 | P1 |
| B10 | 主菜单/弹层背景高斯模糊（E2 `08b`） | 无模糊材质，纯色遮罩（E3 `core/uikit/Sheet.kt`） | 未实现 | P2 |

### 2.3 浏览与页面交互（22）

| # | 原版行为（证据） | olfact 现状（证据） | 状态 | 优先级 |
|---|---|---|---|---|
| C1 | 默认浏览器接管（http/https + WEB_SEARCH + SEND + PROCESS_TEXT + APP_BROWSER，`RoleManager`） | 四组 filter + 角色申请齐全（E3 `AndroidManifest.xml:53-101`、`MainActivity.kt:555-585`） | 已实现 | — |
| C2 | 地址栏输入、搜索、文本提链（N3） | `LinkExtractor` + `UrlSuggestPopup`（搜索/历史/链接/剪贴板四类候选）（E3 `LinkExtractor.kt:1-172`、`UrlSuggestPopup.kt`） | 已实现 | — |
| C3 | 页内查找（查找条、上下、计数） | 完整（E3 `BrowserFragment.kt:669-735`） | 已实现 | — |
| C4 | 长按菜单 7 项：全屏查看/保存图片/看图模式/复制链接/识别二维码/拦截网页元素/拦截过滤网址（E2 `02`） | 链接菜单：新标签/复制/下载/书签/分享/AI/查找/刷新；图片菜单本轮才补「保存图片/识别二维码」，缺 全屏查看/看图模式/拦截网页元素/拦截过滤网址（E3 **(HEAD)** `LongPressSheet.kt:150-207`） | 部分 | P0（本轮） |
| C5 | 网页视频全屏（custom view） | 进入/退出 + 返回键 + 系统栏恢复（E3 `MainActivity.kt:196-287`、`BrowserChromeClient.kt:204-218`） | 已实现 | — |
| C6 | 无图/夜间网页/桌面 UA/自定义 UA/字号/JS 开关（E2 `19`） | 六项均在 `BrowserConfig` 生效（E3 `WebBrowserSurface.kt:335-358`） | 已实现 | — |
| C7 | 自定义 UA 管理：多 UA 列表、按站点指定（`UAListActivity`，E1） | 只有一条全局自定义 UA 文本（E3 `SettingsSpecs.kt:218-245`）；站点 UA 通路未接（`UaManager.kt:11` 恒 `{ null }`） | 部分 | P1 |
| C8 | 网站配置管理：按域名配置 JS/无图/夜间/UA/DoH（`DomConfigsActivity`/`view_domain_config_popup`，E1） | `SiteConfigStore` 有读写实现但**零调用**，无列表/编辑页（E3 `SiteConfigStore.kt:41-63`）；主菜单「网页设置」打开的是全局外观页 | 未实现 | P1 |
| C9 | 阅读模式（正文重排、字号/背景/进度，E1 `view_read_bottom`、菜单第 12 格） | 无 reader 后端；主菜单该格换成 AI 助手（E3 **(HEAD)** `MainMenuSheet.kt:34,72`） | 裁剪 | P1 |
| C10 | 无痕模式（独立会话、不落历史） | 标签级无痕：不写历史/URL 不落盘，但与普通标签共用 Cookie（E3 `BrowserSession.kt:62`、README 已知限制） | 部分 | P1 |
| C11 | 网络日志：网页请求/资源日志查看（E1 `layout_web_view_debug`、`view_debug_popup`，菜单第 8 格） | 只有应用内环形运行日志（`AppLog`，300 条），注释明确“不记录每个网页请求”（E3 `ToolsFragment.kt:18`、`AppLog.kt:8`） | 未实现 | P1 |
| C12 | 查看源码（HTML source 页面，`activity_html_source`，E1） | 无（曾有一个跳协议页的“假工具箱”入口，已移除，现无源码查看能力） | 未实现 | P2 |
| C13 | 网页翻译接口（沉浸式翻译，E2 `11`） | AI 整页翻译/划词翻译属新增替代，不是原版翻译接口配置（E3 `AiActions`、`AiFragment`） | 部分 | P1 |
| C14 | 拦截网站跳转 / 跳转外部网站策略（E1 布局文案） | 无对应逻辑与设置 | 未实现 | P2 |
| C15 | 长按自由复制（网页文字/代码） | 无自定义实现，仅 WebView 默认文本选择 | 未实现 | P2 |
| C16 | 强制页面缩放（E2 `11`） | `web.page_zoom` 死键，无界面无消费者 | 未实现 | P2 |
| C17 | 允许网页获取位置（E2 `18`） | `ui.allow_location` 死键；无 `onGeolocationPermissionsShowPrompt` | 未实现 | P1 |
| C18 | 允许网页打开应用（E2 `18`） | 已接 `ExternalIntents` + 开关（E3 `ExternalIntents.kt`、`K.ALLOW_OPEN_APP`） | 已实现 | — |
| C19 | 返回不重载（E2 `18`） | `ui.back_no_reload` 死键；返回栈行为未接 | 未实现 | P1 |
| C20 | 强制新窗口打开（E2 `18`） | `ui.force_new_window` 死键 | 未实现 | P1 |
| C21 | 扫一扫 / 当前页二维码分享（E2 `07`、E1 `activity_capture`） | CameraX+ZXing 扫码、当前页二维码（E3 `ScanActivity`、`QrShareFragment`） | 已实现 | — |
| C22 | 网页文件上传/选择（`onShowFileChooser`） | 完整实现含取消与后台标签处理（E3 `WebBrowserSurface.kt:174-202`、`BrowserFileChooser.kt`） | 已实现 | — |

### 2.4 嗅探与播放器（16）

| # | 原版行为（证据） | olfact 现状（证据） | 状态 | 优先级 |
|---|---|---|---|---|
| D1 | 媒体嗅探：m3u8/mp4/mpd 等，含无扩展名与规则嗅探（E1 `DetectorManager`、`JsPluginHelper`） | 只识别**带扩展名且 GET** 的请求（E3 README「已知限制」、`BrowserClient`）；无嗅探规则引擎 | 部分 | P0 |
| D2 | 音视频嗅探提示（发现即提示，E2 `15`） | `sniff.tip` 死键；`SnifferSink` 只记录不提示（E3 `SnifferSink.kt:13`） | 未实现 | P1 |
| D3 | 嗅探结果列表：标题/时长/地址/下载（E1 `activit_media_list`、`item_media`） | `SnifferSheet` 只有类型徽标 + 播放/下载，无时长、无地址、无大小（E3 **(HEAD)** `SnifferSheet.kt:51-114`） | 部分 | P1 |
| D4 | 悬浮嗅探播放/悬浮嗅探模式（E2 `15`、`view_float_video`） | 无悬浮窗/后台播放（裁剪） | 裁剪 | — |
| D5 | 嗅探规则管理（E2 `15`、JS 规则） | 无（规则引擎裁剪） | 裁剪 | — |
| D6 | 内置播放器（Media3，弹幕/字幕/轨道/画面比例/循环/选集，E1 `custom_exo_playback_top_view` 20+ 控件） | Media3 + 控制条（播放/暂停/进度/倍速/锁/PiP/全屏/跳片头尾）（E3 `PlayerControlsView.kt`、`VideoPlayerActivity.kt`）；无弹幕/字幕/轨道/比例/循环 | 部分 | P1 |
| D7 | 播放页：当前播放 + 上一个/下一个/列表/竖屏全屏（E2 `04`） | 当前播放 + 播放/嗅探结果/下载/收藏/复制/回来源页/默认倍速；**无 上一个/下一个/播放列表/竖屏全屏/选集**（E3 **(HEAD)** `PlayerFragment.kt:102-193`） | 部分 | P0 |
| D8 | 快速投屏 4 项：网页投屏/DLNA 投屏/投屏直链/更多投屏（E2 `04`，E1 `activity_screen`/`item_dlan_ui_device_pop_layout`） | HEAD 无；工作树新增「快速投屏」（外部应用直达 + 复制直链），**无 DLNA 协议栈**（E3 工作树 `PlayerFragment.kt:275-290` 注释） | 部分（本轮） | P1 |
| D9 | 更多操作：片头片尾/播放器/定时停止/更多功能（E2 `04`） | HEAD 只有「默认倍速」；播放器控件已有跳片头/跳片尾按钮，但 `PlaybackOptions.skipIntroMs` 恒 0、无设置入口 → **按钮永不出现**（E3 `PlaybackOptions.kt:8-10`、**(HEAD)** `PlayerFragment.kt:93-97`） | 部分 | P0 |
| D10 | 自定义播放器/备用播放器（E2 `15`、E1 `PlayerChooser` 20+ 包名） | `FallbackPlayer` 20+ 包名自动兜底，但无「选择播放器」入口/设置（E3 `FallbackPlayer.kt`、`PlaybackIntents`） | 部分 | P1 |
| D11 | 长按倍速设置 / 双击快进快退(10s) / 双指捏合缩放 / 重力感应自动横屏（E2 `15`） | 双击 ±10s、长按 2x 硬编码；`player.gravity_rotate`/`web.double_tap_zoom` 死键；无缩放手势设置（E3 `PlayerGestureController.kt:27-29`） | 部分 | P1 |
| D12 | 播放器手势：亮度/音量/进度滑动、锁屏（E1 `simple_video_audio_brightness_dialog`） | 锁、单击显隐、双击快进、长按倍速；亮度/音量滑动未实现（E3 `PlayerGestureController.kt:10-13` 注释“已按方案砍掉”） | 部分 | P2 |
| D13 | 断点续播（继续播放） | `PlayerPrefs` 按 URL hash 存位置（E3 `PlayerPrefs.kt:21-35`） | 已实现 | — |
| D14 | 视频收藏/我的收藏（E2 `04`） | `FavoriteStore` + `FavoritesFragment`（E3 `PlayerFragment.kt:150-176`） | 已实现 | — |
| D15 | 定时停止/播放列表/选集/循环方式（E1 `activity_video_play`、`custom_exo_playback_top_view`） | 均无（`定时` 仅出现在备份/DoH 语境） | 未实现 | P1 |
| D16 | 边下载边播放（E1 `fragment_download_list` 文案“边下载边播放 >”） | 无（下载详情只有 打开/暂停/删除） | 未实现 | P2 |

> 音乐播放、朗读 TTS、后台播放、弹幕/字幕源搜索为 TECH-PLAN 裁剪项，见 §4。

### 2.5 下载（13）

| # | 原版行为（证据） | olfact 现状（证据） | 状态 | 优先级 |
|---|---|---|---|---|
| E1 | 网页触发下载先弹「温馨提示 / 是否允许网页中的下载请求 / 文件名可编辑 / 取消·确定」（E2 `03`、E1 `start_download_dialog`） | HEAD 收到 WebView 下载请求**直接入队**，无确认、文件名不可改（E3 `WebBrowserSurface.kt:226-242`）；本轮新增 `WebDownloadConfirm.kt`（工作树） | 未实现（本轮修） | P0 |
| E2 | 下载无需弹窗确认开关（E2 `17`） | 无该设置键/入口（只有 `dl.*` 十项，无“免确认”） | 未实现 | P1 |
| E3 | 添加下载对话框：文件名/网址/后缀/内置下载器·其它下载器/大小（E2 `01`） | 居中对话框：网址/文件名/后缀；无下载器切换、无大小显示（E3 **(HEAD)** `AddDownloadSheet.kt:13-70`） | 部分 | P1 |
| E4 | 外部下载器委派（ADM/1DM/FDM/迅雷等，E2 `01` 按钮、E1 `<queries>` 27 个包） | `ExternalDownloaders` 11 种实现完整，但**全仓零调用**（E3 `ExternalDownloaders.kt:21-80`） | 未实现 | P0 |
| E5 | 我的下载：已下载/下载中两档 + 六项菜单（排序/批量删除/文件管理/显示时间/分类显示/更多设置）+ 新增/清空（E2 `05/06`） | 两档 + 七项菜单（多「筛选类型」）+ 新增/清空（E3 **(HEAD)** `DownloadListFragment.kt:242-305`） | 已实现 | — |
| E6 | 文件管理：内置文件浏览器（`FileBrowserActivity`，E1） | 只有「复制目录路径 / 尝试打开系统文件管理器」两项（E3 **(HEAD)** `DownloadListFragment.kt:302-320`） | 部分 | P1 |
| E7 | 下载设置 10 项：自定义下载器/同时任务/普通线程/M3U8 线程/自动合并/转存公开目录/分块大小/安装包清理/免确认/强提示（E2 `17`） | 10 项但口径不同：线程/并发/优先系统/仅 WiFi/通知/仅充电/广告过滤/分块大小/下载目录/清除已完成（E3 `SettingsSpecs.kt:139-196`）；缺 M3U8 线程、自动合并开关（死键）、转存、安装包清理、免确认、强提示 | 部分 | P1 |
| E8 | 下载通知/前台服务（E1 `DownloadForegroundService`） | WorkManager `setForeground` + 完成/失败通知（E3 `DownloadWorker.kt:30-80`） | 已实现 | — |
| E9 | 队列/并发/断点续传（E1 `DownloadManager`） | 队列持久化 + 分块 Range + 暂停/继续/重试（E3 `DownloadQueue.kt`、`ChunkDownloader.kt`） | 已实现 | — |
| E10 | 下载详情（文件信息/打开/分享/删除）（E1 `item_download`/`activit_download_list`） | 详情页：路径/地址/大小/暂停/继续/打开/分享/删除（E3 `DownloadDetailFragment.kt`） | 部分 | P2 |
| E11 | M3U8 下载 + 合并 + AES-128（E1 `M3u8Utils`/`VideoProcessManager`） | `M3u8Downloader`/`Aes128Decryptor`/`TsRemuxer`/`AdBreakFilter`（E3） | 已实现 | — |
| E12 | 自动转存公开目录（E2 `17`） | 未实现，README 明确“未接 SAF 目录选择器” | 未实现 | P1 |
| E13 | 安装包自动清理 / 下载完成强提示（E2 `17`） | 均无 | 未实现 | P2 |

### 2.6 广告拦截（7）

| # | 原版行为（证据） | olfact 现状（证据） | 状态 | 优先级 |
|---|---|---|---|---|
| F1 | 广告拦截开关 + 拦截计数（E2 `16`） | 开关 + 元素隐藏开关 + 今日/累计计数（`BlockStats` 真实落盘，`recordBlocked` 有调用）（E3 `AdBlockFragment.kt:54-77`、`AdBlockManager.kt:242`） | 已实现 | — |
| F2 | 订阅管理：添加/更新/启停/规则数（E2 `16`、E1 `fragment_adblock_*`） | 订阅地址增删、立即更新、规则数显示（E3 `AdBlockFragment.kt:77-148`） | 已实现 | — |
| F3 | 白名单域名（E2 `16`） | 白名单站点编辑/一行一个（E3 `AdBlockFragment.kt:149-166`、`WhitelistStore`） | 已实现 | — |
| F4 | 网址过滤拦截：手动添加要拦的网址（E1 `view_dialog_block_url_add`/`FilterListSettingsActivity`） | 无手动黑名单入口（只有订阅规则） | 未实现 | P1 |
| F5 | 网页元素拦截：点选元素/管理隐藏规则（E1 `FilterListSettingsActivity`、`activity_filter_settings`） | 只有订阅里的 `##selector` cosmetic CSS 注入，无点选/管理 UI（E3 `WebBrowserSurface.kt:119-120`） | 部分 | P1 |
| F6 | 强力拦截模式 / 移除悬浮广告（E2 `16`） | 均无 | 未实现 | P2 |
| F7 | 广告拦截器 Pro / Adblock Plus 订阅（E2 `16`） | 无对应内置订阅/Pro 入口 | 裁剪 | — |

### 2.7 脚本 / 搜索 / 其它工具（7）

| # | 原版行为（证据） | olfact 现状（证据） | 状态 | 优先级 |
|---|---|---|---|---|
| G1 | 网页插件：列表/启停/编辑/删除/导入（`JSListActivity`/`JSEditActivity`，E1） | 安装（网址/粘贴/新建）、启停、编辑、删除、撤销（E3 `ScriptFragment.kt`） | 已实现 | — |
| G2 | 插件库/在线插件市场/插件更新（`activit_js_list` 文案“插件库”“搜索插件名、域名”，E1） | 无插件库、无脚本更新检测 | 未实现 | P2 |
| G3 | GM_* 脚本能力（油猴语义） | 常用子集（`GM_getValue`/`xmlhttpRequest`/`addStyle` 等 + `GM.*` Promise），缺 `@require`/`@resource` 自动下载、`GM_download`、菜单命令（E3 README；`GmBridge.kt`） | 部分 | P1 |
| G4 | 搜索引擎管理：增删改、分组、颜色、搜索模式（`SearchEngineMagActivity`，E1） | 3 内置（百度/必应/Google）+ 1 条自定义模板（E3 `LinkExtractor.kt:125-171`） | 部分 | P1 |
| G5 | 搜索建议来源（E2 `18`） | `ui.suggest_source` 死键；建议弹层自己做（历史/链接/搜索） | 未实现 | P2 |
| G6 | 搜索引擎切换条（E2 `19`） | 无 | 未实现 | P2 |
| G7 | 搜索框长按/关键词编辑/搜索记录清空（E1 `activity_search_v2`） | 地址栏无“编辑关键词”“清空搜索记录”入口 | 未实现 | P2 |

### 2.8 设置与数据 · 关于（15）

| # | 原版行为（证据） | olfact 现状（证据） | 状态 | 优先级 |
|---|---|---|---|---|
| H1 | 设置首页 10 个入口分 3 组：基本/外观/下载/广告/嗅探 + 奇妙工具箱/小程序/数据备份 + 更多设置/关于（E2 `08`） | 10 个入口但构成不同：基本/外观/下载/广告/嗅探 + 加密DNS/脚本/AI/UA + 数据备份/隐私与安全/关于（E3 `SettingsFragment.kt:123-144`）；缺 奇妙工具箱/小程序，多出 5 个自有页 | 部分 | P1 |
| H2 | 基本设置 10 项（E2 `18`） | 5 项 + 3 组：恢复标签/搜索剪贴板/搜索引擎管理/允许打开应用/历史限制/恢复默认（E3 `SettingsSpecs.kt:40-101`）；缺 返回不重载/搜索建议来源/允许获取位置/历史继续播放提示/强制新窗口 | 部分 | P1 |
| H3 | 外观/手势 11 项（E2 `19`） | 9 项：夜间/护眼/底部样式/字体/网页字号/夜间网页/无图/桌面UA/JS（E3 `SettingsSpecs.kt:103-137`）；缺 壁纸 4 项/地址栏沉浸/搜索切换条/推荐自定义/高斯模糊/标签栏样式/上滑手势 | 部分 | P1 |
| H4 | 嗅探和播放器 11 项（E2 `15`） | 3 项：启用嗅探/默认倍速/画中画（E3 `SettingsSpecs.kt:198-216`）；缺 悬浮/极速/嗅探提示/规则/自定义播放器/备用播放器/缩放/长按倍速/双击/重力 | 部分 | P1 |
| H5 | 更多设置 11 项（E2 `11`） | 只有「隐私与安全」5 项（退出清数据/阻止第三方Cookie/清缓存/清Cookie/系统权限）（E3 `SettingsSpecs.kt:247-296`）；缺 内部文件管理/网站配置/网站密码/磁力/秘密空间/清除数据多选/翻译接口/自定义UA管理/强制缩放 | 部分 | P1 |
| H6 | 关于与帮助 8 项：版本+更新日志/检查更新/自动检查更新/新版地址/开源地址/使用协议/隐私政策（E2 `10`） | 品牌区 + 设为默认浏览器 + 用户协议/隐私政策/开源许可/问题反馈 + 构建信息（E3 `AboutFragment.kt:38-92`）；缺 更新日志/检查更新/自动更新/新版地址 | 部分 | P1 |
| H7 | 数据备份：备份到本地 / 从本地恢复 / WebDav（E2 `14`）+ 定时/恢复快照（E1 `WebDavOfficer`） | 本地 ZIP 导出/导入、WebDAV 上传/恢复、测试连接、恢复前快照、定时（E3 `BackupFragment.kt`、`BackupPipeline`） | 已实现 | — |
| H8 | WebDAV：账号密码/备份文件间隔 12 小时/文件标识/手动上传/恢复/使用说明（E2 `12`） | 服务器/账号/密码/连接测试/自动备份（关闭·每天·每周）（E3 `BackupFragment.kt:130-177`）；缺 备份文件标识、12 小时间隔选项、使用说明页 | 部分 | P2 |
| H9 | 退出时清除数据（E2 `11`） | 返回键退出触发历史/缓存/Cookie/本地存储/标签会话/最近嗅探清理（E3 `AppPrivacy.kt`、`SettingsSpecs.kt:252-256`） | 已实现 | — |
| H10 | 清除数据（可多选：缓存/历史/Cookie/…，E2 `11`） | 只有 清除缓存 / 清除 Cookie 两个动作 | 部分 | P2 |
| H11 | 恢复默认设置 — | 已有，且同步复位拦截/DoH/夜间/定时备份（E3 `SettingsSpecs.kt:68-99`） | 新增 | — |
| H12 | 设置搜索 — | 首页搜索框按标题与子页项过滤（E3 `SettingsFragment.kt:57-121`） | 新增 | — |
| H13 | 语言切换（多语言资源，E1 `values-en` 存在） | `more.language` 死键；仅中文资源（README） | 未实现 | P2 |
| H14 | 开发者模式/开发者手册/日志级别（E1 `activity_dev_assistant`、DEX） | `more.dev_mode`/`more.log_level`/`more.web_log` 死键；有「运行日志」页但无级别控制 | 未实现 | P2 |
| H15 | 新手引导/使用说明/帮助搜索（E1 `activit_help`、`activit_help_search`、`新手引导`） | 无帮助中心/引导页（`ToolsFragment` 曾把协议页当工具箱，已修但仍无帮助） | 未实现 | P2 |

### 2.9 系统集成（6）

| # | 原版行为（证据） | olfact 现状（证据） | 状态 | 优先级 |
|---|---|---|---|---|
| I1 | 默认浏览器角色（E1 manifest） | 四组 filter + `ROLE_BROWSER` 申请 + 状态显示（E3 `MainActivity.kt:555-585`） | 已实现 | — |
| I2 | 接收分享文本（`SEND text/plain`） | 已接（manifest + `handleIntent`） | 已实现 | — |
| I3 | 外部应用打开媒体/播放器（`hiker.intent.category.player`、`SEND video/*`；E1 manifest） | 无对应 intent-filter 与分发逻辑 | 未实现 | P2 |
| I4 | 桌面搜索小部件（`SearchAppWidget`，E1 manifest） | manifest 只有 MainActivity / ScanActivity / FileProvider，无 widget receiver、无 appwidget 布局 | 未实现 | P1 |
| I5 | 添加到桌面快捷方式（`DesktopShortcutHelper`，E1 类清单） | 无 | 未实现 | P2 |
| I6 | 通知权限/下载通知（E1 权限清单） | 通知权限申请 + 下载前台通知（E3 `MainActivity.kt:402`、`DownloadWorker`） | 已实现 | — |

---

## 3. 优先级清单

### P0（阻塞体验，必须本轮或下轮收口）

| ID | 原版行为 | olfact 现状 | 证据 | 建议改动 | 验收标准 |
|---|---|---|---|---|---|
| P0-1 | 网页下载先确认，文件名可编辑（`03`） | 直接入队，文件名取 Content-Disposition | **(HEAD)** `WebBrowserSurface.kt:226-242`；工作树 `WebDownloadConfirm.kt` | 已在进行：`WebBrowserSurface` 调 `WebDownloadConfirm`，确认后 enqueue；保留 Cookie/UA/Referer | 点网页下载 → 弹出可编辑文件名对话框；取消不入队；确认后队列文件名=用户输入 |
| P0-2 | 图片长按 7 项（`02`） | 缺 全屏查看/看图模式/拦截网页元素/拦截过滤网址（本轮补了保存图片/识别二维码） | **(HEAD)** `LongPressSheet.kt:150-207`；工作树 `:52-55` 注释 | 补 4 项真实后端：全屏图查看 Activity、看图模式列表、元素拦截选择器、URL 过滤加入口 | 图片长按 7 项全在，且每项都有真实结果 |
| P0-3 | 嗅探提示：发现媒体即反馈（`15`） | `sniff.tip` 死键，无任何提示 | `AppSettings.kt:63`、`SnifferSink.kt:13` | 在嗅探命中回调里做角标/Toast/悬浮入口，接 `K.SNIFF_TIP` | 播放页面媒体时出现一次可见提示，关闭开关后不提示 |
| P0-4 | 播放页 上一个/下一个/列表/竖屏全屏（`04`） | 无播放列表与选集，连播需回嗅探页 | **(HEAD)** `PlayerFragment.kt:102-193` | 引入“播放列表”模型（嗅探结果/收藏同源），补 4 个动作与竖屏全屏 | 从嗅探结果连续播 3 条不用回退；列表可切换 |
| P0-5 | 选择下载器/播放器（`01`/`15`） | 外部下载器与外部播放器能力已写但零入口 | `ExternalDownloaders.kt:21-80`（无调用）、`FallbackPlayer.kt` | 设置页加「下载器」与「播放器」两个选择项 + 添加下载对话框切换 | 装了 ADM 时对话框出现「其它下载器」且能唤起；播放器可手动选外部播放器 |
| P0-6 | 片头片尾可设秒数（`04`/`15`、`activity_video_play`） | 控件有按钮，`skipIntroMs/skipOutroMs` 恒 0，按钮永不显示 | `PlaybackOptions.kt:8-10`、`PlayerControlsView.kt:171-176` | 播放器内「片头片尾」设置（跳片头/片尾秒数，按站点记忆） | 设 90s 片头后，起播 0–90s 显示「跳片头」并可点 |

### P1（明显差距，本轮主力）

| ID | 原版行为 | olfact 现状 | 证据 | 建议改动 | 验收标准 |
|---|---|---|---|---|---|
| P1-1 | 主菜单 15 格语义（`09`） | 3 格替换 + 网站配置→网页设置 | **(HEAD)** `MainMenuSheet.kt:74-105` | 「悬浮嗅探」至少接“嗅探结果浮层/提示”语义、「网络日志」接请求日志或改名「运行日志」并在 UI 明示、「网站配置」指向站点配置页（待 P1-3） | 15 格文案与行为一一对应，不再“同名不同事” |
| P1-2 | 阅读模式（`activity`/DEX） | 无后端，菜单格被 AI 替代 | **(HEAD)** `MainMenuSheet.kt:34,72` | 二选一：实现正文抽取+重排阅读页；或明确列为裁剪并在设置/文档说明 | 若实现：任意文章页可进阅读模式、可调字号/背景 |
| P1-3 | 网站配置管理（`DomConfigsActivity`） | `SiteConfigStore` 零调用、无列表页 | `SiteConfigStore.kt:41-63`、`UaManager.kt:11` | 加「网站配置」页：列已配置域名，可编辑 JS/图片/夜间/UA/DoH；主菜单与更多设置入口指向它 | 对 `example.com` 关图 → 该站生效，其它站不受影响；UA 按站点生效 |
| P1-4 | 返回不重载 / 强制新窗口 / 允许获取位置 / 历史继续播放提示 / 搜索建议来源 | 5 个死键，UI 无入口 | `AppSettings.kt:25,26,31,33,34` | 逐项接线：BACK_NO_RELOAD→返回栈判断；FORCE_NEW_WINDOW→新标签策略；ALLOW_LOCATION→geolocation 回调；CONTINUE_PLAY→历史项提示；SUGGEST_SOURCE→建议列表顺序 | 每项在设置页可见、开关能改变真实行为 |
| P1-5 | 嗅探结果信息量（`media_list`） | 无时长/大小/地址 | **(HEAD)** `SnifferSheet.kt:51-114` | 嗅探结果补 时长（HLS 解析/MediaMetadataRetriever）、大小、地址复制 | 列表项显示 时长/大小/地址，可复制 |
| P1-6 | 投屏（`04`，DLNA/网页投屏） | 仅外部应用直达（本轮），无 DLNA | 工作树 `PlayerFragment.kt:275-290` | 保持“外部应用直达+复制直链”，在 UI 注明不支持 DLNA；若要真投屏需引第三方协议（另行评估） | 点「投屏」能选到已装 Cast 应用；不支持时明确提示 |
| P1-7 | 下载设置 10 项（`17`） | 缺 M3U8 线程/自动合并/转存/安装包清理/免确认/强提示 | `SettingsSpecs.kt:139-196`、`DownloadKeys.kt:17-18`（死键） | 补 M3U8 独立线程、合并开关接线、免确认开关（配合 P0-1）、完成强提示、安装包清理 | 6 个缺失项在设置页可用，且各自改变真实行为 |
| P1-8 | 外部下载器 + 添加下载对话框（`01`） | 能力无入口；对话框缺下载器切换与大小 | `ExternalDownloaders.kt`、**(HEAD)** `AddDownloadSheet.kt:13-70` | 见 P0-5；补 HEAD 请求大小显示 | 对话框显示大小；可选内置/其它下载器 |
| P1-9 | 文件管理（内置文件浏览器） | 只有复制路径/系统管理器 | **(HEAD)** `DownloadListFragment.kt:302-320` | 提供应用内下载目录文件列表（打开/分享/删除/改名） | 下载列表 ⋮ → 文件管理能浏览并操作文件 |
| P1-10 | 广告：网址过滤 + 元素拦截管理（`16`/`filter_settings`） | 无手动黑名单；元素规则不可管理 | `AdBlockFragment.kt`、`FilterListParser.kt:6` | 加 URL 过滤列表（一行一条，进引擎）与元素隐藏规则列表页 | 手动加一条 URL 规则能拦住；cosmetic 规则可增删 |
| P1-11 | 网络日志/查看源码（`view_debug_popup`） | 只有应用运行日志 | `ToolsFragment.kt:18`、`AppLog.kt:8` | 增加网页请求日志（WebViewClient 采样）与查看源码页 | 菜单「网络日志」能看到当页请求；「查看源码」可显示 HTML |
| P1-12 | 搜索引擎管理（`SearchEngineMagActivity`） | 3 内置 + 1 自定义模板 | `LinkExtractor.kt:125-171` | 引擎列表（增删改/排序/默认/搜索模式），地址栏长按切换 | 可添加第 4 个引擎并在建议弹层切换 |
| P1-13 | 首页壁纸/图标颜色/自定义快捷方式（`19`） | 静态插画 + 4 固定入口 | `HomeFragment.kt:252-257`、`fragment_home.xml` | 壁纸选择/随机/图标色、自定义快捷方式（新增/编辑/删除） | 换壁纸立即生效；可添加第 5 个自定义入口 |
| P1-14 | 关于：更新日志/检查更新/自动更新/新版地址（`10`） | 全部缺失 | `AboutFragment.kt:38-92` | 至少接「更新日志」（CHANGELOG）与「检查更新」（GitHub Release API）；自更新按裁剪决策 | 关于页能看到版本更新日志；检查更新有明确结果 |
| P1-15 | 桌面小部件（`SearchAppWidget`） | 无 | `AndroidManifest.xml` | 加搜索 widget（点击开首页搜索） | 桌面能添加“olfact 搜索”小部件并跳转 |
| P1-16 | 无痕隔离 / 底部上滑手势 | 共用 Cookie；无手势 | `BrowserSession.kt:62`、README 限制 | 无痕独立 CookieJar 或进无痕时清 Cookie（需权衡）；底部栏上滑接菜单/标签 | 无痕退出后普通标签无残留登录态；上滑能打开多窗口 |
| P1-17 | 下载免确认/强提示/自动转存公开目录（`17`） | 无 | `SettingsSpecs.kt:139-196`、README | 见 P1-7；自动转存需 SAF 目录授权 | 开启转存后文件出现在用户选的公开目录 |
| P1-18 | 嗅探提示 + 嗅探覆盖（无扩展名） | 无提示；只认带扩展名 GET | `SnifferSink.kt`、README 限制 | 提示见 P0-3；嗅探增加“响应 Content-Type 探测”（OkHttp 旁路或 `shouldInterceptRequest` 头部判定） | blob/m3u8 无扩展名场景命中率提升，有可验证用例 |
| P1-19 | 脚本半实现（`@require`/`GM_download`/菜单命令） | 缺失 | README 已知限制、`GmBridge.kt` | 补 `@require`/`@resource` 下载缓存与 `GM_download` | 引用 `@require` 的脚本能跑通；`GM_download` 进下载队列 |
| P1-20 | 语言/开发者模式/帮助中心 | 死键/无入口 | `AppSettings.kt:111-115` | 语言先做“仅中文”明示；开发者模式接日志级别；帮助页补使用说明 | 设置项不再是死键或被移除 |

### P2（细节，按需）

| ID | 差异 | 证据 | 建议 |
|---|---|---|---|
| P2-1 | 首页诗词固定 5 条、不联网 | `HomeFragment.kt:53-59` | 可接受；若要联网诗句需服务端，注意隐私 |
| P2-2 | 统计卡「网页插件」= 脚本数 | `HomeFragment.kt:298` | 文案或计数口径对齐（脚本 vs 插件） |
| P2-3 | 多窗口列表只有一种样式 | `fragment_tabs.xml` | 补“图文卡片/紧凑”两档样式设置 |
| P2-4 | 底部导航定制只有 4 预设 | `BottomBarSlots.ORDERS` | 无自定义槽位则说明“4 套对应原版” |
| P2-5 | 底部地址栏沉浸/搜索切换条/高斯模糊 | 无 | 视觉项，成本低优先级低 |
| P2-6 | 长按自由复制 | 无 | WebView 默认已可复制，可选 |
| P2-7 | 强制页面缩放（死键） | `AppSettings.kt:46` | 接 `WebSettings.setUseWideViewPort/loadWithOverviewMode` 或删键 |
| P2-8 | 清除数据不可多选 | `SettingsSpecs.kt:262-292` | 补多选对话框（缓存/历史/Cookie/本地存储/断点） |
| P2-9 | WebDAV 备份文件标识/12h 间隔/使用说明 | `BackupFragment.kt:161-177` | 补文件标识与小时级间隔选项 |
| P2-10 | 下载列表“筛选类型”为新增、文件管理受限 | `DownloadListFragment.kt:242` | 保留（新增无害），文件管理见 P1-9 |
| P2-11 | 播放器手势不可配（倍速/秒数） | `PlayerGestureController.kt:27-29` | 本轮 `PlaybackBehaviorPrefs` 已覆盖，复核即可 |
| P2-12 | 设置页图标/分区与 08 图有出入（分组数量、图标尺寸） | `SettingsFragment.kt:123-144` | 本轮 settings-ui 已重做视觉，按截图复核 |
| P2-13 | 首次启动协议门禁缺失 | `AboutFragment.kt` | 若要合规，首启弹协议 |
| P2-14 | 分享只支持文本，不支持图片/媒体 | `AndroidManifest.xml:82-88` | 加 `SEND image/*` 与保存后分享 |

---

## 4. 明确裁剪项（不是本轮缺陷）

依据 `docs/TECH-PLAN.md §1.2` 与实现注释；本轮用户要求“全面复刻”，**先确认这些是否仍然有效**：

| 裁剪项 | 原版证据 | olfact 处理 |
|---|---|---|
| 规则引擎（`hiker://`、列表/节点规则、订阅、校验、导入、文章/影视列表） | 4501 类中最大一块；`ui/rules/*`、`ui/home/ArticleList*` | 整块去掉（README/TECH-PLAN） |
| 网页小程序 / 奇妙工具箱 | `MiniProgramActivity`、`activity_mini_program` | 去掉；首页第 5 格、设置分区缺 |
| 迅雷 SDK | `ThunderManager`、`libthunder` | 去掉 |
| 磁力/BT（jlibtorrent） | `TorrentEngine`、`MagentForegroundService` | 去掉；设置「磁力种子引擎」缺 |
| 投屏协议（DLNA/UPnP 控制点） | `ui/dlan/*`、`RemoteServerManager`、`activity_control_acticy` | 去掉；仅保留外部应用直达 |
| 悬浮嗅探 / 极速播放 2.0 / 嗅探规则 / 隧道播放 | `DetectorManager`、`LivePlayerHelper`、`WebPlayerHelper` | 去掉 |
| 音乐播放 / 耳机按键 / 后台播放 | `MusicForegroundService`、`HeadsetButtonReceiver` | 去掉 |
| 朗读 TTS | `ReadAloudService`、`朗读引擎/语速` | 去掉 |
| 秘密空间 / 应用密码 / 网站密码 | `秘密空间设置`、`应用账号/密码` | 去掉 |
| 表单记忆 / 文件解压 | `FormInputMagActivity`、`ZipUtils` | 去掉 |
| 主题壁纸（原版） | `主题壁纸管理`、`主页壁纸` | 去掉（但首页壁纸卡仍是静态图，见 P1-13 的可选范围） |
| 悬浮球 / 自更新 / 友盟统计 / X5 内核 | 对应 SDK | 去掉 |
| 视频手势亮度/音量 | `simple_video_audio_brightness_dialog` | 去掉 |
| 弹幕 / 字幕 / 音轨 | `custom_exo_playback_top_view` | 去掉 |
| `Adblock Plus` 内置订阅 / 拦截器 Pro | `16` 截图 | 去掉（订阅机制保留） |
| 边下载边播放 | `fragment_download_list` | 去掉（可后补，见 P2） |
| 下载器/播放器“云端推荐”类服务端内容 | `官方推荐`/`云助手` | 去掉 |

---

## 5. 不确定项（需真机 / 抓包 / 进一步解码）

| # | 不确定点 | 为什么不确定 | 建议验证方式 |
|---|---|---|---|
| U1 | 原版「网站配置」页字段与生效范围 | 只有 `DomConfigsActivity` 类名与 `view_domain_config_popup` 布局，未解码其表单字段 | `aapt2 dump xmltree --file res/<layout>` 解 `view_domain_config_popup`；或真机截图 |
| U2 | 原版「网络日志」到底记什么 | 只有 `layout_web_view_debug`/`view_debug_popup` 与类名，未见字段 | 真机打开该页截图；或解 `WebViewDebug` 类字符串 |
| U3 | 原版「阅读模式」页面结构与能力 | refs 缺该页截图（README 已列为缺口） | 真机进入阅读模式截图 |
| U4 | 原版「主页推荐自定义」「奇妙工具箱」具体内容 | 依赖规则引擎/服务端配置 | 真机 + 抓包 |
| U5 | 原版 WebDAV「备份文件间隔」可选值 | 截图只显示当前值「12小时」 | 真机点开选项截图 |
| U6 | 原版「UA标识」「悬浮嗅探」的行为细节 | 菜单项无对应截图 | 真机操作录屏/截图 |
| U7 | 原版下载「显示时间/分类显示」具体表现 | 只有菜单文案 | 真机切开关对比截图 |
| U8 | 原版嗅探规则/极速播放实现边界（本地代理？WebView 注入？） | DEX 有 `LivePlayerHelper`/`WebPlayerHelper`，未反编译方法体 | jadx 反编译 `ui/video/remote/*` 与 `DetectorManager` |
| U9 | 原版更新检查接口与「新版地址」 | 需抓包或反编译 `AboutOfficer`/`app_updater_*` | 抓包或 jadx |
| U10 | 原版「秘密空间」入口与行为 | 裁剪项，但用户若要求复刻需知道规则 | 反编译 `SecretSpace` 相关类 |
| U11 | olfact 所有结论未经真机验证 | 本机无 adb/模拟器；WebView、DownloadManager、PiP、相机均未运行验证 | 真机按 §6 验收清单逐项走查 |

---

## 6. 本轮 5 组并行改动的覆盖建议（验收点）

审计时工作树已出现下列新文件/大改，矩阵中对应条目标「本轮」。建议各组按下表自检，避免与审计结论错位：

| 组 | 已覆盖条目 | 验收点 |
|---|---|---|
| browser-menu | P0-2（图片长按）、P1-1（菜单语义/视觉） | 图片长按 7 项中已实现 2 项；缺的 4 项要么实现要么在 UI 说明；菜单 15 格逐格点开验证 |
| home-ui | P1-13（首页视觉/壁纸卡）、B10 | 4 入口 vs 原版 5 入口的口径要在文档/注释留痕；壁纸卡是否变成可点 |
| settings-ui | H1/H2/H3/H4（设置页视觉与结构）、B9 相关 | 设置页视觉按 `08/18/19/17/15/16/11/10` 逐屏比对；新增项要真接线（不接受死键） |
| media-download | P0-1（下载确认）、E3/E5/E7、P1-7 | 下载确认→入队→通知→列表→详情全链走通；`WebDownloadConfirm` 要接进 `WebBrowserSurface.onDownload` |
| via-ai | H12/G（AI 新增能力）、P2-12 | AI 助手会话/划词翻译入口与设置页一致；不影响原版对齐判定 |
| player（跨组） | P0-4/P0-6/P1-6/P1-11 | `PlaybackBehaviorPrefs` 落盘；跳片头秒数真生效；播放列表模型是否引入 |

---

## 7. 附录

### 7.1 死设置键（定义但无消费者/无入口）

生产代码里定义 `SettingsKey` 70 个（另有 2 个测试用占位键），其中 21 个零消费者：

| 键 | 定义位置 | 对应原版设置 |
|---|---|---|
| `ui.back_no_reload` | `AppSettings.kt:25` | 返回不重载（`18`） |
| `ui.suggest_source` | `AppSettings.kt:26` | 搜索建议来源（`18`） |
| `ui.allow_location` | `AppSettings.kt:31` | 允许网页获取位置（`18`） |
| `ui.continue_play` | `AppSettings.kt:33` | 历史继续播放提示（`18`） |
| `ui.force_new_window` | `AppSettings.kt:34` | 强制新窗口打开（`18`） |
| `ui.fullscreen_scroll` | `AppSettings.kt:37` | 全屏/上滑手势相关 |
| `ui.swipe_back` | `AppSettings.kt:38` | 底部上滑/返回手势（`19`） |
| `web.double_tap_zoom` | `AppSettings.kt:39` | 双指捏合缩放（`15`） |
| `web.page_zoom` | `AppSettings.kt:46` | 强制页面缩放（`11`） |
| `player.skip_intro` | `AppSettings.kt:65` | 片头片尾（`04`/`15`） |
| `player.gravity_rotate` | `AppSettings.kt:66` | 重力感应自动横屏（`15`） |
| `sniff.tip` | `AppSettings.kt:63` | 音视频嗅探提示（`15`） |
| `privacy.dnt` | `AppSettings.kt:107` | —（原版无对应，可删） |
| `more.language` | `AppSettings.kt:111` | 语言切换 |
| `more.notify` | `AppSettings.kt:112` | 通知总开关 |
| `more.dev_mode` | `AppSettings.kt:113` | 开发者模式 |
| `more.log_level` | `AppSettings.kt:114` | 日志级别 |
| `more.web_log` | `AppSettings.kt:115` | 网页日志/网络日志 |
| `ad.count_day` | `AppSettings.kt:74` | 拦截计数日期（真实计数走 `BlockStats`） |
| `dl.auto_rename` | `DownloadKeys.kt:17` | 自动合并/命名（`17`） |
| `dl.m3u8_merge` | `DownloadKeys.kt:18` | M3U8 自动合并（`17`） |

> `ad.count_total`/`ad.count_today` 仅作 `AdBlockFragment` 的降级读数（真实数据来自 `BlockStats`），不算完全死键。

### 7.2 能力已写但零入口（假实现/半实现）

| 能力 | 实现位置 | 现状 | 结论 |
|---|---|---|---|
| 外部下载器委派 11 种 | `download/.../external/ExternalDownloaders.kt:21-80` | 全仓无调用 | 接线到设置项与添加下载对话框（P0-5） |
| 站点配置存储 | `web/.../browser/SiteConfigStore.kt:41-63` | `configFor` 零调用 | 配 UI（P1-3） |
| 按站点 UA | `web/.../browser/UaManager.kt:11` | `siteConfigs` 恒 `{ null }` | 随 P1-3 接线 |
| 播放器跳片头/片尾 | `PlayerControlsView.kt:171-176`、`PlaybackOptions.kt:8-10` | 永为 0 | 配设置（P0-6） |
| 播放器外部兜底 | `player/.../external/FallbackPlayer.kt` | 仅失败时自动，无手动选择 | 配“选择播放器”（P0-5） |
| 拦截计数降级字段 | `AppSettings.kt:72-74` | 与 `BlockStats` 双轨 | 删降级或统一 |

### 7.3 主菜单逐格对照（`09` 截图 vs HEAD）

| 格 | 原版 | olfact HEAD | 判定 |
|---|---|---|---|
| 1–5 | 加书签 / 书签 / 历史 / 下载 / 插件 | 同 | ✅ |
| 6 | 悬浮嗅探 | 嗅探结果（`MainMenuSheet.kt:81`） | ❗语义替换 |
| 7 | UA标识 | UA标识 → 打开 UA 管理页（`:82-86`） | 逻辑差异（原版行为待真机确认，见 U6） |
| 8 | 网络日志 | 运行日志（`:87`） | ❗语义替换（应用日志≠请求日志） |
| 9 | 刷新 | 同 | ✅ |
| 10 | 工具箱 | 同（扫一扫/二维码/运行日志，`:89`） | ✅ |
| 11 | 无痕模式 | 同 | ✅ |
| 12 | 阅读模式 | AI 总结（`:92`） | ❗裁剪替换 |
| 13 | 全屏 | 同 | ✅ |
| 14 | 夜间模式 | 同 | ✅ |
| 15 | 网站配置 | 网页设置（全局外观）（`:95-99`） | ❗语义替换 |
| 底部 | 退出 / 收起 / 设置 | 同 | ✅ |

### 7.4 长按菜单对照（`02` 截图 vs HEAD）

| 原版 | olfact HEAD | 状态 |
|---|---|---|
| 全屏查看 | — | ❌ |
| 保存图片 | 本轮补（工作树 `LongPressSheet.kt:182`） | 本轮 |
| 看图模式 | — | ❌ |
| 复制链接 | ✅ | ✅ |
| 识别二维码 | 本轮补（`:197`） | 本轮 |
| 拦截网页元素 | — | ❌ |
| 拦截过滤网址 | — | ❌ |

### 7.5 设置页覆盖对照（原版 78 项 vs olfact 52 个入口 / 43 项生效）

| 原版页 | 原版项数 | olfact 同页入口 | 已接项 |
|---|---|---|---|
| 基本设置 | 10 | 6 | 5 |
| 外观/手势 | 11 | 9 | 8 |
| 下载相关 | 10 | 10 | 8（2 项空壳） |
| 广告拦截 | 8 | 5 | 3 |
| 嗅探和播放器 | 11 | 3 | 3 |
| 更多设置 | 11 | 5 | 5 |
| 关于与帮助 | 8 | 6 | 4 |
| 数据备份/WebDAV | 9 | 8 | 7 |
| 主菜单/首页/播放器等页面级入口 | — | — | 见 §2 |
| **合计（设置项）** | **78** | **52** | **43（约 55%）** |

> 项数为人工按截图与 layout 归并；「已接项」= 有入口且改动真实生效，不含死键。

### 7.6 复现与证据位置

| 证据 | 生成方式（中间产物在 `..\.tools\tmp\parity_*`） |
|---|---|
| 原版资源表 | `aapt2 dump resources` → `parity_resources.txt`；`aapt dump --values resources` → `parity_resources_values.txt` |
| manifest 组件/权限 | `aapt2 dump xmltree --file AndroidManifest.xml` → `parity_manifest.txt` |
| DEX 字面量/类型 | 自写 DEX 解析 → `parity_dex_strings.txt` / `parity_dex_cn.txt` / `parity_dex_types.txt` |
| 布局 UI 文案 | 321 个自定义 layout 的 `text/hint/title` 抽取 → `parity_layout_texts.txt` |
| 设置键消费分析 | 正则 + 人工复核 → `parity_settings_usage.txt` |
| olfact 中文字面量 | `parity_olfact_cn.txt`（1434 条） |
| 原版截图 | `docs/refs/*.jpg`（19 张，本文引用的编号即文件名前缀） |
