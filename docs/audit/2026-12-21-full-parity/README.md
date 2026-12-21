# olfact 全量审计与 6.82 UI 复核（2026-12-21）

> 基线：`olfact` rc35（`fe01c08`，versionCode 35），工作树在审计期间并行修复。
> 原版：嗅觉浏览器 6.82（`com.hiker.youtoo`，versionCode 2332）。
> 真机：Redmi Note 7（lavender），Android 12 / API 32，1080×2340，serial `6334a6ab`。
> 本文是汇总报告；逐模块证据见同目录 `audit-app.md`、`audit-browser.md`、`audit-media.md`、
> `device-ui-inventory.md`、`original-apk-ui-inventory.md` 与 `original-ui-catalog.json`。

## 1. 结论

1. 原版 6.82 的可视规模比上一轮矩阵大：静态盘点 **114 个页面/组件、107 个设置项（10 分区）、
   60 组菜单约 210 个动作**；真机本轮拍到 **78 屏**（PNG 81 张，覆盖约 72–80% 的用户可达界面，
   10/10 设置分区与一级页面全覆盖）。
2. olfact 的主干已完成度较高：设置项对账 101 条中 **69 已实现 / 9 部分 / 4 未实现 / 9 裁剪**，
   死设置键从 21 个降到 2 个；主菜单 15 格、下载/书签/历史/播放页壳、嗅探面板等已对齐。
3. 审计发现 **3 个数据/安全级 P0** 并已修复：
   - 网络安全配置把随仓库分发的代理 CA 放进 `base-config`（任意站点可被中间人）；
   - 无痕 Cookie 容器切换会全局清 Cookie，导致普通会话静默掉登录。
   - 备份缺 4 类用户手工数据（快捷方式、手动过滤、元素规则、站点配置）。
4. 另修复 13 项 P1 级问题（备份缺 4 类数据、站点配置不生效、`target=_blank` 失效、
   图片长按判定、当前页源码入口、恢复默认越界、协议文案、播放器定时停止换集重置/连播默认、
   最近嗅探鉴权头、DASH 假成功、下载完成提示、网络日志一键开启）。
5. 仍未复刻的重能力（规则引擎 `hiker://`、小程序运行时、迅雷 SDK、磁力/BT、秘密空间、
   弹幕/字幕、悬浮嗅探、隧道播放、网页投屏、自更新等）继续列为**明确边界**，不是“已完成”。

## 2. 规模与覆盖

| 维度 | 数量 | 证据 |
|---|---|---|
| 原版页面/组件 | 114 | `original-apk-ui-inventory.md`、`original-ui-catalog.json` |
| 原版设置项 | 107（10 分区） | 同上；比旧矩阵 78 多 29 |
| 原版菜单动作 | 约 210（60 组） | 同上 |
| 真机截图 | 78 屏（PNG 81 张，含 3 张纯截图） | `.tools/olfact-adb/original-ui-20261221/` |
| 原版布局资源 | 508 个已解析 | `original-ui-catalog.json` |
| olfact 设置对账 | 101 条 | `audit-app.md` |
| 审计 findings | 71 条（P0 3 / P1 21 / P2 47） | `findings-*.jsonl` |

真机覆盖：首页、首页编辑态、搜索长按菜单、主菜单、设置首页、基本/外观/下载/广告/嗅探/
更多/关于、书签、历史、下载（两档 + 菜单 + 添加对话框）、网站配置、浏览器地址栏、标签页、
播放器详情/控制条/快速投屏、长按图片/链接菜单、阅读模式等。
未拍到：扫码取景、网页内查找、查看源码、网页下载确认、内置二维码页、秘密空间内部、
主页壁纸管理、收藏列表入口、帮助中心、选集/多集、横屏与小部件/通知栏——列入待补。

## 3. 已修复

### 3.0 首页 UI 对照

| 原版 6.82 | rc36 |
|---|---|
| ![原版首页](previews/original-home.png) | ![rc36 首页](previews/olfact-home.png) |
| ![原版编辑态](previews/original-edit-mode.png) | ![rc36 编辑态](previews/olfact-edit-mode.png) |

原版搜索框长按菜单见 `previews/original-search-menu.png`；rc36 的 6 项菜单已按同一顺序复刻。

