# rc35：真机复验 rc34 与嗅探分类 chip 高亮修复（2026-12-20）

基线：`a144f13`（rc34 修复提交，tag `v1.0.0-rc34`）。修复版本：`1.0.0-rc35`（versionCode 35）。

## 1. 设备与方法

- 设备：Redmi Note 7（lavender），Android 12 / API 32，arm64-v8a，WebView 100.0.4896.127，屏幕 1080×2340。
- 安装：本地 `:app:assembleDebug` 产出的 `app-arm64-v8a-debug.apk`（applicationId
  `cn.olfact.browser.debug`，versionName `1.0.0-rc34-debug`，versionCode 34），在已装 rc33 debug 的设备上
  `adb install -r` 覆盖安装，保留现有数据与已配置的 AI 供应商。
- 页面：用户指定 `https://m.bjnews.com.cn/detail/1756872866129887.html`（新京报移动版，
  《九三阅兵完整视频（收藏版）》，页面主体为视频播放器）。
- 原始证据留在工作区 `.tools/olfact-adb/rc34-device/`（不入库）：截图、uiautomator XML、logcat。
  关键文件：`02-article-loaded.png`、`04-ai-summary-2s.png`、`05-ai-summary-done.png` /
  `05-ai-summary-done-ui.xml`、`08-sniffer-panel.png` / `08b-sniffer-panel-ui.xml`、
  `09-sniffer-detail-ui.xml`、`10-sniffer-video-tab.png`、`13-chip-video-selected.png` /
  `13-chip-video-selected-ui.xml`、`logcat-app.txt`、`logcat-all.txt`。

## 2. rc34 两项修复的真机结果

### 2.1 AI 总结：通过

- 点右下 AI 悬浮按钮（content-desc「AI 工具：总结、翻译、对话」）→「AI 总结本页」。
- 2 秒后已从原网页进入「AI 助手」界面（供应商 chip 显示已配置的 `皮皮 · deepseek-v4.1-flash`），
  先显示「正在回答…」，随后生成完整回答（停留在助手页，未再出现「没有读取到网页正文」toast）。
- 回答内容与页面实际相符：主要是 54:13 的视频播放器界面、未加载出视频标题/简介，底部为报料邮箱。
- 日志：清空后全程记录，应用 pid 的 logcat 和整段 logcat 中
  `WebViewMethodCalledOnWrongThreadViolation` / `Called on thread` 均为 **0 次**；无 FATAL EXCEPTION。
- 结论：rc34 的主线程取地址 / 缓存 URL 修复在真机有效。

### 2.2 嗅探面板：通过

- 菜单 →「悬浮嗅探」进入「嗅探结果」一级面板。
- 首次进入摘要「当前页 · 共 35 条 · 可播放 1 条」；分类 chip 全部 35 / 视频 1 / 音频 0 / 图片 15 /
  文档 0 / 脚本 12。列表从第一行起逐行显示：PNG/JPG 角标、文件名、`图片 · PNG · 300 B`、host/path、详情按钮；
  可访问性树里能看到完整的行节点（修复前只有计数、列表节点为空/不可见）。
- 点第一行「详情」打开 `SnifferDetailSheet`：名称、完整 URL、类别/类型/扩展名/MIME/大小/时长/加密/
  发现方式/所在框架/来源页/页面标题，请求头列表（Referer、User-Agent，敏感头说明），底部复制链接/
  复制为 cURL/下载按钮，全部可见。
- 点「视频 1」分类后列表筛出 1 条：`5627281659826089570.m3u8`，`视频 · application/x-mpegurl ·
  15.5 KB · 54:13 · 探测`，host/path 为 `media.bjnews.com.cn/video/out/2025/09/03/...m3u8`。
- 覆盖安装后重新加载页面再开一次：当前页 36 条（多出的一次加载资源），列表与分类计数正常。

## 3. 真机复查新发现：分类 chip 高亮不切换

- 现象：点「视频 1」后列表和摘要都正确筛到 1 条，但截图 `10-sniffer-video-tab.png` 与 UI tree 仍显示
  「全部 35」高亮（`contentDescription=全部，35 条，已选中`），「视频 1」没有已选中。
- 根因：`SnifferFragment.renderCategoryChips` 有「labels 没变就跳过重建」的缓存：
  `if (labels == lastChipLabels) return`。点分类只改变 `category`，计数标签不变，于是重建被跳过，
  chip 的选中底色/`isSelected`/contentDescription 都保留旧的「全部」。
- 修复：新增 `lastChipCategory`，缓存键改为「计数标签 + 当前分类」；分类切换时重建分类芯片；
  `onDestroyView` 一并重置。列表筛选逻辑本身未改。
- 回归：`SnifferFragmentRenderTest.allResourceKindsRenderAndFilter` 在点「图片」后新增断言——
  重新找到的「图片」chip `isSelected=true` 且 contentDescription 含「已选中」，「全部」chip `isSelected=false`。
  加断言后先在旧代码上跑出失败（`AssertionError at SnifferFragmentRenderTest.kt:98`），修后该测试通过。
- 真机复验：把修复重新打 debug 包覆盖安装，再走同一路径点「视频 1」：
  UI tree 显示 `全部 36`（无已选中）、`视频 1` desc「视频，1 条，已选中」，截图里绿色高亮在「视频 1」；
  列表仍为那 1 条 M3U8。随后再点 AI 总结本页仍能进入助手并完成回答，pid 日志中 WrongThread 仍为 0。
  修复后的截图/树：`13-chip-video-selected.png`、`13-chip-video-selected-ui.xml`、
  `14-ai-summary-after-chip-fix.png`、`14-ai-summary-after-chip-fix-ui.xml`、`logcat-app-final.txt`。

## 4. 验证与发布

- 本地（Windows，工作区 `.tools/android-sdk` + `.tools/gradle-home` 离线）：
  - `SnifferFragmentRenderTest`：加断言后旧代码失败（`AssertionError at SnifferFragmentRenderTest.kt:98`），
    修复后通过。
  - `:app:testDebugUnitTest` 全量：**336 tests / 0 failed / 0 errors / 0 skipped**（51 suites）。
  - `:app:lintDebug`：BUILD SUCCESSFUL，0 error（339 warning，均为既有/提示级）。
  - `git diff --check` 无空白错误。
- 真机：本文件第 2、3 节，均由 rc34/rc35 的 debug 构建实测。
- 未做：真机「播放」按钮进入播放器；本次只验证到嗅探列表/详情/筛选与 AI 总结。

## 5. 发布验收

待 CI / Release 完成后补充。
