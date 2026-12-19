# 一级菜单页复刻规格：下载列表页 / 设置首页（原版 6.82 取证）

> **角色**：只读规格提取（不改任何源码 / 测试 / 构建文件，唯一产出是本文件）。
> **原版基线**：嗅觉浏览器 6.82（`com.hiker.youtoo` / 业务包 `com.example.hikerview`），APK 取自
> `.tools\tmp\parity_orig.apk`，布局取证为 `.audit\olfact-parity-20261219\orig\res_layout\*.txt`（`aapt2 dump xmltree`）。
> **olfact 基线**：`main@2527025` + 工作树未提交改动（lead 的外壳 `core/.../uikit/SheetPage.kt`
> 已提供 `panelBackgroundRes` / `header.inlineSlot` / `searchInline` / `searchBelow` / `actionBar`，
> 遮罩已改 `#80000000`、标题已改 `#333333`；`uikit_bg_sheet_gray.xml`（设置首页灰面板）已存在；
> 历史页已按外壳改完，可作参照实现；`app/src/test/.../ui/sheet/SheetRenderPreviewTest.kt` 提供 Robolectric 渲染预览，可当验收辅助）。
> **证据等级**：`E1` = 反编译 layout / drawable / 资源表 / DEX 字面量直接可证；`E2` = 截图直接可证（本轮对截图做了像素取样换算）；
> `E3` = olfact 源码静态阅读；`E4` = 推断 / 待真机核对，已单列不确定项。
> **本轮未做的取证**：未跑 class→layout 归属扫描（DEX 常量反查），故"哪个类 inflate 哪个 layout"对设置首页仍是推断（见 B-6 U1）。
> **路径基准**：下文 `.audit/...` 相对工作区根 `D:\Documents\deepseek-harness\default-workspace`。

## 0. 关键换算（截图 ↔ dp，两节共用）

截图 1280×2772（`docs/refs/05/06/08`）。用页面内**已知 dp 的控件**反推比例，避免拿状态栏高度猜：

| 标定物 | XML 原值（E1） | 截图像素（E2） | 反推 px/dp |
|---|---|---|---|
| 下载页「新增/清空」按钮 | 66×28dp | 宽 215px / 高 92px | 3.26 / 3.29 |
| 设置首页卡片左右外边距 | 15dp | 49px | 3.27 |
| 下载页页头标题中心 | paddingTop 10 + 44/2 = 32dp | 面板顶 435 + 102 = 537px（实测 538） | 3.20 |
| 下载页 tab 选中文字「已下载」 | 16sp×3 字 = 48dp 宽 | 148px | 3.08 |

取 **≈3.2 px/dp（屏宽 ≈400dp）**，误差 ±3%。换算结果：

| 量 | 截图值 | 换算 |
|---|---|---|
| 下载页面板顶（遮罩高） | y=435px | **15.7% 屏高 ≈ 136dp** |
| 设置首页面板顶（遮罩高） | y=747px | **27.0% 屏高 ≈ 233dp** |
| 两者差 | 312px | ≈ 97dp（lead 定 90→194，差 104dp，同量级） |
| 面板外遮罩取样 | RGB 127/127/127 | 浅色底上约 **50% 黑**；外壳现值 `#80000000` 已对齐（旧 `#66000000` 偏浅） |

> 下载页 XML 明确 `layout_marginTop=90dp`（相对**内容区顶**，E1）；截图 136dp − 90dp = 46dp，
> 即原版这块设备的系统栏/窗口偏移约 46dp。设置首页无静态容器（弹层由代码定位），
> 233dp − 46dp ≈ **187dp**，与 lead 的 194dp 基本吻合（差 7dp，属换算误差）。
> 结论：**两页的 90 / 194dp 是"状态栏底到面板顶"口径**，与外壳当前实现
> `resolvePanelTop = statusBar + dp(panelTopDp) - loc[1]`（`SheetPage.kt:214-229`）一致，
> 预期屏幕位置 = 状态栏高 + 90 / 194；截图那台设备状态栏约 46dp → 136 / 233，正好对上。见 §附 V0。

---

# A. 下载列表页

## A-1 原版结构与尺寸

### A-1.1 归属与结构树

页面由三份布局拼成：`activit_download_list`（外层，E1）→ `fragment_download_list`（页面内容，E1）→ `item_download` / `item_download_highlight`（行，E1）。
id 命名（`download_list_window / download_list_bg / download_header_tab / download_view_pager / download_list_title_text / download_list_add / download_list_url / menu_icon`）
与截图 05/06 完全对应，可确认归属（E1+E2）。

```
RelativeLayout  id=download_list_window  match×match  background=color/transparent #00000000   activit_download_list.txt:3-7
└ LinearLayout   id=download_list_bg  match×match  vertical
     背景=shape_top_border_radius（16dp 顶圆角白面板 + 顶部 1.2dp 渐变细线）
     marginTop=90dp  paddingTop=10dp                                             同:8-15
  ├ RelativeLayout 页头  match×44dp  marginStart/End=5dp                         同:16-20
  │ ├ Button id=download_list_add 66×28dp  （右端「清空」，文字由代码设置）
  │ │    bg=button_layer（白底/8dp 圆角/1dp #F2F2F2 描边）  centerVertical
  │ │    alignParentEnd  marginEnd=5dp                                         同:21-28
  │ ├ Button id=download_list_url 66×28dp 同上  text=「新增」
  │ │    toStartOf=download_list_add  marginEnd=5dp                            同:29-37
  │ ├ TextView id=download_list_title_text  text=「我的下载」20sp #FF333333
  │ │    maxLines=1/ellipsize=end  centerVertical
  │ │    marginStart/End=5dp                                                   同:38-50
  │ └ ImageView id=menu_icon 32×32dp  padding=4dp  src=drawable/all_home
  │      contentDescription=「菜单」 centerVertical
  │      marginEnd=5dp  toEndOf=download_list_title_text                       同:51-60
  ├ EnhanceTabLayout id=download_header_tab  match×32dp  marginTop=10dp
  │    marginStart/End=5dp
  │    tabIndicatorColor=greenAction #FF109D58 / tabIndicatorHeight=2dp
  │    tabIndicatorWidth=12dp / tabTextColor=#FF999999
  │    tabSelectTextColor=greenAction / tabTextSize=16sp / tab_Mode=1           同:61-75
  └ ViewPager id=download_view_pager  match×match
       background=color/card_bg #FFEEF2F5
       paddingStart/End=5dp  paddingBottom=5dp                                  同:76-83
```

`fragment_download_list`（RecyclerView + 两个默认 GONE 的条）：

```
LinearLayout vertical match×match                                              fragment_download_list.txt:2-5
├ RecyclerView id=download_list_recycler_view  match×0dp weight=1             同:6-10
├ RelativeLayout id=card_bg  match×wrap  gravity=bottom|start(0x51)
│    background=bg_round_radius_8（白 8dp 圆角） visibility=GONE
│    marginTop=10 / marginBottom=5 / marginStart/End=5  paddingTop/Bottom=10   同:11-23
│  ├ ImageView id=card_img 44×44dp  centerVertical marginStart=10/End=8       同:24-30
│  ├ TextView id=playView 「继续播放」16sp green  centerVertical
│  │    padding 5/5、8/8  alignParentEnd marginEnd=10  bg=tab_item_default    同:31-48
│  └ TextView id=card_textView 16sp #109D58(0x7f0600db)  maxLines=2
│        centerVertical toStartOf=playView toEndOf=card_img                   同:49-61
└ LinearLayout id=select_bg  match×44dp  gravity=bottom|start
     background=shape_top_border（#EEEEEE 底 + 顶部 0.8dp 白线） visibility=GONE 同:62-68
  ├ TextView id=select_all   「全选」  weight=1 16sp #222222 padding=10dp      同:69-79
  ├ TextView id=select_revert「反选」                                          同:80-90
  ├ TextView id=select_cancel「取消」                                          同:91-101
  └ TextView id=select_done  「删除选中」                                      同:102-112
```

### A-1.2 行布局 `item_download` / `item_download_highlight`（E1）

