# 嗅觉浏览器 6.82 原版 UI / 功能静态盘点（APK 侧）

> 任务：不操作真机，仅基于原版 APK 与既有反编译产物，产出**完整、可检索**的原版 UI/功能目录，供逐项复核 olfact 复刻覆盖。
> 机器可读版本：`original-ui-catalog.json`（pages 114 / settings 111 / menus 60）。
> 只读产出，未修改 olfact 源码。

## 0. 结论摘要

| 维度 | 原版实际 | 上一轮矩阵口径 | 差异 |
|---|---|---|---|
| 用户可见页面（Activity/Fragment/弹层） | **114 条目录条目**（含 20 条重裁剪区） | 未成体系（矩阵按功能链写） | 本轮首次给出全量页面目录 |
| 设置项 | **107 项 / 10 个分区**（另 4 项极速播放子页） | 78 项 | **+29 项，低估 37%** |
| 菜单/弹层动作项 | **60 组 / 约 210 个动作** | 仅覆盖主菜单 15 格 + 长按 7 项 | 遗漏抽屉菜单、链接长按、播放器 5 项等 |
| 关键尺寸规格 | 已提取（§4） | 无 | 新增 |

五个最重要的静态发现：

1. **设置项不是 78 而是 107**。漏得最多的是「嗅探和播放器」（原版 **22** 项，矩阵记 11）与「外观/手势」（**16** 项，矩阵记 11），「更多设置」也是 **15** 项（矩阵记 11）。
2. **首页宫格是 6 个入口（收藏/书签/下载/历史/插件/设置），不是 5 个**（矩阵 A2 记为"书签/下载/历史/设置/小程序"）。小程序不在首页宫格，在设置与抽屉里。
3. **抽屉主菜单（`layout_main_menu`）8 格完全没进矩阵**：新版/手册/当前/搜索 + 规则/清洁/备份/离开，头部是 收藏数/书签/历史/下载。
4. **图片长按是 10 项，不是 7 项**（多出 新窗口打开/后台打开/复制图片链接）；**链接长按 7 项**（新窗口打开/后台打开/复制链接/复制文本/外部打开/拦截网页元素/拦截过滤网址）在矩阵里完全没有对应条目。
5. **原版「网络日志」不是请求日志列表**，而是 WebView 调试面板（`layout_web_view_debug` + `DebugPopup`：列表规则/节点规则/源码高亮/云开发助手）。矩阵 U2 的猜测方向需要修正；olfact 的「运行日志」与原版仍是两件事，但原版语义也不是"请求列表"。

---

## 1. 方法与证据等级

- 资源：`aapt2 dump resources` → `orig/resources.txt`（8113 条 id→name），508 个 layout 的 xmltree 文本（`orig/res_layout/*.txt`），16 个 menu xml，13 个 xml（含 1 个 preference）。
- 字节码：`classes2.dex`（**唯一** 含业务代码的 dex，`dexdump` 带指令与常量池）→ 自写解析器聚合「每个类引用的 layout id / id id / 字符串常量 / const-class 目标」；officer 类进一步按指令序还原 `OfficeItem(title, desc)` 构造序列。
- 证据等级：`E1` = 资源/字节码直接可证；`E2` = 截图可证（本轮不产）；`E3` = 静态阅读推断；`E4` = 推断。
- 复现脚本（只读，位于 `.audit/olfact-full-20261221/_work/`）：`resolve.py`（id 解析）、`parse_dex.py`（dex→JSON）、`extract_settings.py`（officer→设置项）、`gen_catalog.py`（出 JSON 目录）。

> 注：`strings_zh.tsv` 只有 109 条中文（其余 458 条为库字符串），因此**设置标题、菜单文案几乎全部来自 DEX 常量池**，不能用 strings.xml 枚举。

---

## 2. 页面目录（按功能分组）

字段：`名称 | 类 | layout | 入口 | 关键文案 | 范围`。`范围` = `核心` / `重裁剪区`（规则引擎、迅雷、磁力、投屏协议、小程序、秘密空间、音乐/朗读等 TECH-PLAN 裁剪项）。完整 114 条见 JSON `pages[]`。

### 2.1 首页与抽屉（4）

| 页面 | 类 | layout | 入口 | 关键文案 |
|---|---|---|---|---|
| 首页 | `ui.browser.WebViewActivity` | `activity_browser` | LAUNCHER | logo、`shortcut_search` 搜索框、`shortcut_add` 新增快捷方式、`shortcut_search_scan` 扫码 |
| 抽屉主菜单 | 同上 | `layout_main_menu` + `layout_main_menu_head` | 首页左滑 / 头像 | 海 阔 视 界 / 不一样的视界，不一样的精彩！/ 新版·手册·当前·搜索 / 规则·清洁·备份·离开；head：收藏数·书签·历史·下载 |
| 首页 6 宫格 | 同上 | `view_home_top_fragment` | 首页顶部 | 收藏 / 书签 / 下载 / 历史 / 插件 / 设置 |
| 全局搜索弹层 | `ui.search.GlobalSearchPopup` | `activity_search_v2` | 首页搜索框 / 长按 | 全部 / 历史： / 编辑： / 网页浏览 / 访问： / 搜索引擎管理 |

### 2.2 浏览与网页交互（13）

