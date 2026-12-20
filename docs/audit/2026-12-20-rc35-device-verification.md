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

## 4. 追加修复：AI 总结漏掉短正文（用户指出）

- 第一次 rc34 真机总结（22:11）的回答是「网页正文仅包含视频播放器界面元素……未加载出视频标题、简介、
  章节或其他正文内容」。页面实际有「转存！骄傲！」「阅兵完整视频来了」「今天的中国」
  「江山壮丽、人民豪迈」「更无惧任何风浪」「让我们一起铭记历史」「从伟大胜利走向伟大复兴」等正文。
  用户指出总结内容不对劲；前一轮复验只确认了「能启动、能生成」，没有把内容正确性当验收项，属于漏检。
- 用 Playwright（Chrome、移动 UA）取同一页 JS 执行后的 outerHTML（工作区
  `.tools/olfact-adb/rc34-device/article-rendered.html`，73,015 字符）复现：
  - video.js 把播放器控件/无障碍文案插进 `<p class="videoP">`，`<p>` 正则会把这 406 字的控件文本
    （「Video Player is loading… Current Time 0:00 / Duration 54:13… Fullscreen」）当成段落；
    另外有 68/21 字的「dialog window / modal window」无障碍段落和 30 字邮箱段。
  - 原 `ReadabilityExtractor` 只保留 ≥20 字段落，于是 5–11 字的 7 句正文全被滤掉、只剩控件与邮箱；
    模型据此回答「没有正文」。
- 修复 `ai/src/main/java/cn/olfact/ai/summarize/ReadabilityExtractor.kt`：
  - `MIN_PARAGRAPH_CHARS` 20 → 4：只丢 1–3 字的按钮/杂项，保留中文短讯、图集/视频导语式短段落。
  - 新增 `playerNoiseRegex`：段落 HTML 含 `video-js` / `vjs-*`，或文本含 Video.js 的
    「Video Player is loading」「Beginning of dialog window」「End of dialog window」
    「This is a modal window」时跳过，不再当文章正文。
  - 抽取候选先 trim、按 4 字过滤、去重；`assemble` 的评分/排序与 48k 上限不变。
- 回归：`ai/.../ReadabilityExtractorTest` 新增「短段落正文不会被唯一的长邮箱段落挤掉」——同结构 HTML
  断言 7 句短正文与邮箱都保留，Video.js 控件/弹窗文案剔除。用真实渲染 HTML 的临时同断言测试也通过；
  实际抽取结果：`新京报客户端 | 好新闻 无止境 | 转存！骄傲！ | 阅兵完整视频来了 | 今天的中国 |
  江山壮丽、人民豪迈 | 更无惧任何风浪 | 让我们一起铭记历史 | 从伟大胜利走向伟大复兴 | 编辑 辛婧 |
  新京报报料邮箱：82708677@bjnews.com.cn`（不再含 Video.js 控件段）。
- 真机重验（修复后重新 `assembleDebug`、`adb install -r`，走同一路径）：总结变为
  「新京报客户端发布阅兵完整视频，标题为“转存！骄傲！”」「文章称“今天的中国江山壮丽、人民豪迈，
  更无惧任何风浪”」「号召读者铭记历史，“从伟大胜利走向伟大复兴”」「编辑为辛婧，文末附…邮箱」
  等，包含正文；应用日志 `WrongThreadViolation` 仍为 0。证据：
  `16-summary-after-extractor-fix.png`、`16-summary-after-extractor-fix-ui.xml`、
  `logcat-app-extractor-fix.txt`。

## 5. 验证与发布

- 本地（Windows，工作区 `.tools/android-sdk` + `.tools/gradle-home` 离线）：
  - `SnifferFragmentRenderTest`：加断言后旧代码失败（`AssertionError at SnifferFragmentRenderTest.kt:98`），
    修复后通过。
  - `:ai:testDebugUnitTest` 全量：**78 tests / 0 failed / 0 errors / 0 skipped**（10 suites；
    `ReadabilityExtractorTest` 4 个用例通过，含新增短正文 + Video.js 噪声用例）。
  - `:app:testDebugUnitTest` 全量：**336 tests / 0 failed / 0 errors / 0 skipped**（51 suites）。
  - `:app:lintDebug`：BUILD SUCCESSFUL，0 error（339 warning，均为既有/提示级）。
  - `git diff --check` 无空白错误。
- 真机：本文件第 2、3、4 节，均由 rc34/rc35 的 debug 构建实测。
- 未做：真机「播放」按钮进入播放器；本次只验证到嗅探列表/详情/筛选与 AI 总结。

## 6. 发布验收

- 提交：`4de7ff9dabaef3f460c7c2f1bcd21d263908fb18`（main 与 tag `v1.0.0-rc35` 同一提交：
  含 rc34 的两项修复、嗅探 chip 高亮修复、AI 总结正文抽取修复与真机记录）。
- main 验证 run：https://github.com/U707T/olfact/actions/runs/50638904188 —— success
  （unit tests、assembleDebug）。
- tag 发布 run：https://github.com/U707T/olfact/actions/runs/50639300898 —— success；
  unit tests、assembleDebug、native libdoh_proxy.so、lint（app/core/ai/player/web/download 六个）全部 success，
  assembleRelease + publish success；仅手动入口 libadblock_ffi.so 按设计 skipped。
- Release：https://github.com/U707T/olfact/releases/tag/v1.0.0-rc35 ，非草稿、prerelease=true、
  published 2026-12-20T14:53:48Z。
- 附件（均 uploaded）：
  - app-arm64-v8a-release.apk — 18,653,197 字节，sha256
    `1c9c92d23968a859909e62adda6bdfed5addd9d568c48272f779016a44c1e403`
  - app-armeabi-v7a-release.apk — 14,080,633 字节，sha256
    `2039f267436eb4882d4b49d39ba209ec40207a7dc9a7d5a7123e968ddfe6268a`
