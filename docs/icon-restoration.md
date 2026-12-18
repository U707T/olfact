# 原版图标还原台账（1.0.0-rc26）

本轮把 app / core / player 中仍由项目自绘的图标，尽量换成用户提供并在本地解码的
「嗅觉浏览器 6.82」原版资源。只复用图标素材，不引入原版代码、规则、SDK 或网络行为。
原 APK 不随仓库分发；下面的原资源名、资源 ID 和 APK 内路径均可回查该包及矢量文件头部的注释。

## 范围与数量

- 共还原 **109 个资源槽位**：`app` 50、`core` 50、`player` 9。
- 其中 **100 个 Android VectorDrawable XML**，来自 50 个不同的原版矢量 drawable；另有
  **9 个原版 xhdpi PNG**，来自 3 个不同的原版位图 drawable。
- 位图替换同名矢量：每个模块的 `fullscreen`、`lock`、`unlock` 删除旧 XML，在
  `src/main/res/drawable-xhdpi/` 放入同名 PNG。Android 资源名不变，调用方不需要改 ID。
- 已在本轮之前复用的原版资源（如 `orig_*` 和底栏资源）保持原样，不在下面的 109 个槽位内。
- 没有找到可核实对应的自绘图标继续保留，见文末「保留的自绘兜底」。

## 实际改动边界

### 矢量

用本机 Android SDK 的 `aapt2 dump xmltree` 从原始 APK 解码原矢量，再按目标资源名写入三个模块。
每个还原后的 XML 头部记录原资源名、资源 ID、APK 内回查路径及目标名。

- 不改路径、控制点、视口、宽高、填充规则、描边宽度或分组。100 个槽位的 `pathData` 与原矢量
  在统一空白、大小写及数字末尾 `.0` 的表示后逐项一致（100/100）。
- 原资源以资源引用或自己的 `tint` 表达的颜色，在本地解析为具体的 `#AARRGGBB`。共 3 个原矢量、
  5 个槽位应用了原 `tint`：
  - `close_gray` → `close`：原 `tint=#FF8A8A8A`，写入不透明的填充色；
  - `ic_baseline_add_24` → `plus`：原 `tint=@7F060030` 解析为 `#FF222222`；
  - `ico_action_back_black` → core 的 `back`：原 `tint=#FF333333`。
- 原矢量 `ic_baseline_add_24`、`ico_action_back_black`、`ic_stat_next` 的
  `fillColor=@0106000B` 是 Android 内置黑色引用；解码时解析为原来的 `#FF000000`，不留下
  不可解析的资源引用。其余颜色字面量保持原样。
- 已去掉已解析的根 `tint` 属性，没有给还原图标添加新的着色层。矢量声明的原始尺寸也保持原样；
  页面或播放器原来指定的显示尺寸未在本轮更改。

### 位图

| 原 drawable | APK 内 xhdpi 条目 | 安装到 |
|---|---|---|
| `ic_fullscreen_white` | `res/9X1.png`（56×56） | `app/ic_fullscreen`、`core/uikit_ic_fullscreen`、`player/ic_player_fullscreen` |
| `ic_lock_closed` | `res/6M.png`（64×64） | `app/ic_lock`、`core/uikit_ic_lock`、`player/ic_player_lock` |
| `ic_lock_open` | `res/xV.png`（64×64） | `app/ic_unlock`、`core/uikit_ic_unlock`、`player/ic_player_unlock` |

9 个写入仓库的 PNG 都与原 APK 对应条目的字节完全一致（逐个比较 SHA-256），不是重绘或缩放产物。

## 逐项映射

下表为 53 个原资源的全部去向；`—` 表示该模块没有此槽位。未列出的既有资源不在本轮范围。