| 页面 | 类 | layout | 入口 | 关键文案 |
|---|---|---|---|---|
| 浏览器主页 | `ui.browser.WebViewActivity` | `activity_browser` + `view_stub_browser_content` | 任意跳转 | 顶部 `TabRecyclerView` 标签栏 + 地址栏；底部 4 套 `view_stub_browser_bottom1..4` |
| 主菜单 15 格 | `ui.browser.view.BrowserMenuPopup` | `view_browser_menu_popup` | 底栏胶囊 / 长按 | 见 §3 mn-01~18 |
| 二级菜单 9 格 | `ui.browser.view.BrowserSubMenuPopup` | `view_browser_sub_menu_popup` | 主菜单「更多」/ 顶栏 | 页内查找·开发调试·翻译·保存网页·离线页面·标记广告·查看源码·无图模式·护眼模式 |
| 链接长按 | `WebViewActivity#chooseOperationForUrl` | 无 layout（AlertDialog） | 网页链接长按 | 7 项，见 mn-30 |
| 图片长按 | `WebViewActivity#chooseOperationForImageUrl` | 无 layout | 网页图片长按 | 10 项，见 mn-31 |
| 图片查看器 | `ui.browser.view.ImagesViewerPopup` | `popup_images_viewer` | 看图模式 | 保存 / 原图 / 已加载原图 |
| 查看源码 | `ui.browser.HtmlSourceActivity` | `activity_html_source` | 二级菜单 | 网址 / 加载中 / HTML高亮 |
| 网络日志 | `ui.browser.view.DebugPopup` | `view_debug_popup` | 主菜单第 8 格 | 列表规则 / 节点规则 / 切换云开发助手 / 设置云助手地址 |
| 网页图片列表 | `ui.browser.PictureListActivity` | `activit_pic_list` | 看图模式 | 动态解析规则有误 / 链接格式有误 |
| 阅读模式底栏 | `WebViewActivity` | `view_read_bottom` | 主菜单第 12 格 | 字号 / 背景 / 进度 |
| 键盘工具条 | `ui.view.KeyboardToolPop` | `pop_soft_keyboard_top_tool` | 地址栏聚焦 | 输入辅助 |
| 翻译弹层 | `ui.view.dialog.TranslatePopup` | `pop_translate_popup` | 二级菜单 | 翻译中... |
| 自由复制 | `ui.view.dialog.CustomCopyPopup` | `view_custom_copy_text` | 文字长按 | 自由复制 |

### 2.3 标签 / 多窗口（2）

`MutiWondowPopup`（`pop_muti_window`）、`MultiWondowTextPopup`（`pop_multi_window_text`）：新建窗口 / 清除全部窗口 / 清除其它窗口。

### 2.4 书签 · 收藏 · 历史（5）

| 页面 | 类 | layout | 入口 | 关键文案 |
|---|---|---|---|---|
| 书签 | `ui.bookmark.BookmarkActivity` | `activity_bookmark` | 首页宫格 / 抽屉 head | 新建书签·新建文件夹·排序方式·拖拽排序·书签导出·书签导入·秘密空间·失效检测 |
| 书签编辑 | `BookmarkEditPopup` | `pop_input_bookmark_add` | 书签新增/编辑 | 选择文件夹 / 还没有文件夹，先新建一个吧 |
| 文件夹选择 | `BookmarkFolderPopup` | `pop_bookmark_folder` | 书签移动 | 文件夹树 |
| 我的收藏 | `ui.setting.CollectionListActivity` | `activit_collection` | 首页宫格「收藏」 | 全部 / 二级列表 / 网页浏览 / 我的收藏 / 清空 |
| 历史 | `ui.setting.HistoryListActivity` | `activit_history` | 首页宫格「历史」 | 今天 / 全部 / 一键续看模式 / 小程序 |

### 2.5 下载与文件（6）

`DownloadRecordsActivity`（`activit_download_list`，我的下载：已下载/下载中）、`DownloadRecordsFragment`（`fragment_download_list`）、`MediaFileListsActivity`（本地音视频）、`FileBrowserActivity`（`activity_file_browser`，文件管理）、`DownloadDialog`（`view_download_dialog` / `start_download_dialog`）。

### 2.6 插件 / 脚本 / 嗅探规则（7）

`JSListActivity`（`activit_js_list`，插件库/检查脚本更新）、`JSEditActivity`（`activity_js_edit`，从油猴脚本转换）、`AdListActivity`（元素拦截）、`AdUrlListActivity`（网址过滤）、`VideoRuleListActivity`（音视频嗅探正则规则）、`UserScriptOptionsPopup`（运行中的插件）、`JSUpdatePopup`（一键更新/静默更新）。

### 2.7 搜索（5）

`SearchActivity`（`activit_search_result`，聚合搜索中…）、`SearchInOneRuleActivity`、`SearchEngineMagActivity`（`activity_engine_mag`）、`SearchEngineEditPopup`（`pop_input_sengine_add`）、`SearchEngineListActivity`（`activit_ad_list`，主页搜索引擎切换条数据源）。

### 2.8 设置（25 条，含子页）

10 个分区入口见 §3；页面实体全部是 `BaseSettingActivity`（`activity_base_setting`：`b_container` + `appBar` + `collapsingToolbar` + `home_toolbar` + `recyclerView`），由不同 "Officer" 填充：

