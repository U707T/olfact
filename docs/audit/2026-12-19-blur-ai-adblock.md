# rc31 交付记录：背景模糊 / AI 入口 / 图标尺寸 / 广告拦截

日期：2026-12-19。基线：`main@53673c0`（rc30 发布文档）+ 工作树中未提交的「加书签与首页快捷方式」
改动（另有 `2026-12-19-bookmark-shortcut/README.md`）。本文件记录本轮复核、改动、验证与仍存差距。

## 1. 问题与证据

| 用户反馈 | 复核结论 | 根因 |
|---|---|---|
| 加入背景模糊 | rc28 只在主菜单接了一个同步全屏截图实现，一级面板完全没有 | 材质只接了 `MainMenuSheet`，而且全尺寸截图 + 全尺寸位图 |
| AI 总结/翻译入口不见了 | 长按菜单里其实还有，但 `ai.translate` 默认值是 **false**，所以「AI 翻译本页」默认被过滤掉；主菜单 rc28 起恢复原版 15 格后 AI 只剩长按菜单底部 | 默认值 + 入口层级过深 |
| AI 会话台不见了 | `AiAssistantFragment` 代码完整，但只能通过长按菜单最底部进入 | 同上；不是功能被删 |
| 工作箱图标过大 | `ToolsFragment` 图标 30dp（24dp 矢量放大 1.25x）、箭头 30dp 粗箭头；设置首页行尾也是 30dp 粗箭头 | 直接照搬了「30dp 盒子」，未区分盒子与图形尺寸 |
| 广告拦截是否好用 | 只靠 2 条内置**节选**（约 60 条）生效；EasyList China 默认禁用；WebView 判定永远按「后缀猜类型」，带 `$script/$image/$xhr` 选项的规则永远失配；`fetch()` 的 `Sec-Fetch-Dest: empty` 未被识别 | 可用但覆盖极低，对中文站点几乎无效 |

## 2. 改动

### 2.1 轻量背景模糊

- 新增 `core/src/main/java/cn/olfact/core/uikit/BackdropBlur.kt`
  - `BackdropBlur.captureView`：1/8 缩小 + 两轮可分离盒式模糊（≈ 高斯），1080×2340 → 135×292（约 150KB）。
  - `BackdropBlur.captureWindow`：真机 API 26+ 用 `PixelCopy.request` 读窗口像素（WebView 是硬件层，
    软件 `View.draw` 可能拿不到内容），缩小、模糊后立即回收全尺寸临时位图（1×1 极端窗口避免
    `createScaledBitmap` 返回原图后误回收）；API 24–25 与单测走同步路径。
  - `SheetBackdrop`：Nav 在 `add` 面板前发起截图，按 generation/请求令牌一次性交付给新挂载的
    `SheetPageView`；`consume` 返回令牌用于回调/销毁时只取消自己的那一次，不误清后一个面板。
    关闭/换页/迟到异步结果按 token 丢弃回收，不跨页面复用旧底图。
- `core/uikit/SheetPage.kt`：`SheetPageView` 内新增模糊层（在 scrim 之下）+ `applyBackdrop`，
  onDetachedFromWindow 按 token 取消等待并回收；没有底图时保持原纯色遮罩（不再调亮）。
  **等待 PixelCopy 时把新面板设为 INVISIBLE**，防止异步拷贝下一帧时把新面板自身拍进底图；
  callback 或 320ms 超时后恢复显示（若截图迟到仍可补上）。
- `app/menu/MainMenuSheet.kt` + `BlurBackdrop.kt`：主菜单改为 PixelCopy 异步路径 + 同步降级；
  每次 expect 带 generation 令牌，dismiss 后迟到的回调既不会写已销毁窗口，也不会误贴到快速重开的
  下一份菜单；遮罩维持原 0.45 压暗（模糊底图不做额外提亮）。
- `app/nav/Nav.kt`：`pushOverlay` 在开启开关时调用 `SheetBackdrop.prepare(window)` 并在
  `executePendingTransactions` 后校验面板类型。
- 开关 `ui.gaussian_blur` 默认改为 **true**；设置文案「主菜单与一级面板」。

### 2.2 AI 入口（不改原版主菜单 15 格）

