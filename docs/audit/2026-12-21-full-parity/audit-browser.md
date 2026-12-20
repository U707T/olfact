# olfact 浏览器内核与扩展功能审计（rc35 / HEAD `fe01c08`）

> 角色：只读审计（`audit-browser`）。不改源码、不操作真机、不跑重型构建。
> 基线：`olfact` 工作树 HEAD `fe01c08`（1.0.0-rc35，versionCode 35，工作树干净）。
> 原版基线：`docs/refs/` 19 张截图 + `.audit/olfact-parity-20261219/orig/`（`layout_texts.tsv`、`strings_zh.tsv`、
> `layout_names.txt`、`resources.txt`、`dex_cn_strings.txt`）。
> 证据等级：**E3** = 源码静态阅读（本轮全部结论）；**E1** = 原版布局/资源直证；**E2** = 原版截图。
> 已修判定只承认「代码可证入口 + 消费者闭环」，不等于真机验收。

---

## 1. 范围与方法

范围（按任务书，只读）：

- `web/`：`BrowserView` / `BrowserClient` / `BrowserChromeClient` / `BrowserConfig` / `SiteConfig(Store)` /
  `UaManager` / `CookieJar` / `NetworkLog` / `SuggestionEngine` / `WebRtcGuard` / `PageSniffer*` / `doh/*`。
- `app/`：`BrowserFragment`、`WebBrowserSurface`、`DefaultBrowserSurface`、`SurfaceCache`、`BrowserSession`、
  `MainActivity`（底栏/全屏/返回/intent）、`LongPressSheet`、`MainMenuSheet`、`ElementPicker`、`ImageViewerActivity`、
  `SourceViewActivity`、`NetworkLog*`、`UrlSuggestPopup`、`ReaderActivity`、`SiteConfigsFragment`、`UaFragment`、
  `AdBlockFragment`、`ScriptFragment`、`BackupFragment` / `AppBackup`。
- `core/`：`adblock/*`（Manager/Whitelist/Manual/Cosmetic/Subscription/BlockStats）、`script/*`（Store/Bridge/
  Source/Menu/Dependency）、`storage/Settings`、`backup/BackupSections|BackupProviders`。

方法：

1. 逐键核对 `AppSettings.K` / `HomeK` / `DownloadKeys` 的消费者（`grep` 计数 + 人工判读），找**死键/只写不读**。
2. 逐入口核对 UI 可达性（菜单/弹层/Fragment/Activity 的调用方），找**假入口/零调用**。
3. 跨层核对「设置键 → 配置快照 → WebView 应用点」，找**半实现（写了不生效）**。
4. 与原版 `layout_texts.tsv` 的布局文案逐项对表，列差距。
5. 对上一轮（parity-matrix / rc28 / rc32-rc35）已报问题做回归判定，标注「已修/已过时」。

**未做**：真机走查（device 组负责）、ADB、Gradle 构建、Robolectric 全量回归。

---

## 2. 逐项状态表

图例：✅ 已实现（有可信入口且闭环）｜🟡 部分｜❌ 未实现｜⚠️ 假入口/半实现/死键｜🔁 已修（旧问题）

### 2.1 内核与页面渲染

