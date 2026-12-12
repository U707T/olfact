# 2026-11-28 浏览器壳生命周期 + 撤销/备份投递修复

承接 rc17（网页全屏 / 收藏补全）之后的一轮定向审计。范围只到「最近改动过、且没有真机
验证」的路径，不重跑全量审计。

## 基线

- `main@daf3917`（`1.0.0-rc17` / versionCode 17），工作树干净。
- 环境：Linux 沙箱（aarch64 proot），JDK 21 + Android SDK 37 + Gradle 9.7.0；
  本机可编译、可跑纯 JVM 单测，**没有 adb / 模拟器**。
- 读过的文件：`MainActivity`（全屏宿主 + Intent 入口）、`BrowserFragment`（视图/返回/文件选择）、
  `WebBrowserSurface`（宿主绑定、全屏、销毁）、`BrowserChromeClient` + `CustomViewSession`、
  `DefaultBrowserSurface`、`SurfaceCache`、`BrowserSession` + `TabsFragment`、
  `HistoryStore` / `FavoriteStore` / `BookmarkStore`、`BackupPipeline` / `BackupReader` /
  `BackupWriter` / `BackupMerger` / `WebDavClient` / `AppBackup`、
  `ChunkDownloader` / `Http` / `DohDns` / `UpstreamPool` / `HttpResponse`（后四个只做了
  边界抽读，没有逐行走完）。
- 未读：`web/doh` 的编解码细节、`ai` 全模块、`player` 的 Media3 生命周期、Room 层。

## 分诊

规模口径：`*/src/main` 下的 `.kt`（文件数 / 行数）+ `src/test` 文件数；总计 241 文件 / 28 288 行。
项目生命周期：长期演进（个人自用的 Android 浏览器），批量策略：逐模块分批（上一轮全量见
[`2026-11-21-full-audit.md`](2026-11-21-full-audit.md)，本轮只重审 rc17 改过、且无真机验证的路径）。

| 模块 | 规模 | 等级 | 依据（证据） | 本轮处理 |
|---|---|---:|---|---|
| `app` | 71 / 11 041 · 18 | 🟡 | `BrowserFragment` 724 行仍是地址条 / 查找 / 标签 / 文件选择 / 全屏五件事；`MainActivity` 549 行（底栏 + Intent + 全屏 + 眼睛护理）；数据层基本单一职责 | 修 5 条（浏览器壳 2 / 会话 1 / 撤销 2） |
| `core` | 73 / 7 329 · 17 | 🟡 | 最大 `AdBlockManager` 367 行；备份/脚本/拦截按包分开，备份读取已经「先校验再合并」 | 修 1 条（WebDAV 投递） |
| `web` | 34 / 3 655 · 13 | 🟡 | `TunnelProxy` 436 行手写线程与连接池；DoH 解析层有独立单测 | 未重读 |
| `download` | 31 / 3 271 · 20 | 🟡（上一轮 🔴 已收） | `DownloadQueue` 544 行仍同时管调度 / 状态机 / 通知 / 进度；分块与 HLS 有长度校验 | 抽读未发现新问题 |
| `player` | 14 / 1 468 · 4 | 🟡 | `VideoPlayerActivity` 454 行；Media3 生命周期只能在真机验 | 未读 |
| `ai` | 18 / 1 524 · 7 | 🟡 | 结构匀称；上一轮已修取消与 SSE 语义 | 未读 |

跨模块嫌疑：`BrowserSurface` 的默认空实现（`attachHost` / `refreshConfig` / `exitCustomView`）
让「兜底渲染器」和「web 渲染器」的能力差异只能靠读实现判断，见文末「跨模块观察」。

## 🔴 阻断性（已修）

### 1. 切出去再回来，网页全屏被自己关掉