| 分区 | 实现类 | 项数 |
|---|---|---|
| 基本设置 | `NormalSettingOfficer` | 10 |
| 外观/手势 | `WebViewActivity#showUI` | 16 |
| 下载相关 | `DownloadOfficer` | 11 |
| 广告拦截 | `AdblockOfficer` | 8 |
| 嗅探和播放器 | `XiuTanOfficer`（+`PlayerFastPlayOfficer` 子页 4） | 22 |
| 奇妙工具箱 | `MiniProgramActivity` / `activity_mini_program` | 内容页 |
| 小程序 | `MiniProgramOfficer` | 8 |
| 数据备份 | `MoreSettingActivity` 弹层 4 项 + `WebDavOfficer` 6 项 | 10 |
| 更多设置 | `MoreSettingOfficer` | 15 |
| 关于 | `AboutOfficer` | 7 |

其它设置相关页面：`ProtocolActivity`（协议/隐私）、`UpdateRecordsActivity`（更新日志）、`DomConfigsActivity`（网站配置管理）、`DomainConfigPopup`（本站配置浮层）、`UAListActivity`、`FormInputMagActivity`（网站密码）、`TextSizeActivity`、`X5DebugActivity`、`AdSettingsActivity`（Adblock Plus）、`FilterListSettingsActivity` + `FilterWhiteListActivity`（拦截器 Pro）、`MoreSettingMenuPopup`（10 区菜单）。

### 2.9 播放器（10）

`VideoPlayerActivity`（`activity_video_play`）、`custom_exo_playback_top_view`、播放列表、更多设置（定时停止/外挂弹幕/外挂字幕/搜索弹幕/搜索字幕）、`DanmuSearchPopup`、`SubtitleSearchPopup`、`VideoSwitchPopup`、`M3u8ClearRulePopup`、`view_float_video`（悬浮视频）、`view_music_float`（音乐浮窗，裁剪）。

### 2.10 投屏（6，重裁剪区）

`DlanListPop` / `DlanListPop2`（`item_dlan_ui_device_pop_layout`）、`MediaPlayActivity` / `MediaPlayActivity2`（`activity_dlan_play_layout`，"波澜投屏2"）、`com.uaoanlao.tv.ScreenActivity`（`activity_screen`）、`ControlActicy`（`activity_control_acticy`）。

### 2.11 磁力 / 迅雷（2，重裁剪区）

`WebViewActivity#showMagnetList`（磁力浮层）、`ui.thunder.ThunderManager`（迅雷 SDK / libtorrent）。

### 2.12 小程序 / 奇妙工具箱（3，重裁剪区）

`MiniProgramActivity`（`activity_mini_program`，奇妙工具箱）、`MiniProgramFragment`（`fragment_mini_program`）、`MiniProgramListPopup`（`pop_mini_program`）。

### 2.13 壁纸 / 扫码 / 其它（10）

`PictureOnlineActivity`（在线壁纸，`activity_picture_list`）、`PictureItemsActivity`（分类）、`MyCaptureActivity`（`activity_capture`，扫一扫）、`GlobalDialogActivity`（`activity_empty_dialog`）、`EmptyActivity`、`ResolveIntentActivity` / `SearchIntentActivity`（外部打开/分享）、`LogsPopup`、`InputConfirmPopup`、`ConfirmPopup`、`SearchAppWidget`（`widget_search`）。

### 2.14 规则引擎（13，重裁剪区）

`ArticleListRuleMagActivity` / `ArticleListRuleEditActivity` / `ArticleListRuleSearchActivity`、`RulesSubscribePopup`、`ImportSubscribeCheckPopup`、`RuleStatisticsActivity`、`RuleVerifyActivity`、`HighLightEditActivity` / `HighLightViewActivity`、`PublishCodeEditActivity`、`DevAssistantActivity`、`ClazzFetchPopup`、`RuleMenuPopup`。

---

## 3. 设置项全表（107 项 / 10 分区）

字段：`项 | 类型 | SP 键（能读到才写） | 选项 / 默认`。类型：`switch` / `list` / `page` / `edit` / `action`。默认值来自布局与 `PreferenceMgr.getXxx(key, default)` 常量，读不到的标 `—`（记为 E3）。

### 3.1 基本设置 · 10 项（`NormalSettingOfficer.show`）

| # | 项 | 类型 | 键 | 选项/默认 |
|---|---|---|---|---|
| 1 | 启动时恢复标签 | list | `recoverLastTab` | 不恢复 / 手动恢复 / 自动恢复 / 恢复为后台标签（默认 恢复为后台标签） |
| 2 | 返回不重载 | switch | `pageCache` | 开/关（默认 关） |
| 3 | 搜索建议来源 | list | `suggestFrom` | 网络 / 书签 / 小程序 / 历史记录（默认 网络） |
| 4 | 搜索自动提取剪贴板 | switch | `sclip` | 默认 开 |
| 5 | 搜索引擎管理 | page | — | → `SearchEngineMagActivity` |
| 6 | 允许网页打开应用 | switch | — | 首次选「允许提示」后弹"网页打开应用全局设置"，选项 允许提示 / 不再提示 |
| 7 | 允许网页获取位置 | switch | — | 弹窗"是否允许网页获取位置信息？" 允许 / 不允许 |
| 8 | 历史记录限制 | list | — | 不记录历史 / 100 / 300 / 500 / 1000 / 1万 / 10万 条（默认 1000） |
| 9 | 历史继续播放提示 | switch | `playLast` | 默认 开 |
| 10 | 强制新窗口打开 | switch | `forceNewWindow` | 默认 关 |