```
CardView  match×wrap  marginTop=10dp  marginStart/End=5dp
          cardCornerRadius=8dp  cardElevation=0  focusable/clickable/longClickable=false   item_download.txt:3-13
└ LinearLayout id=item_download_bg  paddingTop=5dp                               同:14-19
  ├ RelativeLayout                                                       同:20-23
  │ ├ ImageView id=imageView 60×60dp  alignParentEnd  marginTop=5 / marginEnd=10
  │ │    visibility=GONE（图片下载预览位）                                同:23-30
  │ ├ TextView id=item_download_title  16.5sp #FF222222  maxLines=3  ellipsize=end
  │ │    paddingTop/Bottom=3dp  paddingStart/End=10dp  toStartOf=imageView 同:31-43
  │ └ TextView id=item_download_time  #FF757575  gravity=top  maxLines=1
  │      visibility=GONE  below=item_download_title  paddingStart/End=10dp
  │      （未设 textSize → 跟随主题默认）                                 同:44-57
  └ LinearLayout 三列统计  gravity=centerVertical  paddingTop=5 / paddingBottom=8
       paddingStart/End=10dp                                              同:58-66
    ├ TextView id=item_download_status   weight=1 gravity=start   #FF757575    同:67-75
    ├ TextView id=item_download_downloaded weight=1 gravity=center #FF757575    同:76-84
    └ TextView id=item_download_speed     weight=1 gravity=end|center_v #FF757575 同:85-93
```

- 四个统计/时间 TextView **都没有显式 `textSize`**（E1）；`item_download_title` 16.5sp、色 #FF222222，其余 #FF757575。
- `item_download_highlight` 与 `item_download` **几何完全相同**，仅 5 处 `textColor` 换成 `color/yellowAction`（实测值 `#FF109D58`，与 greenAction 同值）→ 它就是**多选选中行**用的绿色文字版本（`item_download_highlight.txt` 与 `item_download.txt` diff 只有这 5 行）。
- 行高推算：5 + 标题(3+~21+3) + 统计(5+16+8) ≈ **61dp/行**（单行标题）；无分隔线，行间距由 `marginTop 10dp` 提供。

### A-1.3 空态（截图 06，E2）

逐行取样确认：面板下方 y=760→2700 全部是 `#EEF2F5`（ViewPager 底色），**没有任何图标 / 文案 / 按钮**。
`item_empty` 是 0×0 的空 FrameLayout（`item_empty.txt:1-4`），`activit_empty_fragment` 是另一套带 Toolbar 的通用空页，**与下载列表无关**。
即：**原版下载列表空态 = 纯留白**（不是"暂无下载"提示）。

### A-1.4 菜单浮层（截图 05 + 像素测量，E2）

| 量 | 实测 |
|---|---|
| 位置 | 锚在 32dp 页头菜单图标**正下方**，左边缘≈图标左边缘−2.5dp |
| 尺寸 | 宽 357px ≈ **111dp**（wrap 自适应），高 911px ≈ **285dp**，6 项均分 **≈47.5dp/项** |
| 圆角 / 阴影 | 白色圆角浮层，圆角≈**14dp**（顶行内缩 48px 拟合），有投影 |
| 分隔线 | 每项之间 1 条 `#EEEEEE` 细线（截图 (238,238,238)） |
| 文字 | 15sp 左右、深灰（≈#333~#444），水平居中 |
| 六项 | 排序方式 / 批量删除 / 文件管理 / 显示时间 / 分类显示 / 更多设置（E1 截图 + olfact 现有实现同口径） |

## A-2 交互（原版）

| 交互 | 行为 | 证据 |
|---|---|---|
| 点遮罩 / 系统返回 | 关闭面板（回到上一层） | E4（布局 root 无返回箭头；面板外区域无控件） |
| 点标题右侧 32dp 菜单图标 | 弹出 A-1.4 六项浮层 | E2 截图 05 |
| 「新增」 | 打开添加下载对话框（`view_dialog_download_add` / `start_download_dialog`） | E1 布局存在；E2 `01-下载-添加对话框` |
| 「清空」（右端 66×28 按钮） | 清空当前 tab 列表（确认方式待真机核对） | E4 |
| tab「已下载 / 下载中」 | 切换 ViewPager（另可左右滑动，ViewPager 原生） | E1 + E2 |
| 排序方式 | 弹选择（按时间/名称/大小…具体项未知） | E4 |
| 批量删除 | **进入多选模式**：出现底部 44dp 四按钮条（全选/反选/取消/删除选中），选中行改为绿色文字（`item_download_highlight`） | E1 两份行布局 + `select_bg` 结构 |
| 文件管理 | 进内置文件浏览器（`FileBrowserActivity`，见 parity-matrix E6） | E1 类名 |
| 显示时间 | 切换 `item_download_time` 的显示 | E1（该 TextView 默认 GONE） |
| 分类显示 | 按类型分组/过滤（`item_download_dir` 等） | E4 |
| 更多设置 | 进「下载相关」设置页 | E2/parity-matrix E7 |
| 点行 | 打开下载详情/播放（具体行为待真机核对） | E4 |
| 「继续播放 / 边下载边播放」浮动条 | 仅边下边播任务时显示（本项已在 TECH-PLAN 裁剪） | E1（`card_bg` 默认 GONE） |

## A-3 当前差异（文件:行号）

| # | 差异 | 位置 |
|---|---|---|
| D1 | 页面是**整页 Fragment**（左上有 40dp 返回箭头），不是"遮罩 + 90dp 面板" | `app/src/main/res/layout/fragment_download_list.xml:8-12,30-36` |
| D2 | 入口用 `Nav.push` / `Nav.toggle`（replace 覆盖，底下页面不可见，无遮罩） | `HomeFragment.kt:357`、`HomeFragment.kt:665`、`Nav.kt:219`、`MainMenuSheet.kt:89` |
| D3 | 页头按钮顺序：新增→清空→⋮（最右）；**原版是 标题→菜单图标(32dp)→新增→清空** | `fragment_download_list.xml:52-80` |
| D4 | 菜单图标在最右且 34dp；原版 32dp、紧跟标题、`padding=4dp`、图标为 `all_home` 均衡器样式 | `fragment_download_list.xml:73-80`、`dimens_media.xml:40` |
| D5 | 66×28 按钮圆角 14dp、描边 `#DDDDDD`；原版 `button_layer` = 8dp 圆角 + 1dp `#F2F2F2` | `media_bg_pill_outline.xml`、`dimens_media.xml:34`、`colors_media.xml:20` |
| D6 | tab 行高 40dp（原版 32dp）；指示条 12×2dp + 间距 3dp（原版 tab item 44dp 高、指示条 12×2.4dp 紧贴文字下方） | `fragment_download_list.xml:83-141`、`dimens_media.xml:36-39` |
| D7 | 额外加了 `LoadingBar` 2dp 与「失败聚合条」，原版都没有 | `fragment_download_list.xml:144-162`、`DownloadListFragment.kt:232-245` |
| D8 | 行内有**左侧 24dp 文件图标 + 2dp 进度条 + 行按压 ripple**；原版行只有 标题/时间/右侧 60dp 缩略位/三列统计，无图标无进度条 | `DownloadRow.kt:28-63,78-104` |
| D9 | 行内边距 10/8dp、标题 16.5sp ✓，但统计文字硬编码 12sp；原版统计文字未设 textSize（主题默认，约 14sp） | `DownloadRow.kt:44-50,106-112`、`dimens_media.xml:47` |
| D10 | 行外边距 `marginTop=10 / 左右 5` ✓ 与原版一致，但外壳通用 `applySheetCardMargins` 默认 6dp，接入时**必须传 10dp** | `DownloadRow.kt:83-89`、`SheetPage.kt:478` |
| D11 | 空态显示 13sp「暂无下载 / 没有正在下载的任务」；原版是纯留白 | `DownloadListFragment.kt:76-79,269-278` |
| D12 | 「批量删除」= 弹确认框删全部；原版是进入多选模式（四按钮条 + 选中行绿字） | `DownloadListFragment.kt:315-332` |
| D13 | 菜单浮层行高 40dp、15sp、无分隔线、右对齐锚点；原版 47.5dp/项、有 #EEEEEE 分隔线、左对齐锚在图标下方 | `AnchoredMenu.kt:42-46,50-67,86-89,100` |
| D14 | 没有 `item_download_highlight` 对应的选中态 | 全仓无 |
| D15 | 下载行点击 → 下载详情页；原版点行行为未证实（U4） | `DownloadListFragment.kt:81-86` |