- 位置：`app/src/main/java/cn/olfact/app/ui/browser/WebBrowserSurface.kt`（`attachHost`）
- 问题：条件写成 `if (previousHost !== host && host != null) chrome?.hideCustomView()`。
  `BrowserFragment.onPause()` 会 `attachHost(null)`，`onResume()` 再 `attachHost(fragment)`；
  第二次调用时 `previousHost == null`、`host != null`，于是被判定成「换了宿主」，正在播放的
  custom view 被收掉。
- 为什么：rc17 已经修过一次「onPause 不能收全屏」，但只挡住了 `host == null` 这一半；
  回前台这一半把刚修的行为又抵消了。用户切出去看条通知、开一次系统文件选择器、接个电话，
  回来视频就没了 —— 而全屏视频场景下这些操作都很常见。
- 修复：抽出纯函数 `shouldEndCustomViewOnHostChange(previous, next)`：
  只有「两个都非 null 且不是同一个」才收。`null → host`（恢复）与 `host → null`（暂停）
  都保留展示。
- 回归：`CustomViewHandoffTest`（2 例）。

## 🟡 建议修复（已修）

### 2. 离开页面后全屏覆盖层留在 Activity 上

- 位置：`BrowserFragment.releaseSurface()` / `MainActivity.hideBrowserFullscreen()`
- 问题：覆盖层是 `MainActivity` 的，但收尾只挂在 `WebChromeClient` 的会话上。
  `releaseSurface()`（切标签、进设置、Fragment 出栈）只把 WebView 摘下来放进缓存，
  没有通知「这个页面不再展示了」。
- 为什么：全屏时点外链（`singleTask` → `onNewIntent` → 新标签）或任何会换页面的入口，
  视频会继续盖在新页面上；按一次返回才消失，且此时按钮/地址条都点不到。
  正常 UI 路径下底栏被覆盖层挡住，触发面不大，但属于「状态留在错误生命周期」。
- 修复：`BrowserSurface` 接口新增 `exitCustomView(): Boolean`（默认 `false`），
  `WebBrowserSurface` 转发给 `BrowserChromeClient.hideCustomView()`；
  `releaseSurface()` 在摘视图之前先调用它。会话收尾仍走 `onCustomViewHidden`，恰好一次。

### 3. 空白标签会抹掉「上次会话」（默认 `manual` 模式）

- 位置：`app/src/main/java/cn/olfact/app/data/BrowserSession.kt`（`save`）
- 问题：`saved = persistable().takeIf { 有非空 url }.orEmpty()`，一旦所有标签都是空白页就写空数组。
  旧代码只对「只有一个启动占位页」做了早退。
- 为什么：默认 `ui.restore_tabs = manual`，上次会话文件是「手动恢复」的唯一来源。
  用户随手多开一个空白标签、什么也没打开就切走，`onPause → save()` 会把会话清空，
  标签页里的「恢复上次的 N 个标签」从此消失。只浏览无痕页时也会命中（无痕标签被过滤后为空）。
- 修复：把决策抽成纯函数 `tabSnapshotForSave(mode, tabs, closedSinceLaunch)`：
  - `never`：始终写空（切到「不恢复」后旧会话不该留在文件里）；
  - 普通标签有真实网址：写这些标签；
  - 用户本进程里关过普通标签（单个 / 其它 / 全部）：空白是操作结果，照实写空；
    只关无痕标签不算（无痕本来就不落盘，关掉它不该影响上次会话）；
  - 其余：返回 `null`，保留磁盘上的会话文件。
- 回归：`TabSnapshotPolicyTest`（6 例）。

### 4. 撤销删除把旧记录插到列表顶部

- 位置：`HistoryStore.restore()` / `FavoriteStore.restore()`
- 问题：两处都 `data.add(0, item)`，而列表按时间倒序展示，历史还按「今天 / 昨天 / 具体日期」
  分组。
- 为什么：删除一条上周的历史再点「撤销」，它会出现在「今天」分组里（时间戳还是上周的），
  `HistoryFragment` 是按相邻条目切组的，于是分组和顺序一起错；收藏同理，旧收藏跳到最前面。