| 项 | 状态 | 证据（HEAD） | 说明 |
|---|---|---|---|
| WebView 壳、Activity Context、Autofill | ✅ | `WebBrowserSurface.kt:130-180`、`BrowserView.kt:169-172` | rc32 修复保留 |
| 全局 UA / 桌面 / 自定义 / 8 预设 | ✅ | `UaManager.kt:18-116`、`UaSettings.kt:24-45` | 站点级优先级链正确 |
| 无图 / 夜间网页 / JS / 字号 / 页面缩放 / 双击缩放 | ✅ | `BrowserView.kt:293-316, 375-411` | 设置页改动会 `reloadPagesOnResume` |
| 站点配置（按域名 JS/图片/夜间/UA/DoH） | 🟡⚠️ | `SiteConfig.kt:22-51`、`SiteConfigStore.kt:63-108`、`BrowserView.kt:283-316,474-484` | **只在 `loadUrl` 入口生效**；站内跳转、刷新、保存后都不重新应用（见 P1-1、P1-2） |
| 网页全屏（custom view） | ✅ | `BrowserChromeClient.kt:41-58`、`MainActivity.kt:213-287` | 只允许当前前台渲染器挂载 |
| 文件上传 / 多选 / 取消 | ✅ | `BrowserChromeClient.kt:72-87`、`BrowserFragment.kt:607-633`、`BrowserFileChooser.kt` | 单飞 + 取消回调有兜底 |
| 外部 intent / 唤起应用开关 | ✅ | `ExternalIntents.kt:8-29`、`BrowserClient.kt:244-251` | 拒绝 javascript/data/file/content |
| 新窗口（target=_blank / window.open） | ❌⚠️ | `BrowserView.kt:153,157`、`BrowserChromeClient.kt:90-135` | `setSupportMultipleWindows(false)` 使 `onCreateWindow` **永不回调**，`onNewWindowUrl` 是死代码（P1-3） |
| 渲染进程回收 | ✅ | `WebBrowserSurface.kt:255-274`、`BrowserClient.kt:254-259` | 会重建容器 |
| 标签会话 / 恢复标签 / 3 个离屏缓存 | ✅ | `BrowserSession.kt`、`SurfaceCache.kt:16-52`、`MainActivity.kt:126-132` | 上限 24 标签、LRU 3 |
| 无痕（不写历史/URL 不落盘） | ✅ | `BrowserClient.kt:222-225`、`BrowserSession.kt:63-71` | 标签级属性固定 |
| 无痕 Cookie 隔离 | 🟡⚠️ | `CookieJar.kt:44-50,115-143` | 实现是「全局清空 + 按主框架 host 回填」，会丢 PATH 限定/第三方 Cookie（P0-1） |
| 地址栏 / 文本提链 / 多链接批量开 | ✅ | `LinkExtractor.kt`、`UrlSuggestPopup.kt:109-136`、`BrowserFragment.kt:887-914` | N3 闭环 |
| 搜索建议（在线来源） | ⚠️ | `SuggestionEngine.kt:43-79`、`UrlSuggestPopup.kt:138-155`、`BrowserFragment.kt:926-929` | 无任何在线建议请求；`ui.suggest_source` 只改文案与搜索 URL（P1-6） |
| 搜索引擎管理 | 🟡 | `LinkExtractor.kt:124-171`、`SettingsSpecs.kt:555-574` | 硬编码 4 个 + 1 条自定义模板，无增删改/排序（P2-15） |
| 页内查找 | ✅🟡 | `BrowserFragment.kt:829-1058` | 计数/上下/无匹配齐全；入口只在长按菜单（P2-6） |
| 长按菜单（链接/图片） | 🟡 | `LongPressSheet.kt:171-244` | 7 项齐全；图片判定靠 URL 扩展名（P1-7） |
| 网页元素拦截（点选） | 🟡 | `ElementPicker.kt`、`CosmeticRuleStore` | 可用但比原版弱（无节点树/预览/重置，P2-10） |
| 查看源码 | 🟡 | `SourceViewActivity.kt`、`BrowserView.kt:418-424`、`LongPressSheet.kt:225,300-305` | 只有链接长按入口，取的是当前页 DOM（P1-8） |
| 阅读模式 | ✅ | `ReaderActivity.kt:147-160`、`MainMenuSheet.kt:158-166` | 有真实后端（字号/主题/进度/朗读） |
| 网络日志 | 🟡⚠️ | `BrowserClient.kt:180-194,281-289`、`NetworkLog.kt`、`NetworkLogFragment.kt:129-144` | 数据层真实；默认关闭且要开发者模式，空态指路文案与实际路径不符（P1-4、P2-5） |
| 保存网页 / 离线页面 / 标记广告 | ❌ | 全仓 grep 无命中 | 原版 `view_browser_sub_menu_popup` 有；无任何说明（P1-5） |
| WebRTC 默认关闭 / DNT | ✅ | `WebRtcGuard.kt`、`BrowserChromeClient.kt:159-171` | document-start + 原生双层；EME 放行 |
| DoH（三档/规则/竞速/缓存/熔断/隧道） | ✅🟡 | `DohAdapter.kt`、`web/doh/*`、`ProxyBridge.kt:47-77` | L2 依赖 ProxyController（Android 10+），设置页未声明（P2-12） |
| Linux.do 加速 | ✅ | `DohAdapter.kt:97-136`、`web/doh/LinuxDoNative.kt` | 有开关与状态行 |
| 广告拦截（订阅/白名单/手动 URL/元素/计数） | ✅ | `AdBlockManager.kt`、`AdBlockFragment.kt:246-450` | 双轨计数已收敛到 `BlockStats` |
| UserScript / GM 桥 | ✅🟡 | `GmBridge.kt`、`ScriptSourceImpl.kt`、`ScriptFragment.kt:823,879-880` | 菜单命令只在脚本页、无插件库（P2-8/P2-9） |
| 备份/恢复相关数据 | 🟡⚠️ | `BackupSections.kt:31-39`、`AppBackup.kt:110-128` | 缺网站配置、手动/元素拦截规则、主页快捷方式（P0-2） |

### 2.2 与原版 6.82 的浏览器相关差距（E1 证据）