### 3.1 P0

| ID | 问题 | 修复 |
|---|---|---|
| APP-P0-01 | `network_security_config.xml` 的 `base-config` 信任 `@raw/proxy_ca`，而 `ca.key` 随 Git 分发 | 代理 CA 移入只覆盖 `linux.do` / `ldstatic.com` / `challenges.cloudflare.com` 的 `domain-config`；`base-config` 只信任系统根；新增 `NetworkSecurityConfigTest` 防回归；`certs/SECURITY.md` 标明私钥等同公开值 |
| B-P0-1 | 进出无痕时 `removeAllCookies` + 只回填主框架 `path=/` Cookie，第三方/SSO/PATH 限定 Cookie 永久丢失 | 停止容器交换；无痕只保留“不写历史/URL/最近嗅探”，Cookie 共用；入口首次提示、README/帮助同步；新增 `IncognitoCookiePolicyTest` 守卫 |
| B-P0-2 / APP-P1-01 | 备份只含 7 段，缺首页快捷方式、手动 URL 过滤、元素隐藏规则、站点配置 | 备份格式升 v5，新增四段；旧 v4 按空段兼容；恢复合并而非覆盖；四类重载生效；新增 `BackupFourSectionsTest`、`HomeShortcutBackupTest` |

### 3.2 P1

| ID | 问题 | 修复 |
|---|---|---|
| B-P1-1 | 站点配置只在 `loadUrl` 应用，点链接/刷新/保存后不生效 | `BrowserClient.onPageStarted` → `BrowserView.onMainFrameStarted` 重算；JS/无图/UA 变化时一次性 reload；`reload()` 先应用配置；保存后置 `reloadPagesOnResume` |
| B-P1-2 | `setSupportMultipleWindows(false)` 使 `target=_blank` 永不回调 | 改为 true，`onCreateWindow` 两段式承接；`NewWindowPolicy` 只放行用户手势 + http/https，挡广告弹窗 |
| B-P1-7 | 图片长按按 URL 后缀判定 | `LongPressTarget.isImage` + `BrowserView.lastLongPressTarget`，按内核命中类型判定，后缀只作链接兜底 |
| B-P1-8 | 查看源码只有链接长按入口 | `ToolsFragment` 增加“查看当前页源码” |
| B-P1-4 | 网络日志默认关闭且空态指路到不存在的路径 | 空态改为“立即开启”，直接写 `more.web_log` 并重绘，不再跳设置页 |
| APP-P1-02 | 恢复默认设置 `prefs.clear()` 连 WebDAV 凭据/SAF 授权/协议同意一起清 | `SettingsRepository.resetExcept(keep)`；保留 WebDAV 凭据与排程、转存授权、协议同意、插件排序、阅读器偏好、TTS 语速；对话框文案逐项说明 |
| APP-P1-03 | 恢复后 WebDAV 密码为空但自动备份仍开启，定时备份静默失败 | 导入后检测“URL 有值、密码为空”则暂停自动备份并在恢复结果提示；`syncSchedule` 不再空跑 |
| APP-P1-04 | 首启协议称“不申请定位”，实际会申请定位/麦克风/通知 | 协议第 5 条改为按功能申请的真实清单 |
| M-P2 | 连播只在“列表循环”下生效，默认 off 播完即停 | 队列有下一集即自动连播；“不循环”只在列表末尾停；单集循环仍交给 ExoPlayer |
| M-P1（定时） | 每次换集重新计时，定时停止永远不触发 | 使用绝对截止时间 `sleepDeadlineMs`，连播换集不重置；显式打开新视频才重置 |
| M-S1 | 最近嗅探不持久化请求头，起播会员 m3u8 403 | `SnifferFeed` 增加进程内 `liveHeaders` 旁路（不落盘），播放时补齐 Cookie/Authorization |
| M-S2 | DASH 等不可下载资源仍提示“已加入下载队列” | `enqueueSniffedDownload` 先拒绝 DASH/`.mpd` 并包住异常；调用方提示“暂不支持” |
| M-D2 | 完成状态的降级信息（remux 回退/未合并/广告过滤）不显示 | 下载详情在 DONE 且 error 非空时显示“完成提示” |

### 3.3 首页 UI（本轮复刻）

