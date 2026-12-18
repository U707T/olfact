# olfact rc21 基线审计与 rc22 定向修复 · 2026-12-18

基线：`main@5334fdf`（`1.0.0-rc21` / versionCode 21），开始时工作树干净。场景：长期自用的 Android 本地优先浏览器，包含可选的 DoH、AI、WebDAV 与脚本网络能力；按功能链并行审查、实现，最后由 lead 复核整合并纳入 `1.0.0-rc22`（versionCode 22）。

## 分诊与范围

| 模块 / 功能链 | 等级 | 已有依据与待核对点 | 本轮处理 |
|---|---|---|---|
| UserScript / GM 桥 | 🔴 | README 自述“GM 原生桥未接入”；`GmBridge`/`GmJsInterface` 已有但生产代码没有 `addJavascriptInterface`；解析、保存、撤销、注入存在多处不一致 | 接线并补 capability、路由、存储可靠性、`GM.*`/`@noframes`、无损撤销 |
| 浏览器 UI / 标签生命周期 | 🟡 | 重定向/SPA URL 与 `tab.url` 可能分叉；缓存切换先 offer 再 take 的次序需核对 | 修 URL 同步、缓存预占，补纯逻辑/JVM 回归 |
| 备份 / 数据恢复 | 🔴 | 恢复前快照的轮换、冷启动初始化、v3 ZIP 完整性均为数据安全链路 | 修 3 条并补测试；其余数据一致性问题列后 |
| DoH / 网络 | 🟡 | 粘性按全局 host 保存、规则变更清理、固定 4 线程解析池 | 按文档归属粘性并清理；有界线程池与执行起点计时 |
| 下载 / 播放 / AI | 🟡 | DASH 假成功、HLS DATERANGE 误判、长文总结无重试、206 Range 校验、翻译截断提示 | 修 5 条并补专项回归 |
| 其它模块 | 🟢/未全量 | 本轮未逐行重读全部上游/资源/原生细节；无 Android SDK，无法做平台构建与真机验收 | 不把局部 JVM 结果当作完整 Android/真机通过 |

## 已实施修复

### 🔴 数据恢复

- **恢复旧快照时，快照保留策略可能先删掉用户刚选中的源文件；无效备份也会轮换旧回滚点。**
  位置：`app/src/main/java/cn/olfact/app/data/AppBackup.kt`、`core/src/main/java/cn/olfact/core/backup/BackupPipeline.kt`。
  原因与影响：旧流程先写 pre-restore 快照并按保留数裁剪，再打开源备份恢复；本地源恰好是旧 pre-restore 文件时会被裁掉，损坏备份的反复尝试也会挤掉可用回滚点。
  修复：新增 `restoreWithPreRestoreSnapshot`，先用 `readArchive` 完整校验，再生成快照，最后应用已校验的 archive；`pruneLocal` 同时保护新快照与源文件。回归：旧 pre-restore 可恢复、其余快照按保留位轮换、无效备份不创建/不轮换快照。
- **冷启动缺模块会把备份流水线永久钉在降级状态。**
  位置：`AppBackup.install/ensureInstalled`、新增 `BackupPipelineSlot.kt`。
  原因与影响：首次构建时 scripts/adblock/settings 为 null 会缺少对应 provider；原 `pipeline != null` 直接 return，模块随后就绪也不会重建。
  修复：按缺失依赖集合缓存并同步重建；依赖出现后重建、更新 runner/degraded 状态，并发首次构建只建一次，构建失败可重试。
- **v3 备份缺少 `scripts/<id>.user.js` 条目仍被当成成功恢复。**
  位置：`BackupReader.kt`。
  修复：`manifest.version >= 3` 时，任何 ScriptRecord 缺对应条目均抛 `BackupFormatException`；v1/v2 保留旧版“空正文可跳过”的兼容语义。

### UserScript / Tampermonkey 兼容

- **GM 原生桥没有接到 WebView（最大缺失）。**
  位置：`GmBridge.kt`、`GmJsInterface.kt`、`WebBrowserSurface.kt`、`BackendInstall.kt`。
  原因与影响：`GmBridge` 只被 `ScriptSourceImpl` 包进脚本字符串，页面没有 `__olfactGmBridge` 原生对象，所有存储/XHR 能力实际不可用。
  修复：每个 `BrowserView` 在建好后、首次加载前挂 `GmJsInterface`；使用每 WebView 随机 capability（只存在闭包内，原生端常数时间比较）拒绝任意页面/iframe 的通用调用。回包由 `GmEmitRouter` 绑定发起请求的 WebView，不再经全局 `InjectionBus`；销毁/渲染进程回收时移除接口、轮换 capability 并丢弃迟到回包。每文档随机 nonce 拼入 callId，避免跨页同号串回调。
