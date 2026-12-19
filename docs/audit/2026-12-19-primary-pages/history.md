# 历史页面（原版 `activit_history`）逐项复刻规格

> **任务**：一级菜单页面 UI 复刻 · 历史页前期规格提取（只读分析，未改任何源码/测试/构建文件）。
> **原版基线**：嗅觉浏览器 6.82（`com.hicker.youtoo` / 业务包 `com.example.hikerview`），APK 见 `..\.tools\tmp\parity_orig.apk`。
> **当前实现基线**：`olfact` 工作树（2026-12-19 08:20 读取）。此时 lead 正在实现一级页共享外壳，`git status` 显示：
> `M app/.../ui/history/HistoryFragment.kt`、`M app/.../ui/history/HistoryAdapter.kt`、`M app/.../nav/Nav.kt`、`M app/.../ui/HomeFragment.kt`、`M core/res/values/uikit_colors.xml`、`?? core/.../uikit/SheetPage.kt` 等。本文第 3 节的行号按这份工作树文件计。
> **证据等级**：`E1` = aapt2/resource 表直接可证；`E3` = 原版 DEX 字节码静态反编译（本文用内联 DEX 解析读出 `HistoryListActivity` / `HistoryListAdapter` 的方法名、常量、调用序列，可复核）；`E4` = 推断/需真机。

---

## 0. 证据与口径

| 证据 | 位置 | 说明 |
|---|---|---|
| 布局文本 dump | `.audit\olfact-parity-20261219\orig\res_layout\*.txt` | aapt2 `xmltree`；`E:` 视图、`A:` 属性；dp/sp 原值 |
| 资源表 | `...\orig\resources.txt` | `resource 0x7f06xxxx color/xxx` 下一行是取值；`(file) res/xx.xml` 是 drawable XML |
| drawable 细节 | 本文用 `aapt2 dump xmltree --file res/xx.xml <apk>` 现场 dump | 见 §0.2 |
| 原版类/方法 | `classes2.dex` 内联解析 | `HistoryListActivity`、`HistoryListAdapter`、`HistoryListActivity$1..$3`、`HistoryListAdapter$TimeHolder/$RuleHolder/OnItemClickListener` |
| 中文文案 | `...\orig\dex_cn_strings.txt` / `layout_texts.tsv` | 用于交叉验证弹层与 Toast 文案 |

### 0.1 布局资源 → APK 文件

| layout | APK 文件 | 用途 |
|---|---|---|
| `activit_history` | `res/uF1.xml` | 历史页面本体（面板页） |
| `item_history` | `res/F1.xml` | 历史条目（80×110dp 缩略图容器；无图时缩略图隐藏） |
| `item_history_pic` | `res/We.xml` | 历史条目（70×96dp 缩略图变体，内容区 minHeight 96dp） |
| `item_history_time` | `res/TS.xml` | 日期分组头 |
| `item_empty` | `res/Mj1.xml` | 0×0dp FrameLayout（占位，历史页未见使用） |
| `item_button_group` | `res/x4.xml` | 顶部分组横条 chip |
| `pop_custom_center_recycler_view` | `res/Ui.xml` | 长按条目「请选择操作」居中弹层 |
| `popup_center_list_item` | `res/Wa.xml` | 上述弹层的行 |
| `button_layer` | `res/aF.xml` | 页头右侧文字按钮背景 |
| `ripple_white` | `res/2Z.xml` | 条目内层 / 底栏按钮按压底 |
| `ripple_disabled_grey` | `res/bC2.xml` | 多选态行背景 |
| `shape_top_border` | `res/iO.xml` | 多选底栏顶部 0.8dp 细线 |
| `shape_top_border_radius` | `res/Mo1.xml` | 白色面板（16dp 顶部圆角 + 1.2dp 顶边） |
| `shape_corners_top_grey` / `shape_corners_top` | `res/Ob.xml` / `res/sA.xml` | 面板顶边的两层 |
| `tab_item_selected` / `tab_item_default` | `res/_-.xml` / `res/TD.xml` | chip 选中/默认背景 |
| `ripple_gray_corners` | `res/h91.xml` | chip 默认背景的内层 |
| `et_cursor` | `res/yY.xml` | 搜索光标（1.5dp，#529ECC） |

### 0.2 关键取值（资源表实值）

| 资源 | 值 | 说明 |
|---|---|---|
| `color/transparent` (0x7f060336) | `#00000000` | 页面根背景 |
| `color/black_third` (0x7f060034) | `#FF333333` | 页头标题「历史记录」 |
| `color/blackText` (0x7f06002c) | `#FF222222` | 条目标题 |
| `color/black_666` (0x7f060030) | `#FF222222` | 搜索输入文字 |
| `color/tabText2` (0x7f060320) | `#FF888888` | 搜索 hint |
| `color/gray` (0x7f0600d1) | `#FF838383` | 日期分组头文字 |
| `color/gray_rice` (0x7f0600d2) | `#FFF5F5F5` | 缩略图占位（Glide placeholder 也是它） |
| `color/gray_rice_deep` (0x7f0600d4) | `#FFF2F2F2` | 搜索框底色 / 文字按钮描边 |
| `color/card_bg` (0x7f060040) | `#FFEEF2F5` | 列表容器背景 |
| `color/text` (0x7f060325) | `#FF222222` | 多选底栏文字 |
| `color/grey_black` (0x7f0600de) | `#FFDFDFDF` | ripple 色 / 多选态行底 |
| `color/whiteblack` (0x7f06033f) | `#99999999` | 面板顶边渐变终点色 |
| `color/little_yellow` (0x7f0600f2) | `#F0E6F3E6` | chip 选中底（浅绿） |
| `color/yellowAction` (0x7f060347) | `#FF109D58` | chip 选中文字 |
| `color/blackText3` (0x7f06002e) | `#FF444444` | chip 默认文字 |
| `color/redColor` (0x7f0602fc) | `#FFFF8A65` | 「续播视频」角标底色 |

---

## 1. 原版结构树

