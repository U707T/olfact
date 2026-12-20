# rc34：AI 总结无法启动、嗅探有计数但列表空白（2026-12-20）

基线：`e9d34dd`（rc33 文档提交）。修复版本：`1.0.0-rc34`（versionCode 34）。

## 1. 用户现象与取证

- **AI 总结无法启动**：点总结/整页翻译后停在原页，只提示「没有读取到网页正文，请等待页面加载完成后重试」，
  始终进不了会话。真机日志：`A WebView method was called on thread 'DefaultDispatcher-worker-1'`，
  异常为 `WebViewMethodCalledOnWrongThreadViolation`，来自 `WebView.getUrl`。
- **嗅探有数量没有下面列表**：嗅探面板的分类计数与摘要正常（设备截图里有 83 条），但列表区域完全空白。
  `.tools/olfact-adb/`（工作区，不入库）保留了当时截图与 UI dump；设备在修复后已离线，未能重新真机复验。
- 本地复现/回归由 Robolectric 定向测试承载：`AiCaptureThreadTest`、`SurfaceThreadAccessTest`、
  `SnifferRowRenderTest`。

## 2. 根因

### 2.1 AI 抓正文触犯 WebView 线程约束

`AiActions.capturePageContext` 的 SUMMARY 分支：

```kotlin
withContext(Dispatchers.Default) {
    runCatching { ReadabilityExtractor.extract(html, surface.url()).text }
        .getOrNull() ...
}
```

`surface.url()` → `WebBrowserSurface.url()` → `web?.url`。`WebView.getUrl()` 只允许在创建 WebView 的主线程调用，
后台线程调用抛 `WebViewMethodCalledOnWrongThreadViolation`；`runCatching` 把异常吞成 null，
`captureBlockMessage` 于是给出 `NO_PAGE_CONTENT_MESSAGE`。整页翻译/划词翻译同链路的
`evaluateJavascript` 已会 post 到主线程，但入口/抓取后的 `entryStillCurrent` 仍会直接读 `surface.url()`/`title()`，
任何后台调用方（脚本菜单等）都会踩同一约束。

### 2.2 嗅探行被空 outline 裁成透明

`SnifferRowView.init` 原设置：

```kotlin
background = ContextCompat.getDrawable(context, R.drawable.uikit_ripple_row)
clipToOutline = true
```

`uikit_ripple_row.xml` 只有一个 `<item android:id="@android:id/mask">`，没有内容层。Android 14 的
`RippleDrawable.getOutline`（`javap` 核对 `android-all` 14-robolectric 字节码）遍历子层时会跳过 mask，
没有内容层就直接返回、不写 outline；`clipToOutline = true` 于是把整行内容裁成空。
RecyclerView / 计数与数据都正常，所以「有数量、下面什么都没有」。

## 3. 修复

- `app/.../ui/ai/AiActions.kt`：`capturePageContext` 先在挂起协程所在主线程读取 `surface.url()`，
  再把 `html` 与地址传给后台 `ReadabilityExtractor.extract`。`internal` 仅放宽给同包测试。
- `app/.../ui/browser/WebBrowserSurface.kt`、`DefaultBrowserSurface.kt`：`url()` / `title()` 增加线程门——
  调用线程是主 looper 时仍返回实时 `WebView` 值，后台线程只返回主线程回调（及 `loadUrl`）缓存的
  `@Volatile lastUrl` / `lastTitle`，不再从后台触碰 WebView；`onPageStarted/onPageFinished/onTitleChanged`
  与 `loadUrl` 维持缓存，`destroy` 时清空。`lastUrl` 也补 `@Volatile` 保证跨线程可见性。
- `app/.../ui/player/SnifferAdapter.kt`：`SnifferRowView` 的卡片背景改为带内容层的 `RippleDrawable`：
  `GradientDrawable` 圆角实色内容（`uikit_sheet_surface`，日/夜取主题色）+ 同圆角 mask + 日/夜按压色。
  outline 由内容层给出，保留 `clipToOutline=true` 的圆角裁剪与按压波纹。
- 版本：`app/build.gradle.kts` → `1.0.0-rc34` / 34；根 `CHANGELOG.md`、应用内
  `app/src/main/assets/CHANGELOG.md`、README 文档表同步。

## 4. 回归测试

| 测试 | 锁住的行为 |
|---|---|
| `AiCaptureThreadTest.summaryCaptureReadsUrlOnMainThreadAndExtractsText` | 假渲染器只在主线程允许 `url()`；总结抓取必须主线程取地址，并成功抽出两段正文 |
| `AiCaptureThreadTest.translatePageCaptureReturnsVisibleText` | 整页翻译在主线程执行 JS、返回可见正文 |
| `SurfaceThreadAccessTest.webSurfaceUrlCanBeReadFromBackgroundThreadWithoutTouchingWebView` | `WebBrowserSurface` 后台读 `url()` 不抛错、拿到最近地址 |
| `SurfaceThreadAccessTest.defaultSurfaceUrlCanBeReadFromBackgroundThread` | 兜底 `DefaultBrowserSurface` 同口径 |
| `SnifferRowRenderTest.rowBackgroundHasContentLayerAndClipableOutline` | 行背景是至少两层（内容层 + mask）的 `RippleDrawable`，`getOutline` 非空 |
| `SnifferRowRenderTest.rowActuallyDrawsOpaquePixelsWhenLaidOut` | 测/布/绘制后存在不透明卡片像素（Robolectric NATIVE graphics） |
| `SnifferRowRenderTest.rowCardUsesSheetSurfaceColorInDay` / `...AtNight` | 日/夜分别取 `uikit_sheet_surface` 主题卡色（夜间用 `night` qualifier） |

## 5. 验证与发布

（见文末「发布验收」；本地/CI 结果与提交、tag、Release 以实际记录为准。）

## 6. 发布验收

待 CI / Release 完成后补充。
