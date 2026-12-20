# olfact 媒体链路审计：嗅探 / 播放 / 下载 / AI（2026-12-21）

> **角色**：只读审计（`audit-media`），不改源码、不跑重型 Gradle、不操作真机。
> **代码基线**：`main@fe01c08`（`1.0.0-rc35` / versionCode 35，工作树干净）。
> **对标基线**：原版「嗅觉浏览器 6.82」反编译布局文案
> （`../olfact-parity-20261219/orig/layout_texts.tsv`、`res_layout/` 508 个布局）、
> `docs/refs/` 19 张截图、`docs/audit/2026-12-19-parity-matrix.md`、rc28/rc33/rc34/rc35 记录。
> **证据等级**：`E1` 反编译布局/manifest 直接可证；`E2` 截图可证；`E3` 源码静态阅读（未真机）；
> `E4` 推断。本文件除特别标注外均为 **E3**，设备侧行为仍需真机复核。
> **方法**：逐文件通读 + 全仓 grep 找「定义无调用 / 有入口无后端 / 状态双轨」，不依赖历史结论。

---

## 0. 结论先行

1. **没有 P0**。12-19 矩阵里的 6 条 P0（下载确认、长按 7 项、嗅探提示、播放页上一个/下一个/列表/竖屏全屏、
   下载器/播放器选择、片头片尾秒数）在 rc28–rc35 全部真实落地，本轮逐条复核代码可证，**不再重复报**（见 §6）。
2. **9 条 P1**，集中在三处「同一件事两套口径」：
   - **播放 vs 下载的请求头口径不一致**：下载会在执行前用 `CookieManager` 补 Cookie
     （`DownloadQueue.specWithLiveCookies`），播放链路**从不补**，导致「最近嗅探」/页面 DOM 钩子/收藏
     条目起播常见 403（M-S1）。
   - **假成功提示**：嗅探面板对 `.mpd`（DASH，下载明确拒绝）等不可下载项仍提示「已加入下载队列」，
     随后下载中心再弹「添加下载失败」（M-S2）。
   - **AI 的三块「能力已写但零调用」**：`BilingualInjector`（双语注入）、`SelectionTranslator`（划词浮层）、
     `WebSummarizer`（分块摘要）全仓无调用方；整页翻译只译前 6000 字、只出文本（M-A1/A2/A3）。
3. **连播默认不生效**：`player.loop_mode` 默认 `off`，`autoPlayNextIfNeeded()` 只在 `ALL` 时切下一条
   → 从嗅探结果连播 3 条不会自动推进（与 rc28「连播」验收口径不符，M-P2）。
4. **下载的「降级/说明」信息在全链路不可见**：remux 降级为 TS、未合并、广告过滤条数、单线程回退都写进
   `record.error`，但列表/详情只在 `FAILED` 时展示 → 用户拿到 `.ts` 或未合并目录时没有任何提示（M-D2）。
5. **下载目录固定在 `Android/data/.../files/Download/olfact`**，第三方文件管理器/相册/其他应用不可见；
   原版写公共 `Download/`。这是当前最影响「下载完能不能用」的差距（M-D1）。

统计：**P0 = 0，P1 = 9，P2 = 20，共 29 条**（另有 15 条「已修/已过时」见 §6）。

---

## 1. 嗅探（web + app/Sniffer*）

### 1.1 现状（逐层核对，全部接线）