| 原版布局 | 原版文案/能力 | olfact | 判定 |
|---|---|---|---|
| `view_browser_menu_popup` | 15 格：加书签/书签/历史/下载/插件/悬浮嗅探/UA标识/网络日志/刷新/工具箱/无痕/阅读模式/全屏/夜间/网站配置 | `MainMenuSheet.kt:135-174` 15 格同名同序，且都接真实后端 | ✅（旧「3 格语义替换」已修） |
| `view_browser_sub_menu_popup` | 页内查找/开发调试/翻译/保存网页/离线页面/标记广告/查看源码/无图模式/护眼模式 | 页内查找/查看源码/无图/护眼/翻译有替代入口；**保存网页/离线页面/标记广告/开发调试无实现** | ❌ 静默裁剪 |
| `view_domain_config_popup` | 17 个站点级开关（禁用广告拦截/网页插件/嗅探提示/悬浮嗅探/强提示/免确认/唤起应用/自定义UA/跳转外部策略/禁止获取位置/剪贴板写入拦截/强力拦截/护眼/返回不重载/强制新窗口…） | `SiteConfig.kt:6-20` 仅 7 项（JS/图片/夜间/desktopUA/UA预设/自定义UA/DoH） | 🟡 字段覆盖 7/17 |
| `view_pop_web_input` | 地址栏浮层：进入/复制/粘贴/剪切/清除 | `UrlBar.kt` 只有清除 + 提交/动作图标 | 🟡 |
| `view_pop_web_input_engines` | 搜索分组/清空搜索记录/历史/搜索 | 有引擎切换条（`BrowserFragment.kt:460-522`）；无搜索分组/清空记录 | 🟡 |
| `activity_search_v2` | 编辑关键词/清空记录/显示样式/搜索模式 | 无 | ❌ |
| `activit_js_list` / `activity_js_edit` | 插件库、按插件名/域名搜索、域名作用域 | 有搜索与编辑；**无插件库** | 🟡 |
| `layout_web_view_debug` | 元素拦截面板：节点/HTML/父/兄/弟/子、保存/编辑/预览/重置/清除拦截/拦截网站跳转 | 点选 + CSS 选择器弹窗 | 🟡 |
| `view_web_bottom_fragment` | 12 项含 加入收藏/嗅探设置/网页翻译 | 长按菜单覆盖大半；无「加入收藏」 | 🟡 |
| `view_stub_browser_bottom1..4` | 4 套底栏布局 + 窗口数 + 嗅探音视频角标 | 4 变体槽位（`BottomBarSlots`） | ✅ |
| `view_dialog_ua_add` | 网站名称/地址 + 默认/Android/PC/iPhone/塞班Wap | 8 预设 + 站点级 | ✅（塞班预设缺，P2） |
| `activity_filter_settings` | 启用拦截器 + 已拦截广告数 | `AdBlockFragment.kt:93-132` | ✅ |

---

## 3. P0 清单

### P0-1 无痕 Cookie 容器切换会全局清 Cookie，只回填主框架访问过的域名 → 静默掉登录 / 丢数据

- 位置：`web/src/main/java/cn/olfact/web/browser/CookieJar.kt:115-143`（`swapContainer` / `snapshotInto` / `restore`），
  写入点 `app/.../WebBrowserSurface.kt:231`（`recordHost` 只在主框架 `onPageStarted` 调用）。
- 现状：进出无痕各触发一次「快照 → `CookieManager.removeAllCookies` → 回填」。
  - 快照用 `getCookie("https://host/")`，只拿到 **path=/ 的 Cookie**，`Path=/app`、`/user` 等会话 Cookie 直接丢；
  - 回填只针对 `normalHosts`（主框架访问过的主机），**第三方/SSO/子资源域 Cookie 全部永久丢失**（`accounts.google.com`、CDN 登录态等）；
  - `removeAllCookies` 异步，回填在回调里；页面可能先用「空 Cookie」加载一次（表现为刚切回标签就掉登录）。
- 原版行为：无痕 = 独立会话，普通会话的 Cookie 不受影响（原版 `无痕模式` 独立 WebView 会话）。
- 影响：用户只要进一次无痕，多个站点会静默退出登录；已保存的第三方授权态不可恢复。属**数据错误/丢失**。
- 修复方案：
  1. 短期（低风险）：改为「进无痕前 `flush` + 备份整份 cookie 库文件（`app_webview/Cookies` 不可直读时用 `getCookie` 全量枚举 + 记录 host 集合由 `shouldInterceptRequest` 补齐，而非仅主框架）」，退出时整体还原；
  2. 正确做法：无痕标签使用**独立 WebView 数据目录**（`WebView.setDataDirectorySuffix` 不行——进程级），或直接改用「无痕期间禁用持久化 + 退出即 `removeAllCookies`」，并在 UI 明示「退出无痕后需重新登录」；
  3. 至少在 `recordHost` 里补 `shouldInterceptRequest` 的 host，并把 `getCookie` 枚举改为「按 host 记录其所有已知 path」。
- 验收：登录 A 站（含 path=/user 的会话 Cookie）+ 登录第三方 SSO → 进无痕浏览 → 退出 → A 站仍为登录态、SSO 未掉；`CookieManager.getCookie` 前后集合差异为空。

### P0-2 备份/恢复缺浏览器侧用户数据（网站配置、手动/元素拦截规则、主页快捷方式）

- 位置：`core/.../backup/BackupSections.kt:31-39`（`BackupProviders` 只有 settings/bookmarks/history/favorites/scripts/subscriptions/whitelist）；
  `app/.../AppBackup.kt:110-128`（装配同上）；`web/.../SiteConfigStore.kt:16`（独立 DataStore `olfact_sites`）；
  `core/.../adblock/AdBlockManager.kt:408-409`（只导出订阅 + 白名单）；`app/.../HomeShortcutStore.kt:20,30`（`filesDir/home_shortcuts.json`）。
- 现状：`SettingsSectionImpl` 只导出 `olfact_settings` 这一份 DataStore（`AppBackup.kt:411-412`）。
  因此：站点配置（JS/无图/夜间/UA/DoH）、手动网址过滤规则、元素隐藏规则、自定义主页快捷方式 **全部不在备份里**；
  恢复后用户看到「备份成功」但这些配置消失。`shared/manual`/`cosmetic` 的 JSON 在 `files/adblock/`，也不在 zip。