- 修复：新增 `newestFirstInsertIndex(items, timestamp, value)` 二分找位置
  （相同时间戳插在已有同值之后），两处 `restore` 改用它；历史插回后再 `trimLocked(limit)`
  兜住「上限刚被调小」的情况。
- 回归：`NewestFirstOrderTest`（6 例）。

### 5. WebDAV 半截备份会占住保留窗口

- 位置：`core/src/main/java/cn/olfact/core/backup/BackupPipeline.kt`（WebDav 分支）/
  `WebDavClient`
- 问题：`client.put(remotePath, bytes)` 直接写最终文件名；失败/超时后服务器上可能留下一个
  同名的截断 zip，`pruneWebDav` 又只按文件名排序保留最新 N 份。
- 为什么：那份「假成品」既恢复不了（`BackupReader` 的 SHA-256 会拒绝），又会把真正可恢复的
  旧备份挤出保留窗口 —— 一次断网的重试就可能把最后一两份好备份顶掉。
- 修复：新增 `WebDavClient.move(from, to)`（`MOVE` + `Destination` + `Overwrite: T`，
  405/501 返回 `false`）；`BackupPipeline.uploadBackup` 先 PUT 到 `<name>.part`，
  再 MOVE 成正式名，失败清理 `.part`；服务器不支持 MOVE 时退回直接 PUT 最终名，
  不让「老服务器」变成「备份失败」。
- 回归：`WebDavClientTest`（MOVE 成功 / 不支持返回 false）、`BackupPipelineTest`
  （PUT→MOVE 顺序且不留 `.part`、上传失败不产生正式备份名）。

## 🔵 可选优化（未做）

- `BrowserSurface` 的默认空实现已经有 `attachHost` / `refreshConfig` / `exitCustomView` 三个，
  `DefaultBrowserSurface` 与 `WebBrowserSurface` 的能力差异越来越大。建议在接口注释里列一张
  「能力表」，或者在 `refreshConfig()` 之类的空实现上标 `@Deprecated` 之外的显式说明。
- `AppSettings.init()` 仍在冷启动 `runBlocking(1s)`；要做「首帧必需项镜像」才能去掉，
  本轮不动。

## ✅ 做得好的地方

- `CustomViewSession` 的单一所有权：拒绝、抛异常、重复请求都会立刻回调 `onCustomViewHidden`，
  页面不会等一个永远不来的回调；`finish()` 先把 `active` 清空再回调，重入安全。
- `BrowserFragment.onShowCustomView` 的四道门槛（`surface` / `binding` / `isResumed` /
  `Nav.current()`）挡住了「缓存标签把视频盖到当前页」。
- 备份读取是「先整体校验再合并」：条目名、条目数、解压总量、SHA-256、脚本 id 冲突
  任何一步失败都不动现有数据。
- 下载的两条链路都有长度校验（单流 Content-Length、分块 Content-Range + part 长度），
  失败保留可续传分片。

## 跨模块观察

- 「谁拥有展示状态」这件事在浏览器壳里有三份：Activity 的覆盖层、WebChromeClient 的会话、
  Surface 的 `customViewHost`。本轮用 `exitCustomView()` 把「离开页面」这条路径接上，
  但三者的生命周期仍然是手工同步的。如果后续再加「网页全屏 + 画中画」之类的能力，
  建议把这三份状态收进一个 `FullscreenCoordinator`（Activity 级），而不是继续加布尔判断。

## 发布前复核（自查本轮改动）

按「单个 diff 评审」的方式把本轮 22 个文件重新过了一遍，发现并修掉 1 条自己引入的问题：

- **Windows 轻量验证会编译失败**（🟡，已修）：`app/tools/test-app-data.ps1` 用的是**显式文件清单**，
  不是整目录扫描。本轮新增的 `TabSnapshot.kt` / `NewestFirstOrder.kt` / `CustomViewHandoff.kt`
  被 `BrowserSession.kt`、`HistoryStore`/`FavoriteStore` 与 `CustomViewHandoffTest` 引用，
  却没进清单 —— 在 Windows 上会直接 `unresolved reference`。已把三个文件补进清单并核对了
  `core/tools/test-core-ai.ps1`（`backup` 目录本来就是整包包含，无需改）。
  沙箱没有 PowerShell，这一条只做了静态核对；Gradle 侧编译/单测覆盖的是同一份代码。

