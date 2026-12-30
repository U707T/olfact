# 2026-12-30 · Via 式底栏与操作逻辑对齐

参考：`APK/work/report/Via_7.6.1_UI操作逻辑逆向报告.md` 与本地 `APK/work/jadx/sources` 反编译源码（`ow.java`、`d.java`、`vd2.java`、`vw.java`、`ov.java`）。

## 底栏（对齐 Via 7.6.1 默认偏好）

Via `ow.i()` 的五个槽位：`[后退] [前进] [新建标签] [标签数] [菜单]`，五格 `weight=1` 等宽。长按默认值来自 `vd2`：

| 槽位 | 点击 | 长按（Via 默认） | 长按键 |
|---|---|---|---|
| 后退 | 网页后退 / 关抽屉 / 首页回顶 | 当前页滚到顶部 | `keyback=2` |
| 前进 | 前进，无前进历史时刷新 | 当前页滚到底部 | `keyforward=3` |
| 新建 | 新建空白标签（内嵌主页） | 打开地址输入 | `keyhome=4` |
| 标签数 | 标签页抽屉 | 新建标签 | `keytab=5` |
| 菜单 | 主菜单 | 关闭当前标签 | `keymenu=1` |

- `BottomBar.Item` 新增 `weight`，`BottomBar.configure` 优先按权重等分布局（原固定 36dp 排列不受影响）。
- `BottomBarSlots` 默认变体改为 `via` 五槽，`via` / `default` / `icon` 同排列；`pill` / `back` / `tabs_left` 保留为 6.82 可选外观，长按仍走旧表。
- `K.BOTTOM_STYLE` 默认值改为 `via`；设置页选项同步（旧用户已保存的 `pill` 等不会被强制迁移）。
- `MainActivity` 增加 `new_tab` 分发、Via 长按表；`BrowserFragment` 增加 `scrollToTop/scrollToBottom/openAddressInput`；`HomeFragment` 增加 `scrollToBottom`。

## AI 面板

- 头部新增「更多」菜单：新主题（清空确认）、复制全部、导出会话（系统分享），对齐 Via `Lv90` 的「新主题 / 导出 / 清空」。
- 供应商 chip 限制最大宽度，避免头部被长模型名挤爆。

## DoH / Linux.do 加速

- `DOH_ENABLED` 默认改为 `true`，保证默认设置下「Linux.do 加速」（`DOH_LINUX_ACCEL` 默认 `true`）能真正启动原生线路。
- DoH 页文案注明「默认开启」「加速依赖本开关」。
- 未改动 `DohAdapter` / `DohManagerImpl` 的运行语义，保留 `DOH_ENABLED=false → appDns()==null` 的既有契约与全部现有测试。

## 嗅探 / 脚本 / 设置

- 嗅探面板（`SnifferFragment`）已有分类、搜索、排序、多选、预览、cURL 详情；本轮未改。
- 脚本管理（`ScriptFragment`）已有排序、导入/导出、更新检查、GM 菜单命令；本轮未改。
- 加密 DNS、脚本管理、AI 供应商、UA 管理仍为设置首页独立入口。

## 毛玻璃与 UI 样式（对齐 Via 材质）

- 新增 `LiveBackdropBlur`（`core/uikit`）：API 31+ 用 `RenderNode` + `RenderEffect.createBlurEffect(16.67f)`，按 1/3 缩放录制底层视图再放大，对齐 Via 的实时材质思路。
- **默认关闭**：新增设置键 `ui.live_blur`（`K.LIVE_BLUR`，默认 false）。`LiveBackdropBlur.supported()` 同时检查该开关、API 31+、硬件加速、非 Robolectric；关闭时 `SheetPageView` / `BottomDrawerLayout` 继续走原有的 1/8 静态截图模糊，主菜单也保持静态模糊（Dialog 独立窗口取不到底层 Activity 视图）。
- 设置页新增「实时模糊（实验）」开关（外观/手势 → 底部栏与手势），说明默认关闭、Android 12+ 生效。
- 遮罩加深对齐 Via：一级面板 `uikit_sheet_scrim` 由 `#80000000` → `#D8000000`（夜间 `#E6000000`），标签抽屉 `#4D000000` → `#B3000000`（夜间 `#CC000000`）。
- 面板圆角由 24dp/22dp 调到 28dp（`uikit_bg_sheet_edge` / `uikit_bg_sheet_gray` / `uikit_bg_bottom_drawer`），兼顾 Via 的大圆角观感与页头标题/按钮不贴角；`SheetPageView` 面板加 `clipToOutline = true` 防止子视图溢出圆角。

## 图标与尺寸审计

- 主菜单 `mj_ic_*` 全部 24dp/24 viewport，尺寸已统一。
- 长按菜单的 `orig_m_ai`（32dp/1024）、`orig_m_refresh`（144dp/1024）替换为 `mj_ic_ai` / `mj_ic_refresh`（24dp/24）。
- 书签行 `ic_bookmark`、地址建议 `ic_history`、下载后缀 `ic_file`（均 144dp/1024）替换为对应的 `mj_ic_*` 24dp 版本。
- 其余 `ic_*` 虽有 20/22/28/30/36dp 声明差异，但都在固定 dp 容器里用 FIT_CENTER 缩放，视觉由 viewport 图形占比决定，本轮未逐个替换（未发现明显不协调）。

## 验证

本地离线（工作区 JDK 21 / `.tools/gradle-home` / `.tools/android-sdk`）：

- `./gradlew --offline :core:compileDebugKotlin :app:compileDebugKotlin` 通过
- `./gradlew --offline :app:testDebugUnitTest` 通过（519 tests，0 failures）
- `./gradlew --offline testDebugUnitTest`（全模块）通过
- `app/tools/test-app-data.ps1`：349 tests OK
- `app/tools/test-ui-pure.ps1`：18 tests OK
- `web/tools/test-web.ps1`：279 tests OK
- `core/tools/test-core-ai.ps1`：427 tests OK
- `tools/test-download-player.ps1`：265 tests OK
- 图标替换与实时模糊开关后重新编译 `:core:compileDebugKotlin :app:compileDebugKotlin` 通过，`:app:testDebugUnitTest :core:testDebugUnitTest :web:testDebugUnitTest` 通过。

待验证：真机底栏外观/长按手感、滚动脚本在真实站点、AI 更多菜单、DoH 默认开启后的实际加速效果；未执行 Android Lint 与打包（按工作区约定交 CI）。