- 原版行为：`14-设置-数据备份弹窗` 的备份覆盖「网站配置/插件/规则」等自有数据。
- 影响：换机/重装即丢用户自建资产，且无任何提示（`degradedReason` 只报模块未就绪）。
- 修复方案：
  1. `BackupProviders` 增加 `sites: ListSection<SiteConfigRecord>`、`manualFilters: WhitelistSection`、`cosmeticRules: ListSection<CosmeticRecord>`、`homeShortcuts: ListSection<ShortcutRecord>`；
  2. `SiteConfigStore` 暴露 `exportAll()/importAll()`（复用现有 JSON 编解码）；`ManualFilterStore`/`CosmeticRuleStore` 暴露导出/合并；
  3. 恢复后调用 `SiteConfigStore.load()`、`AdBlockManager.reload()`（现已存在，会重读 manual/cosmetic）、`HomeShortcutStore` 重载 + 主页刷新；
  4. 备份版本号 +1，旧档缺段按空处理，不报错。
- 验收：配置 2 个站点 + 3 条手动 URL 规则 + 2 条元素规则 + 1 个主页快捷方式 → 备份 → 清数据 → 恢复 → 四项逐条存在且立即生效；旧版 zip 仍可恢复（不崩、不误删）。

---

## 4. P1 清单

### P1-1 站点配置只在 `loadUrl` 入口应用：站内跳转、刷新、保存后都不生效

- 位置：`web/.../BrowserView.kt:293-316`（`applyEffectiveConfig`），调用点仅 `:108,274,365,476,482`（`loadUrl`/`applyConfig`/`setImagesEnabled`）；
  `web/.../BrowserClient.kt:198-227`（`onPageStarted/onPageFinished` 只做隐私/嗅探兜底与 cosmetic CSS）；
  `app/.../SiteConfigsFragment.kt:563-576`（`saveDraft` 不置 `RuntimeFlags.reloadPagesOnResume`）。
- 现状：`BrowserView` 的类注释（`:289-292`）声称「每次主框架导航都会走一遍：从 A 站跳到 B 站，站点规则必须当次就换掉」，
  但链接点击、`history.pushState`、`reload()` 都**不经过** `BrowserView.loadUrl`，`applyEffectiveConfig` 不会被调用。
  结果：从搜索结果点进目标站（跨站）时目标站的 JS/无图/夜间/UA 配置不生效；改完站点配置保存后当前页也不刷新，
  手动「刷新」也不会应用（`reload()` 未覆写）。
- 原版行为：站点配置在页面加载时按域名判定并即时生效（`view_domain_config_popup` + `DomConfigsActivity`）。
- 影响：网站配置最常用的入口（点搜索结果进站）实际是**假的**；用户会认为「设了没用」。
- 修复方案：
  1. `BrowserClient.onPageStarted` 中调用 `(view as? BrowserView)?.applyEffectiveForNavigation(url)`；
  2. 该方法比较「新 host 的 effectiveConfig」与当前 `settings`，变化时应用；JS/无图这类只能在文档开始前生效的项，
     用一次性 `reload()`（带 `skipOnce` 标记避免死循环）或 `WebViewClient.shouldInterceptRequest` 前无法处理时接受一次重载；
  3. `SiteConfigsFragment.saveDraft` 成功后置 `RuntimeFlags.reloadPagesOnResume = true`；
  4. `BrowserView` 覆写 `reload()` → `applyEffectiveConfig(url)` 后再 `super.reload()`。
- 验收：给 `example.com` 关 JS/无图 → 从百度搜索结果点进该站 → 图片不加载、JS 不执行；改配置保存返回 → 当前页自动刷新并生效；
  同页手动刷新后仍生效；访问其它站不受影响。

### P1-2 `target=_blank` / `window.open` 不会开新标签（`onCreateWindow` 永不触发）

- 位置：`web/.../BrowserView.kt:153,157`（`javaScriptCanOpenWindowsAutomatically=false`、`setSupportMultipleWindows(false)`）；
  `web/.../BrowserChromeClient.kt:90-135`（`onCreateWindow` 两段式实现）；
  `app/.../WebBrowserSurface.kt:325-326`（注释「页面 target=_blank / window.open：开新标签」）。
- 现状：全仓没有任何 `setSupportMultipleWindows(true)`（grep 仅 `BrowserView.kt:157`）。
  Android 文档：`supportMultipleWindows=false` 时 `WebChromeClient.onCreateWindow` 不会被调用，且所有窗口都在同一 WebView 打开。
  因此 `onNewWindowUrl`（含两段式 transport 代码）是**死代码**；`window.open` 还被 `javaScriptCanOpenWindowsAutomatically=false` 额外限制。
- 原版行为：新窗口/新标签打开（原版是多窗口 TabManager，`view_stub_browser_bottom` 的窗口角标即为此设计）。
- 影响：网页里的「在新窗口打开」失效，当前页被导航走，用户丢失原页面；注释/文档与实现相反。
- 修复方案：`BrowserView.init` 改 `setSupportMultipleWindows(true)` + `javaScriptCanOpenWindowsAutomatically=true`，
  依赖已实现的 `onCreateWindow` + `openInNewTab`（`WebBrowserSurface.kt:540-553`）承接；
  若担心 `window.open` 滥用，可按「是否用户手势」在 `onCreateWindow` 里过滤（`isUserGesture`）。