> 注：`恢复为后台标签` 是第 1 项的**选项**，不是独立项（矩阵若按截图数成 11 项，属误读）。

### 3.2 外观 / 手势 · 16 项（`WebViewActivity#showUI`）

| # | 项 | 类型 | 键 | 选项/默认 |
|---|---|---|---|---|
| 1 | 主页背景壁纸 | list | `homeBackground` | 预设壁纸 / 自定义（默认 本地默认） |
| 2 | 主页图标颜色 | list | `homeIconColor` | 颜色列表（默认 默认） |
| 3 | 主页壁纸管理 | page | — | 壁纸库 / 设置壁纸 / 清除壁纸 |
| 4 | 主页随机壁纸 | switch | `randomPic` | 需本地壁纸库，开启前提示"N 张壁纸，确定开启随机壁纸模式吗？" |
| — | *（分隔行，`item_line_card`）* | — | — | — |
| 5 | 底部导航定制 | list | `bottomBar` | 主页\|刷新 / 主页\|前进 / 后退\|前进 / 窗口\|前进 |
| 6 | 底部地址栏沉浸 | switch | — | 默认 关 |
| 7 | 搜索引擎切换条 | switch | — | 默认 关 |
| 8 | 主页推荐自定义 | page | — | 主页推荐源 |
| 9 | 高级材质显示（高斯模糊） | switch | `blur` 系 | 默认 关 |
| 10 | 标签栏样式设置 | list | `tabStyle` | 图文卡片 / 紧凑 等 |
| 11 | 底部上滑手势 | switch | — | 默认 关 |
| 12 | 手势前进后退 | switch | — | 默认 关 |
| 13 | 搜索记录显示样式 | list | — | 双行左右滑动 / 多行纵向滑动 |
| 14 | 网页字体大小 | page | — | → `TextSizeActivity` |
| 15 | 清除主页背景 | action | — | 立即生效 |
| 16 | 恢复主页配置 | action | — | 重置主页布局/快捷方式 |

### 3.3 下载相关 · 11 项（`DownloadOfficer.show`）

| # | 项 | 类型 | 键 | 选项/默认 |
|---|---|---|---|---|
| 1 | 自定义下载器 | list | `defaultDownloader` | 内置下载器 / 系统下载器 / 系统浏览器 / IDM+ / M3u8Loader / ADM / ADM + IDM / 闪电下载器 / 全能下载器 / FDM / Aria2（11 种，默认 内置下载器=0） |
| 2 | 同时下载任务数 | list | `download.maxConcurrentTask` | 1~8（默认 3） |
| 3 | 普通格式下载线程数 | list | `download.d1` | 1~8（默认 4） |
| 4 | M3U8下载线程数 | list | — | 数值 / 与下载一致 |
| — | *（分隔行）* | — | — | — |
| 5 | M3U8自动合并 | switch | — | 默认 开 |
| 6 | 自动转存公开目录 | switch | `autoMove` | 默认 关 |
| 7 | 自定义下载分块大小 | edit | — | 默认 4MB |
| 8 | 安装包自动清理 | switch | `download.apkClean` | 默认 关 |
| 9 | 下载无需弹窗确认 | switch | `download.noConfirm` | 默认 关 |
| 10 | 下载完成强提示 | switch | — | 默认 关 |
| 11 | 切换下载协议 | switch | `download.d1` 系 | 默认 关 |

### 3.4 广告拦截 · 8 项（`AdblockOfficer.show`）

| # | 项 | 类型 | 键 | 选项/默认 |
|---|---|---|---|---|
| 1 | 广告拦截开关 | switch | `adBlock` | 状态文案"当前广告拦截处于 已开启/已关闭" |
| 2 | 网址过滤拦截 | page | — | → `AdUrlListActivity` |
| 3 | 网页元素拦截 | page | — | → `AdListActivity` |
| — | *（分隔行）* | — | — | — |
| 4 | 强力拦截模式 | switch | `forceBlock` | 默认 关 |
| 5 | 移除悬浮广告 | switch | `floatBlock` | 默认 关 |
| 6 | 广告拦截订阅 | page | — | 自实现订阅（非 ABP） |
| 7 | 广告拦截器 Pro | page | — | → `FilterListSettingsActivity` |
| 8 | Adblock Plus 订阅 | page | — | → `AdSettingsActivity` |

### 3.5 嗅探和播放器 · 22 项（`XiuTanOfficer.show`）—— 矩阵最大缺口