## A-4 复刻方案（文件与关键改动点）

> 参照已改完的历史页：`app/.../ui/history/HistoryFragment.kt:45-123`（onCreateView 直接 new `SheetPageView`）、`:113-121`（`actionBar.setActions` + `onBack`）、`:127-139`（`OnBackPressedCallback`）。
> 外壳入口：`Nav.pushOverlay` / `Nav.toggleOverlay`（`Nav.kt:84-93,114-119`）。

1. **入口改覆盖层**（不动业务逻辑，只换导航方法）
   - `HomeFragment.kt:357`、`HomeFragment.kt:665`：`Nav.push(DownloadListFragment())` → `Nav.pushOverlay(...)`
   - `Nav.kt:219 openDownloads()`：`toggle(...)` → `toggleOverlay(...)`
   - `MainMenuSheet.kt:89`：`Nav.toggle(DownloadListFragment())` → `Nav.toggleOverlay(...)`
   - 这些页面不实现 `ChromeAware` → 底栏本来就隐藏，覆盖层不会和底栏打架（`MainActivity.kt:478-482`）。

2. **`DownloadListFragment` 改为外壳承载**（照抄 HistoryFragment 写法）
   - `onCreateView` 构造 `SheetPageView(ctx)`：`panelTopDp = 90`；`header.title = "我的下载"`；
   - 页头右侧：`header.addTextAction("新增")`、`header.addTextAction("清空")`（66×28 / 8dp 圆角 / 1dp #F2F2F2 已由外壳提供，正好等于原版 `button_layer`）；
   - 菜单图标：**外壳已支持，不需要改动**——用 `header.inlineSlot`（`SheetPage.kt:255-259`，位于标题与右侧动作之间、`weight=1`）：
     `header.inlineSlot.addView(ImageView(ctx).apply { ... }, LinearLayout.LayoutParams(ctx.dp(32), ctx.dp(32)).apply { marginStart = ctx.dp(5) })`
     正好复刻"标题 → 32dp 图标 → 空档 → 新增/清空"；图标资源换成原版等价的均衡器样式（`drawable/all_home`；olfact 侧现有 `ic_more` 是三点，建议新增同形 32dp 图标），点击弹 A-1.4 浮层；
   - 删除 `fragment_download_list.xml` 里的 `back` 控件与 `title/按钮/more`（页头由外壳负责）；返回只靠 `sheet.onBack = { Nav.pop() }` + `OnBackPressedCallback`。
3. **内容区**：`sheet.body` 里放 `FrameLayout { RecyclerView + EmptyView }`：
   - RecyclerView：`setPadding(5,5,5,24)`、`clipToPadding=false`、`itemAnimator=null`（与 HistoryFragment:69-75 一致）；
   - tab 条：在 body 顶部自绘 32dp 高、两等分（文字 16sp、选中 `#109D58` 粗体、未选中 `#999999`，指示条 12×2.4dp 绿色、紧贴文字下方 0dp 间距），下面接 ViewPager 等价物（用两块 RecyclerView 或一个 tab 状态 + 单列表，不必真上 ViewPager）；内容区底色 `#EEF2F5`（`media_page_bg`）。
   - `LoadingBar` 可保留（2dp，非原版），「失败聚合条」建议保留但仅 `下载中` tab 且失败数>0 时显示（现有逻辑已是如此）。
4. **行布局 `DownloadRow`**：按 A-1.2 改
   - 背景 8dp 圆角白卡（`sheetCard()` 或 `media_bg_download_row` + `applySheetCardMargins(topDp = 10)`），去掉 `foreground` ripple（原版 CardView 不可点/无波纹；若保留点击反馈，用 `?attr/selectableItemBackground` 也可，标为有意偏差）；
   - 去掉左侧 24dp 文件图标、去掉进度条（进度由 `item_download_status` 文案 + 已下载/速度两列表达；如需保色彩提示，失败行仍用 `media_accent`）；
   - 结构改为：标题（16.5sp #222222，maxLines 3，padding 3/10）→ 可选时间行（`showTime`，默认色 #757575）→ 三列统计（padding 5/8/10、单行、左中右对齐）；右侧 60dp 缩略图位保留为 `GONE`（图片类下载可启用）；
   - 选中态：`setSelected()` 时把 4 个文字色切到 `#109D58`（等价 `item_download_highlight`），背景仍白。
5. **多选模式**（新功能，对齐原版）
   - `selecting` 状态 + `page.actionBar.setActions(listOf("全选","反选","取消","删除选中")) { ... }`（外壳 `SheetActionBar` 已支持任意标签，44dp/16sp/等分，`SheetPage.kt:430-448`）；
   - 菜单「批量删除」→ `enterSelection()`，不再直接弹确认；「删除选中」二次确认后 `remove(id, false)`；
   - 批量模式下点行 = 切换选中；点行进详情的行为只在非多选时生效。
6. **菜单浮层**：给 `AnchoredMenu.show` 增加可选参数（`rowHeightDp = 48`、`divider = true`、`alignToAnchorStart = true`），默认值保持不变（不影响底栏/标签的既有菜单），下载页传新参数；`#EEEEEE` 分隔线 1px。
7. **空态**：`render()` 空列表时 `empty.visibility = GONE`，直接留白（`#EEF2F5`）；仅"下载模块未就绪"时显示错误提示 + 返回动作（保留可用性兜底）。
8. **保留的 olfact 增强**（与原版不同但建议留）：失败聚合条、长按行的操作菜单（详情/继续/暂停/分享/复制路径/删除）——原版长按行为未证实（U4）。
9. `fragment_download_list.xml` 可整体废弃，或改名为 `.content` 只保留"tab 条 + 列表 + 空态"供 `body.addView(inflate(...))` 复用（二选一，推荐前者，减少两套布局）。

## A-5 验收点

- V1 从首页「下载」入口 / 主菜单「下载」/ 首页统计卡「文件下载」进入，都能看到：上方半透明遮罩（能看见底下首页）→ 90dp 处 16dp 圆角白面板；点遮罩、按返回键都能关闭并回到进入前页面。
- V2 页头：标题「我的下载」20sp #333333 左起；其后 32dp 均衡器图标；右侧「新增」「清空」各 66×28dp、8dp 圆角、1dp #F2F2F2 描边；按钮右外边距 10dp（5+5），两按钮间距 5dp；无返回箭头。
- V3 tab：高 32dp、16sp、选中绿 `#109D58`、未选中 `#999999`、指示条 12×2.4dp；「已下载/下载中」切换不重建页面、列表内容随之切换。
- V4 行：白卡 8dp 圆角、左右 5dp、行间距 10dp、无左侧图标/无进度条、标题 16.5sp、三列统计左右中；点「显示时间」后时间行出现/消失。
- V5 「批量删除」进入多选：底部 44dp 条出现「全选/反选/取消/删除选中」，选中行文字变绿；「取消」退出并清除选中。
- V6 菜单图标点开：白色 14dp 圆角浮层、6 项、项高≈48dp、项间 1px `#EEEEEE` 分隔线、左对齐锚在图标下方。
- V7 空列表：内容区纯留白（无图标无文案）。
- V8 截图像素比对（同一设备截图，1280 宽基准）：面板顶 y 允许 ±3% 屏高（≈435px ±40px，见 V0）；页头标题中心到面板顶 ≈102px；首个卡片/首个列表顶部 = 10dp paddingTop。

## A-6 不确定项