- `app/data/AppSettings.kt`：`ai.translate` 默认值 `false → true`（关闭开关仍可用）。
- `app/ui/browser/BrowserFragment.kt`：右下角 AI 悬浮按钮（44dp 圆形实底：card 色 Oval + 1dp 描边 +
  2dp elevation + RippleDrawable，`ic_ai` 单色描边；深色网页上可见），点按/长按弹出
  「AI 总结本页 / AI 翻译本页 / 翻译选中文字 / AI 助手对话 / AI 设置」；地址条、查找条、
  空白新标签页、错误页时自动隐藏；show/hide、onPageStarted、showError/hideError、renderBlank、load、
  acceptPageUrl、onResume、showTab 所有出口（含同标签/无 binding/缓存非加载）同步可见性。
- `app/ui/tools/ToolsFragment.kt`：新增 AI 工具卡（总结 / 翻译 / 对话）。
- `app/ui/ai/AiActions.kt`：`prepare(activity, onReady)` 统一快速配置：没有供应商 → 原地
  `promptAddProvider` 表单（DeepSeek/OpenAI/本机 Ollama 预置，远端空 Key 被拦、loopback 可留空）；
  新装预置供应商缺 Key → `promptApiKey` 密码框（只标当前 provider/model，写入本机 Keystore）；
  保存成功后通过 continuation 自动继续原动作（打开总结/翻译、发送或重试）。`promptAddProvider`
  生产优先走 `OlfactServices.aiProviders`（AiAdapter→同一 ProviderStore/SecretBox），
  测试可注入临时 `ProviderStore` + `InMemorySecretBox`。
- 抓正文/选区修正：`openAssistant` 协程返回后 `entryStillCurrent` 校验 Activity 未 finish、
  `ActiveSurface` 仍是同一渲染器、仍在 `BrowserFragment`、同 tab、tab/surface URL 没变；变化即丢弃。
  SUMMARY/TRANSLATE_PAGE 空正文、TRANSLATE_SELECTION 空选区留在原页 toast，不进入必败会话；
  CHAT 无正文仍可进入。`loadContext` 只在初始 mode==TRANSLATE_SELECTION 时把 presetContext 当
  选区，其它来源无 seedText 即无选区；`requiresPage` 纳入 TRANSLATE_SELECTION；快捷「翻译选中」
  无选区先 toast、不加气泡不发请求。
- `app/ui/ai/AiAssistantFragment.kt`：空态按钮改「立即配置」（按缺供应商/缺 Key 分别弹出快速配置）；
  `promptAddProvider/promptApiKey` 保存后自动继续 `sendPrompt`/`retryLast`（取消不丢输入、不加气泡）。
- `app/ui/settings/pages/AiFragment.kt`：功能开关副文案改为实际入口，并如实标注会话每轮约 6000 字上限。
- **未解决（既有）**：长文 SUMMARY 不再走 WebSummarizer/Translator 分块（会话仅注入约 6000 字），
  长文后半段不会进入总结/翻译请求；见 §4。

### 2.3 图标尺寸

- `SettingsRowView` 行尾：`ic_arrow_right`（大号粗箭头）→ `core/uikit_ic_chevron_right` 细 chevron；
  保留原 30dp 盒子（图形视觉约 6.5×11dp）。
- `ToolsFragment` 行图标 / 行尾箭头：30dp 图形直接铺满 → 30dp 盒子 + 3dp 内边距 = 24dp 视觉图形；
  行高仍 46dp，文字 16sp 不变。
- 其它页面同查：下载页菜单图标 32dp 是原版页头动作（`orig_all_home`），保持不变。
- 设置首页入口分组对齐：前 3 卡只放原版项（5 / 2 / 2，小程序为裁剪项），项目自有
  加密 DNS/脚本管理/AI 供应商/UA 管理/隐私与安全/帮助中心统一放第 4 卡；「关于与帮助」行改「关于」。
  基本设置首卡补回「搜索引擎管理」第 5 行；第三卡恢复「历史记录限制 → 历史继续播放提示 →
  强制新窗口打开」。搜索条和 15 行 4 卡结构仍是有意保留的差异（原版无搜索条、10 行 3 卡）。

### 2.4 广告拦截

上一轮已做（保留）：`core/api/AdBlock.kt` 带类型 `shouldBlock` 重载；`ResourceType.fromRequest`
按 `Sec-Fetch-Dest` → `Accept` → 后缀推断；`BrowserClient` 传请求类型；`easylist-china` 默认启用；
`AdBlockManager.start` 先落内置规则再后台更新。按只读审查逐项复核后，本轮再补：