```
RelativeLayout  (id/ad_list_window, match×match, bg #00000000, contentDescription="背景，点击返回上一级")
└ LinearLayout  (id/ad_list_bg, vertical, match×match, bg=shape_top_border_radius, paddingTop=10dp, marginTop=90dp)
  ├ RelativeLayout  页头 (match×44dp, marginStart/End=5dp)
  │ ├ TextView      (id/ad_list_title_text, "历史记录", 20sp, #FF333333, maxLines=1, centerVertical, marginStart=5dp)
  │ ├ ImageView     (id/menu_icon, 32×32dp, padding=4dp, src=drawable/all_home, centerVertical, toEndOf 标题)
  │ │                 └ 点击：锚点弹层「一键续看模式」
  │ ├ CardView      (match×28dp, centerVertical, marginStart/End=10dp, corner=14dp, elevation=0,
  │ │                toStartOf 删除按钮, toEndOf menu_icon)
  │ │ ├ EditText    (id/search_edit, 14sp, #FF222222, hint="搜索" hintColor=#FF888888, bg=#FFF2F2F2,
  │ │ │              gravity=center_vertical, paddingStart=12dp, paddingEnd=37dp, maxLines=1)
  │ │ └ ImageView   (id/search_clear, 28×28dp, padding=6dp, src=drawable/search_clear,
  │ │                gravity=END|CENTER_VERTICAL, marginEnd=5dp, 初始 INVISIBLE)
  │ └ Button        (id/ad_list_add, "删除", 66×28dp, bg=button_layer(白底/8dp圆角/1dp #F2F2F2 描边),
  │                  centerVertical, alignParentEnd, marginEnd=10dp)
  ├ RecyclerView    分组/类型横条 (id/group_recycler_view, match×wrap, marginTop=5dp, marginBottom=10dp,
  │                 marginStart/End=5dp, paddingStart/End=5dp, 水平 CenterLayoutManager + MySnapHelper)
  │ └ item_button_group (LinearLayout wrap×wrap)
  │   └ TextView    (id/item_rect_text, 15sp, gravity=center, maxHeight=44dp,
  │                  paddingTop/Bottom=5dp, paddingStart/End=12dp, marginEnd=8dp)
  ├ SmartRefreshLayout (id/refresh_layout, match×0dp weight=1, bg=#FFEEF2F5, paddingStart/End=3dp,
  │                 srlEnableRefresh=false, srlEnableOverScrollBounce/Drag=true)
  │ ├ ClassicsHeader (wrap)
  │ └ RecyclerView  (id/ad_list_recycler_view, match×match)          ← 主列表
  │   ├ TimeHolder → item_history_time (TextView: 12sp, #FF838383, maxLines=1,
  │   │             marginTop=5dp, marginStart=7dp, marginEnd=5dp, match×wrap)
  │   └ RuleHolder → item_history / item_history_pic
  │     CardView    (match×wrap, marginTop=6dp, marginStart/End=5dp, corner=8dp, elevation=0)
  │     └ RelativeLayout (id/item_bg, match×wrap, bg=ripple_white, 点击/长按目标)
  │       ├ CardView 缩略图容器 (id/item_result_img_bg, wrap×wrap,
  │       │            item_history:   marginTop=10dp, marginBottom=8dp, marginStart=10dp, marginEnd=5dp, corner=8dp
  │       │            item_history_pic: marginTop=8dp,  marginBottom=8dp, marginStart=8dp,  marginEnd=5dp, corner=8dp)
  │       │ └ ImageView (id/item_reult_img, item_history 80×110dp / item_history_pic 70×96dp,
  │       │              scaleType=centerCrop, src=#FFF5F5F5 占位)
  │       └ RelativeLayout 内容区 (id/title_bg, match×wrap, padding=5dp, toEndOf 缩略图;
  │                        item_history_pic 另加 minHeight=96dp、alignTop 缩略图)
  │         ├ TextView 标题 (id/item_ad_title, 16.5sp, #FF222222, maxLines=1, ellipsize=end,
  │         │            match×wrap, marginBottom=5dp；置顶时前缀 "‘‘置顶’’&nbsp;&nbsp;"，用 Span 上色)
  │         ├ CardView 角标 (id/item_video_card, wrap×wrap, below 标题, alignParentEnd, corner=8dp, elevation=0)
  │         │ └ TextView (id/item_video, 默认字号, paddingTop/Bottom=3dp, paddingStart/End=5dp, maxLines=1)
  │         │              用于「续播视频」：红底(#FFFF8A65)+白字，点击续播
  │         ├ TextView 网址 (id/item_ad_url, match×wrap, below 标题, centerVertical, toStartOf 角标,
  │         │            maxLines=1, ellipsize=end, **未指定字号/颜色**（跟随主题默认）)
  │         ├ TextView (id/item_status, GONE, maxLines=1)      ← 未使用
  │         └ TextView (id/item_history, GONE, maxLines=1)     ← "足迹：xxx"（视频链接类型时显示）
  └ LinearLayout    多选底栏 (id/select_bg, match×44dp, gravity=bottom|center_horizontal,
                    bg=shape_top_border(白底 + 顶部 0.8dp #FFEEEEEE 细线), 初始 GONE)
    ├ TextView (id/select_all,    "全选", 16sp, #FF222222, gravity=center, bg=ripple_white, padding=10dp, width=0 weight=1)
    ├ TextView (id/select_revert, "反选", 同上)
    ├ TextView (id/select_del,    "删除", 同上)
    └ TextView (id/select_done,   "完成", 同上)
```

> 来源：`res_layout/activit_history.txt:3-164`、`item_history.txt:3-94`、`item_history_pic.txt:3-94`、`item_history_time.txt:3-13`、`item_empty.txt:1-4`、`item_button_group.txt:1-17`。
> 说明：
> - 面板 `marginTop` XML 声明 **90dp**；但 `HistoryListActivity.initView2` 运行时把 `ad_list_bg` 的 `topMargin` 覆盖为 **状态栏高度 + dp(86)**（DEX 反编译：`MyStatusBarUtil.getStatusBarHeight()` + `DisplayUtil.dpToPx(86)` + `add-int/2addr`）。两处不一致，见 §6 U1。
> - `paddingTop=10dp` 只在 `activit_history` 有；`activit_collection` 是 15dp + paddingBottom 10dp + paddingStart/End 5dp（同一模板的不同页面写法）。
> - 搜索条在主列表**上方、页头行内**；不存在独立的「页头 + 搜索行」两行结构。
> - 分组横条在页头与列表之间，**不是日期分组**；日期分组是列表里的 `item_history_time`。
> - 主列表的容器背景是 `#FFEEF2F5`（不是白色）；卡片白底浮在其上。

### 1.1 条目高度（无图态，olfact 数据层唯一可复刻的形态）

原版 `item_history` 在 `picUrl` 为空时把缩略图容器设为 `GONE`（DEX：`getItem_result_img_bg().setVisibility(GONE)`），条目只剩内容区：

```
5dp(内容区 paddingTop) + 标题行(16.5sp ≈ 22dp) + 5dp(标题 marginBottom) + 网址行(默认字号 ≈ 19dp) + 5dp(paddingBottom) ≈ 56dp
```

卡片再带 `marginTop=6dp`，故相邻两卡视觉间距 6dp；列表左右可见内缩 = 容器 padding 3dp + 卡片 margin 5dp = **8dp**。

---

## 2. 原版交互与状态

### 2.1 进入 / 退出

- 入口：主菜单「历史」/ 首页历史入口 → `ui.setting.HistoryListActivity`（`BaseSlideActivity` 子类，面板页）。
- 退出：点面板上方遮罩（根 `ad_list_window` 点击 → `finish()`，DEX `lambda$initView2$1`）；系统返回键同样是 `finish`。
- 无返回箭头；无标题栏。
- `onResume()` → 重新 `loadData()`（DEX `onResume → loadData`），即从详情/播放页返回会刷新。

### 2.2 点击条目（非多选态）

`HistoryListActivity$2.onClick`（`HistoryListAdapter.OnItemClickListener` 实现）按数据分支：

1. `isSelecting == true` → 切换该行 `selected` 并 `notifyItemChanged`，**不跳转**；
2. 「小程序 + 一键续看模式开启 + 有 lastClick」→ `HistoryMemoryService.startPage(...)` 直达续看；
3. `params` 非空（JSON，详情页数据）→ 解析后带 `title/picUrl/data/fromHistory/fromActivity` 打开详情/播放页；
4. `type == "视频链接"` → 魔改/`ed2k` 走外部下载或解析，否则 `PlayerChooser.startPlayer(title, videoUrl)`；
5. 默认 → `WebUtil.goWeb(context, url)` 后 `finish()`（回到浏览页）。
- 例外兜底：`Timber.e` 记录后不崩溃。

> olfact 只有 `url`，对应第 5 分支；第 2/3/4 分支属数据层缺口（见 §4.8）。

### 2.3 长按条目 → 「请选择操作」居中弹层

`HistoryListActivity$2.onLongClick` → `CustomCenterRecyclerViewPopup`（`pop_custom_center_recycler_view`，标题「请选择操作」）。选项随条目变化：

| 条目 | 选项（顺序即代码顺序） |
|---|---|
| `group == "小程序"` | `批量删除` / `删除记录` / `复制标题` |
| 其他 + 已置顶（`params == "true"`） | `取消置顶` / `加入书签` / `复制链接` |
| 其他 | `置顶记录` / `加入书签` / `复制链接` |

- `批量删除`：进入多选模式（底栏出现）。
- `删除记录`：删单条（连带 `HistoryMemoryService` / `LitePal` 记录），刷新。
- `复制标题` / `复制链接`：写剪贴板。
- `加入书签`：写书签并 Toast。
- `置顶记录 / 取消置顶`：写 `params="true"`，置顶项排最前，批量删除时自动忽略（DEX 中文串「已置顶该记录，且批量删除时会自动忽略」）。

弹层结构（`pop_custom_center_recycler_view` + `popup_center_list_item`）：白底、XPopup 圆角 `dp(16)`、底部 padding 16dp；标题 20sp #000000、padding 15dp；列表 padding 10dp，行高约 12dp+12dp、文字 16.5sp、左右 18dp、可选 22dp 图标与 30dp 勾选。

### 2.4 多选模式

