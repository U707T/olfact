# 一级菜单页面复刻规格：工具箱 / 网站配置 / 网络日志

> **性质**：只读取证 + 规格输出。本文件是本次唯一写入；未改任何源码、资源、测试或构建文件。
> **原版基线**：嗅觉浏览器 6.82（`versionCode 2332`，包名 `com.hiker.youtoo`，业务代码包 `com.example.hikerview`，508 个 layout）。
> **取证目录**：`.audit/olfact-parity-20261219/orig/`（`res_layout/*.txt` = aapt2 xmltree 文本；`resources.txt` = 资源表；APK = `.tools/tmp/parity_orig.apk`）。
> **代码基线**：`main@2527025` + 工作树中未提交的共享外壳（`core/.../uikit/SheetPage.kt`、`uikit_bg_sheet_edge/gray/button/card/search.xml`、`app/src/test/.../SheetRenderPreviewTest.kt`，以及 `MainMenuSheet.kt`/`Nav.kt`/`HomeFragment.kt`/`History*`/`uikit_colors.xml` 的改动）。外壳在本次取证期间仍在演进（`panelTopDp` 由 90 改 86 并接入状态栏 inset、新增 `searchInline`/`searchBelow`/`panelBackgroundRes`），下文行号按**08:33 的工作树**计；若 lead 继续改壳，以 `SheetPage.kt` 当前 API 为准。
> **证据等级**：E1 = 反编译资源/资产直接可证；E2 = 实机截图可证；E3 = 源码静态阅读；E4 = 推断（均已单列「不确定项」）。
> **共享外壳**：`SheetPageView` / `SheetPageHeader` / `SheetSearchBar` / `sheetCard`。下文 A/B/C 的复刻方案全部按这套 API 写，不再另造外壳。

---

## 0. 结论先行

| 页面 | 主菜单格 | 原版形态（结论） | 证据强度 | 当前实现 | 复刻动作 |
|---|---|---|---|---|---|
| A 工具箱 / 奇妙工具箱 | 第 10 格 `id/menuTools` | **整页（规则页）**，非弹层；内容由 APK 内置规则 `assets/tools.json`（`title=奇妙工具箱`）驱动 | 页面结论 E1 强（无专用 layout + 自带规则）；「menuTools 点击即打开该规则页」为 E4 | `ToolsFragment`（设置风格页，3 项） | 改为 `SheetPageView` 面板页，原生工具卡片清单；入口改 `Nav.toggleOverlay` |
| B 网站配置 | 第 15 格 `id/menuConfig` | 主菜单进入的是**底部弹层**（`view_domain_config_popup`，当前站点的 18 项开关）；**管理列表页**另有面板页外壳（`activit_ad_lists`） | 弹层 E1；「管理页绑定网站配置」E4 | `SiteConfigsFragment`（设置风格页 + 编辑态） | 用面板页做「站点配置列表 + 编辑态」，18 项开关作为编辑态行；`Nav.toggleOverlay` |
| C 网络日志 | 第 8 格 `id/menuUrls` | **弹层**日志列表（复用 `pop_logs` + `item_log_txt`），标题栏/页头在弹层外 | 布局 E1、绑定 E4 | `NetworkLogActivity`（整页 Activity + 卡片） | 改为 `SheetPageView` 面板页：页头 + 搜索条 + 卡片列表；Activity 退场 |

> 三个页面的共同结论：**原版「一级菜单页」= 顶部遮罩区（原版 layout `marginTop=90dp`）+ 白面板（16dp 顶圆角 + 1.2dp 顶边）+ 44dp 页头 + 可选搜索条 + 卡片列表**，本轮 `SheetPageView` 的数值与原版资源逐项吻合（见附录 A），可以直接作为唯一外壳。

### 0.1 主菜单 15 格 id ↔ 标签（E1 + E2）

`view_browser_menu_popup.xml` 里 15 个 `DrawableTextTightView` 的顺序 + `resources.txt` 的 id 名 + 截图 `docs/refs/09-主菜单九宫格.jpg` 三者互证：

| # | id | 截图标签 | # | id | 截图标签 |
|---|---|---|---|---|---|
| 1 | `menuBookmarkAdd` | 加书签 | 9 | `menuRefresh` | 刷新 |
| 2 | `menuBookmark` | 书签 | 10 | **`menuTools`** | **工具箱** |
| 3 | `menuHistory` | 历史 | 11 | `menuImageMode` | 无痕模式 |
| 4 | `menuDownload` | 下载 | 12 | `menuPure` | 阅读模式 |
| 5 | `menuPlugin` | 插件 | 13 | `menuFullscreen` | 全屏 |
| 6 | `menuXiuTan` | 悬浮嗅探 | 14 | `menuNightMode` | 夜间模式 |
| 7 | `menuUa` | UA标识 | 15 | **`menuConfig`** | **网站配置** |
| 8 | **`menuUrls`** | **网络日志** | 底部 | `menuExit` / `menuFold` / `menuSetting` | 退出 / 收起 / 设置 |

id 名本身是重要证据：`menuUrls`（URL 列表）说明第 8 格原版记的是**网页请求地址**，`menuTools`/`menuConfig` 分别对应工具箱与站点配置；`menuImageMode`/`menuPure` 是历史遗留命名（现语义为无痕/阅读）。

---

## A. 工具箱 / 奇妙工具箱

### A.1 原版入口是页面还是弹层：证据链

按「先定形态、再定结构」的顺序取证，五条证据方向一致：