- `SubscriptionStore.kt`：索引 `version` 1 → 2 一次性迁移。旧安装的 `subscriptions.json` 里
  `easylist-china` 是 `enabled=false`（旧默认），新建索引的默认值救不了老用户；加载 version<2
  的索引时把已存在的 EasyList China 设为启用并立即以 version=2 落盘。取舍：旧版无法区分
  「默认没开」与「用户刻意关闭」，因此刻意关闭的也会被重新启用一次；之后用户再关闭不会复活，
  旧版已删除的不重建。`StoreFile.version` 默认取 `CURRENT_VERSION`，配合 `encodeDefaults`
  不会漏写版本又触发迁移。
- `ResourceType.fromRequest(url, accept, secFetchDest, isForMainFrame = false)`：主框架
  （`document` 或无提示）→ `DOCUMENT`；非主框架 `document`、无提示的 `text/html`、
  `iframe/frame/fencedframe` → `SUBDOCUMENT`，`$document` 不再误中 iframe、`$subdocument` 能命中；
  `embed/object` → `OBJECT`；`empty`、`application/json`、`text/event-stream`、
  `application/x-www-form-urlencoded`、XML/纯文本 `Accept` → `XMLHTTPREQUEST`。
  `*`/`*` 且无扩展名的非主框架请求与普通资源无法区分，保守归 `OTHER`（不扩大 `$xhr` 误杀面；
  真机仍需确认 WebView 回传 `Sec-Fetch-Dest`，Chromium 的 fetch/XHR 应为 `empty`）。
  `BrowserClient` 传 `request.isForMainFrame`；主框架仍不进 `shouldBlock`，只修类型语义。
- Parser 选项别名：`xhr` / `fetch` → `XMLHTTPREQUEST`（标准名 `xmlhttprequest` 保留，
  未知选项仍整条丢弃；真实 EasyList China 样本里只见 `$xmlhttprequest`）。
- `AdBlockManager.start()`：总开关关闭时跳过 `updateAll`（本地 ensure/refresh 保留）；
  启用的在线订阅全部在 12 小时内成功检查过则跳过自动更新，混合场景只拉过期的那几条
  （内置清单不计入节流，`ensureBuiltinsInstalled` 会与 APK 资产比对、跟随版本更新）；
  手动「立即更新」仍 `force=true`。`updateAll` / `updateOne` 全部 304/未变更时不再重建引擎
  （引擎尚未建立时仍重建）。
- 添加订阅去重：`AdBlockController.addSubscriptionAsync`（带默认实现，兼容旧实现）+
  `AdBlockAdapter` 只新增并等待该条 `updateOne`；`AdBlockFragment` 不再在全量 `refreshAsync`
  之前调用 `addSubscription`；`AdBlockManager.addSubscription(autoUpdate=false)` 避免后台再拉一次。
- Kotlin 默认规则上限 20,000 → **30,000**，由 `FilterListParser.DEFAULT_RULE_LIMIT` 单点定义，
  `AdBlockConfig` / `AdBlockEngineFactory` / `KotlinAdBlockEngine` / `parse` / `parseFair` 共用；
  旧 20k 在 EasyList China + 两个内置（约 17.3k）之后再启用 AdGuard 就会截断。
- `AdBlockFragment`：MAIN 标题改「广告拦截与订阅」、开关文案改「广告拦截开关」，开关 /
  元素隐藏规则 / 网址过滤拦截 / 网页元素拦截合到同一张卡；`engineReady=false` 文案改为
  「未就绪（暂无可用规则，检查订阅）」；保存白名单后置 `RuntimeFlags.reloadPagesOnResume = true`
  （返回浏览器后重新加载，按白名单放行）；订阅启停/删除后 2.5s 重绘一次计数（纯界面刷新，
  不发起网络更新）。
- `PatternCompiler.kt` 的端口改动不恢复（`^` 分隔符本就接受 `:`；原尝试无必要，避免引入正则风险）。

## 3. 验证

本地（JDK 21 / Gradle 9.7.0 离线，Windows）：