- 验收：任意页面点 `target=_blank` 链接/`window.open` → 新标签打开且原页不动、标签角标 +1；广告站点自动弹窗不产生新标签（按手势过滤）。

### P1-3 网站配置字段只有 7 项，原版 17 项（站点级差异化能力缺失）

- 位置：`web/.../SiteConfig.kt:6-20`、`SiteConfigStore.kt:88-108`（JSON 只写 7 个键）、
  `app/.../SiteConfigsFragment.kt:290-364`（编辑器 7 行）。
- 原版（E1 `view_domain_config_popup`）：禁用广告拦截、禁用 AdblockPlus(Pro)、禁用网页插件、禁用嗅探提示、禁用悬浮嗅探、
  根据嗅探记录自动播放、下载文件强提示、下载文件无需确认、唤起应用设置、自定义 UA 标识、跳转外部网站策略、
  禁止获取位置、剪贴板写入拦截、禁用强力拦截、禁用护眼模式、禁用返回不重载、禁用强制新窗口。
- 影响：用户在「某站被广告拦截弄坏 / 某站不该自动播放 / 某站禁止定位」时无站级开关，只能全局关功能。
- 修复方案：`SiteConfig` 增字段（建议按原版语义分组）：`adBlockEnabled`、`userscriptEnabled`、`sniffTipEnabled`、
  `webConfirmDownload`、`strongTip`、`openApp`、`allowLocation`、`clipboardBlock`、`eyeCare`、`backNoReload`、
  `forceNewWindow`、`externalLinkPolicy`；`mergeInto(BrowserConfig)` 逐项覆盖；
  `BrowserClient`/`WebBrowserSurface`（adblock hook、下载确认、`allowLocation`）、`BrowserFragment.handleBack` 读取站点覆盖。
- 验收：给站点关掉广告拦截 → 该站请求不再被拦、其它站照旧；站点关下载确认 → 只该站不弹确认；站点禁止定位 → `onGeolocationPermissionsShowPrompt` 拒绝。

### P1-4 「网络日志」默认不可用：默认关闭 + 需开发者模式，且空态指路文案错误

- 位置：`app/.../AppSettings.kt:165`（`more.web_log` 默认 `false`）、`app/.../ui/settings/pages/DevFragment.kt:73-100`
  （只有开启「开发者模式」后才显示「网页请求日志」开关）、`app/.../ui/browser/NetworkLogFragment.kt:133-143`
  （空态文案：去「设置 → 更多设置 → 网页日志」）。
- 现状：主菜单第 8 格「网络日志」永远先看到空态；真实路径是「更多设置 → 开发者选项 → 开发者模式 → 网页请求日志」，
  空态指引的「更多设置 → 网页日志」不存在（`SettingsSpecs.kt:576-637` 的 more 页无此项）。
- 原版行为：`网络日志` 直接展示网页请求记录（`layout_web_view_debug` / `view_debug_popup`）。
- 影响：功能「看起来没做」；按提示找不到开关 → 认为应用坏了。
- 修复方案：把「网页请求日志」从开发者模式里提出来（放「更多设置」页或网络日志页头开关），默认改为**随页面打开自动开启**（环形 300 条，零文件 IO），
  或至少修正空态指路文案并加一键开启按钮（`Nav.push(DevFragment())` 已有，改为直接 toggle）。
- 验收：新装应用点主菜单「网络日志」→ 有当页请求记录；或页内一键开启后立刻出现记录；空态文案与实际路径一致。

### P1-5 原版浏览器二级菜单的「保存网页 / 离线页面 / 标记广告 / 开发调试」无实现且无说明

- 位置：全仓 grep `保存网页|离线页面|saveWebArchive|MHTML|标记广告|开发调试` = 0 命中。
- 原版（E1 `view_browser_sub_menu_popup`）：页内查找 / 开发调试 / 翻译 / 保存网页 / 离线页面 / 标记广告 / 查看源码 /
  无图模式 / 护眼模式。
- 影响：TECH-PLAN 未列这三项为裁剪（`§1.2` 只砍规则引擎/小程序/迅雷/磁力/投屏等），属**静默裁剪**，违反简报「不允许静默裁剪」。
- 修复方案：至少实现「保存网页」（`WebView.saveWebArchive` 或 DOM 序列化 + 单文件 HTML 落盘 + 下载中心条目）与「离线页面」列表；
  「标记广告」复用 `ElementPicker` 并落到 `ManualFilterStore`/`CosmeticRuleStore` 双写；
  「开发调试」可复用现有 `DevFragment`/`SourceViewActivity` 或明确写入 TECH-PLAN 裁剪表并给理由。
- 验收：任一文章页可「保存网页」并在文件管理看到离线副本；离线页面列表可打开；「标记广告」后该 URL/元素被拦。

### P1-6 「搜索建议来源」是死语义：没有任何在线建议请求