| # | 项 | 类型 | 键 | 默认 |
|---|---|---|---|---|
| 1 | 悬浮嗅探播放 | switch | `floatVideo` | 关 |
| 2 | 悬浮嗅探模式 | switch | — | 关 |
| 3 | 极速播放模式2.0 | page | — | → `PlayerFastPlayOfficer`（4 项：极速播放开关/自动加黑名单策略/黑名单列表管理/极速播放线程数〔3,6,10,16,24,32,与下载一致〕） |
| 4 | 音视频嗅探提示 | switch | — | 开 |
| 5 | 嗅探规则管理 | page | — | → `VideoRuleListActivity` |
| 6 | 自定义播放器 | page | — | 选择包名 |
| 7 | 备用播放器 | page | — | 选择包名 |
| 8 | 双指捏合缩放 | switch | `towFingerTouch` | 开 |
| 9 | 长按倍速设置 | list | — | 倍速档位（默认 2.0x） |
| 10 | 双击快进快退 | switch | — | 开 |
| 11 | 重力感应自动横屏 | switch | `autoLand` | 关 |
| 12 | 直接全屏播放/返回 | switch | — | 关 |
| 13 | 全局底部进度条 | switch | — | 关 |
| 14 | 跳过片头片尾 | switch | — | 关 |
| 15 | 与其他应用同时播放 | switch | `playReqFocus` | 关 |
| 16 | 流量网络下自动播放 | list | `mobileAutoPlay` | 关闭 / 视频和音乐 / 仅音乐 |
| 17 | 蓝牙断开自动暂停 | switch | `btpb` | 开 |
| 18 | 非Wifi网络提示 | switch | `networkNotify` | 开 |
| 19 | 音乐失败自动下一曲 | switch | `autoNextMusic` | 开 |
| 20 | 隧道播放模式 | switch | `tunneling` | 关 |
| 21 | 自定义投屏 | page | `custom` | 投屏目标 |
| 22 | M3U8广告清除 | page | — | → `M3u8ClearRulePopup`（远程订阅/请输入HTTP订阅地址） |

### 3.6 小程序 · 8 项（`MiniProgramOfficer.show`）

小程序列表 / 剪贴板口令导入 / 新增小程序规则 / 小程序订阅管理 / 小程序订阅开关（`miniProgramEnable`）/ 官方推荐 / 使用说明 / 开发助手（→`DevAssistantActivity`）。

### 3.7 数据备份 · 4 + 6 项

本地（`MoreSettingActivity` 弹层，`lambda$showSetting$211`）：**备份到本地 / 从默认备份位置恢复 / 选择备份文件来恢复 / WebDav**。
WebDav（`WebDavOfficer.show`）：**设置账号密码 / 备份文件间隔 / 备份文件标识 / 手动备份上传 / 从WebDav恢复 / 使用说明**。
备份文件间隔选项 7 档：一小时内 / 6小时内 / 12小时内 / 24小时内 / 两天内 / 三天内 / 一周内不重复备份（默认 12 小时）。

### 3.8 更多设置 · 15 项（`MoreSettingOfficer.show`）

内部文件管理 / 网站配置管理 / 网站密码管理 / 磁力种子引擎 / 秘密空间设置 / 清除数据（缓存等，多选）/ 退出时清除数据 / 清除Cookie / 网页翻译接口（手动选择 / 沉浸式翻译 / 百度翻译 / 谷歌翻译）/ 自定义UA管理 / 强制页面缩放（`forceScale`）/ 自定义DNS解析 / 浏览器代理替换 / 开发者模式 / X5内核调试。

### 3.9 关于与帮助 · 7 项（`AboutOfficer.show`）

更新日志 / 检查更新 / 自动检查更新 / 新版地址 / 开源地址 / 使用协议 / 隐私政策（「当前版本：」为标题文本，不计项）。

### 3.10 与 parity-matrix「78 项」口径对账

| 分区 | 原版实测 | 矩阵 7.5 记 | 差 | 矩阵漏掉的项 |
|---|---|---|---|---|
| 基本设置 | 10 | 10 | 0 | —（但矩阵把"恢复为后台标签"当独立项的可能需核） |
| 外观/手势 | **16** | 11 | +5 | 主页壁纸管理、主页随机壁纸、搜索引擎切换条、主页推荐自定义、手势前进后退、搜索记录显示样式、清除主页背景、恢复主页配置（矩阵 11 项只到"壁纸4项/沉浸/切换条/推荐/模糊/标签栏/上滑"） |
| 下载相关 | **11** | 10 | +1 | 切换下载协议 |
| 广告拦截 | 8 | 8 | 0 | — |
| 嗅探和播放器 | **22** | 11 | +11 | 悬浮嗅探模式、极速播放模式2.0（子页4项）、直接全屏播放/返回、全局底部进度条、与其他应用同时播放、流量网络下自动播放、蓝牙断开自动暂停、非Wifi网络提示、音乐失败自动下一曲、隧道播放模式、自定义投屏、M3U8广告清除 |
| 小程序 | **8** | 0（未计） | +8 | 全部分区（矩阵只在裁剪表里一句带过） |
| 数据备份 | **10** | 9 | +1 | 备份文件间隔 7 档、使用说明已确认存在（矩阵 H8 记"缺"） |
| 更多设置 | **15** | 11 | +4 | 网页翻译接口 4 选项、自定义DNS解析、浏览器代理替换、开发者模式、X5内核调试（矩阵归到"缺"但没计数） |
| 关于 | **7** | 8 | −1 | 矩阵把"版本号"当一项（实为标题文本） |
| **合计** | **107** | **78** | **+29** | 另有极速播放子页 4 项 |