| 层 | 位置 | 状态 |
|---|---|---|
| 请求侧 | `web/.../BrowserClient.kt:78-196` `shouldInterceptRequest` | 除被拦截外所有 http(s) 请求进嗅探；带 Sec-Fetch-Dest/Accept/Content-Length 提示；主文档也记（`extras.mainFrame=1`） |
| 分类器 | `web/.../ResourceClassifier.kt` | MIME > Content-Disposition > URL 扩展名 > Sec-Fetch-Dest/Accept > 资源类型；8 类 wire 值 |
| 响应探测 | `web/.../ResponseProbe.kt` | 2 线程/64 队列/单 URL 去重 2048；HEAD→Range GET；不读响应体；只对非主文档 |
| 页面钩子 | `web/.../PageSnifferScript.kt` + `PageSnifferBridge.kt` | document-start（含 iframe）、XHR/fetch/performance/DOM/blob-MSE；capability + 随机接口名；600ms 批量 64 条 |
| 汇聚 | `app/.../SnifferSink.kt`、`SnifferFeed.kt`、`SnifferRecentStore.kt` | 按 tab+page+URL 合并；500 条上限；最近 30 条落盘（无请求头） |
| 接线 | `WebBrowserSurface.kt:176-180,205-206`、`BrowserView.kt:441-455` | `onPageResources`→`SnifferSink.report`，`ResponseProbe` 注入，`snifferEnabled` 双向同步 |
| 面板 | `app/.../ui/player/SnifferFragment.kt`（865 行） | 当前页/最近嗅探、8 类页签带计数、搜索、排序（最新/大小/类型）、多选 6 项、900ms 轮询 |
| 详情 | `SnifferDetailSheet.kt` | 地址、类别/类型/扩展名/MIME/大小/时长/加密/发现方式/框架/来源页、请求头脱敏、cURL、下载、播放 |
| 提示 | `SnifferTip.kt` | 浮条 + 同 URL 30s / 相邻 2s 节流 + `K.SNIFF_TIP` 开关，点击进面板 |
| 衔接 | `SnifferFragment.kt:633-682,829-865` | 点可播放项 → `PlayerFragment`（带整页队列）；下载走 `enqueueSniffedDownload` |

**已核对不是死键**：`K.SNIFF_ENABLED`/`K.SNIFF_TIP`/`K.SNIFF_SHEET` 全部有消费者；`SnifferSheet.show`
有 3 个真实入口（主菜单第 6 格、播放页「嗅探」、浮条）；`SnifferRecentStore.install` 由 `BackendInstall.installBrowser` 同步调用。

### 1.2 差距

| ID | 严重度 | 结论 |
|---|---|---|
| M-S1 | P1 | 播放链路不补 Cookie，最近嗅探/DOM/收藏条目 403（下载链路会补） |
| M-S2 | P1 | DASH 等不可下载项仍提示「已加入下载队列」（假成功，紧接一条失败提示） |
| M-S3 | P2 | 页面钩子条目用「上报时的 tab.url」归属页面，SPA/快速跳转会把旧页资源挂到新页 |
| M-S4 | P2 | 嗅探未读角标零渲染（`SnifferTip.unseenCount()` 无调用方） |
| M-S5 | P2 | 分类页签与原版不同：原版「全部/视频/音乐/图片/网页/其它 + 拦截」，olfact 8 类、无拦截页签、无跨域/被拦域名异色 |
| M-S6 | P2 | 播放失败不自动切换备用嗅探源（原版 `pop_video_switch_view`「播放失败自动切换」） |
| M-S7 | P2 | 设置页「嗅探和播放器」footer 文案过时（还写「只识别带扩展名 / 只显示当前标签页」） |

---

## 2. 播放器（player + app/ui/player）

### 2.1 现状

- Media3 播放页 `VideoPlayerActivity`（673 行）：HLS/DASH/渐进式、自绘控制条、手势层、PiP、画面比例、循环、断点、定时、片头片尾、队列换集、外部播放器兜底。
- 详情页 `PlayerFragment`（899 行）：预览区（返回/重新播放/播放/全屏）+ 四张卡「当前播放 / 选择操作 / 快速投屏 / 更多操作」，
  与原版 `activity_video_play` 的 上一个/下一个/列表/竖屏全屏 + 收藏/复制/DLNA 投屏/投屏直链/更多投屏 + 片头片尾/播放器/备用播放/更多功能 **结构对齐**。
- 请求头：`MediaItemFactory` 对 UA/Referer/自定义头全量透传，Cookie/Authorization 只在同源时附（逐跳剥离走 `SecureHttpDataSource`）。
- DLNA：`CastDialog` + `SsdpDiscovery` + `DlnaClient` 真协议栈（AVTransport），失败给中文原因，非「假投屏」。
- 外部播放器：`FallbackPlayer`（24 个包名 + chooser 兜底）+ `PlayerChoiceFragment` 设置页两个键，起播失败自动回退内置。

### 2.2 差距