- 进入：仅从长按菜单「批量删除」进入（推断为唯一入口，E3/E4）。状态：`isSelecting=true`、`isSelectingAll` 复位；底栏 `select_bg` 播放 ValueAnimator/AnimatorSet 后 `VISIBLE`。
- 点击行：切换 `selected` + `notifyItemChanged`；选中行背景换成 `ripple_disabled_grey`（`#FFDFDFDF`，无 ripple）；未选中保持 `ripple_white`。**原版没有勾选图标**。
- 底栏「全选」：`isSelectingAll` 取反式全选（`lambda$initView2$8` 遍历全部行 `setSelected`，再翻转 `isSelectingAll`）。
- 「反选」：`lambda$initView2$10` 遍历 `rules` 逐行取反。
- 「删除」：`batchDelete()` → 先查空：空则 Toast「还没有历史记录」；否则确认弹窗「确认删除所选」+ 「是否删除选中的 N 条记录？」→ 确认后从 `allRules/groupRules/rules` 三份列表移除、`ViewHistory.delete`、`HistoryMemoryService.batchDelete`，Toast 结果并刷新。
- 「完成」：`lambda$initView2$11` 逐行 `setSelected(false)+setSelecting(false)`、清 `isSelecting`、`select_bg` 设 `GONE`、`notifyDataSetChanged`。
- 多选期间：点分组 chip 被拦住，Toast「批量操作中，操作完了再切换分组吧」。
- 底栏是布局内一块 44dp（竖直 LinearLayout 的最后一项），显示时**列表高度减少 44dp**，不是覆盖层。

### 2.5 页头「删除」= 按时间范围清空（不是多选）

`addBtnListener`（`HistoryListActivity` 构造里挂到 `ad_list_add`）→ 若列表为空 Toast「还没有历史记录」，否则 XPopup BottomList，标题「请选择删除时间范围」，选项：`过去一小时` / `过去24小时` / `过去一周` / `所有时间`。选择后 `deleteByTime(范围)`：按 `System.currentTimeMillis()` 阈值删当前分组记录，**无二次确认**，完成 Toast「已删除 N 条数据」，然后 `loadData()` 刷新。

### 2.6 搜索

- 输入即过滤（`EditText.addTextChangedListener(HistoryListActivity$1)` → `afterTextChanged`）：过滤 `title` / `url` / `params`（params 里 `"title":"..."` 值）**包含**匹配，结果回填 `rules` 并 `notifyDataSetChanged`。
- 同时切换清除图标 `search_clear`：空→`GONE`，非空→`VISIBLE`。
- 清除图标点击：`search_edit.setText("")`（`lambda$initView2$2`）。
- 搜索框支持 Intent extra `"search"` 预填（`initView2` 里读 `getStringExtra("search")`）。
- 搜索无结果时：列表空白，**没有空态提示**。

### 2.7 分组横条（类型/分组切换）

- 数据：`ArticleListRuleGroupAdapter` + `GroupModel`（复用「规则分组」组件）；`updateGroups()` 里构造 2 个固定项（代码常量：`网页浏览`、`全部`）+ 从历史记录 `ViewHistory.group` 去重出的分组，`JSON.toJSONString` 后回填；选中项 `GroupModel.setSelected(true)`。
- 点击 chip：`updateGroupClick` → 更新选中、`updateGroupRules` 过滤 `groupRules`（再叠加搜索词过滤）→ `adapter.notifyDataSetChanged` + `recyclerView.scrollToPosition(0)`。
- 长按 chip：`HistoryListActivity$3.onLongClick` → 居中列表「请选择操作」，选项「清除该分组所有内容」→ 确认后按分组删除（`LitePal.deleteAll` / `HistoryMemoryService.clearPages`）。
- 视觉：chip 15sp；选中 `tab_item_selected`（白底 + 向内 2dp 的 8dp 圆角 #F0E6F3E6 浅绿）+ 文字 #FF109D58；默认 `tab_item_default`（白底 + ripple #DFDFDF）+ 文字 #FF444444；尺寸 padding 5dp/12dp、右间距 8dp、maxHeight 44dp。

### 2.8 页头右侧图标 `menu_icon` → 「一键续看模式」

`lambda$initView2$6`：XPopup AttachList 锚定该图标，单条「一键续看模式」→ 确认框：
- 文案：「开启后点击小程序历史记录会直达播放、阅读、正文页面，全自动跳转，当前已开启/未开启」；
- 按钮：「开启」/「关闭」+「取消」；
- 结果写 `PreferenceMgr` 的 `playLastMode`（0/1）并 Toast「已开启/已关闭」。

### 2.9 空态 / 加载 / 下拉 / 到底

- **无空态视图**：`activit_history` 里没有空态节点，`item_empty` 是 0×0 占位；历史为空时列表区域就是空白（点击页头「删除」会 Toast「还没有历史记录」）。
- **无下拉刷新**：`srlEnableRefresh=false`；`srlEnableOverScrollBounce/Drag=true`，只有回弹。
- **无分页/到底加载**：`loadData()` 一次性读全量，按「历史记录限制」截断（设置项）。
- 加载在 `HeavyTaskUtil.executeNewTask`（后台线程）完成，回 UI `updateGroups → updateGroupRules → showNotify`。

### 2.10 排序 / 置顶 / 分组 / 日期分组头

- `loadData()` 后 `Collections.sort`：按时间倒序；同一 `title@url` 用 `sortMap` 取时间比较（`getInitDate`/`compareV`）。
- 置顶项（`params == "true"`）：排最前，标题前缀 `‘‘置顶’’&nbsp;&nbsp;`（`TextViewUtils.setSpanText`，引号应带颜色），批量删除时自动跳过。
- 日期分组头：`SimpleDateFormat("yyyy年M月d日 EEEE", Locale.CHINA)`，如「2026年12月19日 星期六」；遍历记录时**发现日期变化就插入一个 `type="time"` 的伪记录**，渲染成 `item_history_time`。→ 不是「今天/昨天/更早」。
- 三份列表：`allRules`（全量）、`groupRules`（当前分组）、`rules`（当前展示 = 分组 ∩ 搜索）；底部多选栏作用于 `rules`。

### 2.11 弹层清单（与 `pop_*` 的关系）

| 交互 | 实现 |
|---|---|
| 长按条目「请选择操作」 | `CustomCenterRecyclerViewPopup` → `res/Ui.xml` + `res/Wa.xml` |
| 多选删除确认 / 置顶确认等 | XPopup `asConfirm`（库内布局，无项目 `pop_*`） |
| 页头删除口径 | XPopup `asBottomList`（库内布局） |
| 一键续看模式 | XPopup `asAttachList` 锚定 + `asConfirm` |
| 分组长按 | XPopup `asCenterList` |
| 多选底栏 | 不是弹层，直接在 `activit_history` 里（`select_bg`） |

结论：历史页**没有**独立的多选/菜单 `pop_*` 布局需要复刻（`pop_custom_center_recycler_view` 是通用弹层，可单独排期）。

---

## 3. 当前实现差异清单

> 基线：工作树（lead 正在实现的共享外壳版）。`SheetPageView` / `SheetPageHeader` / `SheetSearchBar` / `SheetActionBar` / `sheetCard` 在 `core/.../uikit/SheetPage.kt`。

### 3.1 结构