1. **主菜单第 10 格确实叫「工具箱」**：`view_browser_menu_popup.xml` 第 10 个 `DrawableTextTightView` 的 id = `menuTools`（E1，`resources.txt`）；截图 `09-主菜单九宫格.jpg` 行 2 末格显示「工具箱」（E2）。
2. **「奇妙工具箱」是同一功能的完整名称，入口在「更多设置」**：`view_more_setting_menu.xml` 里有一行，图标 id `tools_img`、行背景 id `set_bg_tools`、文字「奇妙工具箱」（E1）；该页还有「小程序」（`mini_program_img`/`set_bg_mini_program`）相邻一行，说明两者是并列的两个入口，不是同一弹层的两态。
3. **全量布局里没有工具箱专用布局**：`layout_names.txt`（508 条）中无 `*tool*`/`*box*` 页面或弹层；仅 `item_movie_tools*`（海阔视界遗留的 150dp 图卡）、`pop_soft_keyboard_top_tool`（代码编辑工具条）、`test_toolbar*`（测试布局）。**若原版是原生页或专属弹层，必然存在对应 layout 文件**——没有，说明内容不是由静态布局定义的。
4. **APK 内置了规则内容**：`assets/tools.json`（11.7 KB）顶层 `"title": "奇妙工具箱"`，`col_type: movie_3`，`pages` 内含 3 个子页 `pic` / `epub` / `正文`，每页用 `js:` 规则 `d.push({...})` 生成卡片列表（例如 `pic` 页遍历页面 `<img>` 生成图片地址列表，`desc: float&&300`）（E1）。这是 Hiker 规则引擎的**首页规则对象**，渲染结果是整页列表，不是弹层。
5. **更新日志用「进入」描述**：`assets/update_records.json` 里「新增：主页点击搜索框上方图标**进入**奇妙工具箱」（2024/09/08）、「优化：主页多功能组件改为点击**进入**奇妙工具箱」（2024/10/27）、v6.82「修复奇妙工具箱显示问题」（E1，文案级佐证）。

**结论**：原版「工具箱 / 奇妙工具箱」是**整页**（规则页），由 `assets/tools.json` + 规则引擎渲染；`view_browser_menu_popup` 那层才是弹层，点第 10 格后弹层收起、进入整页。它**不是** `pop_mini_program` 那种搜索弹层，也不是 `activity_mini_program` 那个小程序编辑器页。

### A.2 原版结构与尺寸

规则页的外壳属于规则引擎（`movie_3` 列表页），不在这三个页面的复刻范围；可确认的页面级结构只有三件事：

| 项 | 值 | 证据 |
|---|---|---|
| 页面标题 | 「奇妙工具箱」（规则 `title`） | E1 `assets/tools.json` |
| 子页（分类） | 3 个：`pic`、`epub`、`正文`，按 `pages` 顺序切换 | E1 同上 |
| 列表形态 | 每个子页是一列卡片（规则 `d.push` 的 `title`/`desc`/`url`），点击进子页/浏览器 | E1 规则结构 |
| 进入方式 | 主菜单第 10 格；更多设置「奇妙工具箱」行（同一功能） | E1 + E2 |
| 弹层形态 | 无（无半高弹层布局，无搜索框/开关行） | E1 反面证据 |

> 规则页具体的行高/字号由规则引擎的 `item_movie_*` 系列决定，**不应**作为「一级菜单页」的复刻基准；本轮按共享外壳的原版面板页常量落地。

### A.3 交互（原版）

- 进入：主菜单弹层点「工具箱」→ 弹层关闭 → 整页进入（更新日志「进入」）。
- 分类切换：3 个子页（pic / epub / 正文）在页内切换，规则里以 `pages` 顺序驱动。
- 卡片点按：执行该工具（跳网页 / 取页面图片 / 生成 epub / 抽正文），部分带 `float&&300` 悬浮参数。
- 返回：系统返回键 / 面板上方遮罩回上一级。
- 无顶部动作按钮、无搜索框（规则页不具备这类页头）。

### A.4 当前实现差异（文件:行号）

| 位置 | 现状 | 差异 |
|---|---|---|
| `app/src/main/java/cn/olfact/app/menu/MainMenuSheet.kt:105` | `Nav.toggle(ToolsFragment())` | 用 `replace` + 左右滑转场；原版是「底下页面留存 + 点遮罩返回」的覆盖层 → 应改 `Nav.toggleOverlay` |
| `app/src/main/java/cn/olfact/app/ui/tools/ToolsFragment.kt:19` | `Fragment(R.layout.fragment_page)`，即设置页外壳（`fragment_page.xml`：`PageHeader` 大标题 + `ScrollView` 内容 `paddingStart/End 16dp`） | 无 90dp 遮罩、无 44dp 页头、无 20sp 标题、无 66×28 动作、无卡片 5/6dp 外边距 |
| `ToolsFragment.kt:22-24` | `b.header.title = "工具箱"`，`PageHeader` 是 24sp 粗体大标题 + 返回箭头 | 原版一级页面板页无返回箭头，标题 20sp #222222 |
| `ToolsFragment.kt:27-42` | `sectionTitle("工具")` + `SettingGroup` 三行设置项（扫一扫 / 分享当前页二维码 / 运行日志） | 只有 3 项且为设置行风格；原版是卡片列表 + 3 个分类；缺「查看源码 / 网页翻译 / 阅读模式 / 小程序」等真实工具 |
| `ToolsFragment.kt:41` | 「运行日志」跳 `LogFragment` | 语义上属于「开发者/日志」，应与「网络日志」一起归到日志分组，避免与 C 页重复入口 |
| `MainMenuSheet.kt:98-103` | 第 8 格已接 `NetworkLogActivity` | A 页里再放「网络日志」会和 C 页形成双入口，需二选一（建议 A 只放入口按钮，C 做页面） |

### A.5 复刻方案

**方案 A（推荐，贴合本轮外壳）**：新建 `app/src/main/java/cn/olfact/app/ui/tools/ToolsSheetFragment.kt`，用 `SheetPageView`：

1. 外壳：`SheetPageView(ctx)` 默认 `panelTopDp = 90`；`header.title = "工具箱"`；不显示搜索条（原版无搜索）；`header` 右侧不放动作按钮（原版无），若需要给「设置」则用 `addIconAction(R.drawable.ic_settings, "设置")`（32dp）。
2. 内容：`sheet.body` 内放一个 `RecyclerView`（`LinearLayoutManager`，`padding 5dp/5dp/5dp/24dp`，`clipToPadding=false`，`itemAnimator=null`），与 `HistoryFragment.kt:68-99` 同参数。
3. 分组 + 卡片（每张卡 `sheetCard()` + `applySheetCardMargins()`，8dp 圆角、左右 5dp、上 6dp）：
   - 「扫描与识别」：扫一扫（→ `ScanActivity`，现 `ToolsFragment.kt:29-32`）；分享当前页二维码（→ `QrShareFragment`，现 `ToolsFragment.kt:33-40`）。
   - 「日志与调试」：网络日志（→ C 的新面板页，或 `Nav.pushOverlay`）；运行日志（→ `LogFragment`，现 `ToolsFragment.kt:41`）；查看源码（`SourceViewActivity` 已有）。
   - 「页面工具」：网页翻译（`AiActions` 已有）；阅读模式（`ReaderActivity.openFromCurrentPage`，`MainMenuSheet.kt:110-118` 已有调用范式）。
   - 卡片内容同 `HistoryAdapter.kt:110-168`：标题 16.5sp `uikit_sheet_title`、摘要 13sp `uikit_sheet_hint`、右侧箭头 24dp `ic_arrow_right`（原版 `drawable/ic_arrow_right` 0x7f080193 用在 `view_domain_config_popup` 的箭头行）。