- 固定 5 个圆形入口：书签 / 下载 / 历史 / 设置 / 小程序。
- 新增“网页小程序”：本地网页快捷方式列表（增删改、点按浏览器打开），承接原版第 5 圆与设置入口；
  hiker 规则运行时不提供，页面内明确说明。
- 自定义快捷方式移到统计卡/壁纸卡下方，不再挤占顶部圆网格。
- 长按任一入口/卡片进入编辑态：黑色 X 角标、底部绿色“＋”、“恢复默认布局”、返回退出。
- 长按首页搜索框：本地音视频 / 设置壁纸 / 在线壁纸 / 图标颜色 / 壁纸管理 / 清除壁纸。
- 设置首页补回“小程序”行，恢复原版第 2 卡“奇妙工具箱 / 小程序 / 数据备份”的顺序。

### 3.4 第二轮补齐（同 rc36）

| 离线页面 | 站点配置（当前站点） | 搜索引擎列表 |
|---|---|---|
| ![离线页面](previews/olfact-offline.png) | ![站点配置](previews/olfact-siteconfig-edit.png) | ![搜索引擎](previews/olfact-search-list.png) |

划词翻译浮层：

![划词翻译浮层](previews/olfact-selection-translate.png)

- **站点配置 14/17**：新增站点级广告拦截、用户脚本、嗅探提示、下载确认、唤起应用、定位、
  返回不重载、强制新窗口 8 个字段，全部有真实消费点；编辑页分「浏览 / 功能与权限」两组。
  仍未接的 3 项是 AdblockPlus Pro、悬浮嗅探、站点级护眼（无对应后端，不做假开关）。
  主菜单「网站配置」现在直接打开当前域名编辑器（无页面时才落回列表），对齐原版入口语义。
- **保存网页 / 离线页面**：工具箱新增“保存当前网页”“离线页面”“标记广告”“开发调试”；
  HTML 快照存 `filesDir/offline`（上限 100 页、坏索引/缺文件跳过、原子写），
  离线页用 WebView 以原 URL 为 base 打开；UI 明示“不打包图片/CSS”。
- **播放器控制条**：顶栏新增“更多”，5 项——下载 / 投屏 / 选集列表 / 定时停止 / 画面比例；
  定时显示剩余时间，比例循环并写回设置；投屏复用 DLNA `CastDialog`。
- **在线搜索联想**：地址栏按“搜索建议来源”请求百度/必应/Google 联想词，
  1.5s 超时/失败静默回退本地候选；`off` 不请求。
- **全局字体缩放**：阅读器/图片查看/源码/网络日志/扫码页统一走 `FontScale`，不再只有主界面生效。
- **死键清理**：删除 `more.notify`、`ad.count_day`。
- **搜索引擎管理**：新增列表页（增删改 / 上移下移 / 设默认），列表存
  `ui.search_engines` JSON；空/坏档回退内置三家，旧 `ui.search_custom` 自动迁移成一条自定义引擎；
  地址栏切换条与下拉搜索行改读动态列表；列表页顶部增加分组切换条（全部 / 已配置分组）。

### 3.5 AI 整页双语对照（第三轮）

- 浏览器 AI 悬浮按钮与工具箱各新增「整页双语对照」入口，保持原「AI 翻译本页」不变。
- 用 `BilingualInjector` 收集段落 → 一次 `chat.complete` 翻译 → 按同长度 JSON 对齐 →
  把译文插到每段原文后面；再次点入口清除双语块（切换语义）。
- 上限 60 段 / 12k 字符；空译文、长度不足、模型不返回 JSON 都有明确提示，不进入会话页、
  不崩溃；注入前校验页面未切换。

### 3.6 AI 划词翻译浮层（第四轮）

- `BrowserView` 注入幂等的 `selectionchange` 监听，通过 `OlfactSelection` JS 桥把选区文本与
  viewport 坐标回报给宿主；
- `BrowserFragment` 在 WebView 上方显示 40dp「译」按钮（选区上方优先、空间不足放下方、
  按 WebView 缩放换算并夹在容器内）；真机发现系统选择工具栏在选区上方，已改为
  **优先放选区下方**，避免被「复制/分享/全选」条盖住；点击复用现有 `AiMode.TRANSLATE_SELECTION` 会话；