| # | 差异 | 原版 | 当前 | 位置 |
|---|---|---|---|---|
| S1 | 搜索条位置 | 在 44dp 页头内联（标题与按钮之间） | 页头下方**独立一行**（36dp 高 + 上下 5dp margin） | `core/.../uikit/SheetPage.kt:119-131`；`app/.../history/HistoryFragment.kt:59-66` |
| S2 | 页头内缺少 `menu_icon`（一键续看模式入口） | 32dp 图标 | 无 | `SheetPage.kt:188-282` |
| S3 | 面板顶部内边距 | 面板内 `paddingTop=10dp` | 页头直接贴面板顶 | `SheetPage.kt:112-118` |
| S4 | 顶部分组/类型横条 | 有（网页浏览/小程序/自定义分组 chips） | 无，只有日期分组 | `HistoryFragment.kt:247-265` |
| S5 | 条目缩略图 / 角标 / 足迹 | 有（80×110 或 70×96） | 无（仅标题/网址/时间） | `HistoryAdapter.kt:110-168` |
| S6 | 条目右侧时间列 | 原版条目**没有**时间列（时间只体现在日期分组头） | 右侧显示 `HH:mm`/`MM-dd` | `HistoryAdapter.kt:144-155,170-176` |
| S7 | 多选勾选圈 | 原版无勾选图标，选中整行变灰底 | 右侧 20dp 勾选 Icon | `HistoryAdapter.kt:157-166` |
| S8 | 长按菜单 | 「请选择操作」弹层（置顶/书签/复制/删除/批量删除） | 长按 = 直接进入多选 | `HistoryAdapter.kt:103-106`：`HistoryFragment.kt:163-169` |
| S9 | 页头「删除」语义 | 弹「请选择删除时间范围」清空 | 进入/退出多选，文字在「删除/取消」间切换 | `HistoryFragment.kt:58,145-161` |
| S10 | 空态 | 无空态视图（空白 + Toast） | `EmptyView` 图标+文案+按钮 | `HistoryFragment.kt:76-99,230-244` |
| S11 | 列表容器背景 | `#FFEEF2F5` | 白色（面板底） | `SheetPage.kt:55-57` |
| S12 | 滚动回弹 | SmartRefresh 开启 overScroll 回弹 | `overScrollMode = NEVER`，无回弹 | `HistoryFragment.kt:72` |
| S13 | 多选底栏顶线 | 白底 + 顶部 0.8dp `#FFEEEEEE` 细线 | 纯白无细线 | `SheetPage.kt:379-382` |

### 3.2 尺寸

| # | 项 | 原版 | 当前 | 位置 |
|---|---|---|---|---|
| D1 | 页头高 | 44dp（含搜索） | 44dp 页头 + 28dp 搜索 + 上下 5dp → 总 82dp | `SheetPage.kt:112-131` |
| D2 | 搜索条 | 28dp 高 / 14dp 圆角 / 两侧 margin 10dp | 高度已覆盖为 28dp/14dp，但占独立行；输入区 paddingStart 12/End 37 一致 | `HistoryFragment.kt:61-62`；`SheetPage.kt:295-303` |
| D3 | 清除图标 | 28×28dp，padding 6dp，marginEnd 5dp | 32×32dp，padding 7dp，marginEnd 5dp | `SheetPage.kt:312-348` |
| D4 | 卡片外边距 | 上 6dp / 左右 5dp | 同（`topMargin=6, marginStart/End=5`）✔ | `HistoryAdapter.kt:115-122` |
| D5 | 列表可见内缩 | 容器 padding 3dp + 卡片 5dp = **8dp** | 列表 padding 5dp + 卡片 5dp = **10dp** | `HistoryFragment.kt:74` |
| D6 | 卡片内边距 | 内容区 padding 5dp | `12dp / 11dp` | `HistoryAdapter.kt:114` |
| D7 | 标题与网址间距 | 5dp（标题 `marginBottom`） | 3dp（网址 `paddingTop`） | `HistoryAdapter.kt:138` |
| D8 | 日期分组头 | 12sp，`marginTop=5 / marginStart=7 / marginEnd=5` | 13sp，`padding(10,14,10,6)` | `HistoryAdapter.kt:60-64` |
| D9 | 底栏按钮 padding | 每格 `padding=10dp` | 无 padding | `SheetPage.kt:384-400` |
| D10 | 面板顶部 padding | 10dp | 0 | `SheetPage.kt:112-118` |

### 3.3 颜色

| # | 项 | 原版 | 当前 | 位置 |
|---|---|---|---|---|
| C1 | 页头标题 | `#FF333333`（black_third） | `#FF222222`（正文色） | `uikit_colors.xml:48`；`SheetPage.kt:195` |
| C2 | 面板顶边 | 1.2dp 渐变 `#1F000000 → #99999999` | 渐变终点写成 `#00000000`（更淡） | `core/res/drawable/uikit_bg_sheet_edge.xml` |
| C3 | 列表容器背景 | `#FFEEF2F5` | 无（白） | 见 S11 |
| C4 | 多选选中行 | `#FFDFDFDF` 灰底 | 底色不变，仅加勾选图标 | `HistoryAdapter.kt:94-99` |
| C5 | 多选底栏 | 顶部 0.8dp `#FFEEEEEE` 线 | 纯白 | `SheetPage.kt:381` |
| C6 | 日期分组头 | `#FF838383` | `#FF888888` | `HistoryAdapter.kt:62` |
| C7 | 条目网址行 | 未指定（主题默认） | 13sp `#FF888888`（近似值，见 U4） | `HistoryAdapter.kt:132-139` |

### 3.4 交互

| # | 项 | 原版 | 当前 | 位置 |
|---|---|---|---|---|
| I1 | 点击条目 | 收起面板并打开浏览器 | 同 ✔ | `HistoryFragment.kt:104-107` |
| I2 | 长按条目 | 「请选择操作」弹层 | 直接进入多选并勾选该行 | `HistoryAdapter.kt:103-106` |
| I3 | 多选入口 | 弹层「批量删除」 | 页头「删除」或长按 | `HistoryFragment.kt:58,163-169` |
| I4 | 页头「删除」 | 时间范围清空（过去一小时/24h/一周/所有） | 多选开关 | `HistoryFragment.kt:58` |
| I5 | 全选/反选 | 遍历 `rules`（当前展示集合） | 遍历 `visibleEntries()` ✔（等价） | `HistoryFragment.kt:179-189` |
| I6 | 删除选中确认 | 「确认删除所选」+「是否删除选中的 N 条记录？」 | 「删除记录」+「将删除选中的 N 条浏览记录，不可恢复」 | `HistoryFragment.kt:197-203` |
| I7 | 搜索 | 实时过滤 title/url/params | 实时过滤 title/url ✔ | `HistoryFragment.kt:63-66,171-177` |
| I8 | 搜索清除按钮 | INVISIBLE→显示，点清空 | GONE→显示，点清空 ✔ | `SheetPage.kt:320-326,349-352` |
| I9 | 搜索无结果 | 空白列表 | 「没有匹配…」+ 清除搜索按钮 | `HistoryFragment.kt:231-242` |
| I10 | 空列表点删除 | Toast「还没有历史记录」 | 「没有选中的记录」 | `HistoryFragment.kt:192-195` |
| I11 | 返回键 | 直接 `finish` | 多选态先退出多选 | `HistoryFragment.kt:121,127-139` |
| I12 | 打开/关闭动画 | `BaseSlideActivity` 面板转场（细节未解） | 遮罩 180ms 淡入 + 面板 220ms 上移 56dp | `SheetPage.kt:156-163` |
| I13 | 进入方式 | `finish` 返回底层页面 | `Nav.pushOverlay`（add 叠层）+ pop ✔ | `Nav.kt:84-96,169-176`；`HomeFragment.kt:176,359` |

---

## 4. 复刻方案（保持 `HistoryStore` / `HistoryAdapter` 数据契约不变）

### 4.1 原则

1. **不新增数据字段**：`HistoryEntry(title, url, visitedAt)` 已够复刻「无图条目 + 日期分组 + 搜索 + 多选 + 按时间范围删除」。缩略图/置顶/续看/小程序/分组 chips 需要新字段或新数据源，列入「本轮不做」，不塞假数据。
2. **外壳不另立一套**：页面仍由 `SheetPageView` 组装；需要的能力以「给 `SheetPageView` 加小能力」的方式补，不在 `HistoryFragment` 里手搓第二套页头/底栏。
3. 原版条目**无时间列**，olfact 也应收掉右侧时间列（时间由分组头承担），避免与分组头语义重复。

### 4.2 页面骨架（`SheetPageView` 小步扩展）