其余复核结论：

- `BrowserSurface.exitCustomView()` 是带默认实现的新接口方法，`DefaultBrowserSurface` 与
  测试里的 `Surface` 替身都不用改；`:app:assembleDebug` 已实际验证。
- `BrowserSession` 删掉了 `persistable()` / `hasOnlyStartupPlaceholder()` 与 `startupPlaceholderId`，
  全仓库已无引用（`grep` 确认），`BrowserSessionTest` 改用 `tabSnapshotForSave` 断言同一条契约。
- `HistoryStore.restore()` 多了一次 `trimLocked(limit)`，`app/tools/tests-data/StoreSnapshotTest`
  的「负上限」用例仍然成立（restore 后即为空，随后的 `trim()` 是幂等的）。
- 备份两条新用例都走真实 `WebDavClient` + `MiniHttpServer`，没有 mock 掉 MOVE 语义。

## 验证

| 入口 | 结果 |
|---|---|
| `./gradlew :app:compileDebugKotlin --offline` | BUILD SUCCESSFUL |
| `./gradlew :app:assembleDebug --offline` | BUILD SUCCESSFUL（含资源 / dex） |
| `./gradlew :app:testDebugUnitTest` | 112 例，105 通过 + 7 例环境失败（见下） |
| `./gradlew :core:testDebugUnitTest` | 95 例全部通过（含新增 4 例） |
| `./gradlew testDebugUnitTest`（六模块） | 486 例，479 通过 + 同上 7 例 |
| `web` / `download` / `player` / `ai` | 101 / 110 / 24 / 44 全通过 |

**已知环境失败**：`app` 的 `SurfaceCacheTest`（Robolectric）在 aarch64 proot 下会
`UnsatisfiedLinkError: no conscrypt_openjdk_jni-linux-aarch_64`，与代码无关；
该项目在 x86_64 CI 上正常。本轮新增用例全部是纯 JVM，不受影响。

## 待真机验收

- 网页全屏：播放中切后台/回前台、系统文件选择器、来电、旋转、分屏、返回手势。
- 切标签/进设置时全屏是否立即收掉，系统栏是否按「菜单全屏」状态恢复。
- 默认 `manual` 下「开一个空白标签 → 切后台 → 回来」会话是否还在。
- 历史/收藏撤销后分组与顺序。
- WebDAV：Nextcloud / 坚果云等对 `MOVE` 的实际响应（405 时应自动退回直接 PUT）。

## 发布结果（2026-11-29）

- 分支 CI：`main@074b6ec` run [46206491187](https://github.com/U707T/olfact/actions/runs/46206491187)
  —— `unit tests` + `assembleDebug` 通过（分支 push 不跑 lint）。
- tag `v1.0.0-rc18`：run [46206718590](https://github.com/U707T/olfact/actions/runs/46206718590)
  —— 六模块 lint、单测、debug 构建、签名 release 全部 success。
- Release：<https://github.com/U707T/olfact/releases/tag/v1.0.0-rc18>（prerelease）
  - `app-arm64-v8a-release.apk` 3 466 845 B
  - `app-armeabi-v7a-release.apk` 3 465 415 B
  - `apksigner verify`：V2，`CN=olfact browser, OU=U707T, O=U707T, C=CN`；
    `aapt2 dump badging`：versionCode 18 / versionName 1.0.0-rc18 / minSdk 24 / targetSdk 37。
- 本机 CI 未覆盖的 `SurfaceCacheTest`（Robolectric）在 CI 的 x86_64 上通过，
  说明沙箱那 7 例失败确实只是 aarch64 + conscrypt 的环境问题。