- 空选区/滚动/页面导航/View 销毁自动隐藏；位置计算有纯 JVM 测试。

### 3.7 AI 长文分块总结 + 站点级护眼（第五轮）

- `WebSummarizer` 从零调用改为接入「AI 总结本页」：正文 >6000 字时走
  「分段摘要 N/M → 合并成稿」并流式写入会话卡片；短文本保持原单轮路径；
  成稿进入 history 可继续追问；失败可重试、截断有提示。单次最多 12 个分块，
  超长文只总结前 12 块并在成稿末尾标注，避免几十次串行请求。
- 站点配置新增「护眼模式」三态（跟随/开启/关闭），`MainActivity` 按当前页域名
  覆盖全局遮罩，换页/换站立即重算；JSON 短键 `ec`、备份记录同步。

### 3.8 下载默认转存公开目录（第六轮）

- 「自动转存公开目录」默认改为开启：下载完成后把文件复制到系统 `下载/olfact`
  （MediaStore，Android 10+；旧系统直接写公共 Downloads），不再要求先选 SAF 目录；
- SAF 目录仍是可选覆盖；私有目录中的原文件保留，便于应用内文件管理/断点续传；
- 设置页文案同步为「未选择（默认复制到系统「下载/olfact」）」。

### 3.9 长按菜单对齐原版 7 项（第七轮）

- 图片长按一级菜单固定原版 7 项：全屏查看 / 保存图片 / 看图模式 / 复制链接 /
  识别二维码 / 拦截网页元素 / 拦截过滤网址；
- 链接长按一级菜单固定原版 7 项：新窗口打开 / 后台打开 / 复制链接 / 复制文本 /
  外部打开 / 拦截网页元素 / 拦截过滤网址；
- 原有下载、书签、收藏、分享、查看源码、AI 总结/翻译、页内查找、刷新收进「更多」二级 Sheet，
  不再让一级菜单比原版长一截。

### 3.10 首页「最近访问」默认关闭（第八轮）

- 原版首页没有「最近访问」；此前有历史就会显示，破坏首屏结构。
- 新增 `ui.home_recent` 开关（默认关闭），放在「外观/手势 → 主页」；开启后才显示最近 3 条历史。
- 真机默认首页已无该区块，5 圆 + 诗词 + 统计/壁纸结构与原版一致。

### 3.11 悬浮嗅探浮球（第九轮）

- 「嗅探和播放器」新增「悬浮嗅探浮球」开关（默认关闭）；站点配置新增「悬浮嗅探」三态，
  可与全局取交集。
- 发现可播放媒体后在页面右侧显示 50dp「嗅 N」浮球，可拖动；点击打开嗅探结果并清零角标；
  离开页面/切换 Activity 自动移除。
- 未开启时仍保留原来的底部提示浮条，行为不变。

## 4. 仍未收口（按优先级）

### P1

1. **AI 长文分块总结的边界**：已接入 `WebSummarizer`，单次最多 12 块；超长文只总结前
   12 块并标注；整页双语单次只翻前 60 段/12k，
   输出超 `maxTokens` 时整体失败，不会部分注入。
2. **下载是「私有原文件 + 公开副本」双份**：公开目录默认有副本，但应用内下载详情仍指向
   `Android/data` 原文件；删除任务只删私有文件，公开副本需用户自行管理。
3. **站点配置剩余 1 项**：AdblockPlus Pro（缺独立引擎，未做假开关）。
4. **保存网页是 HTML 快照**，不打包图片/CSS/字体；离线页断网只剩文字与内联样式。
5. **搜索引擎管理**已支持增删改/排序/默认/分组筛选。

### P2

- 首页搜索框仍是内联输入，原版是静态框 + 底部搜索面板（26 个搜索源/分组）。
- 设置子页行项目与原版仍有差距（嗅探 22→14、更多 15→7、外观 16→20），部分项是新增替代。
- 网站配置入口语义：原版直接弹当前域名面板，olfact 先进列表页。
- 分享仅 `text/plain`，不支持图片/媒体 stream。
- Room 三表零调用；真实持久化是 SharedPreferences JSON。
- 字体缩放只作用于 MainActivity。
- 两个死键 `more.notify`、`ad.count_day`。

### 明确边界（未复刻）