| 改动点 | 做法 | 影响面 |
|---|---|---|
| 面板顶部 10dp | `SheetPageView` 增加 `var panelContentTopDp: Int = 0`，`column` 顶部加该 padding；历史页设 10 | 仅 `SheetPage.kt`，默认 0 不影响其他页 |
| 搜索内联 | 给 `SheetPageHeader` 增加「中间槽」`fun setInlineContent(view: View)`：加到标题与 actions 之间、垂直居中、`LayoutParams(0, MATCH_PARENT, 1f)`；`SheetPageView` 增加 `inlineSearch: Boolean` 开关：true 时把 `search` 从独立行移入页头中间槽（高 28dp、marginStart/End 10dp、圆角 14dp） | `SheetPage.kt`；只有历史页开 |
| 备选（不改外壳） | 保留独立搜索行，接受 **82dp vs 44dp** 的页头高度差，并在文档标注为「已知偏差」 | 0 改动 |
| 列表容器 | `SheetPageView.body` 允许设背景（`body.setBackgroundColor(#FFEEF2F5)`）；列表 `paddingStart/End=3dp`、`clipToPadding=false`、`overScrollMode=IF_CONTENT_SCROLLS`、底部 10dp | `HistoryFragment.kt` |
| 多选底栏 | `SheetActionBar` 加 0.8dp 顶部细线 drawable（白底 + `#FFEEEEEE` 0.8dp）；每格 `padding=10dp` | `SheetPage.kt` + 新 drawable |
| 删除按钮 | 已对齐（66×28、8dp、1dp `#F2F2F2`）；仅需确认是否保留 Ripple 遮罩（原版为纯 shape，无 ripple） | `SheetPage.kt:227-247` |

### 4.3 条目布局（`HistoryAdapter`）

按原版「无图态 `item_history`」实现，保持 `Item.Entry` 结构：

```
RecyclerView.LayoutParams(MATCH, WRAP) + topMargin 6dp + marginStart/End 5dp
└ sheetCard(ctx)  ·  8dp 圆角白卡  ·  RippleDrawable(#1F000000, card)
  └ 内容 LinearLayout(vertical)  ·  padding 5dp
    ├ 标题 TextView  16.5sp #FF222222  maxLines=1 ellipsize=end  marginBottom=5dp
    └ 网址 TextView  （建议 13sp #FF888888，原版未指定，见 U4）maxLines=1 ellipsize=end
```

- 删除 `time` 列与 `check` 列；多选态用**卡片背景**表达：选中 → 纯色 `#FFDFDFDF`（`ripple_disabled_grey`），未选中 → 白底 + ripple。
- 点击：`if (selecting) onToggleSelect else onOpen`（保持现有分流）。
- 长按：改为弹「请选择操作」菜单（见 4.6），不再直接进多选。
- 可选增强（不依赖数据层）：`置顶`不可做；`加入书签`（`BookmarkStore.add`）、`复制链接`（ClipboardManager）、`删除记录`可做。

### 4.4 日期分组头

`HistoryAdapter` 的 `Header` 样式改为原版 `item_history_time`：

- 12sp、`#FF838383`、`maxLines=1`、`marginTop=5dp`、`marginStart=7dp`、`marginEnd=5dp`（不要 `padding(10,14,10,6)`）；
- 文案格式：`SimpleDateFormat("yyyy年M月d日 EEEE", Locale.CHINA)`（如「2026年12月19日 星期六」），按 visitedAt 分组；
- 保持 `clipToPadding=false` 与列表 3dp 内边距。

> 「今天 / 昨天」分组属 olfact 现有实现，比原版更好读但属偏差；若坚持复刻则改用绝对日期（推荐），否则在验收里明确标注。

### 4.5 状态切换（`HistoryFragment`）

| 状态 | 触发 | 行为 |
|---|---|---|
| 普通 | 默认 | 卡片点击打开；长按弹菜单 |
| 多选 | 长按菜单「批量删除」或（兼容）长按直接进入 | `selecting=true`、底栏显示（列表缩短 44dp）、卡片点击切换选中、选中卡片灰底；返回键/「完成」退出 |
| 搜索 | 输入变化 | 实时过滤 `title/url`，重组日期分组，清除图标显隐；无结果时保留 EmptyView（明确标为 olfact 增强） |
| 按时间清空 | 页头「删除」 | 弹 BottomList：过去一小时 / 过去24小时 / 过去一周 / 所有时间 → 用 `visitedAt` 阈值删除 → Toast「已删除 N 条数据」 |
| 空列表 | `items.isEmpty()` | 保留 `EmptyView`（原版无，标为增强）；页头「删除」在空列表时 Toast「还没有历史记录」（对齐原版文案） |
| 退出 | 遮罩/返回键 | 多选 → 先退出多选；否则 `Nav.pop()` |

### 4.6 原版动作 → olfact 落点映射

| 原版动作 | olfact 落点 | 是否可做 |
|---|---|---|
| 点条目 → 打开并收起面板 | 现状 `Nav.pop() + Nav.openBrowser(url)` | 已可 |
| 长按 → 请选择操作 | `Dialogs`/`AnchoredMenu` 居中弹层（项目已有 `core/uikit/AnchoredMenu.kt` 可复用；没有居中列表弹层则加一个轻量实现） | 可 |
| 删除记录 | `HistoryStore.removeConfirmed` + Snackbar 撤销（现状能力保留） | 已可 |
| 复制链接 / 加入书签 | `ClipboardManager` / `BookmarkStore.add` | 可 |
| 置顶 / 取消置顶 | 需 `HistoryEntry.pinned` 字段 | 不做 |
| 批量删除（多选） | 现有 `deleteSelected()` | 已可 |
| 页头删除 = 时间范围 | 用 `visitedAt` 过滤 + 确认无（原版无确认） | 可，本轮补 |
| 一键续看模式 | 需小程序历史 + `playLastMode` | 不做 |
| 分组 chips | 需 `group` 字段 | 不做 |
| 日期分组头 | `visitedAt` 分组 | 已可，改样式/格式 |

### 4.7 需要改的文件与关键代码点

**必改**

1. `app/src/main/java/cn/olfact/app/ui/history/HistoryAdapter.kt`
   - `buildRow()`（:110-168）：去掉 time/check，改 padding 5dp、标题 marginBottom 5dp、卡片 8dp/6dp/5dp 参数（`sheetCard` + 手动 LayoutParams）。
   - `bind()`（:90-107）：选中态切背景（新增 color/drawable）；长按改为回调 `onLongPress(entry)`。
   - `Header` 创建（:59-69）：改 12sp/#838383/边距。
   - `formatTime()`（:170-176）：删除（时间列取消）。
2. `app/src/main/java/cn/olfact/app/ui/history/HistoryFragment.kt`
   - 页头按钮（:58）：改为「删除」→ 时间范围清单；不再切文字。
   - 搜索（:59-66）：改用内联搜索（若 `SheetPageView` 提供）；圆角 14dp/高 28dp 保留。
   - 列表（:69-75）：paddingStart/End 3dp、底部 10dp、`overScrollMode` 放开、body 背景 `#FFEEF2F5`。
   - `render()`（:226-266）：分组文案与格式改绝对日期；条目构造参数去掉 selected 之外的展示字段；长按回调接线。
   - 新增：`deleteByRange(range)`、`showLongPressMenu(entry)`、多选进入/退出（已有）→ 入口改到长按菜单。
3. `core/src/main/java/cn/olfact/core/uikit/SheetPage.kt`
   - `panelContentTopDp`（新属性，默认 0，历史 10）。
   - `SheetPageHeader.setInlineContent()` + `SheetPageView.inlineSearch`（历史页用）。
   - `SheetActionBar`：加顶部 0.8dp 线、每格 padding 10dp。
4. `core/src/main/res/values/uikit_colors.xml`
   - 新增 `uikit_sheet_list_bg #FFEEF2F5`、`uikit_sheet_row_selected #FFDFDFDF`、`uikit_sheet_divider #FFEEEEEE`（或 `#FF333333` 标题色开关，见 U2）。
5. `core/src/main/res/drawable/uikit_bg_sheet_actionbar.xml`（新）：白底 + 顶部 0.8dp `#FFEEEEEE`；`uikit_bg_sheet_row_selected.xml`（新）：`#FFDFDFDF` 8dp 圆角。
6. `core/src/main/res/drawable/uikit_bg_sheet_edge.xml`：把渐变终点 `#00000000` 改回原版 `#99999999`（或保留现状并标偏差，见 U2）。

**不必改**

- `HistoryStore` / `BookmarkStore` 数据层、`ListRow.kt`（历史页不再用）、`Nav.kt`（lead 已加 `pushOverlay/current`）、`HomeFragment.kt`（入口已改）、`EmptyView.kt`（继续用）。