- U1（E4）「清空」是否需要二次确认、清空是"删记录"还是"删文件"——原版只有 `清空` 文案，无布局可证；现有 olfact 的确认框建议保留。
- U2（E4）「排序方式/分类显示」的候选值与表现（parity-matrix U7 同项）；当前实现的"按时间/名称/大小"和"全部/视频/音频/其他"是 olfact 口径。
- U3（E4）点行的默认行为（进详情页 / 直接打开文件 / 播放）无原版截图与 DEX 证据。
- U4（E4）长按行行为（是否直接进入多选）未证实；`item_download` 的 `longClickable=false` 只能说明行本身不置 longClickable 标记。
- U5（E2→E4）空态是否在"下载中"tab 也完全留白；截图 06 是「已下载」tab 的空态。
- U6 没有"有数据的下载列表"截图，行内边距/字色/行高只能靠 `item_download.xml` 复刻；建议复刻后截同机型图与 06 的空态区域比对，行本身没有截图基准。
- U7（E4）原版多选条底色：`shape_top_border` = `#EEEEEE` 底 + 顶部 0.8dp 白线；外壳 `SheetActionBar` 是纯白。视觉差异极小，若要求逐像素再改。

---

# B. 设置首页

## B-1 原版结构与尺寸

### B-1.1 内容与归属

设置首页 = **10 个入口，3 张白色卡片**（5 / 3 / 2），与截图 08 完全对应。
静态布局是 `view_more_setting_menu`（10 条文案 + 10 个 `icon_set_*` 图标 id 全部对得上，E1+E2）；
**没有找到包含它的静态容器布局**——`view_setting_menu_popup` / `view_setting` 都是别的弹层，`activity_main` 只 include 了 `view_setting`。
据此判断：设置首页是一个由代码 inflate + 定位的覆盖层（E4，见 B-6 U2）。

```
ScrollView  match×wrap  background=bg_round_gray
            （shape：16dp 左上/右上圆角，solid=color/gray_rice_deep #FFF2F2F2）
            scrollbars=none                                              view_more_setting_menu.txt:3-7
└ LinearLayout vertical match×wrap  paddingTop=2dp                     同:8-12
  ├ CardView 组1  match×wrap  margin=15dp  cornerRadius=10dp  elevation=0
  │    cardBackgroundColor=color/white #FFFFFFFF                        同:13-19
  │ └ LinearLayout vertical  paddingTop/Bottom=5dp                      同:20-25
  │   ├ 行 基本设置   RelativeLayout  id=0x7f0a0546
  │   │     paddingTop/Bottom=8dp  marginBottom=7dp  paddingStart=15/End=8
  │   │     background=ripple_white（#FFFFFFFF 底 + 波纹）             同:26-35
  │   │   ├ ImageView id=0x7f0a01f9 30×30dp padding=3dp src=icon_set_base 同:36-41
  │   │   ├ ImageView 30×30dp alignParentEnd src=ic_arrow_right           同:42-46
  │   │   └ TextView 16sp textColor=color/text #FF222222
  │   │        text=「基本设置」centerVertical marginStart=12/End=40
  │   │        toEndOf=第一个 icon                                         同:47-56
  │   ├ 行 外观/手势  （同上，icon_set_ui，id=0x7f0a054b）               同:57-87
  │   ├ 行 下载相关    （icon_set_download，id=0x7f0a0547）              同:88-118
  │   ├ 行 广告拦截    （icon_set_ad，id=0x7f0a0538）                    同:119-149
  │   └ 行 嗅探和播放器（icon_set_video，id=0x7f0a054d）**无 marginBottom** 同:150-179
  ├ CardView 组2  match×wrap  marginBottom=15 / marginStart=15 / marginEnd=15
  │    cornerRadius=10dp  white                                        同:180-188
  │ └ LinearLayout paddingTop/Bottom=5dp                                同:189-194
  │   ├ 行 奇妙工具箱（icon_set_tool，id=0x7f0a054a）                    同:195-225
  │   ├ 行 小程序    （icon_set_mini，id=0x7f0a0545）                    同:226-256
  │   └ 行 数据备份  （icon_set_backup，id=0x7f0a0539）无 marginBottom    同:257-286
  └ CardView 组3  match×wrap  marginBottom=15 / marginStart=15 / marginEnd=15
       cornerRadius=10dp  white                                        同:287-295
    └ LinearLayout paddingTop/Bottom=5dp
      ├ 行 更多设置（icon_set_more，id=0x7f0a053a）                       同:302-332
      └ 行 关于    （icon_set_about，id=0x7f0a01e0，TextView id=0x7f0a0639）同:333-363
```

### B-1.2 尺寸链（E1）

| 元素 | 值 |
|---|---|
| 面板底 | `#FFF2F2F2`，仅顶部两角 16dp 圆角（`bg_round_gray`），无白底、无 1.2dp 灰边 |
| 面板首个卡片顶 | 面板顶 + 2dp(LinearLayout paddingTop) + 15dp(卡片 margin) = **17dp**（截图 747→803 = 56px ≈17.5dp ✓ E2） |
| 卡片 | 白 `#FFFFFF`、圆角 **10dp**、elevation 0；左右外边距 **15dp**（截图 49px ✓）、卡片间距 **15dp**（截图 49px ✓） |
| 卡片内上下留白 | 5dp + 5dp |
| 行高 | 8 + 30 + 8 = **46dp**；行间距 **7dp**（组内最后一行不留） |
| 图标 | 30×30dp 盒子、padding 3dp（视觉 24dp），单色（tint 正文色） |
| 标题 | 16sp `#FF222222`，单行，距图标 12dp，右侧预留 40dp |
| 箭头 | 30×30dp `ic_arrow_right`（细箭头，视觉约 7×9dp），贴卡片右 8dp padding 内 |
| 按压反馈 | `ripple_white`（白底波纹；不是整行灰底） |

组高验证（E1 计算 vs E2 截图）：组1 = 10 + 5×46 + 4×7 = **268dp**（截图 874px ≈273dp）；组2 = 162dp（528px≈165dp）；组3 = 109dp（355px≈111dp）。偏差 ≤5dp，属线宽/圆角取样误差。

### B-1.3 截图 08 的其它确认

- 面板顶 y=747px，面板是浅灰 `#F2F2F2`，与下方卡片白底对比明显；**面板内没有标题、没有搜索框、没有 tab**。
- 三个卡片之后到底部是面板底色，无 footer 文案。

## B-2 交互（原版）

| 交互 | 行为 | 证据 |
|---|---|---|
| 点行 | 进对应子页（基本设置 / 外观手势 / 下载相关 / 广告拦截 / 嗅探和播放器 / 奇妙工具箱 / 小程序 / 数据备份 / 更多设置 / 关于） | E1 icon+文案 + E2 |
| 点遮罩 / 系统返回 | 关闭设置面板，回到底下页面 | E4（无标题栏/返回控件；截图无返回箭头） |
| 滚动 | 卡片列表可滚动（ScrollView） | E1 |
| 无搜索 | 截图与布局都没有搜索控件 | E1+E2 |
| 无底部按钮 | 组3 之后直接结束 | E1 |

## B-3 当前差异（文件:行号）