- 位置：`web/.../SuggestionEngine.kt:43-79`（只有本地历史/提链/搜索行，无网络）、
  `app/.../ui/browser/UrlSuggestPopup.kt:138-155`（`SUGGEST_SOURCE` 只决定「百度/必应/Google 搜索」文案）、
  `app/.../BrowserFragment.kt:926-929` + `SettingsSpecs.kt:74-84`（文案声称「在线建议来源」）。
- 现状：下拉候选 = 本地提链 + 历史 + 一条搜索行；选「百度/必应/Google」只改变这条搜索行的引擎与文案，没有任何建议词请求。
- 原版行为：地址栏输入即拉取所选来源的联想词（`view_pop_web_input_engines` 的 `搜索分组`/`loading...`）。
- 影响：设置项文案与实际能力不符；用户以为能关「在线建议」，其实本来就没有。
- 修复方案：二选一——(a) 实现建议接口（百度 `sugrec`/必应 `api/v1/suggestions`，走 `AppDns`+DoH，200ms debounce，失败静默回退本地）；
  (b) 若决定不做，把设置项改名为「搜索建议引擎」并在文案中明确「仅本地候选」，同时把 `SUGGEST_SOURCE` 语义收窄为「搜索行引擎」。
- 验收：(a) 输入「天气」出现 3–8 条联想词，关闭后只剩本地候选；(b) 文案与实现一致，无「在线」字样。

### P1-7 图片长按菜单按 URL 扩展名判定图片，无扩展名/CDN 图片拿不到图片菜单

- 位置：`app/.../ui/browser/LongPressSheet.kt:246-251`（`looksLikeImage` 只看 `.png/.jpg/...`）、`:208-220`（图片分支）。
- 现状：`LongPressTarget.imageUrl` 已由 `hitTestResult` 给出（真实图片命中），但 `LongPressSheet.actions()` 仍用 URL 后缀二次判定：
  `https://picsum.photos/200`、`.../image?id=123`、`data:image/...`、WebP 无后缀 CDN 都不会出现「全屏查看/保存图片/看图模式/识别二维码」。
- 原版行为：图片长按 7 项（`02-浏览-长按菜单.jpg`）按命中类型给菜单，与 URL 形态无关。
- 影响：现代站点大量使用无后缀图片 URL，图片菜单实际命中率低。
- 修复方案：`LongPressTarget` 增加 `isImage` 标志（由 `hitTestResult.type == IMAGE_TYPE` 置位），`LongPressSheet` 用该标志而非后缀；
  `looksLikeImage` 仅作兜底（链接本身是图片时仍可「全屏查看」）。
- 验收：对 `https://picsum.photos/200` 长按 → 出现 7 项图片菜单；对普通链接长按 → 不出现图片项。

### P1-8 「查看源码」只有链接长按入口，取的是当前页源码

- 位置：`app/.../LongPressSheet.kt:225`（仅非图片链接分支）、`:300-305`（`viewSource` 优先用 `BrowserSession.current().url`）、
  `SourceViewActivity.kt`（页面本身可用）。
- 现状：想「查看当前页源码」必须先长按页面里某个链接；若页面没有链接，只能去地址栏复制 URL 后另找入口（无）。
- 原版行为：`view_browser_sub_menu_popup`/`view_web_bottom_fragment` 均有「查看源码」，直接针对当前页。
- 影响：可达性缺陷，用户找不到。
- 修复方案：主菜单「工具箱」加「查看源码」（当前页），并在 `MainMenuSheet` 或 `ToolsFragment` 里调用
  `SourceViewActivity.newIntent(context, BrowserSession.current()?.url, title)`。
- 验收：任意页（含无链接页）2 次点击内打开源码页，内容为当前页 outerHTML。

---

## 5. P2 清单