- **编辑/粘贴脚本的元数据语义互相冲突：缺 `@run-at` 被强制 document-start；删掉 `@match/@exclude/@grant/@run-at` 旧规则仍残留。**
  位置：`core/api/Script.kt`、`ScriptAdapter.kt`、`ScriptStore.kt`。
  原因与影响：API 占位对象 `runAtStart` 默认 true，列表映射只有单布尔；`mergeHeader` 对头部缺失键保留旧值，用户缩小匹配范围/删除排除项实际不生效。
  修复：`runAtStart` 默认 false；存在真实元数据头时，名称、匹配/排除/include、grant、run-at、更新地址、`@noframes` 以头部为唯一来源（删掉即失效），无头编辑保留调用方元数据；裸脚本解析显式标记 `hasMetadata=false`，避免被误当成空头。
- **删除脚本后撤销会丢完整元数据，仅 `@include` 的脚本会变成全站匹配。**
  位置：`ScriptFragment.kt`、`ScriptAdapter.kt`、`core/api/Script.kt`。
  修复：列表 API 附带不透明 `coreSnapshot`，删除撤销走 `ScriptStore.restore()` → `restoreOne` 恢复完整元数据、启用状态、原时间戳与正文；旧版/损坏快照降级保存时不再把空 matches 补成 `*://*/*`。删除前重新读取快照，避免停用后删除再用旧 enabled 撤销。GM 值仍按原设计随删除清除，撤销不恢复已清除的值。
- **`@noframes` 被忽略。**
  位置：`UserScript.kt`、`UserScriptParser.kt`、`GmBridge.wrap`。
  修复：解析无值布尔标记并持久化（旧索引/备份默认 false）；GM 开/关两种包装均在 IIFE 最前检查 `window.top !== window`。
- **`GmValueStore` 损坏文件会被下一次写入覆盖；写盘失败被吞并保留已修改内存。**
  位置：`GmValueStore.kt`。
  修复：坏档/不可读文件先 `StoreFiles.quarantine` 归档并记录日志，归档失败拒绝覆盖；set/delete 写盘失败回滚内存并抛出。回归含写入失败回滚、损坏归档后可重建。
- **GM_* 覆盖面与隔离不足。**
  位置：`GmBridge.kt` 的 prelude。
  修复：移除 `window.GM_*` 全局赋值（仅闭包局部，保留 `unsafeWindow`）；补 `GM_info.script` 常见字段、`GM_legacy` 别名、`GM.*` Promise 包装、`GM_addElement`、原生优先剪贴板/通知；XHR 支持对象/数组 data、Cookie（非 anonymous）、`responseType=json`、timeout 标记与 `ontimeout`；异常同时输出 `console.error`。设置页移除“GM 未接入”文案，增加真正的“GM_* 原生桥”开关，并明确 `@grant` 当前不逐项限权、`@require/@resource` 不自动下载。

### 浏览器 UI 操作逻辑

- **`tab.url` 在重定向 / SPA `pushState` / hash 路由后停在旧地址。**
  位置：`BrowserClient.kt`、`WebBrowserSurface.kt`、`DefaultBrowserSurface.kt`、`BrowserFragment.kt`、新增 `BrowserUrlSync.kt`。
  原因与影响：只在 `onPageStarted` 写入、`onPageFinished` 丢弃最终 URL；地址栏、书签/分享、后台会话及缓存复用会使用旧 URL，返回标签还可能重载旧页面。
  修复：覆写 `doUpdateVisitedHistory` 通过 `onUrlUpdated` 上报实际 URL；前台统一更新标签/地址条/DNS 徽标（地址栏编辑时不抢文本），后台无宿主时只追赶仍停留在旧地址的标签，不覆盖新导航目标；缓存复用依据实际 `surface.url()` 决定是否 load。
- **切回最久未用的缓存标签时目标先被自身淘汰。**
  位置：`BrowserFragment.showTab`、`SurfaceCache`。
  原因与影响：先 `releaseSurface` offer 当前页，缓存已满 3 项时会淘汰目标，随后 `take(target)` 失败而重建，丢失滚动/表单/SPA 状态。
  修复：`showTab` 在释放旧前台前先 `take(targetId)` 预占目标，再 offer 出旧页并传给 `buildSurface(preclaimed)`；新增真实次序的缓存合约测试。

### DoH