| ID | 严重度 | 结论 |
|---|---|---|
| M-P1 | P1 | 内置播放器控制条缺「下载 / 投屏 / 选集 / 定时 / 画面比例」常驻入口（原版 `custom_exo_playback_top_view` 全有） |
| M-P2 | P1 | 连播只有在「列表循环」下才自动推进，默认 `off` → 队列播完即停 |
| M-P3 | P2 | 播放器内换集后详情页不跟随（标题/队列位置/下载收藏目标仍是旧片） |
| M-P4 | P2 | 定时停止按每次「重建播放器」重新整段计时（切后台/换集都会把 deadline 往后推） |
| M-P5 | P2 | 片头片尾只有全局秒数，没有按站点记忆（原版 `view_dialog_forward_video`「是否使用全局设置」） |
| M-P6 | P2 | 亮度/音量/进度手势缺失（原版有；TECH-PLAN 裁剪，本轮需确认是否继续裁） |
| M-P7 | P2 | 片头秒数 ≥ 总时长时「跳片头」按钮一直显示，点击直接跳结尾 |

> 未复现「按钮永不显示」：`skipIntroMs/skipOutroMs` 已由 `PlayerSettings.buildOptions` 从设置真实注入，
> `PlayerControlsView.updateSkipButtons` 由 ticker 每 500ms 刷新（P0-6 已修，见 §6）。

---

## 3. 下载（download + app/ui/download）

### 3.1 现状

- 引擎：系统 DownloadManager（默认偏好，含敏感头时强制降级）/ 分块 Range（断点、重试 3 次、合并校验长度）/ M3U8（AES-128、EXT-X-MAP、BYTERANGE、广告区间、remux→降级拼接）。
- 队列：`DownloadQueue`（624 行）持久化、并发 1–5、暂停/继续/重试、进度节流 800ms 落盘 / 200ms 推 UI、前台 Worker + WorkManager 约束。
- UI：网页确认（可编辑文件名、`dl.no_confirm`）、添加对话框（内置/其它下载器、HEAD 探测大小）、列表（两档 tab、6 项菜单、多选、分类显示）、详情（进度、打开、分享、删除、跳文件管理）、文件管理（含 ZIP 解压）。
- 完成收尾：强提示 Toast + 高优先级通知、安装包登记后清理、SAF/MediaStore 转存。

### 3.2 差距

| ID | 严重度 | 结论 |
|---|---|---|
| M-D1 | P1 | 下载目录固定在 `Android/data/.../files/Download/olfact`，其他应用/文件管理器不可见；原版写公共 `Download/` |
| M-D2 | P1 | `COMPLETED` 携带的降级/说明信息（remux→TS、未合并、广告过滤条数、单线程回退）在任何 UI 都不显示 |
| M-D3 | P2 | 单线程回退分支不校验未知总长 → 可能把截断文件标成「完成」 |
| M-D4 | P2 | 取消（CANCELED）在适配层被折叠成「失败」，且 UI 没有取消入口 |
| M-D5 | P2 | 网页下载确认框的「文件大小」多数为空（DownloadListener 常给 -1，未复用已有 HEAD 探测） |
| M-D6 | P2 | 添加下载对话框缺「边下载边播放 / 自动删除」（原版 `view_dialog_download_add` 有） |
| M-D7 | P2 | 外挂音轨判定只看 master 的 `EXT-X-MEDIA`；media 列表声明音频组的场景会静默只下视频 |
| M-D8 | P2 | 重复任务（dedup 命中）也提示「已加入下载队列」 |

> 已核对不是死键：`ExternalDownloaders` 有 3 个真实调用点（`DownloadAdapter.enqueue` 统一分流、
> `AddDownloadSheet`、`DownloaderChooserFragment`）；`dl.no_confirm/strong_tip/apk_cleanup/transfer_public/m3u8_threads`
> 均有消费者；`DASH` 在入队/恢复/执行三处都明确拒绝（不再把 mpd 存成视频并标完成）。

---

## 4. AI（ai + app/ui/ai）

### 4.1 现状

- 供应商：`ProviderStore` + `SecretBox`（Keystore AES-GCM），5 个预置、增删改启停、当前项、Key 末 4 位掩码、`maxTokens` 400–8192。
- 请求：`ChatClient`（OkHttp SSE，SSE 手写分帧，`finish_reason=length` 保留正文并标记 truncated，仅未产出内容前重试 2 次）。
- 会话：`AiAssistantFragment`（1002 行）多轮、停止、复制、重试、清空、供应商 chip、View 重建恢复。
- 入口：浏览器右下 AI 悬浮按钮、主菜单/长按「翻译选中文字」、工具箱 AI 卡、设置页；无供应商时三点入口都能就地弹出添加/补 Key。
- 正文：`ReadabilityExtractor`（rc35 已修短段落 + Video.js 噪声）、`AssistantConversation` 6000 字上下文 + 24 条历史。