| ID | 问题 | 位置 | 影响 / 建议 |
|---|---|---|---|
| P2-1 | 死键 `more.notify`（0 消费者、无 UI）、`ad.count_day`（0 消费者） | `AppSettings.kt:162,114` | 删键或接通知总开关；`ad.count_day` 是 `BlockStats` 的重复设计，删 |
| P2-2 | 设置键双份定义：`K.HOME_WALLPAPER/HOME_WALLPAPER_PATH/HOME_ICON_COLOR/PROTOCOL_AGREED/AUTO_UPDATE/UPDATE_URL/UPDATE_CHECK_AT/BACKUP_IDENT` 与 `HomeK.*` 同名重复，`K.*` 那份无消费者 | `AppSettings.kt:30-32,167-175` vs `HomeKeys.kt:20-35` | 默认值/注释已出现漂移（`HOME_ICON_COLOR` 注释不同）；统一到一处，避免下次改默认值只改一边 |
| P2-3 | 「强制页面缩放」改回 100% 不生效（`setInitialScale` 只在 `!=100` 时调用，无法复位） | `BrowserView.kt:305-308` | 记录已应用的 scale，回到 100 时用 `setInitialScale(100)` 或 `reload` 后视为默认；否则用户以为设置卡住 |
| P2-4 | 长按下载/保存图片用系统默认 UA，不是用户选择的 UA 预设 | `BrowserDownloadMetadata.kt:30-32`、`LongPressSheet.kt:378` | 需要桌面 UA 的资源会 403；改为从 `ActiveSurface` 取当前 `settings.userAgentString` |
| P2-5 | `NetworkLogActivity` 是死 Activity（manifest 声明、自带全套 UI，全仓无调用方） | `AndroidManifest.xml:176`、`NetworkLogActivity.kt` | 删类+manifest，或把面板页入口指回它；现在只增加维护面 |
| P2-6 | 页内查找只能从长按菜单进 | `BrowserFragment.kt:241,648-654` | 底栏/主菜单加「页内查找」，原版 `view_stub_main_search` 常驻入口 |
| P2-7 | 地址栏缺「复制/粘贴/剪切」浮层与「清空搜索记录/编辑关键词/搜索分组」 | `UrlBar.kt`、`BrowserFragment.kt:343-377` | 对齐 `view_pop_web_input`/`activity_search_v2`；至少补粘贴与清历史 |
| P2-8 | 脚本菜单命令只在「设置→脚本→更多」里；README 声称「GM_registerMenuCommand 接入浏览器菜单」 | `ScriptFragment.kt:823,913-1054`、`README.md:180` | 浏览器长按/主菜单加「脚本命令」入口，或改 README 文案 |
| P2-9 | 无插件库/在线脚本市场（原版 `activit_js_list` 的「插件库」） | `ScriptFragment.kt` | 可用 GreasyFork 搜索页浏览器内打开兜底；至少在 UI 说明 |
| P2-10 | 元素点选器缺原版节点树面板（节点/HTML/父/兄/弟/子）与「预览/编辑规则/重置/清除拦截/拦截网站跳转」 | `ElementPicker.kt`、`layout_web_view_debug` | 选择器可手改已够用；补「预览命中数」与「清除该站拦截」即可 |
| P2-11 | 白名单只有一行一个的批量文本框，无站点列表/搜索/单删 | `AdBlockFragment.kt:205-218` | 拆成列表页（原版 `fragment_adblock_whitelisted_domains_settings`） |
| P2-12 | DoH L2 需 Android 10+（`ProxyController`），设置页未声明；`doh.sticky` 无 UI | `ProxyBridge.kt:33`、`AppSettings.kt:129` | 页脚注明版本要求；`doh.sticky` 要么加开关要么删键 |
| P2-13 | README「无痕与普通标签共用 Cookie」已过时（实际已做容器隔离） | `README.md:167-168` vs `CookieJar.kt` | 改文档，避免与 P0-1 的修复方向冲突 |
| P2-14 | 「启用 UserScript」开关不刷新当前页，切换后当前页无变化 | `ScriptFragment.kt:879` | 置 `RuntimeFlags.reloadPagesOnResume`（与其它网页开关一致） |
| P2-15 | 搜索引擎硬编码 4 项，无增删改/排序/分组/搜索模式 | `LinkExtractor.kt:124-171` | 原版 `SearchEngineMagActivity` 能力；至少支持增删自定义引擎 |
| P2-16 | 长按菜单无「加入收藏」（原版 `view_web_bottom_fragment`） | `LongPressSheet.kt:171-244` | 加入 `FavoriteStore` 写入入口 |
| P2-17 | 「下载免确认」在无法拿到 Activity 时静默降级为直接入队 | `WebBrowserSurface.kt:383-393` | 与「宁可多问一次」相反；改为 toast 提示后入队或暂存待确认 |

---

## 6. 建议实施顺序

1. **P0-1（Cookie 容器）**：先止血（补 host 采集 + 明确提示），再决定是否改「退出即清」策略。这是唯一会破坏用户既有登录态的问题。
2. **P0-2（备份补段）**：纯增量，风险低，收益高（换机场景）。顺带把 `HomeShortcut` 补进去。
3. **P1-1（站点配置应用点）**：一处 `onPageStarted` + `reload` 覆写即可让「网站配置」从假变真；随后 P1-3 补字段才有意义。
4. **P1-2（新窗口）**：`setSupportMultipleWindows(true)` 是 1 行改动，但要回归「广告弹窗」体验，建议与 P1-3 的站点级开关一起做。
5. **P1-4（网络日志可达）**：开关前移 + 文案修正，纯 UI。
6. **P1-6 / P1-7**：建议入口/判定的小改动，能显著提升「感觉做完了」。
7. **P1-5（保存网页/离线页面）**：工作量最大，建议单独立项；若不做，必须先写入 TECH-PLAN 裁剪表并给理由。
8. P2 批量清理：死键（P2-1/2-2/2-5）、文案（P2-8/2-13）、入口（P2-6/2-8/2-16）。

并行注意：P1-1 会动 `web/BrowserView.kt` + `web/BrowserClient.kt` + `app/WebBrowserSurface.kt`（B 组与浏览器壳文件），
P1-3 会动 `SiteConfig.kt`/`SiteConfigStore.kt` 与设置页；两组若并行需先约定 `SiteConfig` 字段命名与 JSON 键。

---

## 7. 已修 / 已过时（不再重复报）

以下为 parity-matrix（2026-12-19）与旧审计中已报、HEAD 已修的问题，逐条给代码证据：