- **规则/模式变更或关闭标签后旧粘性仍生效，第三方 host 还跨标签共享。**
  位置：`SessionSticky.kt`、`DohManagerImpl.kt`。
  原因与影响：旧粘性按 host 全局保存且只在 TTL 过期；`toggleHostDoh`/`updateRules` 清缓存不清粘性，`RoutingDns` 优先读粘性，界面显示直连但实际仍走 DoH。
  修复：按标签当前文档保存主域及 touch 过的 host；主框架导航、关闭标签、`isStickyHost` 过期裁剪清理；`updateRules`/`enableForHost`/`stop` 在 lifecycleLock 内先 `sticky.reset()` 再发布规则并清缓存。回归覆盖标签关闭/共享 host、导航、规则/模式变更、同页第三方粘性保留。
- **固定 4 线程 DoH 解析池导致多域名首屏排队耗尽期限并回落系统 DNS。**
  位置：`DohDns.kt`。
  修复：改为有界 32 线程（空闲回收，shutdown 关闭），期限从本批第一个任务真正拿到线程开始计，排队任务不会被排队时间判超时；到期仍取走已完成结果并取消未完成任务。回归覆盖阻塞 transport 下多 host 仍走 DoH、排队任务获得完整期限、注入 executor 随 shutdown 关闭。

### 下载 / 播放 / AI

- **DASH 被交给分块引擎下载 MPD 清单并标 COMPLETED。**
  位置：`DownloadQueue.kt`。修复：入队、恢复、执行前均明确拒绝 DASH，`chooseEngine` 也抛错；提示“暂不支持 DASH 下载，仅支持 HLS 与普通文件”，旧队列记录会失败而非假成功。回归覆盖默认/显式引擎、旧 QUEUED/FAILED 记录。
- **HLS `EXT-X-DATERANGE` 任意 ID/CLASS 含 `ad` 子串就当广告，可能静默截短成片。**
  位置：`M3u8Parser.kt`。修复：只认 `X-AD` 或按分隔符切出的明确广告词（ad/ads/advert*/adbreak/adserver/preroll 等），`broadcast`/`header`/`download`/UUID 中 ad 不算；保留 CUE-OUT 等原路径。回归含带/不带 DURATION 的普通 DATERANGE、明确广告 DATERANGE 与过滤后完整性。
- **长选区/划词翻译达到输出上限被静默截断，完成态仍显示普通“完成”。**
  位置：`Translator.kt`、`SelectionTranslator.kt`、`AiActions.kt`。修复：统一 `translationCompletionStatus` / `translationDisplayText`；划词入口和 SelectionTranslator 也传 `onTruncated`，保留已收到译文同时明确提示可能截断；流式正常结束不影响文案。
- **长文总结的非流式 `complete()` 没有瞬时失败重试，一块遇 429/5xx/超时就丢全部已完成分块。**
  位置：`ChatClient.kt`。修复：`complete()` 对 `AiErrorMapper.isRetryable` 错误做最多 2 次有界重试（900/1800ms 退避，可注入 delay，协程取消传播），仅在没有已交付内容时重试；stream 复用同一 helper。回归覆盖 408/429/5xx/超时/IO 后成功、不可重试 4xx 不重试、耗尽只发 3 次、取消不挂起，以及 WebSummarizer 第二块重试后最终成功。
- **带 Cookie/Authorization 的播放源收到 206 只粗略核对起点，缺头/错尾/错总长/Content-Length 不匹配仍当正常流。**
  位置：`SecureHttpDataSource.kt`。修复：206 无论 position 均校验 Content-Range 格式、start、end（含末尾截断）、total 一致性与 Content-Length；缺失/不匹配抛 IOException，正文提前 EOF 报错交由 Media3 重试。新增 `player/src/test/secure-http/` 独立 21 例 JVM harness（真实 Media3 datasource/common + 回环 HTTP）；新测试在旧实现上 13 例失败，新实现全过。

### 测试基础设施

- `app/tools/test-app-data.ps1`、`tools/test-download-player.ps1`、`player/src/test/secure-http/run-secure-http-tests.ps1` 现在将 `java.io.tmpdir` 指向各自被忽略的 `build/` 子目录，避免 Windows 默认 Temp 权限导致 JUnit 临时目录 `AccessDeniedException`；不改变生产依赖或版本。

## 仍在的问题与后续优先级