| # | 差异 | 位置 |
|---|---|---|
| S1 | 页面是整页大标题页头（24sp 粗体「设置」+ 左上返回箭头），原版**无标题无返回箭头** | `app/src/main/res/layout/fragment_settings.xml:9-12`、`SettingsFragment.kt:39-41`、`core/.../uikit/PageHeader.kt:49-56` |
| S2 | 顶部 40dp 白色胶囊搜索框（20dp 圆角）是 olfact 新增，原版没有 | `fragment_settings.xml:14-33`、`dimens_settings.xml:14-15` |
| S3 | 无遮罩 / 无面板外壳，整页白/灰底直接铺满 | `fragment_settings.xml:3-7`、`SettingsFragment.kt:29-61` |
| S4 | 卡片左右 16dp、间距 16dp（原版 15/15） | `dimens_settings.xml:10-11` |
| S5 | 卡片圆角 10dp ✓，但卡片内上下 padding 10dp（原版 5dp） | `core/.../SettingGroup.kt:29,34` |
| S6 | 行高 `minimumHeight=56dp`、左右 padding 20/14（原版 46dp / 15/8） | `core/.../SettingItem.kt:94-95` |
| S7 | 行尾箭头是自绘 6.5×13.5dp（24dp 盒子），原版是 `ic_arrow_right` 30dp 图片 | `SettingItem.kt:118-120,316-352` |
| S8 | 入口构成=**14 条**（5/4/3/2），原版=10 条（5/3/2）；缺「奇妙工具箱」「小程序」，多「加密 DNS / 脚本管理 / AI 供应商 / UA 管理 / 隐私与安全 / 帮助中心」 | `SettingsFragment.kt:132-165` |
| S9 | 「下载相关」等行有 `pageId`，搜索时显示「包含：xxx」副标题，原版无此形态（可保留，见 B-4.3） | `SettingsFragment.kt:73-86` |
| S10 | 现有搜索逻辑（150ms 防抖、匹配入口+子页项）是**真功能**，改造时不能丢 | `SettingsFragment.kt:42-59,64-119` |
| S11 | 入口 `Nav.push` / `Nav.toggle`，不是覆盖层 | `HomeFragment.kt:367`、`Nav.kt:221`、`MainActivity.kt:369`、`NetworkLogActivity.kt:82` |
| S12 | `SettingsSurface.kt` **不是 UI 文件**（纯函数：日志级别/下载器/播放器/语言文案），本轮不需要改 | `SettingsSurface.kt:11-46` |

> 关于"现有 10 个入口"：任务书的口径与工作树不一致——工作树 `SettingsFragment.kt:132-165` 实际是 **14 条**
> （组1 5 条、组2 4 条、组3 3 条、组4 2 条）。B-4.2 按 **14 条逐条映射**，并给出"保原版视觉 3 卡 + 自有入口单独成卡"的方案。

## B-4 复刻方案（文件与关键改动点）

### B-4.1 外壳与骨架

1. 入口改覆盖层：`HomeFragment.kt:367`、`Nav.kt:221 openSettings()`、`MainActivity.kt:369`（底栏菜单长按/设置格）、`NetworkLogActivity.kt:82` → `pushOverlay` / `toggleOverlay`。
2. `SettingsFragment` 改为 `onCreateView` 构造 `SheetPageView`：
   - `panelTopDp = 194`（屏幕位置 = 状态栏 + 194dp，见 V0）；
   - **面板底色用灰面板**：`panelBackgroundRes = cn.olfact.core.R.drawable.uikit_bg_sheet_gray`（外壳已提供，`SheetPage.kt:82-91`；drawable 已存在 = `#F2F2F2` + 16dp 顶圆角、无描边），正好等于原版 `bg_round_gray`；
   - **隐藏 44dp 页头**（原版无标题）：`header.visibility = GONE`；原版没有任何关闭按钮，关闭靠遮罩/系统返回，与外壳一致。
3. body = `ScrollView`（`overScrollMode=never`、`clipToPadding=false`）→ `LinearLayout vertical, paddingTop = 2dp`，卡片按 B-4.2 顺序加入，卡片之间 15dp、左右 15dp。

### B-4.2 10 个原版入口 ↔ 现有 14 条的对应与处理（不丢功能）

| 原版卡片/顺序 | 原版入口 | olfact 现入口（`SettingsFragment.kt:132-165`） | 处理 |
|---|---|---|---|
| 组1-1 | 基本设置 | 基本设置（`pageId=basic`）✅ | 保留，原位 |
| 组1-2 | 外观/手势 | 外观/手势（`appearance`）✅ | 保留 |
| 组1-3 | 下载相关 | 下载相关（`download`）✅ | 保留 |
| 组1-4 | 广告拦截 | 广告拦截（`AdBlockFragment`）✅ | 保留 |
| 组1-5 | 嗅探和播放器 | 嗅探和播放器（`sniffer`）✅ | 保留 |
| 组2-1 | 奇妙工具箱 | **缺**（`ui/tools/ToolsFragment` 已存在：扫一扫/当前页二维码/运行日志） | **新增一行**指向 `ToolsFragment`（图标 `orig_s_toolbox` 已有）；不新增功能、只补入口 |
| 组2-2 | 小程序 | 缺（TECH-PLAN 明确裁剪 `MiniProgramActivity`） | **不实现**，文档注明裁剪；不要用"AI 供应商"等自有页占位 |
| 组2-3 | 数据备份 | 数据备份（`BackupFragment`）✅ | 保留，并前移到组2（原版位置） |
| 组3-1 | 更多设置 | 更多设置（`more`）✅ | 保留，放到组3第 1 位 |
| 组3-2 | 关于 | 关于与帮助（`AboutFragment`）✅ | 保留，放到组3第 2 位（标签可按原版简化为「关于」，含帮助/协议事实） |
| 自有 | — | 加密 DNS（`DohFragment`） | 保留，放自有卡 |
| 自有 | — | 脚本管理（`ScriptFragment`） | 保留，放自有卡 |
| 自有 | — | AI 供应商（`AiFragment`） | 保留，放自有卡 |
| 自有 | — | UA 管理（`ua`） | 保留，放自有卡 |
| 自有 | — | 隐私与安全（`privacy`） | 保留，放自有卡 |
| 自有 | — | 帮助中心（`HelpFragment`） | 保留，放自有卡（或并入「关于」页，二选一） |

**推荐成卡方案（15 行 = 14 现有 + 奇妙工具箱）**：

- 卡片1（5，与原版逐像素一致）：基本设置 / 外观/手势 / 下载相关 / 广告拦截 / 嗅探和播放器
- 卡片2（6）：奇妙工具箱 / 数据备份 / 加密 DNS / 脚本管理 / AI 供应商 / UA 管理
- 卡片3（2，与原版位置一致）：更多设置 / 关于
- 卡片4（2，olfact 自有）：隐私与安全 / 帮助中心

> 备选（更贴原版 3 卡）：把 6 条自有入口下沉进「更多设置」子页（`SettingsSpecs.more` 里加路由行），首页保持 3 卡 10 行；
> 代价是 6 个页面要新增路由 + 改更多设置页，改动面比"多一张卡"大，建议本轮不做，除非 lead 要求严格 3 卡。

### B-4.3 卡片与行组件

- 卡片容器：复用 `SettingGroup`，但需要**卡片内上下 padding 5dp**（现为 10dp，`SettingGroup.kt:34`）→ 加 `setContentPaddingTopBottom(5)` 或构造参数；圆角 10dp 已正确（`:29`）。
- 首页行：**不要直接改 `SettingItem` 的默认 56dp**（设置子页 18/19 等截图仍是 56dp 行，且 `app/src/test/.../SettingItemClickTest.kt:19` 依赖其行为）。
  建议二选一：
  1. 给 `SettingItem` 增加 `compact = true` 紧凑模式（行高 46dp、padding 15/8、箭头 30dp `ic_arrow_right`、图标 30dp），默认关闭；
  2. 新增轻量 `SheetSettingRow`（仅首页用，30dp 图标 + 16sp 标题 + `ic_arrow_right` + 46dp 行高）。
  推荐 2（影响面最小、不动共享组件的子页表现）。
- 行视觉：白底 + `ripple_white` 波纹（现有 `SettingItem.rippleRow()` 用 #DFDFDF 纯色波纹，可接受），标题 16sp `#222222`，箭头 `ic_arrow_right` 30dp、tint 灰。
- 搜索（S10）：保留。原版无搜索，为不丢功能按"折叠/顶部常驻"二选一：
  - **推荐**：面板顶部放一条 **28dp 紧凑白底/14dp 圆角**搜索条（`sheet.searchBelow("搜索设置", 28, 14)`，`SheetPage.kt:179-196`；外壳自带上下 5dp、左右 10dp 外边距），卡片整体下移约 **38dp**（28 + 5 + 5 + 2 + 15 = 55dp 首卡顶 vs 原版 17dp）；
  - 备选：`sheet.searchInline("搜索设置", 28, 14)`（`SheetPage.kt:163-177`）放进页头 → 需保留 44dp 页头，首卡顶 ≈ 61dp，下移更多；
  - 备选（更贴图）：不显示搜索条，把搜索入口塞进「更多设置」或长按面板空白处触发——不推荐（可发现性差）。
  上述方案都要在验收里写明这是"为了保留 H12 搜索功能的有意偏差"。