> 口径说明：矩阵 7.5 明确写"项数为人工按截图归并"，因此低估主因是**截图只拍到一屏**——嗅探页 22 项需要滚动 2 屏以上。

---

## 4. 菜单 / 弹层全表（60 组，约 210 个动作）

### 4.1 主菜单 15 格（`view_browser_menu_popup`，E1）

3 行 × 5 列 + 底部 3 个图标。每格：24dp 图标 + 12sp 文字，`layout_weight=1`，行间距 27/22/18dp，背景 `bg_round_top_big`。

| 格 | 文案 | id | 行为 |
|---|---|---|---|
| 1 | 加书签 | `menuBookmarkAdd` | 已收藏时变「移除书签」 |
| 2 | 书签 | `menuBookmark` | → BookmarkActivity |
| 3 | 历史 | `menuHistory` | → HistoryListActivity |
| 4 | 下载 | `menuDownload` | → DownloadRecordsActivity |
| 5 | 插件 | `menuPlugin` | → JSListActivity |
| 6 | 悬浮嗅探 | `menuXiuTan` | 切换悬浮嗅探 |
| 7 | UA标识 | `menuUa` | PC / iPhone / 塞班 / 自定义（`changeToPCUA`/`changeToIPhoneUA`/`changeToSaiBanUA`/`changeToGlobalCustomUA`） |
| 8 | 网络日志 | `menuUrls` | → DebugPopup（**WebView 调试面板，非请求列表**） |
| 9 | 刷新 | `menuRefresh` | 重载 |
| 10 | 工具箱 | `menuTools` | 扫码/二维码/源码等 |
| 11 | 无痕模式 | `menuImageMode` | 切换，提示"已开启无痕模式/已关闭无痕模式" |
| 12 | 阅读模式 | `menuPure` | 进入阅读模式 |
| 13 | 全屏 | `menuFullscreen` | 切换 |
| 14 | 夜间模式 | `menuNightMode` | 切换（选中态 `夜间模式√`） |
| 15 | 网站配置 | `menuConfig` | → DomainConfigPopup（本站） |
| 底左 | 退出软件 | `menuExit` | contentDescription「退出软件」 |
| 底中 | 取消 | `menuFold` | contentDescription「取消」 |
| 底右 | 设置 | `menuSetting` | contentDescription「设置」→ 10 区菜单 |

### 4.2 二级菜单 9 格（`view_browser_sub_menu_popup`，E1）

页内查找 / 开发调试 / 翻译 / 保存网页 / 离线页面 / 标记广告 / 查看源码 / 无图模式（切换后变「关闭无图」）/ 护眼模式。

### 4.3 长按菜单（E1，字节码常量可证）

| 场景 | 方法 | 项 |
|---|---|---|
| 底栏胶囊长按 | `lambda$initBottomBar$11` / `$9` | 回到主页 / 复制链接 / 分享链接 / 二维码分享 / 粘贴前往（5） |
| 标签数长按 | `lambda$initBottomBar$14` / `$16` | 新建窗口 / 清除全部窗口 / 清除其它窗口（3，另提示"已清除所有窗口"） |
| 链接长按 | `chooseOperationForUrl` | 新窗口打开 / 后台打开 / 复制链接 / 复制文本 / 外部打开 / 拦截网页元素 / 拦截过滤网址（7） |
| 图片长按 | `chooseOperationForImageUrl` | 新窗口打开 / 后台打开 / 全屏查看 / 保存图片 / 看图模式 / 复制图片链接 / 识别二维码 / 拦截网页元素 / 拦截过滤网址 / 复制链接（10） |
| 未知链接长按 | `lambda$chooseOperationForUnknown$172` | 复制链接 / 全屏查看 / 识别二维码（3） |
| 网页文字长按 | `customCopy` | 自由复制（`view_custom_copy_text`） |
| 书签长按 | `BookmarkActivity#chooseLongClickOption` | 编辑书签 / 拖拽排序 / 删除书签 / 加入秘密空间 / 移出秘密空间（5） |
| 书签文件夹 | `manageGroup` | 重命名文件夹 / 移动文件夹 / 删除文件夹（3） |

### 4.4 列表类菜单

| 位置 | 项 |
|---|---|
| 下载列表右上（`DownloadRecordsActivity.clickMenu`） | 排序方式 / 批量删除 / 文件管理 / 显示时间（切换为「隐藏时间」）/ 分类显示 / 更多设置（6） |
| 下载清空 | 已下载：确认要清空已下载的所有内容吗？（可 仅删除记录）；下载中：确认要清空正在下载的所有任务吗？ |
| 下载条目长按 | 删除其下载记录以及本地文件 / 仅删除记录 |
| 书签页菜单（`res/menu/bookmark_options.xml`） | 新建书签 / 新建文件夹 / 排序方式 / 拖拽排序 / 书签导出 / 书签导入 / 秘密空间 / 失效检测（8） |
| 历史菜单 | 按时间范围删除（"请选择删除时间范围"）/ 清空 / 一键续看模式 |
| 文件管理（`FileDetailPopup`） | 打开 / 分享 / 重命名 / 删除 / 复制路径 |
| 插件列表 | 更新 / 检查脚本更新 / 静默更新 / 删除 / 设置更新地址（E3/E4，来自 `JSListActivity` 文案） |

### 4.5 播放器菜单（E1）

