# rc24 后续 · 日常小问题修复

基线：`main@28451a2`（`fix(web): restore IME for web input taps`，`1.0.0-rc24` 之后的主线提交）。
本轮只做小而独立的可靠性修复，连同基线已有的网页输入法修复一起作为 `1.0.0-rc25` 发布。

## 修复内容

### 失败的主文档导航不再写进历史

`BrowserClient.onPageFinished` 原来无条件调用 `onPageVisited`。Chromium 在主文档网络错误后仍会
回调 `onPageFinished`，所以 rc24 去掉“导航开始就写一条历史”以后，断网、域名拼错、连接被拒绝
的地址依然会以无标题/回退 URL 标题出现在历史和地址栏候选里。

- `web/.../browser/BrowserClient.kt:57`：增加 `mainFrameFailed` 标记；`onPageStarted` 重置，
  主框架 `onReceivedError` 置位，`onPageFinished` 在置位时跳过 `onPageVisited`（仍照常回调
  `onError`）。子资源失败不影响正常页面；下一次成功导航会恢复记录；无痕仍不记录；
  HTTP 错误页仍按 rc24 的约定保留正文，不改。
- 回归：`web/tools/tests/BrowserClientHistoryTest.kt`（轻量桩上驱动真实 BrowserClient；成功、
  主文档失败、子资源失败、失败后成功、无痕 5 例）。

### 暂停下载后不再留下常驻进度通知

`DownloadQueue.pause` 只取消 job、更新 PAUSED 并入队，没有撤掉 `DownloadNotifier` 的
ongoing 进度通知；任务不再有完成/失败回调来替换它，通知无法划掉，会一直停在旧百分比。

- `download/.../queue/DownloadQueue.kt:125`：暂停时调用 `notifierProvider()?.cancel(id)`
  （与 `cancel`/`remove` 一致），继续下载时由后续进度通知重新建立。
- `download/.../notify/DownloadNotifier.kt`：抽出 `DownloadNotificationSink` 窄接口供队列依赖，
  Android 实现不变，测试不再需要构造真实通知管理器。
- 回归：`DownloadQueueRegressionTest` 新增 1 例，用 `DownloadNotificationSink` 替身记录 `cancel`。

### DoH L2 自检失败/隧道退出后真的会重试，并按 10 秒节流

rc24 文档写了“隧道自检失败/连接丢失后每 10 秒自动重试”，但看门狗第一行是
`val active = tunnel ?: return`：自检失败路径会把 `tunnel` 置空，之后看门狗直接返回；
监听线程退出时也只 `noteFailure`，熔断 detach 后不会重建。另一面 `lastAttachAttemptNanos`
只在 `stop()` 里写入，若走到重试分支，过了首次 10 秒后会每个 1 秒 tick 都重建一次。

- `web/.../doh/DohManagerImpl.kt:317,421`：在真正发起重建时和 `bridge.attach` 返回后记录尝试
  时间；`web/.../doh/DohManagerImpl.kt:461` 的看门狗改用纯策略函数，覆盖“隧道为 null”“监听
  线程死亡且仍挂着代理”“attach 异步回调未到”“启动中”“不支持 ProxyController”等状态。
- `web/.../doh/TunnelWatchdog.kt`：新增纯决策 `tunnelWatchdogAction(...)` 与动作枚举。
  仍存活的已挂载隧道按旧行为清零失败计数；死亡隧道先让熔断器计数/detach，再在尝试满 10 秒后
  重建；任何一次重建失败都要等满下一个 10 秒。
- 回归：`web/src/test/.../doh/TunnelWatchdogPolicyTest.kt` 6 例（无隧道重试、死隧道先报熔断、
  间隔内不重试、健康、挂载回调缺失、启动中/不支持不重试）。

### AI 当前供应商与“实际生效”保持一致

`ProviderStore.selected()` 会跳过禁用项并回退到第一个启用项，但列表的 `activeId` 读的是
落盘的原始 `selectedId`：禁用当前项后列表没有任何“当前”，实际请求却用了另一个供应商；
对禁用项点“设为当前”也只写 `selectedId`，不会让它生效。

- `ai/.../ProviderStore.kt:44,58,77`：`select` 忽略不存在/已禁用项；`upsert` 在禁用当前项时
  改选一个启用项、无显式选择时优先选中正在保存的启用项；`remove` 也优先保留启用项。
- `app/.../data/AiAdapter.kt`：`activeId()` 改为 `store.selected()?.id`，旧数据即使残留指向禁用项
  的 `selectedId` 也不会显示错“当前”。
- `app/.../ui/settings/pages/AiFragment.kt:229`：对禁用项点“设为当前”先启用再选中。
- 回归：`ai/.../ProviderStoreTest` 新增 5 例；`app/src/test/.../AiAdapterSelectionTest` 2 例
  （旧数据回退、禁用当前后切换）。

### 恢复备份后的“重新载入应用”入口不再随页面丢失

这个状态原来只放在 `BackupFragment.needsRestart` 字段里。恢复任务应用级执行：成功时如果
用户已离开备份页，只弹 Toast，入口丢失；即使仍在页面，离开/重建后也看不到入口，恢复的
夜间模式与字体缩放一直不生效（`AppBackup.restoreArchive` 只同步了广告、DoH、定时任务与
无图等网页配置，夜间模式/字体缩放仍需 Activity 重建）。

- 新增 `app/.../data/PendingReload.kt`：用独立 SharedPreferences 保存“待重新载入”标记，
  不进入设置导出/备份包，也不改 DataStore 设置项。
- `app/.../ui/settings/pages/BackupFragment.kt:122,384,425`：页面按标记显示入口；恢复成功
  无论页面是否还在都先落标记（离开时 Toast 提示回到备份页）；点击后清标记、同步夜间模式并
  重建。`app/.../OlfactApp.kt:29` 在真正的进程冷启动、已重新应用设置后清标记，避免再次
  显示过时入口。
- 回归：`app/tools/tests-data/PendingReloadTest.kt` 1 例（置位/读取/清除）。

## 本地验证（2026-12-18）

| 轻量回归入口 | 结果 |
|---|---|
| `./web/tools/test-web.ps1` | **173** 通过 |
| `./core/tools/test-core-ai.ps1` | **194** 通过 |
| `./tools/test-download-player.ps1` | **153** 通过 |
| `./app/tools/test-app-data.ps1` | **168** 通过 |
| `./app/tools/test-ui-pure.ps1` | **5** 通过 |

以上仍是替换 Android 边界的纯 JVM 定向回归：不启动真 WebView、不验证系统通知是否真的撤销，
也不证明 DoH 隧道在真实网络上的 10 秒重试时序。Android/Kotlin 编译、Gradle 单测、Lint 与
APK 以同一提交的 GitHub Actions 结果为准；真机验收项另列（恢复页入口、输入法、通知、真实
WebView 错误页与代理重试）。

## 明确未做

- 不改变 rc24 的已知边界（无痕与普通标签共享 Cookie、自定义搜索模板留空回退百度、DASH
  不支持、HLS 外置音轨、GM 权限等）。
- 本记录只覆盖修复内容；`1.0.0-rc25` 的版本号、CHANGELOG 与发版验收以对应 release 提交和
  `v1.0.0-rc25` 标签的 Actions 结果为准。