### B-4.4 页面参数汇总（可直接照抄实现）

```
panelTopDp = 194
panelBackgroundRes = uikit_bg_sheet_gray（#F2F2F2，仅 16dp 顶圆角，无描边）
header = GONE（或仅保留搜索图标）
body = ScrollView > LinearLayout(paddingTop 2dp)
card: margin 15dp（卡片间 15dp、左右 15dp），radius 10dp, white, elevation 0,
      inner padding 5dp top/bottom
row:  46dp（8+30+8），start padding 15dp / end padding 8dp，行间 marginBottom 7dp（组内末行 0）
      icon 30dp(内 padding 3dp，单色 tint #222222) + title marginStart 12dp marginEnd 40dp 16sp #222222
      chevron 30dp ic_arrow_right，alignParentEnd
```

## B-5 验收点

- V1 从首页「设置」、底栏菜单「设置」进入：遮罩 + 面板；面板底色 `#F2F2F2`（非白）、仅顶部两角 16dp 圆角、无 1.2dp 灰边；点遮罩/返回键关闭。
- V2 面板内**无大标题、无返回箭头**；首个卡片顶距面板顶 ≈17dp（±3dp）。
- V3 卡片：白、圆角 10dp、左右 15dp、间距 15dp、无 elevation、卡片内上下 5dp；3~4 张卡。
- V4 行：高 46dp、图标 30dp（视觉 24dp）、标题 16sp #222222、右侧细箭头；行间 7dp；按压有波纹。
- V5 第一张卡 5 行顺序 = 基本设置 / 外观/手势 / 下载相关 / 广告拦截 / 嗅探和播放器。
- V6 原版 10 个入口都能点到（小程序除外），且 14 条现有入口一个不少（含加密 DNS/脚本/AI/UA/隐私/帮助）；每个入口点进去都是原来的页面。
- V7 搜索功能仍在：输入「下载」能过滤出「下载相关」并跳转（保留 H12）。
- V8 截图比对：面板顶 ≈27% 屏高（V0 口径）；卡片左右边距 ≈ 屏宽 3.8%（15dp/400dp）。

## B-6 不确定项

- U1（E4）设置首页的**宿主容器**：`view_more_setting_menu` 没有静态 include，定位（194dp）应由代码 PopupWindow/Dialog 给出；未做 DEX 归属扫描，故"面板顶 194dp"只有截图像素换算（≈187dp 内容口径）支撑，建议真机/模拟器上按 V0 复核。
- U2（E4）面板出现/消失的动效（是否从底部滑入、时长）无证据；olfact 侧沿用外壳动画即可。
- U3（E4）设置首页是否可下拉关闭、点击遮罩关闭——按"面板页"通用行为实现，原版无直接证据。
- U4（E4）「奇妙工具箱」= 原版 `ui.tools` 工具页还是规则引擎工具箱；olfact 的 `ToolsFragment`（扫一扫/二维码/运行日志）是近似替代，语义不完全等价（parity-matrix B9/P1-1 同类问题）。
- U5（E4）「关于」行原版进入的是 `AboutFragment` 还是独立 Activity 未证；olfact 现有 `AboutFragment` 聚合协议/许可/反馈，建议保留布局、只对齐入口位置。
- U6（E2→E4）搜索条保留方案的最终形态（常驻 vs 折叠）需要 lead 拍板；两者都不是原版。

---

# 附：与 lead 外壳的对齐结论（A/B 共用，供外壳侧取舍）

> 外壳 `core/src/main/java/cn/olfact/core/uikit/SheetPage.kt`（工作树未提交）与原版逐项对比：**lead 已把本轮会用到的大部分参数补齐**，
> 下面只列"已就绪 / 仍需注意 / 可选微调"三类，避免重复返工。

| # | 项 | 外壳现状 | 原版证据 | 结论 |
|---|---|---|---|---|
| X1 | 面板背景 | `panelBackgroundRes` 可覆盖（`SheetPage.kt:82-91`），默认白+1.2dp 边；另已加 `uikit_bg_sheet_gray.xml`（#F2F2F2 + 16dp 顶圆角） | 列表页：白 + 1.2dp 边 ✓；设置首页：`#F2F2F2` + 16dp 顶圆角、无白底无边（`bg_round_gray`） | **已就绪**。设置首页 `panelBackgroundRes = uikit_bg_sheet_gray`；列表页用默认值 |
| X2 | 标题右侧图标 | `header.inlineSlot`（`SheetPage.kt:255-259`，位于标题与右侧动作之间、weight=1） | 下载页菜单图标紧跟标题（`toEndOf` 标题、marginEnd 5dp），不是最右 | **已就绪**。下载页往 `inlineSlot` 里塞 32dp ImageView，不改外壳 |
| X3 | 设置首页页头 | 固定 44dp header，`header.visibility = GONE` 可隐藏 | 原版无标题 | 页面侧隐藏即可；`resolvePanelTop` 按 margin 计算，不受 header 隐藏影响 |
| X4 | 遮罩色 | `uikit_sheet_scrim = #80000000`（50% 黑） | 截图取样 RGB 127/127/127 ⇒ 浅底上约 50% 黑 | **已对齐**，无需改动 |
| X5 | 页头标题色 | `uikit_sheet_title = #FF333333` | 下载页 `black_third #333333` ✓；设置子页 `text #222222` | 下载页 ✓；若设置子页后续要 #222222，由子页覆盖，不要在首页纠结 |
| X6 | 面板顶渐变 end 色 | `uikit_bg_sheet_edge`：`#1F000000 → #00000000` | 原版 layer-list：`#1F000000 → color/whiteblack #99999999`（左深右灰的 1.2dp 细线） | 可选微调 end 色为 `#99999999`；只有 1.2dp，优先级最低 |
| X7 | 卡片通用外边距 | `applySheetCardMargins` 默认 `topDp = 6`（`SheetPage.kt:478`） | 下载行 `item_download` = **10dp**；设置卡片 = 15dp | 下载页显式传 `topDp = 10`；设置页不用该函数（走 15dp 卡片） |
| X8 | 卡片圆角 | `sheetCard()` = 8dp（`SheetPage.kt:462`） | 下载行 8dp ✓；设置卡片 **10dp** | 设置页用 `SettingGroup`（10dp）或自绘，不要用 `sheetCard()` |
| X9 | tab 条 / 搜索 / 多选条 | tab 外壳没有；`searchBelow`（36dp/8dp，`SheetPage.kt:179-196`）、`searchInline`（28dp/14dp，`:163-177`）✓；`SheetActionBar` 44dp/16sp（`:430-448`）✓ | 下载 tab：32dp + 12×2.4dp 指示条；设置搜索条原版没有 | 下载页自绘 tab 条（~30 行），或后续沉淀成 `SheetTabBar`；设置搜索条用 `searchBelow(28,14)` |
| X10 | 验收辅助 | `app/src/test/java/cn/olfact/app/ui/sheet/SheetRenderPreviewTest.kt` 用 Robolectric 把 `SheetPageView` 渲染成 `app/build/preview/*.png`（360dp×780dp 基准） | — | 两个页面各加一个 `@Test`（`downloadSheet` / `settingsSheet`）即可在无真机时核对面板位置/圆角/行距；像素比对仍以真机截图为准 |

## V0（跨页统一验收口径，最先验）

1. **主口径（与外壳实现一致）**：面板顶 = 状态栏底 + `panelTopDp`：
   - 下载列表页：状态栏底 + **90dp**
   - 设置首页：状态栏底 + **194dp**
   两者的差 = 104dp，必须明显大于一个页头高度，不能出现"设置页遮罩比下载页只多一点"的观感。