| 位置 | 项 |
|---|---|
| 更多操作（`showMoreSetting`） | 定时停止 / 外挂弹幕 / 外挂字幕 / 搜索弹幕 / 搜索字幕（5） |
| 投屏（`onClick`） | DLNA投屏 / 投屏直链 / 更多投屏（3；网页投屏走 `remotePlay` 字符串） |
| 播放列表（`showChapters`） | 播放列表（空态"当前没有播放列表"）；嗅探地址列表（`showVideoList`，空态"当前嗅探地址列表为空"） |
| 倍速（`res/menu/video_speed.xml`） | x2 / x1.5 / x1.2 / x0.8 / x0.5 / 默认（6） |
| 画面比例（`res/menu/video_mode.xml`） | 默认 / 全屏 / 拉伸宽度 / 拉伸高度（4） |
| 音乐模式（`showMusicMode`） | 列表循环 / 单曲循环 |
| 片头（`lambda$initView$38/$40`） | 点击设为片头（>10 分钟不可设）/ 片头已清除 |
| 定时停止 | 1 / 5 / 10 / 20 / 30 / 45 / 60 分钟后 / 一个半小时后（E1 字符串） |

### 4.6 设置页 / 规则 / 其它

- 设置分区菜单（`view_more_setting_menu`）：基本设置 / 外观/手势 / 下载相关 / 广告拦截 / 嗅探和播放器 / 奇妙工具箱 / 小程序 / 数据备份 / 更多设置 / 关于（10，`WebViewActivity.showSetting` 数组常量可证）。
- 设置子页右上菜单（`SettingMenuPopup` → `view_setting_menu_popup`）：仅「设置」一项 + 返回。
- 规则编辑（`al_rule_edit_options`，12）、规则项（`RuleMenuPopup`，9）、代码编辑（`file_edit_options`，8）、插件编辑（`js_edit_options`，7）、高亮编辑（`high_light_options`，7）、发布（`publish_code_edit_options`，3）、源码（`source_options`，4）、订阅（`menu_filter_settings`，4）、小程序（`mini_program_options`，6）、壁纸（`picture_list_options`，3）、搜索引擎（`engine_mag_options`，3）、播放页（`film_list_options`，7）——逐条见 JSON `menus[]`，全部来自 `res/menu/*.xml`（E1）。

---

## 5. 视觉规格（可直接照抄的数值，E1）

| 区域 | 规格 |
|---|---|
| **首页** | `DrawerLayout` 撑满；顶部 `AppBarLayout.elevation=0` + `minHeight=0`；`EnhanceViewPager` `marginTop=44dp`、`marginBottom=50dp`；标签栏 `TabRecyclerView` 高 30dp 图标 + 32dp 按钮；悬浮圆钮 `CardView` `cardCornerRadius=21dp`、`cardElevation=1.5dp`、按钮 42×42dp，`marginBottom=180dp`、`marginEnd=17dp`；logo 100dp 高 |
| **首页宫格** | `LinearLayout` 白底 `background_white_radius`，`OverlyingView` `margin=10dp`；图标区 45dp 高、`padding=7dp`，文字默认字号居中；两行各 3 格，`weight=1` |
| **抽屉主菜单** | 卡片 `cardCornerRadius=8dp`、`cardElevation=0`、`margin=12dp`、`cardBackgroundColor=gray_rice`；标题 24sp 粗体 + 44dp logo，副标题 14sp `black_666`；格子 `paddingTop/Bottom=10dp`、`drawableWidth=32dp`、文字 15sp |
| **底栏（浏览）** | `bottom_bar_bg` 高 **54dp**，`paddingStart/End=10dp`；主页/刷新/菜单各 36×36dp 圆角 **18dp** 卡片，`marginStart=10/15/15dp`、`marginEnd=18/10dp`；图标 `padding=5dp` |
| **主菜单 15 格** | 背景 `bg_round_top_big`；首行 `marginTop=27dp`；行间距 `marginBottom=22/22/18dp`；图标 **24dp**、文字 **12sp**，每格 `weight=1`；底部行 `paddingTop=10dp`、`paddingBottom=15dp`，图标高 32dp（权重 1:2:1） |
| **设置页（10 区菜单）** | `ScrollView` + `bg_round_gray`；卡片 `cardCornerRadius=10dp`、`margin=15dp`、白底、`elevation=0`；行 `paddingTop/Bottom=8dp` + `marginBottom=7dp`，左右 `padding 15/8dp`；图标 **30dp**（`padding=3dp`），右箭头 30dp；标题 **16sp**、`color/text`，`marginStart=12dp` |
| **设置子页行（`item_setting_more`）** | 行高自适应、`margin=5dp`、`padding 5/3dp`；标题 16sp `color/text`，右侧摘要 14sp `gray_text` `maxLines=1`，右箭头 24dp；`minHeight=24dp` |
| **播放器控制条** | 底部控制区高 **94dp**；播放/暂停、全屏各 36×36dp；集数角标 `exo_video_fullscreen_cover` 36dp 高；次级按钮（上一个/下一个/锁/弹幕）36×36dp、弹幕 28×28dp；「片头」「片尾」胶囊高 32dp、文字 16sp；倍速文字 16sp |
| **条目通用** | 卡片圆角 10dp（设置）/ 8dp（抽屉）/ 21dp（首页浮钮）；主文字色 `color/text`、次要 `gray_text`、`black_666`；强调色 `#ffffc152`（首页悬浮球） |