1. **🟡 恢复冲突选项与实际合并语义不一致。** `BookmarkStore` / `FavoriteStore` / `HistoryStore` 导入忽略 `MergeOptions.preferIncoming` 或只补缺；界面却称“按时间取新”。本轮未改动；应先统一契约与测试。
2. **🟡 普通书签/历史/收藏写入仍为 fire-and-forget。** `JsonPersist.schedule` + `apply()` 吞写失败，UI 立即提示成功；退出 flush 也没有同步回执。存储失败或后台立即被杀时可能丢新增记录，需要用户可见的失败/回执策略。
3. **🟡 备份恢复后“立即重启”不重算夜间模式。** `BackupFragment` 只 `recreate()`，`AppCompatDelegate.setDefaultNightMode` 未重新应用。
4. **🟡 带链接图片长按仍把 href 与图片 src 混成一个 `extra`。** 需用 `HitTestResult.requestFocusNodeHref(Message)` 异步取 `url`/`src`，并给菜单分离链接与图片操作；本轮未做，需真机确认时序与兜底。
5. **🔵 书签撤销/导入排序**未与历史/收藏统一的“最新在前”规则；撤销固定插到顶部、导入追加到尾部。
6. **UserScript 仍是常用子集而非完整 Tampermonkey。** 未实现 `@require`/`@resource` 自动下载缓存、`GM_download`、`GM_registerMenuCommand`、原生 `GM_openInTab` 多标签、`onprogress`/`abort`/`arraybuffer`/`blob`；`@grant` 不逐项限权，`@connect` 不限制目标；同一 WebView 内脚本共享 capability。GM 值不进入备份；撤销不恢复已清除 GM 值。
7. **DoH 残余边界：** `isStickyHost` 仍是所有活动文档并集（DNS 层无标签上下文）；规则变更与并发导航有极小 TOCTOU；极多阻塞域名超过 32 线程仍会排队。实时/动态源在同一 URL 的 Range 请求间改变总长会被 `SecureHttpDataSource` 拒绝（有意保护拼接，但直播源需设备确认）；AI 重试不使用 `Retry-After`，连续重试耗尽后整次总结仍从头开始。

## 实际验证（2026-12-18，本机 Windows / JVM）

| 入口 | 结果 |
|---|---|
| `pwsh -NoProfile -File core/tools/test-core-ai.ps1` | `OK (189 tests)` |
| `pwsh -NoProfile -File web/tools/test-web.ps1` | `OK (148 tests)`（2 个 LiveDoH 默认跳过，含后加入的 Linux.do 加速用例） |
| `pwsh -NoProfile -File tools/test-download-player.ps1 -CheckRemuxTypes` | `OK (152 tests)`；TsRemuxer 对真实 Media3 1.9.0 的 type-check 通过 |
| `pwsh -NoProfile -File player/src/test/secure-http/run-secure-http-tests.ps1` | `OK (21 tests)` |
| `pwsh -NoProfile -File app/tools/test-app-data.ps1` | `OK (165 tests)`（设置脚本内 `java.io.tmpdir` 后无环境失败，含 Linux.do 加速开关进入 DoH 配置的用例） |
| `pwsh -NoProfile -File app/tools/test-ui-pure.ps1` | `OK (5 tests)` |
| `git diff --check` | 通过（仅既有 CRLF→LF 提示） |

说明：app 轻量入口实际编译 BrowserSession/store/ScriptAdapter/DownloadAdapter/SurfaceCache/BrowserUrlSync/GmEmitRouter 等纯逻辑与替身，**不编译 Android 的 BrowserFragment / WebBrowserSurface / BackendInstall**；后三者只做静态复核。未执行 Gradle `testDebugUnitTest`、`:app:compileDebugKotlin`、lint、APK 构建或真机测试（本机无 Android SDK/adb）；CI 和设备的最终验收仍需要。实现者另用 Node 对生成的 prelude 做了语法检查与假 bridge 运行时冒烟（不替代 WebView 真机行为）。

## 发布前/真机复核清单

- 安装带 `@run-at document-start`、`@noframes` 和 `GM_setValue` / `GM_getValue` / `GM_xmlhttpRequest` 的脚本：确认 document-start 时机、同源 iframe 不执行、GM 值跨重启保留、XHR 可带 Cookie/JSON 响应、切标签后回包不串页。
- 重定向站、SPA pushState、back/forward 后：地址栏/书签/分享 URL、切标签返回不重载旧地址，编辑中的地址文本不被覆盖。
- 多标签（>3 个近期标签）往返：最旧缓存页不重建；全屏跨前后台、切标签仍按 rc18 契约收尾。
- 本地/SAF 恢复旧 pre-restore 快照：源文件不消失、无效 ZIP 不改变回滚点；脚本为空/缺条目 v3 包被拒绝；冷启动备份页不再永久缺段。
- DoH 切本站直连/模式后下一导航按规则；关闭标签后旧第三方不再粘性；慢网/多域名页面不误回退。
- DASH 链接明确提示不支持；HLS 普通 DATERANGE 完整下载；长选区/长文总结截断文案与重试；带凭据 Range 播放正常、错误 206 报错重试。