### 4.8 本轮明确不做（数据层缺口，需另开任务）

| 缺口 | 需要的字段/能力 | 影响 |
|---|---|---|
| 缩略图 80×110 / 70×96 | `HistoryEntry.picUrl` + 图片加载 | 条目结构、`item_history_pic` 变体 |
| 置顶记录 | `HistoryEntry.pinned` + 排序 | 长按菜单项、列表顺序 |
| 续播视频角标 | `HistoryEntry.videoUrl/lastClick/playLastMode` | 条目角标、一键续看 |
| 小程序历史 / 分组 chips | `HistoryEntry.group` + 小程序历史数据源 | 顶部横条、分组筛选与长按清空 |
| 视频链接/ed2k/磁力分支 | 媒体类型 + 外部下载/播放器 | 点击分支 |

---

## 5. 验收点（可量化）

| 组 | 验收项 | 期望值 | 验证方式 |
|---|---|---|---|
| 面板 | 面板顶距屏幕顶 | 90dp（含状态栏口径，±1dp） | 截图量像素 / Robolectric 预览 |
| 面板 | 顶部圆角 | 16dp | 预览图比对 |
| 面板 | 顶部 1.2dp 描边 | `#1F000000 → #99999999` 渐变 | 预览图取样 |
| 面板 | 面板内顶部留白 | 10dp | 预览测量 |
| 页头 | 高度 / 左右外边距 | 44dp / 5dp | 预览 |
| 页头 | 标题 | 「历史记录」20sp，`#FF333333`（或决策后 `#FF222222`），左 10dp（5+5） | 预览 + 代码 |
| 页头 | 删除按钮 | 66×28dp、8dp 圆角、1dp `#FFF2F2F2` 描边、文字 14sp 居中 | 预览 |
| 搜索 | 尺寸/圆角/底色 | 28dp 高、14dp 圆角、`#FFF2F2F2` | 预览 |
| 搜索 | 文字/hint | 14sp `#FF222222` / hint「搜索」`#FF888888` | 预览 |
| 搜索 | 内边距 / 清除图标 | paddingStart 12dp、paddingEnd 37dp；清除 28×28dp、padding 6dp、默认隐藏 | 预览 |
| 列表 | 容器背景 / 内边距 | `#FFEEF2F5`；左右 3dp | 预览取样 |
| 列表 | 卡片外边距 | 上 6dp、左右 5dp（可见内缩 8dp） | 预览测量 |
| 列表 | 卡片圆角 / 内边距 | 8dp / 5dp | 预览 |
| 条目 | 标题 | 16.5sp `#FF222222`，单行省略 | 预览 |
| 条目 | 标题-网址间距 | 5dp | 预览 |
| 条目 | 无图条目高度 | ≈56dp（不含 6dp 外边距） | 预览测量 |
| 分组头 | 字号/颜色/边距 | 12sp `#FF838383`、上 5dp、左 7dp、右 5dp | 预览 |
| 分组头 | 文案格式 | `yyyy年M月d日 EEEE`（「2026年12月19日 星期六」） | 单测字符串 |
| 多选栏 | 高度 / 字号 / 分割 | 44dp、16sp `#FF222222`、白底 + 0.8dp `#FFEEEEEE` 顶线、四等分 padding 10dp | 预览 |
| 多选态 | 行背景 | 选中 `#FFDFDFDF`、未选中白底 ripple `#DFDFDF` | 预览/截图 |
| 多选态 | 列表高度 | 底栏出现时列表减少 44dp（非覆盖） | 运行时布局测量 |
| 交互 | 点条目 | 面板收起 + 浏览器打开该 URL | 单测/手工 |
| 交互 | 长按 | 「请选择操作」弹层（含 复制链接/加入书签/删除记录） | 手工 |
| 交互 | 页头删除 | 弹层 4 档：过去一小时 / 过去24小时 / 过去一周 / 所有时间 | 手工 |
| 交互 | 删除结果 | Toast「已删除 N 条数据」；列表刷新 | 手工 |
| 交互 | 搜索 | 输入即过滤；清除按钮显隐；清空恢复 | 单测 |
| 交互 | 空列表点删除 | Toast「还没有历史记录」 | 单测 |
| 交互 | 返回键 | 多选 → 退出多选；否则 pop | 单测 |

---

## 6. 不确定项（XML / 反编译推不出，需截图或真机）

| # | 不确定 | 原因 | 建议验证 |
|---|---|---|---|
| U1 | 面板顶边到底是 90dp 还是「状态栏 + 86dp」 | XML `marginTop=90dp`，但 `initView2` 用 `statusBarHeight + dp(86)` 覆盖了 `ad_list_bg.topMargin`，两者数值不吻合 | 真机截图量「面板顶到屏幕顶」像素；或看 `BaseSlideActivity` 是否 fullscreen |
| U2 | 页头标题色与面板顶边渐变的最终观感 | XML 标题 `#333333`，共享外壳用 `#222222`；顶边渐变终点原版 `#99999999`、外壳实现 `#00000000`（1.2dp 内差异很小） | 截图取色对比；lead 决策是否统一 |
| U3 | 列表容器背景 `#EEF2F5` 是否真的可见 | 声明在 `refresh_layout` 上，但可能被其他设置/夜间模式覆盖；面板是白底，视觉上应为「浅蓝灰内容区」 | 真机截图 |
| U4 | 条目网址行的字号/颜色 | `item_ad_url` 未声明 `textSize/textColor`，继承主题默认；主题里 TextView 默认值未解 | 截图量字高、取色 |
| U5 | 页头删除按钮的文字大小/颜色 | `Button` 未声明，继承 Button 主题默认（非 TextView 默认） | 截图取色 |
| U6 | `menu_icon` 的图标图形与语义 | `drawable/all_home`（`res/L3.png`），文件名是 `all_home`，但代码行为是「一键续看模式」锚点 | 看 PNG / 真机截图 |
| U7 | 多选底栏出现/消失动画参数 | `AnimatorSet`/`ValueAnimator` 只解码到调用，未取时长/插值器 | 真机录屏 |
| U8 | 页面进入动画 | `BaseSlideActivity` 的转场实现未解码（可能从底部滑入或淡入） | 真机录屏 |
| U9 | `item_history` vs `item_history_pic` 的启用条件 | `getItemViewType` 按 `type=="time"` / `picUrl` 空 / `picUrl` 以 `http` 开头三分支，但字段命名（`picType/noPicType`）与实际布局的对应关系反直觉 | 真机有图/无图两种记录对比 |
| U10 | 分组 chips 的集合与含义 | `updateGroups` 里只解到常量「网页浏览」「全部」+ `ViewHistory.group` 去重，具体 chip 顺序/是否含「小程序」需运行 | 真机截图 |
| U11 | `item_empty`（0×0）用途 | 文件本身无内容，历史页 XML 未引用 | 反编译其他 adapter 使用点或忽略 |
| U12 | 置顶排序细节 | `params=="true"` 参与排序/跳过批量删除，但排序是「置顶优先」还是「置顶也按时间」未解全 | 真机置顶两条对比 |
| U13 | 日期分组是否受「历史记录限制」设置影响 | `loadData` 先读全量再截断，截断发生在服务层，分组头只按剩余记录生成 | 设置小限制后看分组 |
| U14 | 无图条目是否真的隐藏缩略图 | 依据 `getItem_result_img_bg().setVisibility(8)` 的常量推断，未取到 `View.GONE` 的符号 | 真机无图历史条目截图 |
| U15 | 搜索是否覆盖「分组内搜索」 | `updateGroupRules` 先按分组再按搜索词过滤，推断为「当前分组内搜索」 | 真机切分组后搜索 |

---

## 附录 A：颜色速查（原版实值 → 建议 uikit 命名）