| 原版 drawable | app | core | player |
|---|---|---|---|
| `close_gray` | `ic_close` | `uikit_ic_close` | — |
| `ic_action_arrow_right` | `ic_chevron_right` | `uikit_ic_chevron_right` | — |
| `ic_action_last_blue` | `ic_back` | — | — |
| `ic_action_last_white` | — | — | `ic_player_skip_previous` |
| `ic_action_next` | `ic_arrow_right` | `uikit_ic_arrow_right` | — |
| `ic_action_next_white` | — | — | `ic_player_skip_next` |
| `ic_action_player_copy` | `ic_copy` | `uikit_ic_copy` | — |
| `ic_action_player_x5` | `ic_globe` | `uikit_ic_globe` | — |
| `ic_action_save_file` | `ic_check` | `uikit_ic_check` | — |
| `ic_baseline_add_24` | `ic_plus` | `uikit_ic_plus` | — |
| `ic_download2` | `ic_download` | `uikit_ic_download` | — |
| `ic_fullscreen_white` | `ic_fullscreen` | `uikit_ic_fullscreen` | `ic_player_fullscreen` |
| `ic_left_back` | — | — | `ic_player_back` |
| `ic_lock_closed` | `ic_lock` | `uikit_ic_lock` | `ic_player_lock` |
| `ic_lock_open` | `ic_unlock` | `uikit_ic_unlock` | `ic_player_unlock` |
| `ic_pause_` | `ic_pause` | `uikit_ic_pause` | `ic_player_pause` |
| `ic_play_` | `ic_play` | `uikit_ic_play` | `ic_player_play` |
| `ic_reduce` | `ic_minus` | `uikit_ic_minus` | — |
| `ic_stat_next` | `ic_skip_next` | `uikit_ic_skip_next` | — |
| `ic_video_pip` | `ic_pip` | `uikit_ic_pip` | `ic_player_pip` |
| `ico_action_back_black` | — | `uikit_ic_back` | — |
| `icon_account` | `ic_user` | `uikit_ic_user` | — |
| `icon_ai` | `ic_ai` | `uikit_ic_ai` | — |
| `icon_bookmark_add` | `ic_bookmark_add` | `uikit_ic_bookmark_add` | — |
| `icon_browser_bookmark` | `ic_bookmark` | `uikit_ic_bookmark` | — |
| `icon_browser_history` | `ic_history` | `uikit_ic_history` | — |
| `icon_clock` | `ic_clock` | `uikit_ic_clock` | — |
| `icon_cloud6` | `ic_cloud` | `uikit_ic_cloud` | — |
| `icon_code_view` | `ic_file` | `uikit_ic_file` | — |
| `icon_del` | `ic_trash` | `uikit_ic_trash` | — |
| `icon_eye_theme` | `ic_eye` | `uikit_ic_eye` | — |
| `icon_folder3` | `ic_folder` | `uikit_ic_folder` | — |
| `icon_info` | `ic_info` | `uikit_ic_info` | — |
| `icon_menu2` | `ic_grid` | `uikit_ic_grid` | — |
| `icon_menu_code` | `ic_code` | `uikit_ic_code` | — |
| `icon_menu_gray` | `ic_more` | `uikit_ic_more` | — |
| `icon_menu_pencil` | `ic_edit` | `uikit_ic_edit` | — |
| `icon_menu_sort` | `ic_sort` | `uikit_ic_sort` | — |
| `icon_night` | `ic_moon` | `uikit_ic_moon` | — |
| `icon_reader` | `ic_reader` | `uikit_ic_reader` | — |
| `icon_search5` | `ic_search` | `uikit_ic_search` | — |
| `icon_set_ad` | `ic_shield` | `uikit_ic_shield` | — |
| `icon_set_backup` | `ic_cloud_up` | `uikit_ic_cloud_up` | — |
| `icon_set_ua` | `ic_pc` | `uikit_ic_pc` | — |
| `icon_setting5` | `ic_settings` | `uikit_ic_settings` | — |
| `icon_share5` | `ic_share` | `uikit_ic_share` | — |
| `icon_star` | `ic_star` | `uikit_ic_star` | — |
| `icon_trans` | `ic_language`、`ic_translate` | `uikit_ic_language`、`uikit_ic_translate` | — |
| `icon_web_discory` | `ic_tabs` | `uikit_ic_tabs` | — |
| `icon_web_home` | `ic_home` | `uikit_ic_home` | — |
| `list_white` | `ic_list` | `uikit_ic_list` | — |
| `refresh_web_6` | `ic_refresh` | `uikit_ic_refresh` | — |
| `scan_light` | `ic_scan` | `uikit_ic_scan` | — |

这里选择的是原版中与现有功能最接近的素材，不表示每一个都在原版同一业务入口出现。例如
`copy` 采用原版播放器的链环 `ic_action_player_copy`，`history` 采用原版沙漏
`icon_browser_history`，`bookmark` 采用原版叠书 `icon_browser_bookmark`。部分原版素材自带
白色、灰色或黑色，调用方现有的着色逻辑没有在本轮重做；最终色彩以实际界面主题为准。

## 保留的自绘兜底

`bell`、`browser`、`incognito`、`key`、`phone`、`qr`、`speed` 在 app / core 各保留一个矢量
（7 对，共 14 个槽位）；`player/ic_player_open_external.xml` 也保留。合计 15 个槽位。
本轮没有从原版包中核实到这些入口的确切对应素材，因此没有拿其他形状冒充。

## 验证与边界

- 本地 `aapt2 compile` 对三个模块的还原资源全部成功，分别产出 50 / 50 / 9 个条目；静态检查
  100 个还原矢量没有遗留 `@` / `?` 资源引用。
- 对比 100 个槽位的原矢量与还原矢量：几何一致，颜色差异限于上列解析为原值的引用和 `tint`；
  9 个位图与原 APK 字节一致。
- 用本地渲染出的 59 格预览复核 app 的全部还原矢量/位图及 player 的 9 个还原资源：轮廓存在，
  白色素材在深底中可见，未见空图标或解码丢失。预览是静态素材检查，不是 Android 真机截图。
- 本机没有做真机主题下的逐屏目视验收；静态 XML 编译成功也不能替代 CI 的六模块构建与 Lint。
  候选提交的普通 CI、发版标签的完整 CI、签名 APK 及附件状态以 GitHub Actions / Releases 为准。