- `.\gradlew.bat --offline testDebugUnitTest`：全模块 **928 用例，0 失败，2 跳过**（web 既有库用例；
  app 236 / core 252 / web 163 / ai 77 / player 55 / download 145）。
- 新增/扩展用例：
  - `BackdropBlurRobolectricTest`（5）：真实灰度模糊断言、135×292 尺寸、一次性消费、等待 PixelCopy 时
    面板隐藏且超时恢复。
  - `MainMenuBlurRobolectricTest`（2）：开启时主菜单 Dialog 里确实有 135×292 BitmapDrawable 且 15 格
    文案齐全；关闭时无模糊底图，退回纯色遮罩。
  - `SheetVisualAlignmentTest`（4）：30dp 盒子 + 3dp 内边距 / 细 chevron / 15 格不变 / 工具箱 AI 卡。
  - `AiEntryDiscoverabilityTest`（7）：默认开关、实底圆形 FAB 像素、菜单项、缓存换绑/回前台同步、
    离开/切标签/URL 变化丢弃旧快照、空正文/空选区提示、划词上下文语义。
  - `AiQuickConfigTest`（4）：缺 Key 快速配置保存并继续、远端空 Key 被拦、本机 Ollama 可留空、
    「管理供应商」进设置页（临时 ProviderStore + InMemorySecretBox，未直接验证 AndroidKeyStore）。
  - `AdBlockAuditTest`（9）：主/子框架 document 语义、xhr/fetch 别名、30k 上限下 20,500 条不截断、
    真实 EasyList China + 两条内置 asset 共 17,345 条不截断且 4/4 典型广告命中、正常内容 0 误伤。
    真实 EasyList 样本取自本机 `D:/caches/olfact-filter-test/`，CI 无样本时该条自动跳过。
  - `AdBlockStartupUpdateTest`（11）：总开关关闭不联网、12h 节流、混合场景只拉过期订阅、手动强制更新、
    304 不重建、引擎未建仍重建、新增只拉一条。
  - `SubscriptionStoreMigrationTest`（6）：v1 迁移、新建默认、迁移后关闭不复活、旧版已删除不复活。
- `.\gradlew.bat --offline lintDebug :app:assembleDebug`：**BUILD SUCCESSFUL**。
  lint 六模块全部 0 error：app 312 / core 33 / web 27 / ai 7 / player 15 / download 16 warnings（均不拦发布）。
  首次 lint 暴露 `PixelCopy` API 26 而 minSdk 24，已加 `SDK_INT >= O` 守卫后通过。
  Debug APK 产出：`app-arm64-v8a-debug.apk` 16,283,911 字节、`app-armeabi-v7a-debug.apk` 16,282,481 字节。
- 预览图（Robolectric 原生绘制，1080×2340）：`app/build/preview/menu-blur.png`（真实主菜单 + 模糊背景，
  15 格与底部三动作可核对）、`page-tools.png`（24dp 视觉图标 + AI 工具卡）、`page-settings.png`
  （前 3 卡 5/2/2 与原版结构对齐）、`backdrop-blur-panel.png`（合成灰度底图的面板压暗测试）。
  已另存一份到 `docs/audit/2026-12-19-blur-ai-adblock/previews/` 供复核（不是真机截图）。
- 提交/CI/Release 验收见 §5。

## 4. 仍需跟进 / 未验证

- **真机未验证**：PixelCopy 实际窗口内容（WebView 硬件层）、WebView 请求头是否带 `Sec-Fetch-Dest`、
  模糊时延/内存、输入法与返回手势。Robolectric 只能证明同步降级路径与状态机；Android 7.x
  没有 PixelCopy，同步软件绘制可能拿不到 WebView 硬件层画面，仍会退回纯色遮罩。
- **AI 长文仍有限**：会话每轮注入约 6000 字；原 WebSummarizer 的分块摘要没有接回会话页，
  长文总结/整页翻译后半段不进入请求（README 已列为已知限制）。本轮未改 AI 模块存储/会话上下文协议。
- **Rust 广告引擎未随默认 Release 打包**：`.github/workflows/ci.yml` 的 `build-adblock-rust` 是手动 job，
  发布 job 不依赖它；默认 APK 用 Kotlin 降级引擎（规则上限已提到 3 万条：EasyList China + 两条内置
  实测 17,345 条，为再启用 AdGuard 留余量；未用 AdGuard 真实清单验证总量）。
  需要更强规则覆盖时应在发布前手动构建 `libadblock_ffi.so` 并重新打包。