4. 入口：`MainMenuSheet.kt:105` → `Nav.toggleOverlay(ToolsSheetFragment())`（`Nav.kt:114-119`）；`ToolsFragment` 删除或保留为 A 的内部实现（建议直接改名复用，避免两个工具箱）。
5. 更多设置里的「奇妙工具箱」等价入口：若 `SettingsSpecs.kt` 要加一行，跳到同一个 `ToolsSheetFragment`，并在 summary 说明与主菜单同页。

**方案 B（严格照原版，规则页）**：不推荐。需要引入 Hiker 规则引擎渲染 `assets/tools.json`（`col_type movie_3` + `js:` 规则 + `hiker://` 协议），属于 `docs/TECH-PLAN.md` 已裁剪的规则引擎范围；若一定要做，只能退化为「内置本地 HTML 工具页 + WebView」，但原版资源的工具页 HTML 并不在 APK 里（`assets/` 只有 `tools.json`，没有对应 html），等于自造内容，不算复刻。

### A.6 验收点

- 视觉：面板顶边距按「状态栏 inset + `panelTopDp`(86)」换算，屏幕上与原文截图一致（`SheetPage.kt:76,104-114,218-235`）；页头 44dp、标题 20sp #222222；无搜索条、无返回箭头；卡片 8dp 圆角、左右 5dp、间距 6dp；遮罩 #66000000。
- 交互：点遮罩返回上一级；系统返回键 `Nav.pop()`；主菜单再次点「工具箱」不叠第二层（`toggleOverlay` 语义）。
- 内容：至少 6 个工具项可达且不崩（扫描、二维码、网络日志、运行日志、源码、翻译/阅读）；每项失败有 toast 兜底（沿用 `ToolsFragment.kt:30-31` 的 `runCatching` 写法）。
- 回归：A 不再出现「设置风格页」的大标题与 16dp 内容边距；`AppLog`/`WebRequestLog` 的现有注释与入口描述不失效（`AppLog.kt:8`、`DevFragment.kt:26,75-78` 提到「主菜单网络日志」）。

### A.7 不确定项

1. **`menuTools` 的点击目标未反编译确证（E4）**：本规格只证明「奇妙工具箱内容 = 规则页 + 无专用布局」，没有证明 `menuTools` 与「更多设置→奇妙工具箱」是同一目标。若两者不同（例如主菜单进规则页、设置行进小程序容器），A 的结构需要按规则页对齐（见方案 B 的下半段）。
   - 决策建议：问 lead 是否接受「原生工具卡片页」作为合理替代；若要求逐像素，需先补一次 `classes*.dex` 反编译（本机无 jadx）。
2. `tools.json` 无版本字段，无法确认 6.82 是否仍是 `pic`/`epub`/`正文` 这 3 页（E4）。
3. 原版工具箱是否有「小程序」入口（`view_more_setting_menu` 里两者相邻）——若同属一页，卡片清单要加「小程序」；olfact 侧小程序是裁剪项，需 lead 定范围。
4. 原版分类切换控件（顶部 tab / 左侧栏 / 下拉）无法从规则 JSON 确认，属规则引擎 UI，不做复刻。

---

## B. 网站配置

### B.1 原版有两种形态，别混为一谈