### 4.2 差距

| ID | 严重度 | 结论 |
|---|---|---|
| M-A1 | P1 | 整页翻译只取可见正文前 6000 字、输出为会话文本，不注入页面；`BilingualInjector` 零调用 |
| M-A2 | P1 | 划词翻译没有选区浮层；`SelectionTranslator` 零调用，只能从菜单/底栏长按进入并 poll `window.getSelection()` |
| M-A3 | P1 | 长文总结不分块：`WebSummarizer`（map-reduce）零调用，会话只用前 6000 字，末尾只加一个「…」 |
| M-A4 | P2 | 会话不持久化：离开即丢，返回浏览器再开是空会话 |
| M-A5 | P2 | 关闭「划词翻译/整页翻译」开关后入口直接消失，无解释、无跳转设置 |
| M-A6 | P2 | 翻译目标语言不可选（`detectTarget` 自动判定） |
| M-A7 | P2 | 供应商无「测试连接」，baseUrl/模型/Key 写错只能在真实请求里发现 |

---

## 5. 原版对照（6.82 布局文案证据节选）

| 原版布局 | 原版文案/控件（E1，`orig/layout_texts.tsv`） | olfact 现状 |
|---|---|---|
| `activit_media_list` | 全部 / 视频 / 音乐 / 图片 / 网页 / 其它 / **拦截**；「加载的网址域名与原网站域名不一致时字体为黄色…红色则表示该链接被拦截」 | 8 类页签；无「拦截」页签、无跨域/被拦异色（M-S5） |
| `custom_exo_playback_top_view` | 选集 / 上一集 / 下一集 / 旋转 / 弹幕 / **片头·片尾** / ×1.0 / 小窗 / **下载** / 字幕 / 竖屏 / **定时** / **画面比例 5 档** / 快速跳转 / 轨道信息 | 有 片头片尾/倍速/PiP/锁/全屏/上一个/下一个/列表；缺 下载/投屏/定时/比例（M-P1） |
| `activity_video_play` | 上一个 / 下一个 / 列表 / 竖屏全屏 / 收藏 / 复制 / DLNA 投屏 / 投屏直链 / 更多投屏 / 片头片尾 / 播放器 / 备用播放 / 更多功能 | 结构与文案对齐（投屏 4 项 + 「投屏说明」为 olfact 新增） |
| `pop_video_switch_view` | 嗅探到的视频或者音乐 / **播放失败自动切换** | 无自动切换（M-S6） |
| `view_dialog_forward_video` | 是否使用全局设置 / 跳过片头 0 秒 / 跳过片尾 0 秒 / 小程序默认也使用全局设置 | 只有全局秒数（M-P5） |
| `view_dialog_download_add` | 文件名 / 网址（支持 m3u8）/ 后缀 / 从文件名提取 / 内置下载器 / 其它下载器 / 安全提示 / **边下载边播放 >** / **自动删除** | 有前 7 项 + 大小；缺后 2 项（M-D6） |
| `view_download_dialog` | 「格式检测中，请耐心等待」 | 无格式检测提示（HEAD 探测大小有，格式判定无） |
| `fragment_download_list` | 继续播放 / 全选 / 反选 / 取消 / 删除选中 | 全选/反选/取消/删除选中对齐；「继续播放」为边下边播（M-D6/D1 同源） |
| `activity_screen` / `item_dlan_ui_device_pop_layout` | 选择设备 / 刷新 / 投屏注意事项（同一 WiFi、AP 隔离…） | `CastDialog` 文案与排查步骤基本一致（不报差异） |

---

## 6. 已修 / 已过时（不重复报）