---

## 6. 与 olfact 对账（只列有静态证据的项）

### 6.1 矩阵遗漏（原版有、矩阵没有条目）

| # | 原版事实 | 证据 | 建议补入 |
|---|---|---|---|
| 1 | 抽屉主菜单 8 格（新版/手册/当前/搜索/规则/清洁/备份/离开）+ head 收藏数 | `layout_main_menu`、`layout_main_menu_head` | 新增 B11 条目 |
| 2 | 链接长按 7 项 | `chooseOperationForUrl` | 新增 C4b（矩阵只写了图片/文字） |
| 3 | 图片长按实为 10 项（矩阵写 7） | `chooseOperationForImageUrl` | 修正 C4/P0-2 |
| 4 | 嗅探 22 项设置 | `XiuTanOfficer.show` | 修正 H4，并补 11 条裁剪判定 |
| 5 | 小程序 8 项设置分区 | `MiniProgramOfficer.show` | 修正 H1（不是"缺一个分区"而是整区缺） |
| 6 | 数据备份本地 4 项 + WebDav 6 项 + 7 档间隔 | `lambda$showSetting$211`、`WebDavOfficer.show` | 修正 H7/H8 |
| 7 | 播放器更多操作 5 项（定时停止/外挂弹幕/字幕/搜索） | `showMoreSetting` | 修正 D9 |
| 8 | M3U8 广告清除（含远程订阅） | `M3u8ClearRulePopup`、`view_m3u8_clear_rule` | 新增（矩阵无） |
| 9 | 自定义投屏 / 投屏直链 / 更多投屏三入口 | `onClick`、`DlanListPop` | 修正 D8 |
| 10 | 搜索引擎切换条 / 主页推荐自定义 / 搜索记录显示样式 | `showUI` | 修正 H3 |
| 11 | 首页宫格 6 入口（收藏/书签/下载/历史/插件/设置） | `view_home_top_fragment` | 修正 A2（原写 5 个且含小程序） |

### 6.2 矩阵结论被静态证据修正

| 矩阵条目 | 原判断 | 静态证据 |
|---|---|---|
| U1「网站配置字段未知」 | 待真机 | **可结案**：`view_domain_config_popup` 含 拦截跳转 / 允许唤起，总是提示 / 提示两次 / 直接唤起，无需提示 / 禁止唤起应用，叠加 无图 / 夜间 / UA / 嗅探 / 强力拦截 / 返回不重载 / 强制新窗口（后 4 项带"开启…后此选项才生效哦"条件提示） |
| U2「网络日志记什么」 | 待真机 | **可结案**：不是 HTTP 请求列表，而是 WebView 调试面板（`layout_web_view_debug` 320dp + `view_debug_popup`：列表规则 / 节点规则 / 源码高亮 / 云开发助手），面向规则作者 |
| D8「投屏 4 项」 | 4 项 | 播放器内是 3 项（DLNA投屏/投屏直链/更多投屏），「网页投屏」是独立字符串 `remotePlay` 走第三方 SDK |
| H6「关于 8 项」 | 8 项 | 7 项（版本号是标题不是条目） |
| E4「外部下载器 11 种」 | 11 种 | **确认 11 种**，且顺序为 内置/系统下载器/系统浏览器/IDM+/M3u8Loader/ADM/ADM+IDM/闪电/全能/FDM/Aria2（可据此对齐 olfact 列表顺序与文案） |
| §7.3 主菜单 15 格 | 15 格+3 | **完全一致**，逐格 id 与文案已核（见 4.1） |

### 6.3 仍无法静态判定的（需真机）

1. 各 switch 的**初始默认值**（字节码里 `PreferenceMgr.getBoolean(key, default)` 的 default 常量只在部分项可读，本报告已标注能读到的，其余记 `—`）。
2. `主页图标颜色` / `标签栏样式设置` / `搜索记录显示样式` 的**完整选项集合**（选项在 `showUI` 之外的私有方法里按需构造）。
3. 底栏 4 套 stub 的实际槽位组合（`initBottomBar` 有 4 个 layout id，但选择逻辑依赖 `bottomBar` 整数与屏幕宽度）。
4. 规则引擎各页面的字段级 UI（`ArticleListRuleEditActivity` 是巨型表单，本轮只到入口+分组级）。

---

## 7. 交付物

| 文件 | 内容 |
|---|---|
| `original-apk-ui-inventory.md` | 本报告 |
| `original-ui-catalog.json` | `meta` + `pages[114]` + `settings[111]` + `menus[60]`；每条含 `id / name / class / layout / entry / evidence / evidenceLevel`（pages 另有 `group / keyTexts / notes / scope`；settings 另有 `section / type / key / options / default`；menus 另有 `group / resId / text / action / scope`）。`keyTexts` 优先取自 layout 常量（107/114 条有值），无 layout 文案的取自 DEX 常量池。 |
| `_work/` | 只读中间产物与脚本（`dex_classes.json` 每类 layout/id/字符串/const-class 索引、`settings_raw.json`、`components.json`、`layouts_resolved/` 已把 `@0x7f…` 解析成资源名的 508 个 layout） |
