# olfact browser

用 Kotlin 重写「嗅觉浏览器 6.82」的核心能力：现代化、可维护、轻量。
原版（含规则引擎、迅雷 SDK、磁力、投屏等）只作为视觉与行为参照，范围见
[`docs/TECH-PLAN.md`](docs/TECH-PLAN.md)。

**源码版本：`1.0.0-rc52`（versionCode 52）** ·
[已发布版本](https://github.com/U707T/olfact/releases)

- **minSdk 24 / targetSdk 37**，Gradle 9.7.0 + AGP 9.0.1 + Kotlin 2.3.20，JDK 21
- 纯 View 体系（不引 Compose），release 开 R8 + 资源压缩 + ABI split
- 本地优先定向 JVM 回归；完整 Android 检查和发版按 GitHub Actions 执行

## 功能

- **浏览**：WebView 内核、多标签、默认浏览器接管、DoH（内置/自定义上游）、
  广告拦截（订阅 + 手动网址过滤 + 点选元素隐藏）、UserScript / GM_* 原生桥（`@require`/`@resource`、
  `GM_xmlhttpRequest` 进度/取消/二进制、`GM_download`、`GM_registerMenuCommand`、`GM_openInTab`；正则 
  `@include/@exclude`、脚本更新检查）、**WebRTC 默认关闭**（移除 RTC 接口并拒绝采集，可设置开启）、
  **Via 式 UA 切换页**（8 预设 + 自定义 + 按站点）、页内查找、长按菜单（7 项）、网络日志、查看源码、
  网站配置（按域名 JS/无图/夜间/UA 预设/自定义 UA/DoH）、阅读模式、错误页、网页视频全屏。
  顶部为 Via 式标题栏：点标题进入地址/搜索，长按标题或左侧图标操作链接，**标题左右滑动切换相邻标签**
  （84dp 阈值、横向占优、两端不循环）；空白标签在标签内嵌主页，底栏「主页」一键退出当前网页。
- **多窗口**：从底部升起的 Via 式抽屉，单行 48dp 列表（站点标识 22dp + 标题 + 关闭），
  当前标签主题色浅底高亮；底部居中显示「＋ 新建标签页」，顶部搜索按标题/域名过滤；
  长按行可直接关标签 / 关闭其它 / 复制链接，菜单贴行左侧展开；关闭后保留列表滚动位置；
  抽屉按内容自适应高度（两个标签贴合内容，多标签最高 68% 屏高，矮屏/横屏由最小高度兜底）。
- **下载**：系统委派 + 分块 + M3U8（AES-128 流式解密 / remux / 外置音轨合并）+ DASH（MPD 静态清单），
  队列持久化、前台服务通知、全部暂停/继续。
- **播放**：Media3、播放队列/连播、上一个/下一个/列表/选集、竖屏全屏、PiP、倍速、
  片头片尾跳过、定时停止、画面比例/循环、断点续播；DLNA/UPnP 投屏直链。
- **数据**：书签 / 历史 / 收藏 / 脚本 / 设置 / 脚本 GM 值；zip 备份 v6（本地 / WebDAV / 定时 / 备份标识）。
- **系统集成**：WebView 以 Activity Context 创建并声明参与系统自动填充，系统密码管理器可弹建议并填充登录表单；
  地址栏/查找栏排除自动填充；默认浏览器接管、外部下载器/播放器、桌面搜索小部件。
- **工具**：扫一扫（CameraX + ZXing）、当前页二维码、运行日志、文件管理（含 ZIP 解压）、
  朗读 TTS、帮助中心、开发者选项、桌面搜索小部件。
- **AI**：OpenAI 兼容供应商（可拉取模型列表并选择、连通性测试显示首字/完整用时、自定义测试提示词）、
  会话式 AI 助手（网页总结 / 整页翻译 / 划词翻译 + 多轮追问；长文摘要回灌追问上下文）。
  浏览器右下角 AI 悬浮按钮（总结 / 翻译 / 翻译选中 / 对话 / AI 设置）与工具箱 AI 工具卡为直接入口，
   分页主菜单提供 AI 和翻译，悬浮按钮可在 AI 设置中隐藏；没有供应商时点入口可直接添加。
- **材质**：主菜单与全部一级面板共用轻量背景模糊（1/8 小图两轮盒式模糊，常驻约 150KB）；
  可在「外观/手势 → 高斯模糊背景」关闭。真机走 PixelCopy，Android 7.x/单测走同步降级。
- **嗅探**：全资源嗅探；结果页头有「嗅探总开关」与「悬浮嗅探浮球」两个开关（与设置页同键），
  列表带缩略图（图片/视频抽帧/音频封面，失败显示类别占位），点缩略图可预览图片或视频并起播。

## 模块

```
app       壳、导航、界面、默认浏览器接管、模块装配（ModuleBackends）
core      日志/工具/设置(DataStore)/Room/加密 + adblock + script + backup + uikit
web       浏览内核（BrowserView/Client）+ DoH（规则/编码/竞速/隧道）
player    Media3 播放页、PiP、倍速与跳片头
download  系统委派 + 分块 + M3U8（AES-128/remux）+ 队列/通知
ai        供应商管理、SSE 流式、网页总结、整页翻译
```

依赖方向固定：`app → web/player/download/ai → core`，反向依赖会被编译期挡住
（`core/api` 里只有接口与纯数据契约）。

## 本地轻量验证与 CI

2026-11-21 新增 Windows 定向 JVM 入口。默认复用工作区相邻的 `.panelfm-tools/`
中的 JDK 21 / Kotlin 2.4.10 和 `.tools/olfact/lib/` 缓存；可用各脚本的
`-ToolRoot` / `-DependencyRoot` 指向已有工具。生产版本仍以 version catalog 为准，
轻量工具版本不同于生产 Kotlin 2.3.20，不能据此宣称 Android 构建通过。

在仓库根目录依次执行：

```powershell
# 首次获取 Maven 依赖；已有缓存时可跳过两条 fetch，并去掉 -ResolveDependencies
python ./web/tools/fetch-test-deps.py
python ./web/tools/fetch-test-deps.py --shared
./tools/test-download-player.ps1 -ResolveDependencies -CheckRemuxTypes
./core/tools/test-core-ai.ps1
./web/tools/test-web.ps1
./app/tools/test-app-data.ps1
./app/tools/test-ui-pure.ps1
./player/src/test/secure-http/run-secure-http-tests.ps1
```

应用集成入口依赖前两组 core/AI、web 的成功编译产物，会检查产物新鲜度。
依赖下载及替身范围详见[下载说明](download/README.md)、[核心审计](core/AUDIT.md)、
[Web 说明](web/README.md)、[应用轻量验证说明](app/tools/support-data/README.md)。
轻量回归使用实际文件、HTTP、队列、DNS 和业务实现，但替换 Android 平台边界；
不代表 WebView、DownloadManager、WorkManager、PiP、相机或原生播放已验证。

2026-12-20（rc32）本地 Gradle 离线实跑：`testDebugUnitTest` **1020 用例，0 失败，0 错误，2 跳过**
（app 303 / core 272 / web 168 / ai 77 / player 55 / download 145；跳过为 web 既有库用例）；
`lintDebug` 六模块 0 error（app 321 warning、core 34、web 28、ai 7、player 15、download 16）；
`:app:assembleDebug` 产出 arm64-v8a 与 armeabi-v7a 两个 debug APK（15,931,866 / 15,930,436 字节）；
`web/tools/test-web.ps1` 纯 JVM 回归 189 用例通过。轻量脚本仍保留，但不等同于 Android 构建或真机验证。

本机可用工作区 `.tools/android-sdk`（android-37/build-tools 37）与 `.tools/gradle-home` 离线跑
完整 Android 检查（2026-12-19 实测）：

```powershell
$env:JAVA_HOME='<workspace>\.panelfm-tools\jdk21\jdk-21.0.13.1+2'
$env:GRADLE_USER_HOME='<workspace>\.tools\gradle-home'
$env:ANDROID_HOME='<workspace>\.tools\android-sdk'; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
$env:ANDROID_SDK_HOME="$env:ANDROID_HOME\user-home"; $env:ANDROID_PREFS_ROOT=$env:ANDROID_SDK_HOME
$env:JAVA_TOOL_OPTIONS="-Djava.io.tmpdir=<repo>\build\tmp-gradle -Duser.home=<workspace>\.tools\robolectric-home"
.\gradlew.bat --offline :app:assembleDebug testDebugUnitTest
```

（`ANDROID_PREFS_ROOT` 让 debug keystore 落在工作区；`user.home` 让 Robolectric 的锁文件/依赖缓存
不写到只读的用户目录。CI 仍以 Linux runner 为准。）

完整平台检查使用项目的 JDK 21、Android SDK 37 与 Gradle wrapper，在 CI 执行：

```powershell
./gradlew.bat testDebugUnitTest
./gradlew.bat :app:assembleDebug
./gradlew.bat :app:lintDebug
```

有对应 Android 环境时也可本地执行；本地审计不安装重型 SDK。完整 CI 与签名产物状态以 GitHub Actions 对应提交/标签的运行结果为准。

app lint 仍是发布门禁。仅在 app 中临时停用 `FragmentLiveDataObserve`、
`FragmentBackPressedCallback`、`FragmentAddMenuProvider`：它们共用的 AndroidX 检测器在本项目超时，
[升级到 1.9.0 的试跑](https://github.com/U707T/olfact/actions/runs/45179024643/job/137707847110)也未在预算内结束。
新增 Fragment 视图相关的观察者、返回回调或菜单注册时，需人工确认使用 `viewLifecycleOwner`；
现有两处 Fragment 返回回调已核对。检测器修复后应移除此例外。
签名材料放仓库外，`keystore.properties` 已在 `.gitignore`；CI 使用仓库 secrets
（`OLFACT_KEYSTORE_B64` / `OLFACT_STORE_PASSWORD` / `OLFACT_KEY_ALIAS` / `OLFACT_KEY_PASSWORD`）。

## 发版

1. 改 `app/build.gradle.kts` 的 `versionName`（`versionCode` 递增）
2. `CHANGELOG.md` 顶部加同版本段落（CI 会把它贴进 Release）
3. 候选提交标题以 `release:` 开头，推送 main 即跑完整 CI；通过后创建并推送对应的新 tag，例如 `v1.0.0-rc20`；不要移动已有 tag
4. CI 跑单测 / lint / debug → 签 `assembleRelease` → 上传 APK 并创建 Release
   （`-rc` / `-beta` 自动标 prerelease）

## 文档

| 文件 | 内容 |
|---|---|
| [`docs/audit/2027-01-02-rc52.md`](docs/audit/2027-01-02-rc52.md) | **当前改动**：AI 总结/翻译/划词进入只预填、显式开始；DoH 保障域名与证书精确放行、油猴更新/重定向、嗅探/下载收敛、状态栏与 14 色主题 |
| [`docs/audit/2027-01-02-themes.md`](docs/audit/2027-01-02-themes.md) | 同版主题：主题色扩到 14 款，主题页改为样机预览、确认后应用 |
| [`docs/audit/2027-01-02-rc51.md`](docs/audit/2027-01-02-rc51.md) | 上一轮：默认底栏固定后退/前进，标签抽屉与设置面板交互统一 |
| [`docs/audit/2027-01-02-rc50.md`](docs/audit/2027-01-02-rc50.md) | **当前改动**：主菜单底部电源/背景模糊图标收到 24dp（热区仍 44dp），与九宫格图标统一 |
| [`docs/audit/2027-01-02-rc49.md`](docs/audit/2027-01-02-rc49.md) | **当前改动**：Via 式首页/顶栏/标签抽屉/主菜单打磨，首页 5 列与夜间修复，历史/浏览/导航热路径优化与回归 |
| [`docs/audit/2026-12-24-tunnel-stability-linuxdo.md`](docs/audit/2026-12-24-tunnel-stability-linuxdo.md) | **当前改动**：隧道就地换路由与兜底解析（修 ERR_TUNNEL_CONNECTION_FAILED）、Cloudflare 备用端口、只覆盖 linux.do 子域的加速与逐主机叶子证书放行 |
| [`docs/audit/2026-12-22-rc38-ui-fixes.md`](docs/audit/2026-12-22-rc38-ui-fixes.md) | **当前改动**：审计 11 条 UI/操作逻辑缺陷修复 + 多窗口列表交互重做 |
| [`docs/audit/2026-12-21-rc37-sniffer.md`](docs/audit/2026-12-21-rc37-sniffer.md) | rc37：嗅探总开关、缩略图与图片/视频预览；复核未提交改动的收口 |
| [`docs/audit/2026-12-21-full-parity/README.md`](docs/audit/2026-12-21-full-parity/README.md) | rc36：真机全量 UI 复核（78 屏）、114 页面/107 设置项目录、71 条 findings、P0/P1 修复与首页编辑态 |
| [`docs/audit/2026-12-20-rc35-device-verification.md`](docs/audit/2026-12-20-rc35-device-verification.md) | **当前改动**：真机复验 rc34 的 AI 总结与嗅探列表修复；发现并修复嗅探分类 chip 高亮不切换 |
| [`docs/audit/2026-12-20-rc34-ai-sniffer-fixes.md`](docs/audit/2026-12-20-rc34-ai-sniffer-fixes.md) | **当前改动**：AI 总结/翻译抓正文 WebView 跨线程崩溃；嗅探计数正常但列表空白（ripple 无内容层 + clipToOutline） |
| [`docs/audit/2026-12-20-rc33.md`](docs/audit/2026-12-20-rc33.md) | rc33 全资源嗅探（参考 cat-catch）、嗅探面板重做、全量复核修复与发布验收 |
| [`docs/audit/2026-12-20-rc32.md`](docs/audit/2026-12-20-rc32.md) | **当前改动**：rc32 WebRTC 默认关闭、Via 式 UA 切换、油猴兼容增强、系统密码填充修复、一级/二级页面与性能/夜间统一、Via 取证与验证边界 |
| [`docs/audit/2026-12-19-parity-matrix.md`](docs/audit/2026-12-19-parity-matrix.md) | 对 6.82 的 102 条界面/功能/逻辑对标矩阵、P0-P2 差距与明确裁剪项（历史对照） |
| [`docs/audit/2026-12-19-blur-ai-adblock.md`](docs/audit/2026-12-19-blur-ai-adblock.md) | rc31 轻量背景模糊、AI 入口与快速配置、图标/设置对齐、广告拦截类型推断/默认清单/迁移与验证 |
| [`docs/audit/2026-12-19-via-ai-integration.md`](docs/audit/2026-12-19-via-ai-integration.md) | **当前改动**：Via 7.6.1 AI 集成本地取证、AI 图标与会话体验映射 |
| [`docs/icon-restoration.md`](docs/icon-restoration.md) | **当前改动**：用 6.82 原版素材还原 109 个图标槽位；逐项映射、色彩解析与验证边界 |
| [`docs/audit/2026-12-18-followup-small-fixes.md`](docs/audit/2026-12-18-followup-small-fixes.md) | **当前改动**：失败导航不写历史、暂停撤通知、DoH 看门狗真重试、AI 当前供应商一致、恢复后重载提示持久化 |
| [`docs/audit/2026-12-18-rc24-everyday-fixes.md`](docs/audit/2026-12-18-rc24-everyday-fixes.md) | **当前改动**：DoH 慢加载与回退、对话框输入法、历史可见删除与可靠落盘、下载通知、无用入口清理 |
| [`docs/audit/2026-12-18-linuxdo-acceleration.md`](docs/audit/2026-12-18-linuxdo-acceleration.md) | **当前改动**：Linux.do 原生 ECH/HPKE、浏览器 TLS/HTTP2 指纹、本地边缘竞速、APK 打包与真实网络验证 |
| [`docs/audit/2026-12-18-userscript-browser-audit.md`](docs/audit/2026-12-18-userscript-browser-audit.md) | 同轮功能链审查：GM 原生桥接线与脚本兼容、浏览器 URL/缓存切换、备份恢复、DoH、下载/播放/AI 定向修复 |
| [`docs/audit/2026-11-28-browser-shell-fixes.md`](docs/audit/2026-11-28-browser-shell-fixes.md) | 上一轮修复：网页全屏的暂停/恢复与离开页面收尾、标签会话快照、撤销顺序、WebDAV 临时名 + MOVE |
| [`docs/audit/rc17-improvements.md`](docs/audit/rc17-improvements.md) | 上一轮改进：网页视频全屏、收藏补全与验证边界 |
| [`docs/audit/2026-11-27-rc16-fixes.md`](docs/audit/2026-11-27-rc16-fixes.md) | rc16 审计问题对照、本地验证与发布边界 |
| [`docs/audit/2026-11-21-full-audit.md`](docs/audit/2026-11-21-full-audit.md) | 上一轮六模块覆盖、修复与功能优化、本地验证和待 CI/设备项 |
| [`docs/audit/2026-11-05-post-rc11-fixes.md`](docs/audit/2026-11-05-post-rc11-fixes.md) | rc11 之后的历史修复与真机复核清单 |
| [`docs/audit/2026-11-01-rc11-status.md`](docs/audit/2026-11-01-rc11-status.md) | rc11 的逐屏对齐记录（历史对照） |
| [`docs/audit/archive/`](docs/audit/archive/) | 历史审计（rc4 / rc6 基线，不再更新） |
| [`docs/TECH-PLAN.md`](docs/TECH-PLAN.md) | 范围、选型、模块划分、DoH 设计 |
| [`docs/tasks/README.md`](docs/tasks/README.md) | 五批并行的切分、接口契约、交付说明（历史） |
| [`docs/refs/`](docs/refs/) | 原版截图参照 |
| [`core/adblock/INTEGRATION.md`](core/adblock/INTEGRATION.md) | 拦截 / 脚本 / 备份的对接说明 |

## 已知限制

- 本机已有可用 adb 与真机（Redmi Note 7 / Android 12，serial `6334a6ab`），工作区
  `.tools/android-sdk` 可离线编译与跑单测；CI 仍以 Linux runner 为准。视觉、手势、
  WebView 真机行为、DLNA 真投屏与原生播放按需在设备补跑。
- **全资源嗅探（rc33 起，参考 cat-catch）**：不再只认固定扩展名——页面发出的所有 http(s) 请求都会进入嗅探并按
  MIME / Content-Disposition / 扩展名 / 请求用途分类（视频、音频、图片、文档、脚本、样式、字体、XHR 接口、其他），
  无扩展名地址由异步有界的响应头探测补全类型与大小；页面内钩子（document-start，含 iframe）观察 XHR/fetch、performance 资源、
  DOM 媒体/图片/下载链接与 MediaSource/MediaStream 的 blob: 地址。`blob:`（MSE/MediaStream）只能列出、无法直接下载；
  DRM/加密内容不保证可播；主文档响应体不抓取；被广告拦截的请求不嗅探。当前页结果按「标签 + 页面」隔离，
  「最近嗅探」只保留最近 30 条且不含请求头（Cookie/Authorization 等只在内存中，供播放/下载重放）。
- **标签渲染缓存有界**：最多保留 3 个离屏渲染器，按最近使用顺序淘汰；可见页使用独立渲染器。
  缓存命中时保留网页状态，超过容量、内核进程退出或 Activity 重建时仍会重载。
  修改网页设置会丢弃离屏旧配置缓存，并刷新当前页。
- **无痕标签只做到「不记录浏览痕迹」，不做 Cookie 隔离**：渲染器按标签固定无痕属性，不写历史，
  标签会话快照里也不含无痕 URL/标题；但 Android WebView 的 `CookieManager` 是进程级单例，
  没有独立 profile 的 API，所以无痕与普通标签共用 Cookie/缓存。rc36 移除了旧的「进出无痕时
  全局清 Cookie 再按主框架 host 回填 `path=/`」方案——它会永久丢掉 `Path` 限定 / 第三方 / SSO
  Cookie，让普通会话静默掉登录；首次进入无痕会弹窗说明。退出无痕不会自动清除登录态，
  需要时到「设置 → 隐私与安全 → 清除 Cookie」手动清除。
- **HLS 外置音轨合并**：支持 `EXT-X-MEDIA TYPE=AUDIO` 的独立音轨并与视频合轨（Media3 Mp4Muxer）；
  合轨失败会明确报错，不会只保存视频却报告完成；有外置音轨时跳过广告过滤以免音画错位。
- **HLS 广告区间只认明确标记**：`EXT-X-DATERANGE` 的 `ID`/`CLASS` 不再做裸 `ad` 子串匹配，
  避免普通 `broadcast`/`download` 等元数据截断成片。
- **网页全屏依赖 WebView 的 custom view**：已接进入/退出与返回键，真实站点的旋转、系统栏恢复和 DRM 内容仍需设备验收；`blob:`/DRM 视频不保证可被嗅探或交给原生播放器。
- **UserScript 覆盖常用子集，不是完整 Tampermonkey**：已接 `GM_getValue` / `GM_setValue` /
  `GM_deleteValue` / `GM_listValues`、`GM_xmlhttpRequest`（Cookie、timeout、JSON 响应，以及
  `onloadstart` / `onprogress` / `onloadend` / `onabort` / `onerror` / `ontimeout`、`abort()` 取消、
  `arraybuffer` / `blob` 响应）、`GM_addStyle` / `GM_addElement`、`GM_setClipboard` / `GM_notification`
  原生回调、`GM_info`，以及 `GM.*` Promise 包装、`@noframes` 和 `@grant none`。
  `@require` / `@resource` 会在安装时下载缓存（`@require` 按声明顺序注入，`@resource` 供
  `GM_getResourceText` / `GM_getResourceURL` 读取）；`GM_download` 入队下载中心；
  `GM_registerMenuCommand` 接入浏览器菜单；`GM_openInTab` 走原生新标签（默认后台打开，仅 http/https）；
  `@include` / `@exclude` 同时支持通配与 `/正则/flags`；脚本页可检查更新（`@updateURL` / `@downloadURL`）。
  `GM_download` 支持 `onloadstart` / `onprogress` / `onload` / `onerror` / `onabort` 与 `abort()` 取消。
  **仍未实现**：`GM_openInTab` 的 `options.active` / `insert` 透传、`@grant` 逐项限权（仅作元数据记录）、`@connect`
  请求目标限制；`@require` / `@resource` 只接受 http/https 绝对地址（`blob:` / `base64:` / `data:`
  形式会被解析器忽略）；XHR 进度按 32KB 步长回传而非逐 chunk。只应安装可信脚本。
  GM 值随备份一起导出与恢复（按脚本 id 合并，不复活已删除脚本）；删除脚本仍会清除它保存的 GM 值。
- **DASH 下载**：支持静态 MPD（SegmentTemplate / SegmentList / BaseURL + 多轨合并）；dynamic/live、
  多 Period、DRM/ContentProtection、SegmentBase、带范围请求的 SegmentList 与字幕轨会明确拒绝。
  多轨封装走 Media3 Mp4Muxer，失败语义同 HLS 外置音轨。
- **Linux.do 加速只覆盖 `linux.do` 主域与子域**：开启 DoH 后默认交给本机 fluxdo_doh 原生代理
  （ECH/HPKE、浏览器 TLS/HTTP2 指纹、本地边缘竞速），其它域名（含 `ldstatic.com`、
  `challenges.cloudflare.com`）仍走普通 DoH 分流与透明隧道。rc40 移除的共享 CA 不会被恢复：
  原生代理每次进程启动现场生成配对 CA，私钥只在本进程内存；WebView 只对「该主机 + 该张
  叶子证书」精确匹配的请求放行，不写入系统或应用信任库。竞速未就绪、原生库缺失或候选全部
  失败时该域名回退普通隧道，并在设置页显示原因。
- 应用内默认 HTTP 客户端已接 DoH；系统 `DownloadManager` 与播放器的 Media3 HTTP 不经过此入口，
  WebView 的 QUIC 也不在本地 TCP 隧道覆盖范围。
- **DoH 的 L2 隧道只代理 TCP，且只放行常见端口白名单**（80/443/8080/8443/8000/9000 与
  Cloudflare 备用 2053/2083/2087/2096 等）：
  非常用端口的站点（例如 `https://host:12345`）与依赖 UDP/QUIC 的站点在 DoH 开启后可能失败；
  明文 `ws://` 已保留 `Upgrade` 头，但隧道不覆盖其它非 HTTP 协议。
- **L2 代理自检依赖真实网络**：并发 CONNECT 一组探测目标（默认含 `www.gstatic.com`），全部失败时
  退回「仅应用内 DoH」并在设置页显示原因；被屏蔽的网络环境下页面流量可能没有走隧道。
- `libadblock_ffi.so` 默认由手动触发的 CI job 产出，缺失时降级 Kotlin 引擎（规则上限 3 万条）。
- **AI 上下文上限**：会话每轮注入当前网页正文最多约 6000 字；长文总结完成后，后续追问改用摘要成稿
  作为页面上下文（长文摘要已接回会话，换页自动失效）；整页翻译与划词翻译仍受 6000 字上限约束。
- 仅中文资源，未提供英文。
- **仍有原版功能未复刻**：规则引擎（`hiker://`）、小程序运行时、迅雷 SDK、磁力/BT、
  秘密空间/应用密码、后台播放/音乐/耳机按键、弹幕/字幕/音轨、悬浮嗅探/极速播放/隧道播放、
  自更新静默安装、网页投屏/遥控投屏、外挂字幕与亮度音量手势、表单记忆、多语言资源。
  rc28 已补的阅读模式/朗读 TTS/DLNA 投屏直链/ZIP 解压见 CHANGELOG；逐条状态与验收点见
  [`docs/audit/2026-12-19-rc28-report.md`](docs/audit/2026-12-19-rc28-report.md)。
- 下载列表「文件管理」提供「复制目录路径 / 尝试打开系统文件管理器」；未接 SAF 目录选择器
  （下载目录在 `Android/data` 下，Android 11+ 的第三方文件管理器看不到）。

---

## 本地缓存

- Gradle、Android SDK、现有 JDK/Kotlin 工具和工作区 `.tools/olfact/lib/` 是可复用工具及依赖，勿整体删除。
- `web/build/pure-jvm-deps/` 是 Web 回归下载的 Maven 依赖；`*/build/` 下的测试输出可重建，
  但应用轻量集成验证需要先生成 core/AI 与 web 的产物，清理后需按顺序重跑。
- `.tools/olfact/build/core-ai/` 的 GUID 子目录隔离每次测试；`latest-success.txt` 标识最近通过的产物。
- 当前 Windows 的缓存大小、APK 大小和完整构建时长未重新测量；旧 Linux 沙箱数字不代表本机环境。
- 不清理签名材料或真实用户数据，也不为本地测试安装完整 Android/NDK 工具链。