| 形态 | 布局 | 角色 | 证据 |
|---|---|---|---|
| **底部弹层**（主菜单第 15 格进入的形态） | `view_domain_config_popup.xml` | 当前站点的 18 项配置开关，标题「网站配置」，dex 另有「网站配置(」（带域名后缀的标题拼接） | E1 布局 + E3 dex 字符串（2634-2635 行） |
| **管理列表页**（面板页外壳） | `activit_ad_lists.xml` 这类「90dp + 44dp 页头 + 36dp 搜索 + 列表」 | 站点/规则的列表管理，dex 有「网站配置管理」 | 外壳 E1（`activit_ad_lists`、`activit_ad_list`、`activit_ad_url_list` 三份同构）；绑定关系 E4 |
| 相关但不属于本页 | `activity_filter_settings.xml`（启用拦截器 / 已拦截广告数） | 广告拦截总开关与计数页 | E1，**不是**网站配置 |
| 相关 | `fr\*_adblock_whitelisted_domain\*`、`view_dialog_block_url_add.xml` | 白名单 / 添加拦截网址弹窗 | E1，属广告拦截域 |

dex 侧另有语义佐证：「浏览网页时点击右下角的网站配置，一键启用/禁用对应网站的拦截」「可以在网站配置中禁用广告拦截」——说明原版主入口是**针对当前站点的一次性弹层**，不是列表。

### B.2 原版结构与尺寸（弹层 `view_domain_config_popup`）

根 `LinearLayout` 垂直、`layout_height=wrap_content`、背景 `drawable/bg_round_gray`（**16dp 顶部圆角 + #F2F2F2 灰底**，`res/4J.xml`）→ 半高底部弹层，面板铺满宽度：

| 区域 | 尺寸/样式 |
|---|---|
| 标题行 | `RelativeLayout`，`marginTop 10dp`、`paddingTop/Bottom 5dp`；标题 `TextView` **20sp**、色 `color/black_third`(#333333)、`maxLines=1`、`ellipsize=end`、左右 `margin 15dp`；id `textView`(0x7f0a05d4) |
| 内容卡片 | `CardView`：左右 `margin 15dp`、`marginBottom 15dp`、`cardBackgroundColor=@color/white`、`cardCornerRadius 10dp`、`elevation 0` |
| 卡片内滚动 | `ScrollView` 上下 `margin 10dp`、无滚动条；内部 `LinearLayoutCompat` 垂直 |
| 开关行 | `RelativeLayout`：`background=drawable/ripple_white`、`paddingTop/Bottom 7dp`、`marginTop/Bottom 7dp`、左右 `margin 10dp`；左侧 `TextView` **16sp**、色 `color/text`、`marginStart 2dp`、`marginEnd 40dp`；右侧 `com.suke.widget.SwitchButton`（居右垂直居中） |
| 箭头行（3 条） | 同尺寸行；右侧 `ImageView` **24dp**、`src=drawable/ic_arrow_right`、`alignParentEnd`；文字 16sp |
| 分组分隔 | 两个 `View` 各 **10dp** 高（`shape_corners_rice_deep_top/bottom`，圆角 10dp 的 #F2F2F2 块）+ `marginBottom 15dp`，形成组间 20dp 的视觉分段 |
| 组顺序（E1，`layout_texts.tsv` 同序） | ① 禁用广告拦截 / 禁用AdblockPlus(Pro) / 禁用网页插件 ② 禁用嗅探提示 / 禁用悬浮嗅探 / 根据嗅探记录自动播放 ③ 下载文件强提示 / 下载文件无需确认 ④ 唤起应用设置→ / 自定义UA标识→ / 跳转外部网站策略→ ⑤ 禁止获取位置 / 剪贴板写入拦截 / 禁用强力拦截 ⑥ 禁用护眼模式 / 禁用返回不重载 / 禁用强制新窗口（共 18 项：15 开关 + 3 箭头） |

### B.3 原版结构与尺寸（管理列表页外壳，供 B 的列表态使用）

`activit_ad_lists.xml`（E1，逐条读出）：

| 区域 | 尺寸 |
|---|---|
| 根 | 全屏 `RelativeLayout`，`background=color/transparent`，`contentDescription="背景，点击返回上一级"`（整块遮罩点击返回） |
| 面板 | `marginTop = 90dp`、`paddingTop 15dp`、`paddingBottom 10dp`、`paddingStart/End 5dp`、`background=drawable/shape_top_border_radius`（白 + 16dp 顶部圆角 + 1.2dp 顶部 12% 黑→透明渐变边）、高 `match_parent` |
| 页头 | 高 **44dp**；标题 **20sp** `black_third`、单行省略、`marginStart 5dp`；右侧 `Button` **66×28dp**、`drawable/button_layer`（白底 + 8dp 圆角 + 1dp `gray_rice_deep` #F2F2F2 描边），文字 14dp 默认、`marginEnd 10dp`，两个按钮左对齐排（新增 / 分享） |
| 搜索条 | `CardView` 高 **36dp**、上下 `margin 5dp`、左右 `margin 5dp`、**8dp 圆角**、`elevation 0`；`EditText` 14sp、hint「搜索网站域名」、`paddingStart 12dp`、`paddingEnd 37dp`；右侧清空图标 32dp（padding 4dp、`marginEnd 5dp`、默认 `GONE`） |
| 列表 | `RecyclerView` `match_parent`，条目为白卡 |

### B.4 交互（原版）

- 主菜单点「网站配置」→ 弹当前站点弹层；标题带域名（`网站配置(example.com)`）；改动即时生效，无需保存按钮（开关行没有确认键）。
- 箭头行进入二级：唤起应用设置（跳系统应用详情）、自定义 UA（选 UA/管理 UA 列表）、跳转外部网站策略（选择策略）。
- 点弹层外 / 遮罩收起；点「背景，点击返回上一级」回上一级。
- 管理列表页：搜索域名即时过滤、右上「新增」「分享」、点条目进编辑；空态无内容。

### B.5 当前实现差异（文件:行号）

| 位置 | 现状 | 差异 |
|---|---|---|
| `app/src/main/java/cn/olfact/app/menu/MainMenuSheet.kt:121-125` | 第 15 格 `Nav.push(SiteConfigsFragment.newInstance())` | 用 `replace`+左右滑；原版是覆盖层面板页/弹层 → 应 `Nav.toggleOverlay`；且没把当前站点带进去 |
| `app/src/main/java/cn/olfact/app/ui/settings/pages/SiteConfigsFragment.kt:29` | `Fragment(R.layout.fragment_page)`（设置页外壳：`PageHeader` 24sp 大标题 + 内容 16dp 边距） | 无 90dp 遮罩、无 44dp 页头、无 20sp 标题、无 66×28 动作、无 36dp 搜索条、条目不是 8dp 白卡 |
| `SiteConfigsFragment.kt:44-53` | 标题「网站配置」；返回键在「列表态/编辑态」间切换 | 原版编辑态是独立二级（弹层/子页），不是同一页返回键切态 |
| `SiteConfigsFragment.kt:80-110` | 列表态：`sectionTitle("已配置站点")` + `SettingGroup.addRow(setting(...))`（设置行，非卡片）+ 两行「添加网站配置 / 使用当前网站」+ 两段 `note` 说明 | 原版列表是卡片（8dp 圆角 / 5dp 外边距 / 6dp 间距）+ 搜索条 + 右上动作；`note` 无原版对应 |
| `SiteConfigsFragment.kt:97-104` | 「使用当前网站」是列表里的一行设置项 | 原版是主入口直达当前站点（无此中间层），且没有「已配置站点」分组标题 |
| `SiteConfigsFragment.kt:131-181` | 编辑态：`sectionTitle("站点：$host")` + 6 个 `setting` 行（三态选择用 `Dialogs.choose` 弹窗）+ 保存/删除 + note | 原版是 15 个开关 + 3 个箭头行、按 6 组分段、开关直接呈现（不是三态弹窗）；缺「禁用广告拦截/网页插件/嗅探提示/悬浮嗅探/自动播放/下载提示/唤起应用/跳转策略/位置/剪贴板/强力拦截/护眼/返回不重载/强制新窗口」 |
| `SiteConfigsFragment.kt:187-217` | `triRow` 用「跟随全局/开启/关闭」三态弹窗 | 原版是 `SwitchButton` 两态（关闭=不覆盖；无三态概念）→ 复刻时可保留三态语义但视觉用开关行 |
| `SiteConfigsFragment.kt:254-263` | 添加站点走 `Dialogs.input` 弹窗 + 域名校验 | 原版「新增」是页头 66×28 按钮，输入弹窗可保留 |
| `app/src/main/java/cn/olfact/app/ui/settings/SettingsSpecs.kt:467`（UA 分组「按站点设置」）与 `:581`（「网站与工具」→「网站配置」） | 两处 `Row.Nav(target = { SiteConfigsFragment.newInstance() })` | 与主菜单同一页；复刻后要保证三处入口指向同一个新页（避免出现两套网站配置） |

### B.6 复刻方案

**方案 A（推荐，统一到本轮外壳）**：把列表态升级为面板页，编辑态做成「同一页内的二级」，并把原版弹层的 18 项搬进编辑态。改 `SiteConfigsFragment.kt`（或新建 `SiteConfigsPanelFragment.kt` 后删旧类，二选一，别留两套）：

1. 外壳：`SheetPageView(ctx)` + `header.title = "网站配置"` + `header.addTextAction("新增")`；搜索条用现成 API `sheet.searchBelow("搜索网站域名")`（默认 36dp 高 / 8dp 圆角 / 上下 5dp，`SheetPage.kt:180-196`）。
   - 与原版 5dp 外边距的差异：`searchBelow` 给搜索条左右 10dp 外边距（`SheetPage.kt:188-189`），原版 `activit_ad_lists` 是 5dp（与卡片同宽）；建议按原版改成 5dp，否则搜索条比条目窄一档。
2. 列表态：`RecyclerView` + 卡片（`sheetCard()`/`applySheetCardMargins()`）：
   - 主行：主机名 16.5sp `uikit_sheet_title`；副行：`describe(config)`（现 `SiteConfigsFragment.kt:113-127`，13sp `uikit_sheet_hint`）；右侧 24dp `ic_arrow_right`。
   - 顶部/空态：空时空态用 `EmptyView`（`HistoryFragment.kt:76-96` 同款），文案「还没有站点配置」，动作「添加」；不要用 `note` 长文。
   - 当前站点入口：不要放成列表行，改为 `header` 第二个动作「当前站点」（`addTextAction`），无 URL 时 `enabled=false` 并 toast（现 `SiteConfigsFragment.kt:284-290` 的 `currentHost()` 复用）。
3. 编辑态：保持同一 `SheetPageView`，`header.title = "网站配置($host)"`（对齐 dex「网站配置(」）；页头右侧换成「保存」；内容按原版 6 组排列：
   - 组 1 广告：禁用广告拦截 / 禁用 AdblockPlus(Pro) / 禁用网页插件（olfact 现无后端 → 先按「未实现」置灰行，`UiSwitch` 禁用态 + 副标题「暂不支持」）。
   - 组 2 嗅探：禁用嗅探提示 / 禁用悬浮嗅探 / 根据嗅探记录自动播放（同上，置灰）。
   - 组 3 下载：下载文件强提示 / 下载文件无需确认（同上）。
   - 组 4 箭头行：自定义 UA（有后端，`Dialogs.input` 现 `SiteConfigsFragment.kt:151-165`）、唤起应用设置/跳转外部网站策略（置灰）。
   - 组 5 权限：禁止获取位置 / 剪贴板写入拦截 / 禁用强力拦截（置灰）。
   - 组 6 观感：禁用护眼模式 / 禁用返回不重载 / 禁用强制新窗口（置灰）。
   - 有后端的 6 项（JS/图片/夜间/桌面 UA/自定义 UA/DoH，`SiteConfigStore.kt:95-127`）用开关行（`UiSwitch`），文案沿用现有标题；行高与间距按原版：`paddingTop/Bottom 7dp`、行间距 14dp、左右 10dp、文字 16sp。
4. 入口：`MainMenuSheet.kt:123-125` → `Nav.toggleOverlay(SiteConfigsPanelFragment.newInstance(currentHost()))`，有当前站点时直接进编辑态（复刻原版「一键配置本站」）；`SettingsSpecs` 两处入口改指向同一类（列表态）。
5. 分组分隔：原版用 2×10dp 圆角块。面板页里可用 `InsetDivider`/空白 View 20dp 近似；若追求逐像素，用 `#F2F2F2` 10dp 圆角块。

**方案 B（严格照原版：弹层）**：主菜单第 15 格改为半高底部弹层（`Sheet`/`Dialog`）渲染当前站点配置，面板用 `panelBackgroundRes = uikit_bg_sheet_gray`（原版 `bg_round_gray`：16dp 顶圆角 + #F2F2F2）、标题 20sp、卡片 10dp/15dp 边距、15 开关 + 3 箭头行；列表管理页另从设置进入（面板页外壳）。代价：与本轮 `SheetPageView` 外壳不统一，且 A/C 是页面、B 是弹层，观感分裂。**建议不选**，除非 lead 明确要求「逐形态」复刻。

### B.7 验收点

- 视觉：面板顶遮罩（`panelTopDp=86` + 状态栏 inset）+ 44dp 页头 + 20sp 标题 + 右侧 66×28 白底 8dp 圆角 1dp #F2F2F2 描边按钮；搜索条 36dp、8dp 圆角、#F2F2F2、14sp `#888888` 提示；卡片 8dp 圆角、左右 5dp、间距 6dp；编辑态行文字 16sp、行间距 14dp、组间 20dp。
- 交互：主菜单 → 覆盖层面板页（底下浏览器仍在、点遮罩返回）；「当前站点」直达编辑态；搜索按 host 过滤；新增域名校验（含 `.`，`SiteConfigsFragment.kt:256-260`）保留；保存后 `SiteConfigStore` 流更新、列表即时刷新（现 `:60-67` 已实现）；已打开页面刷新后生效（`RuntimeFlags.reloadPagesOnResume` 范式）。
- 数据：`SiteConfigStore` 六字段读写不回归（`web/src/test/.../SiteConfigTest.kt` 应继续通过）；置灰项不得写入 store（保持 `null` = 跟随全局）。
- 回归：`SettingsSpecs.kt:467`（UA 分组）、`:581`（网站与工具）两处入口仍可用且与新页一致；`SettingsFragment.kt:154` 搜索关键词「网站配置」仍能命中。

### B.8 不确定项

1. **主菜单第 15 格是弹层还是页面（E4）**：证据指向弹层（`view_domain_config_popup` 是 wrap 高度 + 顶部圆角 + 标题「网站配置(域名)」）。若 lead 统一按「一级菜单页面」做，需要接受「弹层 → 页面」的形态改动，并在验收时按页面标准判定。
2. 「管理列表页 = 网站配置管理」为 E4：`activit_ad_lists` 三兄弟的标题字面是「广告过滤」，可以确认它们是同一套管理外壳，但**不能**确认它就是「网站配置管理」；若原版管理页另有布局，B 的列表态还要再对齐一次。
3. 原版 18 项里 olfact 有后端的只有 6 项（JS/图片/夜间/桌面 UA/自定义 UA/DoH），其余 12 项无后端。规格建议「置灰 + 暂不支持」，但这会让页面出现大面积禁用行；替代做法是只显示有后端的行（更像 olfact 现状，但与原版信息密度差距大）。**需 lead 决策**。
4. 原版开关是两态（关=不覆盖），olfact 是三态（跟随/开/关）。视觉上用开关、语义上保留三态会自相矛盾，建议编辑态用「开关 + 长按恢复跟随全局」，或对 6 项继续用现在的三态弹窗。**需 lead 决策**。
5. `activity_filter_settings.xml` 已确认不是网站配置（是广告拦截总开关），不再作为候选。

---

## C. 网络日志

### C.1 入口与候选排除

任务给的候选逐一验证：

| 候选 | 实际内容（E1） | 结论 |
|---|---|---|
| `activit_ad_list.xml` | 新增 / 分享 / 标题「广告过滤」/ 列表（id `ad_list_*`） | **排除**：广告过滤名单页 |
| `activit_ad_lists.xml` | 新增 / 分享 / 搜索网站域名 / 列表 | **排除**：域名白名单/管理页（见 B） |
| `activit_ad_url_list.xml` | 新增 / 分享 / 搜索地址 / 列表 | **排除**：完整地址拦截列表 |
| `activit_log.txt` | 不存在（508 个 layout 里无此文件） | 排除 |
| `pop_logs.xml` + `item_log_txt.xml` | 底部弹层：44dp 搜索行（`search_icon` / `clear` / `editText` hint「搜索日志」）+ `RecyclerView`（白面板）+ 单行 14sp 可选文本条目 | **最可能的原版形态**（E1 布局 + E3 dex「网络日志」2639 行 + 「日志已清空」「是否清空日志？」文案） |

补充：主菜单第 8 格的 id 是 **`menuUrls`**（URL 列表），与「网络日志 = 网页请求地址流水」一致；`view_debug_popup`（开发助手：获取源码/执行规则）与 `layout_web_view_debug`（拦截规则选择器）都不是日志。

### C.2 原版结构与尺寸（`pop_logs`，E1）

| 区域 | 尺寸/样式 |
|---|---|
| 根 | `LinearLayout` 垂直、高 `wrap_content`、`background=drawable/bg_round_gray`（16dp 顶部圆角 + #F2F2F2）→ 半高底部弹层 |
| 搜索行 | `RelativeLayout`（`focusable`，点整行展开输入）：左图标 44×44dp（padding 10dp，`search_icon`）、右清空 44×44dp（padding 12dp，`alignParentEnd`）；`EditText` 16sp、`background=null`、高 44dp、`marginTop 10dp`、hint「搜索日志」、`marginEnd 5dp`、默认 `visibility=gone`；同位置叠一个 `TextView` 16sp「搜索日志」作为收起态 |
| 列表 | `RecyclerView` 高 `0dp weight=1`、`background=drawable/shape_top_border`（白 + 0.8dp #EEEEEE 顶线） |
| 条目 | `item_log_txt`：单个 `TextView`，14sp、色 `black_666`(#666666)、`paddingTop 2dp / paddingBottom 3dp / paddingStart|End 5dp`、`textIsSelectable=true`、`focusable`、`longClickable`、单行内容（URL 文本） |
| 标题栏 | 弹层内**没有**标题文字栏（只有搜索行），标题/关闭/清空推测由调用方或弹层外层提供（E4） |

### C.3 交互（原版）

- 从主菜单进入 → 弹层出现，列表是最新在前的请求地址流水（推测，E4）。
- 点搜索行展开输入，按关键词过滤日志；右侧清空图标清空输入。
- 长按/点击条目：复制或选中文本（`longClickable` + `textIsSelectable`，原版行为为复制/查看）。
- 清空日志：dex 有「是否清空日志？」确认文案（E3）。
- 返回：点遮罩/返回键收起。

### C.4 当前实现差异（文件:行号）

| 位置 | 现状 | 差异 |
|---|---|---|
| `app/src/main/AndroidManifest.xml:172-176` | `.ui.browser.NetworkLogActivity`，未指定 theme（默认全屏页面） | 原版是底部弹层/面板页，不是独立全屏 Activity 栈 |
| `app/src/main/java/cn/olfact/app/menu/MainMenuSheet.kt:99-103` | `startActivity(NetworkLogActivity.newIntent(it))` | 打开整页新 Activity，破坏了「主菜单 → 覆盖层面板页」的一致转场；应 `Nav.toggleOverlay` |
| `app/src/main/java/cn/olfact/app/ui/browser/NetworkLogActivity.kt:45-64` | 根 `LinearLayout` + `page_bg`，顶部 `buildHeader()` + summary + `ScrollView(LinearLayout)` | 无 90dp 遮罩、无 44dp 页头（现 8dp padding 的自绘 bar）、无搜索条、条目不是卡片 |
| `NetworkLogActivity.kt:174-195` | 页头：左「关闭」、中间 16sp 标题、右「复制」「清空」文字按钮（14sp 绿色） | 原版页头是 20sp 标题 + 66×28 描边按钮；「关闭」与遮罩返回重复 |
| `NetworkLogActivity.kt:50-55,73-80` | 标题下 12sp 摘要：未开启提示 / 空态提示 / 共 N 条 | 原版无摘要行；提示信息应进空态（`EmptyView`）而不是常驻副标题 |
| `NetworkLogActivity.kt:94-140` | 每条卡片：`roundedBg(card, 10dp)` + 内边距 12/9 + 两行（标签行 12sp、时间状态行 11sp）、`bottomMargin 6dp`，但**左右没有 5dp 外边距**（`listView` padding 10dp 代替） | 原版条目是纯文本行（14sp、5dp 内边距、无卡片背景）；若走本轮外壳则应为 8dp 圆角卡片 + 左右 5dp |
| `NetworkLogActivity.kt:104-108,154-172` | 点按复制 URL、长按复制整行 | 交互可保留；原版是可选文本（`textIsSelectable`） |
| `NetworkLogActivity.kt:88-91` | 倒序展示（最新在上） | 保留；原版顺序无证据（E4） |
| 缺 | 无搜索/过滤 | 原版 `pop_logs` 有搜索行 |
| `web/src/main/java/cn/olfact/web/browser/NetworkLog.kt:101-153,161-196` | 数据侧完整：环形 300 条、method/url/host/kind/status/blocked/elapsed、状态码回填 | **无需改动**，C 只改 UI 与入口 |

### C.5 复刻方案

**方案 A（推荐）**：新建 `app/src/main/java/cn/olfact/app/ui/browser/NetworkLogSheetFragment.kt`，用 `SheetPageView`：

1. 外壳：`header.title = "网络日志"`；页头右侧两个 66×28 动作：`header.addTextAction("复制")`、`header.addTextAction("清空")`（清空前用 `Dialogs.confirm` 复刻「是否清空日志？」，文案对齐 `NetworkLog.kt` 现状 `NetworkLogActivity.kt:189-193`）。
2. 搜索条：`search.visibility = VISIBLE`；`search.hint = "搜索日志"`（对齐原版）；默认 8dp 圆角、36dp 高。过滤规则：`host` / `path` / `method` / `kind.label` 任一 `contains(query, ignoreCase=true)`，输入 200ms 去抖后重绘（`AppLog` 那套 `Handler` 模式可复用，见 `LogFragment.kt:23-29`）。
3. 列表：`RecyclerView` + 卡片（`sheetCard()`/`applySheetCardMargins()`，`padding 5dp`）：
   - 第一行：method 标签（GET 灰 / 其它品牌色）+ kind 标签 + 「已拦截」红标签（现 `NetworkLogActivity.kt:110-121` 的 `tag()` 复用，字号 10sp、4dp 圆角）+ `host+path`（12sp、两行、中间省略）；
   - 第二行：`HH:mm:ss · 状态 · 耗时ms`（11sp `uikit_text_hint`），现 `:123-133`；
   - 点按复制 URL、长按复制整行（现 `:154-172`）。
4. 空态与开关提示：用 `EmptyView`（`HistoryFragment.kt:76-96` 同款）：
   - `WEB_LOG` 关闭：文案「「网页日志」未开启」，动作「去开启」→ 设置页（现 `NetworkLogActivity.kt:76-83` 逻辑迁移）；
   - 开关开但 0 条：文案「还没有请求记录」，动作「刷新」/「返回」。
5. 入口：`MainMenuSheet.kt:99-103` → `Nav.toggleOverlay(NetworkLogSheetFragment.newInstance())`；删除 `NetworkLogActivity` 与 Manifest 条目（`:172-176`），避免双入口；`DevFragment.kt:75-78` 的 toast 文案「去主菜单「网络日志」查看」保持不变。
6. 数据不变：`WebRequestLog`/`NetworkLogBuffer`/`ResourceKind` 一行不动，纯 UI 迁移，`NetworkLogTest.kt` 不受影响。

**方案 B（严格照 `pop_logs`）**：底部半高弹层，面板 `panelBackgroundRes = uikit_bg_sheet_gray`（原版 `bg_round_gray`）+ 44dp 搜索行（收起态显示「搜索日志」文本、点开变输入）+ 白面板 `shape_top_border` 列表 + 14sp 纯文本行；清空/复制放底部 44dp 动作条（`SheetActionBar` 已具备）。优点：形态最像原版；缺点：与 A/B 的页面外壳不统一，且原版「页头」缺失、需要自补关闭方式。**建议作为 A 的降级选项**。

### C.6 验收点

- 视觉：面板顶遮罩（`panelTopDp=86` + 状态栏 inset）+ 44dp 页头（标题 20sp）+ 两个 66×28 动作 + 36dp 搜索条（8dp 圆角 #F2F2F2、提示 14sp #888888）+ 卡片 8dp 圆角、左右 5dp、间距 6dp。
- 交互：搜索按 URL/host 过滤；清空有确认；点按复制 URL、长按复制整行（toast 与现在一致）；遮罩/返回键 `Nav.pop()`；再次点主菜单「网络日志」不叠层。
- 数据：300 条上限、倒序、状态回填（`NetworkLogBuffer.updateStatus`）在 UI 上正确显示；`WEB_LOG` 关闭时页面不采样也不崩（空态 + 引导）。
- 回归：删除 Activity 后无残留 `startActivity` 引用；`DevFragment`、`AppLog` 注释里的入口说明仍准确；`web` 模块单测（`NetworkLogTest.kt`）继续通过。

### C.7 不确定项

1. **`pop_logs` 是否就是「网络日志」（E4）**：`pop_logs` 是通用日志弹层，小程序「查看日志」（`menu_items.tsv:mini_program_options`）也可能复用它；没有资源名/类名直证。若它不是，原版网络日志可能是另一种形态（甚至就是 `menuUrls` 的 URL 列表页），需反编译 `menuUrls` 的点击回调确认。
2. 原版条目内容：只有 URL，还是「方法 + 状态 + 耗时」？`item_log_txt` 只有单行 14sp 文本，倾向单 URL（E4），olfact 的富卡片会更密集——可先保留 olfact 信息量，验收按「不劣于原版」判定。
3. 原版是否按标签页/时间分组：无证据；olfact 现状是全局流水，建议保持（`NetworkLog.kt:158-160` 已说明理由）。
4. 原版是否有关闭/清空按钮的位置：`pop_logs` 布局内没有，属调用方（E4）；方案 A 用页头 66×28 动作是合理补位。

---

## 附录 A：共享外壳数值 ↔ 原版资源对照（E1，可直接作为 lead 的验收依据）

| 外壳规格 | 原版出处 | 结论 |
|---|---|---|
| 面板顶边距 | 原版 layout `marginTop=90dp`；外壳改为 `panelTopDp=86` + 实取系统状态栏 inset（`SheetPage.kt:76,104-114,218-235`） | 按**屏幕绝对位置**对齐，不按布局值直接复制；验收以截图/预览 PNG 为准 |
| 面板 16dp 顶部圆角 + 1.2dp 顶边 | `drawable/shape_top_border_radius`（`res/Mo1.xml`）= `shape_corners_top_grey`（16dp 顶圆角 + `#1F000000`→透明渐变）叠 `top=1.199982dp` | 一致，`uikit_bg_sheet_edge.xml` 写法相同 |
| 遮罩 #66000000 + 点击返回 | 原版根 `RelativeLayout` 无背景、`contentDescription="背景，点击返回上一级"`，面板上方留白透出底下页面；压暗由窗口提供 | 一致（颜色值属实现选择，视觉可接受） |
| 灰色面板（备用） | 原版 `drawable/bg_round_gray` = 16dp 顶圆角 + #F2F2F2，外壳侧对应 `uikit_bg_sheet_gray` | 已备：`panelBackgroundRes = uikit_bg_sheet_gray`（`SheetPage.kt:82-91`），用于设置首页/半高弹层 |
| 视觉回归手段 | — | `app/src/test/java/cn/olfact/app/ui/sheet/SheetRenderPreviewTest.kt` 用 Robolectric 原生图形把外壳画成 PNG（`app/build/preview/`）；建议给 A/B/C 各加一份 preview，提交前肉眼比对 |
| 页头 44dp | `activit_ad_lists` 页头 `layout_height=44dp` | 一致 |
| 标题 20sp / `black_third` | 页头 `TextView textSize=20sp`、`color/black_third` = #333333（外壳用 #222222，差一档） | 建议：要么统一 #333333，要么保留 #222222 并在文档注明 |
| 动作按钮 66×28dp / 8dp 圆角 / 1dp #F2F2F2 描边 | 页头 `Button 66×28dp` + `drawable/button_layer`（`res/aF.xml`：radius 8dp、stroke 1dp `gray_rice_deep`=#F2F2F2、solid white） | 完全一致 |
| 搜索条 36dp / 8dp 圆角 / #F2F2F2 / 14sp / 提示 #888888 | `activit_ad_lists` 搜索 `CardView 36dp + cornerRadius 8dp`，`EditText textSize 14sp`、`hint 搜索网站域名`、`textColorHint=tabText2`(#888888) | 一致；边距建议 5dp（见 B.6） |
| 卡片 8dp 圆角 / 左右 5dp / 间距 6dp | `activit_history` 条目白卡（`HistoryAdapter.kt:110-168` 已按此实现）；`pop_logs` 列表白面板 `shape_top_border`（0.8dp #EEE 顶线） | 一致 |

## 附录 B：证据文件索引

- 主菜单：`.audit/olfact-parity-20261219/orig/res_layout/view_browser_menu_popup.txt`、`orig/resources.txt`（id 名）、`olfact/docs/refs/09-主菜单九宫格.jpg`
- A：`orig/res_layout/view_more_setting_menu.txt`、`orig/res_layout/pop_mini_program.txt`、`orig/res_layout/activity_mini_program.txt`、`orig/layout_names.txt`；内容证据在 APK 内 `assets/tools.json` / `assets/update_records.json`（用 `System.IO.Compression.ZipFile` 直接读，本轮未落盘副本）
- B：`orig/res_layout/view_domain_config_popup.txt`、`activit_ad_lists.txt`、`activit_ad_list.txt`、`activit_ad_url_list.txt`、`activity_filter_settings.txt`、`orig/resources.txt`（`drawable/bg_round_gray`、`drawable/button_layer`、`drawable/shape_top_border_radius` 可复查）、`orig/dex_cn_strings.txt:2634-2636`
- C：`orig/res_layout/pop_logs.txt`、`item_log_txt.txt`、`orig/dex_cn_strings.txt:1961-1962,1990,2639`、`orig/layout_texts.tsv`
- 当前实现：`app/.../menu/MainMenuSheet.kt`、`app/.../ui/tools/ToolsFragment.kt`、`app/.../ui/settings/pages/SiteConfigsFragment.kt`、`app/.../ui/browser/NetworkLogActivity.kt`、`app/.../ui/settings/pages/LogFragment.kt`、`core/.../uikit/SheetPage.kt`、`app/.../nav/Nav.kt`、`app/.../ui/history/HistoryFragment.kt`、`HistoryAdapter.kt`、`web/.../browser/NetworkLog.kt`、`SiteConfigStore.kt`

## 附录 C：实施顺序与风险

1. **先 C 后 A 后 B**：C 是纯 UI 迁移（数据层零改动，风险最低）；A 只需重组入口；B 涉及「弹层 vs 页面」的形态决策与 12 项无后端功能，需要 lead 先定 B.8-3/B.8-4 两个问题。
2. 三处入口统一切到 `Nav.toggleOverlay`（`Nav.kt:114-119`）后，注意 `MainMenuSheet` 关闭与覆盖层入栈顺序：现在 `sheet.dismiss()` 在 `items[index].action` 前执行（`MainMenuSheet.kt:128-131`），覆盖层会盖在浏览器上，符合原版。
3. `SheetPageView` 是 `View`（不是 Fragment 内容壳），新增页面必须 `onCreateView` 返回它，并在 `onDestroyView` 置空引用（`HistoryFragment.kt:287-294` 范式）。
4. 原版 `switch` 是第三方 `com.suke.widget.SwitchButton`；olfact 用 `UiSwitch`，外观与 66×28 按钮同一套色系即可，不必引入依赖。
5. 若 lead 决定 B 走弹层（方案 B），`SheetPageView` 不复用，需另建半高弹层容器（面板背景可用现成的 `uikit_bg_sheet_gray`），A/C 仍用面板页 → 本轮工作量不变但观感分裂，建议避免。
6. 视觉验收先跑 `SheetRenderPreviewTest`（Robolectric 出 PNG，无需真机），再把三份实现各加一个 `@Test` 渲染预览；面板位置/圆角/页头/卡片间距都能在 PNG 上量。