- **原版差距（历史已有记录，本轮未全部处理）**：规则引擎/小程序/迅雷/磁力/投屏协议等按 TECH-PLAN 裁剪；
  设置首页为 15 行 4 卡（前 3 卡 5/2/2 对齐原版，自有 6 项集中第 4 卡），顶部搜索条仍保留（原版无）；
  各设置子页仍是全屏 `PageHeader` 而非原版外观/手势页的圆角浮层，工具箱为原生能力适配；
  部分设置键仍无 UI 消费（如 `PRIVACY_DO_NOT_TRACK` / `NOTIFY` / `AD_COUNT_DAY`），本轮未清理；
  阅读模式/网站配置/网络日志是应用原生实现而非原版规则页。
- **AI 会话台**：未做 Via 的持久化 thread 列表 / 导出 / 消息预览；遵循项目单模型字符串
  设计，不伪造模型列表接口。会话本身可经悬浮按钮与工具箱进入；无供应商/缺 Key 有快速配置入口。
- **广告拦截**：不支持 uBO scriptlet / 过程化规则（解析阶段丢弃，这是安全取舍）；元素隐藏上限 800；
  强力拦截、移除悬浮广告、Adblock Plus 订阅/Pro 仍按原记录裁剪。
- **广告拦截（本轮新增的未验证/取舍）**：WebView 是否回传 `Sec-Fetch-Dest` 仍需真机确认；缺失时
  `Accept` 只有 `*`/`*` 且无扩展名的 fetch/XHR 仍归 `OTHER`（保守，宁可少拦不误杀），
  带 `application/json` 等提示的仍按 XHR。旧安装 v1→v2 迁移会把曾经刻意关闭的 EasyList China
  重新启用一次（见 §2.4 取舍），之后关闭不复活。30k 上限未用 AdGuard 真实清单验证；若合计超限
  仍会按订阅公平配额截断并在设置页 `degradedReason` 标出未完整加载的订阅。添加订阅后的等待与
  启动自动更新/手动全量更新之间没有全局下载互斥（`refresh()` 有串行锁，下载不互斥），极端并发
  下同一条可能被重复请求，但不丢规则。

## 5. 发布验收（rc31）

1. 提交 `fdf624537c7da159966fd52ebffc9dc3b09448cd` 已推送 `main`；main 验证 CI
   [run 50491991935](https://github.com/U707T/olfact/actions/runs/50491991935) 成功
   （unit tests + assembleDebug；普通分支不跑 lint/原生库/发布）。
   （另：前一个 docs-only main 提交 `53673c0` 的 CI 曾有 18 条 Robolectric 用例因
   `MavenArtifactFetcher` 运行时依赖下载失败而红，属网络/缓存瞬态；本次 main 与 tag 均通过。）
2. 注释 tag `v1.0.0-rc31` 指向同一提交；标签 CI
   [run 50492587284](https://github.com/U707T/olfact/actions/runs/50492587284) 成功：
   全模块单测、六模块 lint、assembleDebug、native DoH proxy、签名 Release 构建、JNI/签名检查与发布。
   `libadblock_ffi.so` 手动 job 未触发（skip），默认 APK 仍使用 Kotlin 引擎（30k 上限）。
3. [GitHub Release v1.0.0-rc31](https://github.com/U707T/olfact/releases/tag/v1.0.0-rc31) 已发布：
   `draft=false`、`prerelease=true`、`publishedAt=2026-12-19T13:31:08Z`、`assetCount=2`，两个附件均
   `state=uploaded` 且大小非零：
   - `app-arm64-v8a-release.apk`：18,599,785 字节；
     GitHub Release 摘要 `sha256:3400422a0bbeec436c19c13f71e8f7dc3c04a412bed9880a69c9dcf2b49e0cc6`。
   - `app-armeabi-v7a-release.apk`：14,027,221 字节；
     GitHub Release 摘要 `sha256:f41703aeff4bd5de71e692ddc94e1510309625ccdc859855afe177dafb7bffc4`。
4. 摘要来自 Release API 元数据；本机未下载签名 APK 做独立内容/签名验证，签名与 JNI 检查在标签 CI
   执行。真机仍未验证（见 §4）。