2. **辅助口径（与原版截图对齐）**：`状态栏高 + panelTopDp` 换算成屏高比例。原版截图设备状态栏约 46dp → 下载页 136/891 ≈ **15.7%**、设置页 240/891 ≈ **27.0%**（截图为 435/2772 与 747/2772）。同设备同状态栏高度下复测这两个比例；若本机状态栏只有 24dp，则比例会更小（≈12.8% / 24.5%），属正常，不要按截图比例硬调 dp。
3. 遮罩色：目标浅底上 RGB ≈ (127,127,127)；当前 `#80000000` 已对齐（旧值 `#66` 会偏浅到 ≈153）。

---

## 第二轮深度落地（下载列表条目 / tab / 菜单 / 批量 / 空态）

> **最终状态见 [README](README.md)「收口审查中修掉的真实问题」及最终源码。** 下文是第二轮施工记录：
> 之后修正完成时间/排序、入队状态复位、多选与分类过滤、content URI 分享及目录提示；下文“未做”中
> 多选隐藏项保护与系统文件分享已经补上，其余未做项以 README 的最终缺口表为准。

> 本轮按 lead 要求做「条目绑定、菜单、批量、tab」的逐项对齐，**以反编译为准**。
> 取证位置（`.audit/olfact-parity-20261219/`）：
> `dex/classes2.txt` 的 `DownloadRecordsActivity`（行 1997322 起）、`DownloadRecordsFragment`（1734197 起）、
> `DownloadRecordsAdapter`（1083773 起）、`DownloadStatusEnum`（324510 起）、`SortType`（327029 起）、
> `DownloadConfig`（312884 起）、`DownloadOfficer`（1196084 起）；`orig/res_layout/*`；
> 另有 `aapt2 dump resources/xmltree`（临时 dump 在 `olfact/build/tmp-gradle-deep-download/`）用于取
> `item_download` 的 ripple/底色、XPopup 列表项与菜单项尺寸色值。代码改动只落在
> `app/src/main/java/cn/olfact/app/ui/download/**`、`res/layout/fragment_download_list.xml`、
> `res/values/dimens_media.xml`。

### 一、反编译确认的事实与落地对照

| # | 项 | 原版证据（E1） | 本轮落地 |
|---|---|---|---|
| R1 | 条目三列口径 | `DownloadRecordsAdapter.onBindViewHolder`：左列 `item_download_status`——成功行显示 `fileExtension`（无后缀回退 `SUCCESS.desc`「下载完成」）、未成功行显示 `FileUtil.getFormatedFileSize(size)`；中列 `item_download_downloaded` 始终显示已下载大小；右列 `item_download_speed`——`running` → `currentSpeed+"/s"`，`success` → 平均速度 `totalDownloaded*1000/(finishedTime-saveTime)`（0 → 「光速」），其余 → `getStatus()`（`error` 返回 `failedReason` 原文，其它返回 `DownloadStatusEnum.desc`） | `DownloadRow.bind` 按此重写（同步新增 `DownloadFormat.fileExtension/averageSpeed/kindOf`） |
| R2 | 大小 / 时间 / 状态文案 | `FileUtil.getFormatedFileSize`：`B`/`KB` 用 `#`、`MB`/`GB` 用 `#.00`，数字与单位**无空格**；时间行 = `TimeUtil.formatTime(saveTime)` = `yyyy/MM/dd HH:mm:ss`；`DownloadStatusEnum` 文案 = 格式解析中 / 队列中 / 计算文件大小 / 下载中 / **下载已暂停** / 保存中 / **合并中** / 下载取消 / **下载完成** / 下载失败 / 未知状态 / 已删除 | `DownloadFormat.size/time/stateLabel` 全部改成原版口径（旧文案「已完成/已暂停/合并分片中」作废） |
| R3 | 时间行默认隐藏 | `clickMenu`：`PreferenceMgr.getBoolean("download_time", false)` → 默认 **false**；菜单项文案 = 当前显示时「隐藏时间」、隐藏时「显示时间」；点击后 put 反值 + Toast「设置成功」 | 默认 `showTime=false`；菜单第 4 项按状态在「显示时间/隐藏时间」间切换；写 pref + Toast「设置成功」+ 立即重绘 |
| R4 | 选中样式 | `onBindViewHolder` 只换行背景：`record.isSelected()` → `drawable/ripple_disabled_grey`（纯 `#DFDFDF` 底），否则 `ripple_white`（白底 + `#DFDFDF` ripple）；**文字颜色不变**。`item_download_highlight`（绿字版本）是 `getItemViewType()==1` 即 `isLastPlay`（上次播放）行用的，**不是多选选中态**（修正第一轮 A-1.2 的判断） | `DownloadRow`：普通行 = 白底 + `#DFDFDF` ripple；选中行 = `#DFDFDF` 纯色底；删除「选中行绿字」逻辑 |
| R5 | 行点击 / 长按 | `DownloadRecordsFragment$1.onClick`：多选态 → 切换选中 + `notifyItemChanged`；`videoType=="dir"` → 进分类；`status != SUCCESS` → 直接走 `onLongClick`（弹行操作菜单）；成功行 → 按类型打开（图片查看 / 播放 / 分享…）。`onLongClick` 即行操作菜单 | 多选态点行 = 切换选中；完成行点击 = 进详情（olfact 侧打开/分享入口在详情页）；**未完成行点击 = 行操作菜单**（旧实现是点状态文字重试，已删除）；长按 = 行操作菜单 |
| R6 | 面板顶 | `initView2`：`download_list_bg.topMargin = statusBarHeight + dpToPx(86)`（覆盖布局里的 90dp） | `SheetPageView.panelTopDp = 86`（外壳本身是 `statusBar + panelTopDp`，正好同口径） |
| T1 | tab 默认项 | `initView2`：`getBooleanExtra("downloaded", false)` 为 false → `viewPager.setCurrentItem(1)`，即**默认打开「下载中」** | 默认 `showRunning = true` |
| T2 | tab 文案 / 指示条 | `EnhanceTabLayout.addTab("已下载") / addTab("下载中")`——**不带计数**；`activit_download_list`：`tabIndicatorWidth=12dp`、`tabIndicatorHeight=2dp`、`tabIndicatorColor/tabSelectTextColor=greenAction #109D58`、`tabTextColor=#999999`、`tabTextSize=16sp`、`tab_Mode=1`（固定等分） | 文案/颜色/16sp 已是；指示条从第一轮截图像素推算的 **2.4dp 改回 `2dp`**（`dimens_media.xml`，E1 优先） |
| T3 | 切换行为 | 两个 `DownloadRecordsFragment` 各自持列表与多选态，ViewPager 切换不重建页面 | 单列表 + tab 状态切换、不重建；**差异**：多选态切 tab 会退出多选（原版按 fragment 各保各的，见 U2） |
| M1 | 六项菜单 | `clickMenu`：`asAttachList(["排序方式","批量删除","文件管理", 动态时间项, "分类显示","更多设置"], null, listener)`，锚在 32dp `menu_icon`（`atView`） | 六项顺序/文案一致；锚点/左对齐位置不变 |
| M2 | 浮层尺寸 | XPopup `borderRadius(dpToPx(16))`；`_xpopup_adapter_text`：文字 15sp、`_xpopup_title_color #FF444444`、上下 padding 13dp、左右 25dp；`_xpopup_divider`：0.5dp `#FFEEEEEE` | `DownloadMenu`：圆角 14→**16dp**、项 15sp `#444444`、13/25dp padding、0.5dp `#EEEEEE` 分隔线（旧实现 47.5dp 固定行高 + 无分隔已改） |
| M3 | 排序方式 | `setSortType`：居中列表 `SortType.getNames()` = 「按时间排序 / 按名称排序 / 按时间倒序」，默认 `download_sort=2`（按时间倒序）；选中后写 pref + Toast「排序方式已设置为X」；`sort()` 中 `NAME` 走名称比较、`TIME_REVERSE` 按 saveTime 倒序、`DEFAULT` 按 saveTime 正序 | `SortMode.DEFAULT/NAME/TIME_REVERSE`（默认倒序），对话选项/提示文案照抄；`NAME` 简化为名称升序（U6） |
| M4 | 文件管理 | `startActivity(FileBrowserActivity, extra path = DownloadConfig.rootPath)`——直接打开**下载根目录** | `FileManagerFragment.newInstance(DownloadPaths.downloadsRoot(ctx).absolutePath)`（旧实现不传目录） |
| M5 | 更多设置 | `DownloadOfficer.show(activity)` = 「下载设置」弹层（默认下载器 / 无需弹窗确认 / 自动转存 / 安装包清理 / 同时任务数 / 线程数 / M3U8 线程 / 分块 / h2） | 保持跳「下载相关」设置页（`SettingsPageFragment("download")`，已覆盖默认下载器、线程、并发、M3U8、分块等同一批设置；入口形态不同，见 U7） |
| M6 | 分类显示 | `clickMenu` 分支：居中列表「开启分类显示 / 关闭分类显示」，`checkedIndex = !smartFilm`；开启后 `DownloadRecordsFragment.updateShowList` 按 `videoType=="dir"` 插入 `item_download_dir` 行（标题 = `sourcePageTitle+"（"+sourcePageUrl+"）"`，分类 = 安装包 / 压缩包 / 音乐、音频 / 文档、电子书 / 图片 / 其它格式）；点分类行 `updateShowList(film)` 只看该类，返回键 `backToHome()` 清空 | 新增 `DownloadDirRow` + `DownloadAdapter.Row.Dir`；pref `smartFilm` 默认关；开/关两选项对话；点分类行过滤、返回键回总览（旧实现是「全部/视频/音频/其他」四选过滤框，已删） |
| B1 | 批量入口 | 菜单「批量删除」→ `DownloadRecordsFragment.batchDelete()`：`isMultiDeleting=true`、`select_bg` 可见、`activity.showDeleteBtn()` 把右上角按钮文案改成「删除选中」 | 进入多选时右上角「清空」→「删除选中」，其点击等价「删除选中」 |
| B2 | 底栏四项 | `select_bg`（44dp、`shape_top_border` = `#EEEEEE` 底 + 顶部 0.8dp 白线）：全选 / 反选 / 取消 / 删除选中，16sp `#222222`。全选/反选只改 `record.selected` 后 `notifyDataSetChanged`；取消 = 清空选中 + 隐藏底栏 + 还原按钮 | 四等分与文案一致；底栏用 `LayerDrawable` 复刻 `#EEEEEE` + 顶部 0.8dp 白线（外壳默认是白色，本轮未改 `core/uikit`，页面内覆盖）并把文字改成 `#222222` |
| B3 | 删除确认 | `batchDeleteNow`：无选中 → Toast「没有选中要删除的内容」+ 退出多选；有选中 → 确认框 title「温馨提示」、正文「确认删除选中的N项内容？」→ 后台只删记录（`deleteRecordsSync`），Toast「已删除选中的内容」 | 无选中/有选中两条路径与文案照抄；`remove(id, false)` 只删记录不删文件 |
| B4 | 多选态列表冻结 | `DownloadRecordsFragment.setRules`：`isSorting || isMultiDeleting` 时直接 return，进度刷新不会重排选中项 | `changes` 收集器在多选态跳过 `render()`，退出多选后统一刷新 |
| E1 | 空态 | `fragment_download_list` 的 `item_empty` 是 0×0 空 FrameLayout；截图 06 面板下全为 `#EEF2F5`；无图标/文案/按钮 | 保持纯留白（仅「下载模块未就绪」兜底提示保留） |