| 旧问题 | 旧结论 | HEAD 证据 | 判定 |
|---|---|---|---|
| C8 `SiteConfigStore` 零调用、无列表/编辑页 | 未实现 P1 | `WebBrowserSurface.kt:163-164`（`siteConfigProvider`）、`:221-223`（DoH 覆盖）、`SiteConfigsFragment.kt`（列表+编辑器，主菜单第 15 格/更多设置/UA 页三入口） | 🔁 已修 |
| C7 按站点 UA 通路未接（`UaManager.siteConfigs` 恒 `{null}`） | 部分 P1 | `WebBrowserSurface.kt:158-162`、`UaManager.kt:18-23`、`SiteConfig.effectiveUaPreset` | 🔁 已修 |
| B9 主菜单 3 格语义替换（悬浮嗅探/网络日志/阅读模式/网站配置） | 部分 P1 | `MainMenuSheet.kt:143-173` 15 格同名同序，四格均接真实后端 | 🔁 已修 |
| C4 图片长按缺 4 项 | 部分 P0 | `LongPressSheet.kt:208-220` 七项齐全 + 真实后端（ImageViewer/ElementPicker/ManualFilterStore） | 🔁 已修（新问题见 P1-7） |
| C11 网络日志只有应用运行日志 | 未实现 P1 | `web/.../NetworkLog.kt`、`BrowserClient.kt:180-194`、`NetworkLogFragment.kt` | 🔁 已修（可达性见 P1-4） |
| C12 查看源码缺失 | 未实现 P2 | `SourceViewActivity.kt`、`BrowserView.kt:418-424` | 🔁 已修（入口见 P1-8） |
| C9 阅读模式被裁剪 | 裁剪 P1 | `ReaderActivity.kt`（Readability + 字号/主题/进度/朗读） | 🔁 已实现（不再是裁剪） |
| F4/F5 无手动网址过滤、无元素拦截管理 | 未实现/部分 P1 | `ManualFilterStore` + `CosmeticRuleStore` + `AdBlockFragment.kt:246-450`（两个子页） | 🔁 已修 |
| 死键 `ui.back_no_reload` / `ui.allow_location` / `ui.continue_play` / `ui.force_new_window` / `ui.suggest_source` / `web.page_zoom` / `web.double_tap_zoom` | 21 个死键 | `BrowserFragment.kt:535,771-779`、`WebBrowserSurface.kt:328,524`、`BrowserClient.kt:291-296`、`UrlSuggestPopup.kt:141`、`BrowserView.kt:306,393` | 🔁 已接线（`suggest_source` 语义问题另记 P1-6） |
| P0-1 网页下载无确认、文件名不可改 | P0 | `WebBrowserSurface.kt:360-394`、`WebDownloadConfirm.kt`（含 `NO_CONFIRM` 短路） | 🔁 已修 |
| P0-5 外部下载器 11 种零调用 | P0 | `DownloadQueue`/`DownloadFacade`/`DownloadPolicy`/`AddDownloadSheet`/`DownloaderChooserFragment` 均引用 `ExternalDownloaders`/`DOWNLOADER`/`EXTERNAL_PKG` | 🔁 已接线（下载链路由 media 组复核） |
| 长按下载缺 Cookie/UA/Referer | 部分 | `BrowserDownloadMetadata.kt`、`WebBrowserSurface.kt:363-379`、`LongPressSheet.kt:372-380` | 🔁 已统一 |
| A8 首启协议门禁缺失 | 未实现 P2 | `ProtocolGate.kt`（`HomeK.PROTOCOL_AGREED` 三入口）、`MainActivity.kt:87` | 🔁 已实现 |
| I4 桌面搜索小部件缺失 | 未实现 P1 | `AndroidManifest.xml`（`SearchWidgetProvider` + appwidget meta）、`MainActivity.kt:531-536` | 🔁 已实现 |
| B10 主菜单无模糊材质 | 未实现 P2 | `MainMenuSheet.kt:79-95`、`BlurBackdrop`、`K.GAUSSIAN_BLUR` | 🔁 已实现 |
| H10 清除数据不可多选 | 部分 P2 | `ClearDataDialog`、`SettingsSpecs.kt:512-518` | 🔁 已实现 |

> 注：rc32-rc35 记录中的 WebRTC 默认关闭、UA 预设、油猴增强、AI 抓正文线程、嗅探行绘制、chip 高亮等修复，
> 本轮**静态复核未见回归**（`WebRtcGuard.kt`、`UaFragment.kt`、`GmBridge.kt`、`WebBrowserSurface.url()/title()` 线程门、
> `SnifferAdapter` 内容层背景、`SnifferFragment.lastChipCategory` 均在位），不重复报。

---

## 8. 待补 / 未覆盖

- 真机行为（WebView 实际生效时机、Cookie 容器切换的真实掉登录范围、`target=_blank` 在 WebView 100 的具体表现）需 device 组或后续真机验收；本轮全部为静态结论。
- 「保存网页/离线页面」的工作量评估需先确认是否接受 `saveWebArchive`（MHTML）格式。
- AI 整页翻译的双语注入质量、嗅探/播放链路属 media / AI 组范围，本文只核对入口可达性。
- 原版「查看源码」页是否支持按域名查看规则源码（`activity_html_source` 的 `域名（全局用global）_描述`）未确认，可能不止 outerHTML。