规则引擎 `hiker://`、网页小程序运行时、迅雷 SDK、磁力/BT、秘密空间/应用密码、
后台音乐/耳机键、弹幕/字幕/音轨、悬浮嗅探/极速播放/隧道播放、网页投屏/遥控投屏、
自更新静默安装、表单记忆、多语言资源。理由见 `README.md` 与 `docs/TECH-PLAN.md`；
本轮没有把它们伪装成“已完成”。

## 5. 验证

### 5.1 本地构建与单测（Windows，工作区 `.tools/android-sdk` + `.tools/gradle-home` 离线）

- `.\gradlew.bat --offline testDebugUnitTest`：**1301 tests / 0 failed / 0 errors / 2 skipped**
  （app 477、core 283、web 231（2 skipped）、ai 78、player 87、download 145）。
- `.\gradlew.bat --offline :app:lintDebug`：**BUILD SUCCESSFUL，0 error / 369 warning**
  （均为既有或提示级；新增代码未引入 error）。
- `.\gradlew.bat --offline :app:assembleDebug`：BUILD SUCCESSFUL，产出
  `app-arm64-v8a-debug.apk` / `app-armeabi-v7a-debug.apk`（约 16.7 MB）。
- 新增回归：`NetworkSecurityConfigTest`、`IncognitoCookiePolicyTest`、
  `BackupFourSectionsTest`、`HomeShortcutBackupTest`、`BackupAutoPolicyTest`、
  `SiteConfigNavigationTest`、`NewWindowPolicyTest`、`LongPressTargetTest`、
  `HomeLayoutUiTest`、`MiniProgramStoreTest` 等。

### 5.2 真机（Redmi Note 7 / Android 12）

- 覆盖安装 rc36 WIP arm64 debug（保留数据）后实测：
  - 首页 5 个圆形入口：书签 / 下载 / 历史 / 设置 / 小程序；
  - 长按任一入口进入编辑态：右上角黑色 ×、底部绿色「＋」与「恢复默认布局」、返回退出；
  - 长按搜索框出现原版 6 项菜单；
  - 设置首页恢复 3 卡 10 项（含「小程序」）；
  - 点「小程序」进入「网页小程序」页（空态与添加按钮正常）；
  - 工具箱「保存当前网页 / 离线页面 / 标记广告 / 开发调试」可见；
    保存 `example.com` 后离线列表显示 `Example Domain · example.com · 刚刚 · 8.6 KB`，
    点按进入离线页（返回/分享/删除正常）；
  - 网站配置「当前站点」编辑器可见新增的广告拦截/用户脚本/嗅探提示/下载确认等字段；
  - 设置 → 基本设置 → 搜索引擎管理 → 列表页显示百度/必应/Google、默认徽标与添加按钮；
  - 长按网页正文选中文字后，选区上方出现「译」按钮（`content-desc=翻译选中文字`）；
  - 证据：`.tools/olfact-adb/original-ui-20261221/90-114-*.png`。
- 悬浮嗅探浮球/站点级护眼为第九轮新增；安装时设备已断开 adb，未在本轮真机复验。
- 仍未做端到端真机验收：站点配置跨站生效、`target=_blank` 新标签、图片无后缀长按、
  当前页源码、四类备份恢复、播放器连播/定时停止/投屏、无痕入口提示。

### 5.3 发布

本轮未提交、未推送、未发 release；CI 与 tag 验收留待确认后执行。

## 6. 残余风险

1. **代理 CA 私钥仍在 Git 历史与 `native/doh-proxy/certs/ca.key` 中**：本轮已把信任范围
   限制到 3 个加速域名并加回归测试，但私钥本身仍等同公开值。彻底修复需要在 CI/构建时
   生成一次性 CA，并同步 `libdoh_proxy.so` 与 `res/raw/proxy_ca.der`；这是一项独立的
   构建链改造，未在本轮强行改，避免破坏 Linux.do 加速。
2. 无痕 Cookie 隔离改为“共用 Cookie、只不记录痕迹”，与原版独立会话仍有差距；
   入口已明确提示，不再静默掉登录。
3. 首页编辑态的「＋」固定在底部，但原版与自定义项同一行；本轮优先保证可见可点。
4. 小程序是本地网页收藏等价物，不是 hiker 规则运行时。