| 用途 | 原版值 | 建议 |
|---|---|---|
| 页面遮罩 | 原版根背景为透明，外壳统一 `#66000000` | 保持 `uikit_sheet_scrim` |
| 面板顶边 | `#1F000000 → #99999999`（1.2dp 渐变） | 修 `uikit_bg_sheet_edge.xml` |
| 页头标题 | `#FF333333` | 决策：`uikit_sheet_title` 是否改 |
| 条目标题 | `#FF222222` | 现 `uikit_sheet_title` 可直接用 |
| 搜索底/描边 | `#FFF2F2F2` | `uikit_sheet_search` |
| 搜索 hint | `#FF888888` | `uikit_sheet_hint` |
| 日期分组头 | `#FF838383` | 新增 `uikit_sheet_group` |
| 列表容器 | `#FFEEF2F5` | 新增 `uikit_sheet_list_bg` |
| 多选底栏文字 | `#FF222222` | 复用 |
| 底栏细线 | `#FFEEEEEE` | 新增 `uikit_sheet_divider` |
| 选中行 | `#FFDFDFDF` | 新增 `uikit_sheet_row_selected` |
| 条目 ripple | `#FFDFDFDF` | 已有 `uikit_ripple_row` 近似 |
| chip 选中底/字 | `#F0E6F3E6` / `#FF109D58` | 分组功能落地时再补 |
| 缩略图占位 | `#FFF5F5F5` | 缩略图功能落地时再补 |

## 附录 B：复核方式（不改任何文件）

```powershell
$aapt2 = 'D:\Documents\deepseek-harness\default-workspace\.tools\android-sdk\build-tools\37.0.0\aapt2.exe'
$apk   = 'D:\Documents\deepseek-harness\default-workspace\.tools\tmp\parity_orig.apk'
# 布局 / drawable
& $aapt2 dump xmltree --file res/uF1.xml $apk        # activit_history
& $aapt2 dump xmltree --file res/F1.xml  $apk        # item_history
& $aapt2 dump xmltree --file res/Mo1.xml $apk        # shape_top_border_radius
# 资源取值：在 orig\resources.txt 搜 `0x7f0600xx`，下一行即 ARGB
```

> DEX 结论（方法名/常量/调用序列）来自对 `classes2.dex` 的 `HistoryListActivity` / `HistoryListAdapter` / `HistoryListActivity$1..$3` 反编译；可用 jadx 或 `dexdump -d` 复现同一方法名。

---

## 第二轮深度落地

> **最终状态见 [README](README.md)「收口审查中修掉的真实问题」及最终源码。** 下文是第二轮施工记录：
> 之后已隐藏无消费者的「一键续看模式」、修正全选翻转/批量删除落盘与取消语义；验证数字以 README 为准。

> 本轮按 `dexdump -d` 反编译逐条落地条目结构、长按菜单、页头图标与多选语义。
> 证据简写：`A:<行号>` = `.audit\olfact-parity-20261219\dex\classes2.txt` 中 `dexdump` 文本行号；
> `L:<行号>` = `.audit\olfact-parity-20261219\orig\res_layout\*.txt` 行号。
> 改动文件仅两个：`app/src/main/java/cn/olfact/app/ui/history/HistoryAdapter.kt`、`HistoryFragment.kt`。

### 1. 条目结构（已实现）

按 `HistoryListAdapter.onCreateViewHolder`（A:1181243-1181295，`item_history` = `noPicType`）
与 `onBindViewHolder`（A:1180751-1181242）还原，控件树与显隐条件：

| 控件 | 原版属性（L:item_history.txt） | olfact 落地 |
|---|---|---|
| 根 CardView | 8dp 圆角、`cardElevation=0`、`marginTop=6`、`marginStart/End=5`（L:4-11） | `HistoryAdapter.buildRow` 外层 `FrameLayout` + `uikit_bg_sheet_card`，`RecyclerView.LayoutParams` 同上 |
| `item_bg` | `background=ripple_white`，点击/长按目标（L:12-16；A:1181131-1181140） | `RelativeLayout`，`bind` 里在 `normalBg`/`selectedBg` 间切换 |
| `item_result_img_bg` | 80×110dp、8dp 圆角、上 10/下 8/左 10/右 5dp（L:17-33） | 同名占位 `FrameLayout`，恒 `GONE`（数据层缺 `picUrl`） |
| `item_reult_img` | 80×110、`centerCrop`、占位 `#FFF5F5F5`（L:27-33） | `ImageView` 同参数，占位色 `#FFF5F5F5` |
| 内容区 `title_bg` | `padding=5dp`、`toEndOf` 缩略图（L:34-39） | `RelativeLayout` padding 5dp；`syncContentAnchor()` 按缩略图显隐增删 `START_OF` 规则 |
| `item_ad_title` | 16.5sp `#FF222222`、单行、`ellipsize=end`、`marginBottom=5dp`（L:40-48） | 同；`params=="true"` 时走 `pinnedTitle()` 的 `SpannableString` + 前缀「‘‘置顶’’  」 |
| `item_video_card`+`item_video` | `below` 标题、`alignParentEnd`、8dp 圆角；文字「续播视频」、底 `#FFFF8A65`、白字、padding 3/5（L:49-67；A:1181083-1181125） | 同；`videoUrl` 非空才 `VISIBLE`，点击回调 `onVideoPlay` |
| `item_ad_url` | `below` 标题、`centerVertical`、`toStartOf` 角标、单行（L:68-76） | 同；文本经 `displayUrl()` |
| `item_status` | `visibility=gone`，未使用（L:77-85） | 保留同结构，恒 `GONE` |
| `item_history`（足迹） | 默认 `GONE`；`type=="视频链接"` 时「足迹：xxx / 足迹：无」（L:86-94；A:1181027-1181082） | 保留结构，`footprintOf()` 返回 null → 恒 `GONE` |

- **地址行文本**：原版 `clearUrl()`（A:1180403-1180512）依次做「`;` 切分取首段 → `UrlDetector.clearTag`（去 `x5Play://` 与 22 个 `#xxx#` 标记，A:268759-268813）→ `StringUtil.getDom`（`getRealUrl`→`getDom0`，取 host，A:551497-551595）→ 去掉 `www.`」。所以原版显示的是**域名**，不是完整 URL；olfact 用 `displayUrl/hostOf/clearTag` 等价还原（`HistoryAdapter` 私有方法）。
- **日期分组头**：`lambda$loadData$19`（A:2020306-2020459）用 `SimpleDateFormat("yyyy年M月d日 EEEE", Locale.CHINA)`；格式化结果等于今天时写「今天」，否则写绝对日期；**原版没有「昨天」**。本轮已把第一轮的「今天/昨天/绝对日期」改成「今天/绝对日期」。
- **缩略图/续播/足迹/置顶**：`HistoryEntry` 只有 `title/url/visitedAt`，`HistoryAdapter` 用四个集中取值点保留原版显隐分支：`picUrlOf()`、`videoUrlOf()`、`footprintOf()`、`isPinned()`（当前恒 null/false），补字段后只改这四处。

### 2. 长按菜单（已实现，顺序按反编译修正）

`HistoryListActivity$2.onLongClick`（A:1179170-1179287，源码行 588-606）→
`CustomCenterRecyclerViewPopup.withTitle("请选择操作").with(options, 2, listener)`。选项数组按代码顺序：

| 条件 | 选项（顺序） |
|---|---|
| `group != "小程序"`（A:1179236-1179239） | 加入书签、复制链接、复制标题、删除记录、批量删除 |
| `group == "小程序"`（A:1179204-1179234） | 置顶记录 / 取消置顶、复制标题、删除记录、批量删除 |

> 第一轮文档 §2.3 的选项表（小程序=批量删除/删除记录/复制标题；其他=置顶/加入书签/复制链接）**与代码不符**，以本表为准。

点击分支在 `HistoryListActivity$2$1.click`（A:1178430-1178848）：加入书签 → `BookmarkActivity`（extra `webs`=`title￥url`，A:1178772-1178782）；复制链接 → `ClipboardUtil.copyToClipboardForce(url)`；复制标题 → 复制 title；删除记录 → 无确认直接删（含小程序记忆）+ Toast「已删除该记录」（A:1178621-1178675）；批量删除 → 进入多选（A:1178528-1178559）。置顶/取消置顶走 `HistoryMemoryService.updateTop`（A:1178499-1178527 / 1178592-1178620）。

olfact 落地：`HistoryFragment.showItemMenu()` 用 `Dialogs.choose("请选择操作", ...)` 还原普通记录 5 项并全部接线（加入书签= `BookmarkStore.add`；复制=`ClipboardManager`；删除=`HistoryStore.removeConfirmed`+Toast「已删除该记录」；批量删除=进入多选）。`group=="小程序"` 分支依赖 `group`/`params` 字段，本轮隐藏。