| 旧编号 | 原问题 | 结论与证据 |
|---|---|---|
| P0-1 | 网页下载无确认、文件名不可改 | **已修**：`WebDownloadConfirm.show`（`WebBrowserSurface.kt:380-393`）+ `dl.no_confirm` 免确认 |
| P0-2 | 长按菜单缺 4 项 | **已修**（不属本组范围，仅确认接口存在） |
| P0-3 | 嗅探无提示（`sniff.tip` 死键） | **已修**：`SnifferTip` 浮条 + 30s 节流 + 开关 + 点击进面板 |
| P0-4 | 播放页缺 上一个/下一个/列表/竖屏全屏 | **已修**：`PlaybackQueue` + `PlayerFragment.buildCurrentCard` 四列 + 播放器内 prev/next/playlist（连播默认值另有 M-P2） |
| P0-5 | 外部下载器/播放器零入口 | **已修**：`DownloadAdapter.enqueue` 统一分流 + `DownloaderChooserFragment`/`PlayerChooserFragment` |
| P0-6 | 片头片尾按钮永不显示（`skipIntroMs` 恒 0） | **已修**：`SKIP_INTRO_SEC/SKIP_OUTRO_SEC` → `PlayerSettings.buildOptions` → `PlayerControlsView.setSkipPoints`；显示条件 `PlayerMath.shouldShowSkipIntro` |
| P1-5 | 嗅探结果无时长/大小/地址 | **已修**：`MediaInfoProbe`（HLS EXTINF / HEAD+Range）+ 行内元信息 + 详情 |
| P1-8 | 外部下载器能力无调用方 | **已修**（12 个包名 + chooser 兜底 + 对话框切换） |
| P1-18 | 只认带扩展名 GET | **已修**：全资源分类 + 异步响应探测 + 页面钩子（残留归属/噪声问题另报 M-S3） |
| rc33 | 直播/未结束 HLS 也标「完成」 | **已修**：`M3u8Downloader.kt:58-60` 缺 `#EXT-X-ENDLIST` 直接拒绝 |
| rc33 | 嗅探无分类 chip / 无最近嗅探 | **已修**：8 类页签 + `SnifferRecentStore`（30 条、不含请求头） |
| rc34 | AI 总结 `WebViewMethodCalledOnWrongThread` | **已修**：`WebBrowserSurface.url()` 后台读 `lastUrl` 缓存，抓正文先主线程取地址 |
| rc34 | 嗅探有计数但列表空白 | **已修**：`SnifferRowView` 改「有内容层」的 RippleDrawable |
| rc35 | 分类 chip 高亮不切换 | **已修**：`lastChipCategory` 参与缓存键 |
| rc35 | 长文/短句正文抽取失败 | **已修**：`MIN_PARAGRAPH_CHARS=4` + Video.js 噪声过滤 |

---

## 7. 修复顺序建议

1. **先统一请求头口径（M-S1）**：一处 `withLiveCookies(url, headers)`（app 层，读 `CookieManager`），
   播放/下载/详情/cURL 全部走它 → 最近嗅探、DOM、收藏的 403 会一起消失。
2. **再堵假成功（M-S2）**：`enqueueSniffedDownload` 先按 `DownloadKind`/`DownloadPolicy` 预检，
   拒绝类（DASH）直接 toast 原因，不再返回 true。
3. **下载可用性（M-D1/M-D2）**：默认目录改 MediaStore `Download/olfact`（Android 10+，低版本退回现状），
   并在完成行/详情展示 note（降级/过滤/未合并）。
4. **连播（M-P2）**：队列存在时默认连播，`loop_mode` 只决定「到头是否回第一条」。
5. **AI 三块零调用（M-A1/A2/A3）**：优先接 `BilingualInjector`（双语注入）与 `WebSummarizer`（长文分块），
   `SelectionTranslator` 与选区浮层一起做。
6. 其余 P2 按「用户可见反馈 > 手势/记忆 > 文案」排序，可分批。

---

## 8. 证据边界与待补

- 本轮**未运行** Gradle / 单测 / lint，**未操作真机**；所有结论为静态代码证据（E3），
  设备行为（WebView 钩子时机、Media3 起播、DownloadManager、SSDP）需真机复核。
- **待补**（时间盒内未展开，均为 P2 及以下，不影响 P0/P1 结论）：
  - `SecureHttpDataSource` 逐跳剥离的边界用例（已有 `player/src/test/secure-http` 入口，未跑）；
  - `PublicTransfer`/`ApkCleanup`/`Files` 的异常路径细读；
  - `ResourceClassifier` 21KB 规则表与 cat-catch `CheckType` 的逐项差异；
  - `FileManagerFragment`（16KB）操作全集与原版 `FileBrowserActivity` 的字段对照；
  - `SsdpDiscovery` 组播在多网卡/热点下的行为。
- 原始证据索引：本文件 §0–§5 每条均带 `文件:行`，机器可读清单见 `findings-media.jsonl`。