### 二、改动文件

| 文件 | 改动 |
|---|---|
| `ui/download/DownloadFormat.kt` | 大小/时间/状态文案按原版重写；新增 `fileExtension`、`averageSpeed`、分类 `Kind/kindOf` |
| `ui/download/DownloadRow.kt` | 三列绑定、时间行、选中灰底、去掉状态文字重试；标题/时间/统计 padding 对齐 `item_download` |
| `ui/download/DownloadDirRow.kt`（新） | 「分类显示」的 `item_download_dir` 行（28dp 图标 + 16.5sp 标题「类别（数量）」） |
| `ui/download/DownloadAdapter.kt` | 行类型 `Row.Task / Row.Dir`；点击语义对齐 `OnItemClickListener`（多选切换 / 未完成弹菜单 / 完成进详情） |
| `ui/download/DownloadListFragment.kt` | 默认 tab、面板顶 86dp、动态时间菜单项、排序 3 项、分类显示、批量按钮文案与底栏样式、清空/删除文案、多选冻结、返回键回分类总览 |
| `ui/download/DownloadMenu.kt` | 16dp 圆角、15sp #444444、13/25dp、0.5dp #EEEEEE 分隔线 |
| `res/layout/fragment_download_list.xml` | 仅注释（tab 指示条 2dp 口径）+ 保持无图标空态 |
| `res/values/dimens_media.xml` | `media_tab_indicator_height` 2.4dp → 2dp |

### 三、与第一轮的差异（结论翻转）

1. tab 指示条：第一轮按截图反推 2.4dp → 本轮 E1 布局值 **2dp**。
2. 选中态：第一轮写「选中行绿字（item_download_highlight）」→ 实际绿字是 **上次播放** 行；多选选中 = **#DFDFDF 灰底、文字不变**。
3. 空态：第一轮已改纯留白，本轮确认 `item_empty` 0×0、无文案，结论不变。
4. 菜单：第一轮 14dp 圆角 / 固定 47.5dp 行高 / 无分隔线 → 原版 16dp 圆角 / 13dp 上下 padding（≈47.5dp）/ 0.5dp `#EEEEEE` 分隔线。
5. 「清空」「批量删除」确认文案改为原版原文；右上按钮在多选态改「删除选中」。
6. 默认 tab 改为「下载中」、时间行默认隐藏、面板顶 90→86dp（都是原版代码直接可证）。

### 四、仍缺 / 未能完全对齐

- **缩略图与「上次播放」高亮行**：原版成功行按图片/视频用 Glide 生成 60dp 缩略图（视频按 `playPos` 取帧），并有 `item_download_highlight` 绿字行、点击「播放至 X」续播；olfact 的 `DownloadTask` 没有 `playPos/isLastPlay/缩略图` 字段，本轮不造数据模型。
- **行操作菜单项数量**：原版长按菜单约 20 项（边下边播 / 强制忽略错误 / 强制合并 / 修改后缀 / 重命名 / 修改文件夹 / 转存公开目录 / 更新下载链接 / 恢复全部 等），olfact 只保留可落地项（详情/续传/暂停/复制路径/分享/打开目录/复制地址/删除）。
- **已下载「清空」的双按钮**：原版 `asConfirm(confirm="仅删除记录", cancel="确定")` 两个出口（「确定」还会删文件）；`Dialogs` 只有单确认，当前只删记录不删文件。
- **多选态按 tab 隔离**：原版两个 fragment 各持多选态；olfact 单列表，切 tab 会退出多选。
- **分类行细节**：原版每类有彩色文件类型图标、dir record 也能被全选/批量选中；本轮受「只改 ui/download + 指定布局/维度」约束不新增 drawable，统一 `ic_folder`，分类行不可被选中。
- **排序 NAME 比较器**：原版对文件名做「前缀数字自然排序」的复合比较器；本轮简化为名称升序。
- **「更多设置」入口形态**：原版是 `DownloadOfficer` 的下载设置弹层，olfact 仍是设置子页（设置项本身已覆盖）。
- **失败聚合条**（「N 个失败 · 全部重试」）为 olfact 增强，原版没有，按第一轮 A-4.8 保留。
- 未做真机截图比对；Robolectric 渲染用例见下。

### 五、本地验证

- `:app:compileDebugKotlin`：**BUILD SUCCESSFUL**（JAVA_HOME=jdk21 / ANDROID_HOME=.tools/android-sdk / `--offline`，tmpdir=`build/tmp-gradle-deep-download`）。
- `:app:testDebugUnitTest --tests 'cn.olfact.app.ui.sheet.PrimaryPagesRenderTest'`：**BUILD SUCCESSFUL**（Robolectric 渲出 `download` 页，覆盖 `SheetPageView` + 新 tab/列表外壳的空态路径）。
- 未执行 lint / 真机 / 同机型截图比对；行内文案与色值仍以 `item_download` + 反编译为准。