### 3. 页头 32dp 图标（已实现）

- 布局 `L:activit_history.txt:43-50`：`ImageView` 32×32dp、padding 4dp、`src=drawable/all_home`、`centerVertical`、`toEndOf` 标题——位于标题右侧、搜索条 `toEndOf` 它（L:51-58），所以顺序是「标题 → 图标 → 搜索 → 删除」。
- 点击 `lambda$initView2$6`（A:2020202-2020244）：`XPopup.asAttachList(["一键续看模式"])` 锚定图标；选中后 `lambda$initView2$5`（A:2020127-2020200）弹确认框：正文「开启后点击小程序历史记录会直达播放、阅读、正文页面，全自动跳转，当前已开启/未开启」，按钮「开启/关闭」+「取消」；确认后 `lambda$initView2$3`（A:2020084-2020118）写 `PreferenceMgr` 的 `playLastMode`(1/0) 并 Toast「已开启/已关闭」。
- olfact 落地：`HistoryFragment` 用 `sheet.header.addIconAction(R.drawable.orig_all_home, ...)`（32dp/padding 4dp 样式）后移入 `header.inlineSlot`（标题之后、搜索之前，不改 core/uikit）；点击 → `AnchoredMenu.show(icon, ["一键续看模式"])` → `Dialogs.confirm`，状态写 `SharedPreferences("history_ui")` 的 `playLastMode`（与原版 key 一致）。
- **仍缺**：olfact 没有小程序历史数据源，`playLastMode` 目前不影响任何点击分支（原版由 `HistoryListActivity$2.onClick` 第 2 分支消费，A:1178951-1178981）。

### 4. 多选语义（已实现）

| 项 | 原版（证据） | olfact |
|---|---|---|
| 入口 | 仅长按菜单「批量删除」（A:1178528-1178559）：`isSelecting=true`、`isSelectingAll=false`、遍历 `rules` `setSelecting(true)`、`select_bg` VISIBLE；**不自动选中长按行** | `enterSelection()` 同语义 |
| 行点击 | `HistoryListActivity$2.onClick` 首分支：`isSelecting` 时切换 `selected` + `notifyItemChanged`，不跳转（A:1178899-1178925） | 同 |
| 选中行视觉 | `item_ad_bg` 背景换 `ripple_disabled_grey`（`#DFDFDF` 底 + `#DFDFDF` ripple，A:1181141-1181166；L:res/bC2.xml）；无勾选图标 | `selectedBg` 同色同圆角，无勾选图标 |
| 全选 | 取反式：`next=!isSelectingAll` 遍历 `rules` `setSelected(next)`，再翻转 `isSelectingAll`（A:2020247-2020284） | `selectAllVisible()` 同语义 |
| 反选 | 遍历 `rules` 逐行取反（A:2019981-2020006） | `invertSelection()` 同 |
| 删除 | 空选中 → Toast「待删除列表不能为空」；否则确认框**标题「温馨提示」**、正文**「确认删除所选 N 条内容？注意删除后无法恢复！」**；删完 Toast「已删除」，**无撤销**、不清 `select_bg`（A:2018520-2018586、2019691-2019714） | `deleteSelected()` 文案一致；删完刷新列表、清掉已删 url、**保持多选态**（与原版一致） |
| 完成 | 遍历 `rules` `setSelected(false)+setSelecting(false)`、`isSelectingAll=false`、`isSelecting=false`、`select_bg` GONE（A:2020017-2020058） | `exitSelection()` 同 |

### 5. 空态（已移除）

- 原版 `activit_history` 布局树没有空态节点（L:3-163），`item_empty` 是 0×0 占位且未被历史页引用；搜索/无数据时列表区域就是空白；「还没有历史记录」只在页头删除的 `adapter == null` 兜底里 Toast（A:2020554-2020568），不是空态视图。
- 本轮已移除 `HistoryFragment` 里的 `EmptyView`（图标+文案+按钮）与「没有匹配…」提示；无数据时 `render()` 提交空列表，页面不崩（列表空白）。

### 6. 附带对齐（按代码修正第一轮推断）

- **页头「删除」= 按时间范围清空**：`lambda$new$28`（A:2020554-2020605）`asBottomList` 标题「请选择删除时间范围」，选项顺序 **过去一小时 / 过去24小时 / 过去一周 / 所有时间**，选中直接 `deleteByTime(hours)`（A:2018617-2018693：阈值 `now - hours*3600*1000`，`hours<0` 为「所有时间」），**无二次确认**；完成后 Toast「已删除 N 条数据」（A:2019864-2019892）。本轮已改成这一口径（第一轮是「今天」+二次确认）。
- **列表容器**：原版 `refresh_layout` 背景 `#FFEEF2F5`、左右 padding 3dp、开启 overScroll 回弹（L:96-113）；本轮列表保持 `#EEF2F5`、padding 3dp、`OVER_SCROLL_IF_CONTENT_SCROLLS`。
- **日期分组头**：见 §1 末条。

### 7. 仍缺（数据层缺口，需另开任务）

| 缺口 | 原版字段/能力（`ViewHistory`，A:1022176-1022238） | 影响 |
|---|---|---|
| 缩略图 | `picUrl` + Glide（olfact 未引入图片加载器） | 80×110 缩略图恒 GONE；70×96 `item_history_pic` 变体（`picUrl` 以 http 开头时）不可达 |
| 续播角标 / 续播点击 | `videoUrl`、`lastClick` | `item_video_card` 恒 GONE；`onVideoPlay` 分支不可达 |
| 足迹行 | `type=="视频链接"` + `lastClick` | `item_history` 恒 GONE |
| 置顶 | `params=="true"`（`HistoryMemoryService.updateTop`） | 置顶排序、标题前缀、小程序组菜单项不可达；批量删除时「已置顶自动忽略」也不适用 |
| 小程序历史 | `group=="小程序"` + `HistoryMemoryService` + `playLastMode` 消费 | 分组 chips、小程序组菜单、一键续看模式开关的实际效果缺失 |
| 分组横条 | `group` 去重 + `ArticleListRuleGroupAdapter` | 页头与列表之间的 chips 横条未做 |
| 视频/外部下载分支 | `videoUrl` 的磁力/ed2k/FTP 判断、`PlayerChooser` | 点击条目只走 `WebUtil.goWeb` 等价分支 |

### 8. 与原版仍有偏差（已知）

1. **长按弹层外观**：原版是 XPopup `CustomCenterRecyclerViewPopup`（标题 20sp、行 16.5sp、可选图标），olfact 复用 `Dialogs.choose` 居中卡片（标题+行样式近似，非像素级）。
2. **加入书签**：原版跳 `BookmarkActivity` 并预填 `title￥url` 让用户选文件夹/编辑；olfact 直接 `BookmarkStore.add` + Toast（数据层无书签编辑页入口参数）。
3. **删除后的内存列表**：原版维护 `allRules/groupRules/rules` 三份列表并按对象移除；olfact 每次从 `HistoryStore.items` 重算分组，结果一致但实现不同。
4. **搜索**：原版同时匹配 `params` 里的 `"title":"..."` 值；olfact 只有 title/url 可匹配。
5. **返回键**：原版 `finish()`；olfact 覆盖层先退出多选再 `Nav.pop()`（沿用第一轮，未在本轮改动）。

### 9. 验证

- 编译：`.\gradlew.bat --offline :app:compileDebugKotlin` → **BUILD SUCCESSFUL**（2026-12-19 09:34，JDK 21 / Gradle 离线，独立 tmpdir `build/tmp-gradle-deep-history`）。
- 渲染：`.\gradlew.bat --offline :app:testDebugUnitTest --tests "cn.olfact.app.ui.sheet.PrimaryPagesRenderTest"` → **BUILD SUCCESSFUL**（52s），`app/build/preview/page-history.png` 123041 B；`app/build/preview/failures.txt` 无内容（全部页面渲染成功）。截图可见「标题 → 32dp 图标 → 内联搜索 → 删除」页头、「今天」分组头、白卡条目（标题 + 域名 + 卡片外边距）。
