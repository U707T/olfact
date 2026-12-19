# 一级菜单页复刻规格：书签页 / 收藏页（原版 6.82 取证）

> **角色**：只读规格提取（不改任何源码 / 测试 / 构建文件，唯一产出是本文件）。
> **原版基线**：嗅觉浏览器 6.82（`versionName 6.82` / `versionCode 2332`，包名 `com.hiker.youtoo`，业务包 `com.example.hikerview`），APK 取自
> `D:\Documents\deepseek-harness\default-workspace\.tools\tmp\parity_orig.apk`。
> **olfact 基线**：`main@2527025` + 工作树未提交改动（lead 的一级页外壳 `core/.../uikit/SheetPage.kt` 与 4 个 `uikit_bg_sheet_*.xml` 已在工作树，历史页已按外壳改完）。
> **证据等级**：`E1` = 反编译资源/layout/menu/drawable/DEX 常量直接可证；`E2` = 截图可证（本页 **无** 书签/收藏实机截图，见 §7）；`E3` = olfact 源码静态阅读；`E4` = 推断，已单列不确定项。
> **取证目录基准**：下文 `.audit/...` 路径相对工作区根 `D:\Documents\deepseek-harness\default-workspace`。

## 0. 取证方法与原始命令（可复跑）

| 用途 | 命令 / 产物 |
|---|---|
| 布局文本 | `.audit/olfact-parity-20261219/orig/res_layout/*.txt`（`aapt2 dump xmltree --file res/layout/<name>.xml`） |
| 菜单 | `aapt2 dump xmltree --file res/fI.xml <apk>` → `res/menu/bookmark_options`（8 项） |
| drawable XML | `aapt2 dump xmltree --file res/Mo1.xml / res/iO.xml / res/aF.xml / res/yY.xml / res/Ob.xml / res/sA.xml / res/UH.xml / res/Gn.xml / res/nB1.xml` |
| 资源表（id→名字→值） | `.audit/.../orig/resources.txt`（`aapt2 dump resources`） |
| 布局文案 | `.audit/.../orig/layout_texts.tsv` |
| 中文文案 | `.audit/.../orig/dex_cn_strings.txt`、`strings_zh.tsv` |
| **归属确认**（关键） | 解析 APK 的 `classes*.dex`，按 class_def 扫描方法体里的 `const` 常量与 `const-string/jumbo`，反查 `R$layout` / `R$id` / 字面量 → 确认「哪个类用哪个 layout、用哪些 id、显示哪些文案」。结论见下表的 E1 行 |

**归属确认结果（E1）**：这是本规格最关键的取证，避免把相邻页面（历史页）的布局错配给收藏页。

| 类 | inflate 的 layout | 关键 id / 字面量 |
|---|---|---|
| `ui/bookmark/BookmarkActivity` | `activity_bookmark` | `appBar, home_toolbar, home_recy, dirSepRecyclerView, search_edit, search_clear, select_bg, select_all, select_move, select_del, select_done, sort_ok_bg, sort_ok_btn`；菜单 `R.menu.bookmark_options`；字面量「我的书签」「还没有书签哦」 |
| `ui/bookmark/BookmarkAdapter` | `item_bookmark` | holder id `bg, item_reult_img_bg, item_reult_img, item_text_bg, textView, descView, item_border`；drawable `ic_bookmark_folder, ic_bookmark_url, ripple_white, ripple_disabled_grey`；字面量「个书签」 |
| `ui/bookmark/BookmarkDirAdapter` | `item_bookmark_bread`、`item_bookmark_bread_icon` | holder：`BookmarkBreadHolder` / `BookmarkBreadIconHolder` |
| `ui/bookmark/BookmarkFolderAdapter` | `item_bookmark_folder` | `item_bg, item_icon, item_title` |
| `ui/bookmark/BookmarkFolderPopup` | `pop_bookmark_folder` | `title, recyclerView` |
| `ui/bookmark/BookmarkEditPopup` | `pop_input_bookmark_add` | `title, edit_title, edit_url, edit_icon, group_edit_text, group_img_view, group_select, checkbox_shortcut, tv_cancel, tv_confirm` |
| `ui/setting/CollectionListActivity` | `activit_collection` | `ad_list_window, ad_list_bg, ad_list_add, ad_list_title_text, menu_icon, group_recycler_view, search_edit, search_clear, ad_list_recycler_view`；字面量「我的收藏」「清空」「确认要清空吗？」 |
| `ui/setting/CollectionListAdapter` | `item_history`、`item_history_pic` | `item_ad_bg, item_bg, item_result_img_bg, item_reult_img, title_bg, item_ad_title, item_ad_url, item_video_card, item_video, item_status, item_history` |

> 注：原版布局文件名有拼写错误（`activit_collection` 少一个 `y`），`res_layout` 目录沿用原文件名。

**和 lead 外壳的关系（按此对齐，不重新设计）**：`SheetPageView` 的 90dp 遮罩 / 16dp 顶圆角面板 / 1.2dp 灰边 / 44dp 页头 / 20sp 标题 / 66×28 动作按钮 / 36dp 搜索条 / 8dp 圆角卡片，逐项都能在原版 `activit_collection` + `item_history` 里找到同值来源（见 §2 的「来源」列）。也就是说：**外壳参数本身取证自收藏/历史面板页，书签页在原版是独立 Activity，olfact 侧统一收进同一外壳**——这是本轮唯一有意为之的结构性偏差，需要在验收里写明。

---

## 1. 书签页原版结构树

膨胀入口：`BookmarkActivity`（`HomeTheme`：`windowActionBar=false / windowNoTitle=true`，`AndroidManifest.xmltree.txt:161-164`）。
根布局 `activity_bookmark`（`.audit/.../res_layout/activity_bookmark.txt`）。

### 1.1 结构树

```
CoordinatorLayout  match × match  background=color/white #FFFFFFFF        (activity_bookmark.txt:3-6)
├ RecyclerView id=home_recy  match×match  fitsSystemWindows=true
│    app:layout_behavior=AppBarLayout.ScrollingViewBehavior                 (同:7-12)   ← 书签列表
├ CardView id=sort_ok_bg  44dp 高 / wrap 宽 / gravity=bottom|center_h /
│    marginBottom 15dp / cornerRadius 25dp / elevation 0 / visibility=gone  (同:13-21)   ← 「排序完成」提示
│  └ TextView id=sort_ok_btn  text=「排序完成」16sp #FF109D58(greenAction)
│       bg=gradient_black_ripple  padding 10dp  单行 居中                    (同:22-35)
├ LinearLayout id=select_bg  44dp 高 / match 宽 / gravity=bottom|center_h /
│    bg=shape_top_border(白底+0.8dp #EEEEEE 顶线) / visibility=gone         (同:36-42)   ← 多选底栏
│  ├ TextView id=select_all  「全选」 weight=1 16sp #FF222222 padding 10dp   (同:43-53)
│  ├ TextView id=select_move 「移动」                                        (同:54-64)
│  ├ TextView id=select_del  「删除」                                        (同:65-75)
│  └ TextView id=select_done 「完成」                                        (同:76-86)
└ AppBarLayout id=appBar  match 宽 / wrap 高 / minHeight 0 / elevation 0
     theme=AppBar_dark_theme / fitsSystemWindows=true                        (同:87-94)
  ├ Toolbar id=home_toolbar  match 宽 × 44dp(dimen toolbar_height)
  │    background=white / contentInsetStartWithNavigation=0
  │    layout_scrollFlags=0x5(SCROLL|EXIT_UNTIL_COLLAPSED)
  │    theme=style/Toolbar(文字黑) / popupTheme=ThemeOverlay.AppCompat.Light (同:95-103)
  │    → 标题「我的书签」(DEX 字面量) + 右上溢出菜单 menu/bookmark_options
  ├ CardView 搜索条  match 宽 × 36dp / cornerRadius 8dp / elevation 0
  │    marginStart 15dp / marginEnd 15dp / marginTop 10dp / marginBottom 10dp
  │    layout_scrollFlags=0x5                                              (同:104-113)
  │  ├ EditText id=search_edit 14sp textColor=#FF222222(black_666)
  │  │    hint=「搜索书签标题、链接」 hintColor=#FF888888(tabText2)
  │  │    bg=color/gray_rice #FFF5F5F5  paddingStart 12dp / paddingEnd 37dp
  │  │    textCursorDrawable=et_cursor(1.5dp 宽 #FF529ECC) 单行            (同:114-128)
  │  └ ImageView id=search_clear  32×32dp padding 4dp / marginEnd 5dp
  │       gravity=end|center_v / src=close_circle / visibility=invisible    (同:129-137)
  └ RecyclerView id=dirSepRecyclerView  match 宽 × wrap / marginStart·End 10dp  (同:138-143) ← 面包屑
```

### 1.2 顶部工具栏

- 高 **44dp**（`dimen/toolbar_height` = 44dp，`resources.txt` 0x7f0702a9），白底，无标题控件 → 标题由代码 `toolbar.setTitle("我的书签")`（E1 dex 字面量）。
- 右侧 **溢出菜单**（三点，`showAsAction=0/never` → 全部收进 overflow），`res/menu/bookmark_options`（`aapt2 dump xmltree res/fI.xml`，E1）：
  `新建书签` → `新建文件夹` → `排序方式` → `拖拽排序` → `书签导出` → `书签导入` → `秘密空间` → `失效检测`。
- 布局里 **没有返回箭头**，但 `contentInsetStartWithNavigation=0` 暗示曾考虑导航图标；E1 只能证明「无返回控件」，返回靠系统返回键（E4，见 §7 U2）。
- 滚动行为：Toolbar 与搜索条都带 `layout_scrollFlags=SCROLL|EXIT_UNTIL_COLLAPSED`，AppBar `minHeight=0` → 列表上滑时 **工具栏+搜索条整体收起**，面包屑行（无 scrollFlags）留在顶部。

### 1.3 书签 / 文件夹条目 `item_bookmark`

条目是 **平铺行（不是卡片）**，靠 0.8dp 分隔线切分（`.audit/.../res_layout/item_bookmark.txt`）：

```
RelativeLayout id=bg  match 宽 × wrap  无 XML 背景（adapter 按状态设 ripple_white / ripple_disabled_grey）(item_bookmark.txt:3-6)
├ CardView id=item_reult_img_bg  32×32dp / cornerRadius 16dp(正圆)
│    marginStart 15dp / marginEnd 10dp / marginTop·Bottom 10dp / centerVertical
│    cardBackgroundColor=#FFF5F5F5(gray_rice) / elevation 0                  (同:7-18)
│  └ ImageView id=item_reult_img  20×20dp / center（默认 fitCenter）        (同:19-23)
├ LinearLayout id=item_text_bg  纵向 / match 宽 × wrap
│    toEndOf=item_reult_img_bg / centerVertical / marginTop·Bottom 10dp / marginEnd 15dp (同:24-33)
│  ├ TextView id=textView   16.5sp / #FF333333(dark_edit) / maxLines 1 / ellipsize=end  (同:34-43)
│  └ TextView id=descView   12sp  / #FFA4A4A4(gray_text2) / maxLines 1 / ellipsize=end  (同:44-53)
└ View id=item_border  match 宽 × 0.8dp / #FFEEEEEE / alignParentBottom
     toEndOf=item_reult_img_bg / marginEnd 15dp                              (同:54-61)
```

- 行高推算：图标 32 + 上下 10 = **52dp**；文字列 16.5sp+12sp ≈ 39 + 上下 10 = **≈59dp** → 实现按 `minHeight≈52dp`、自然高约 **58–60dp**。**不是 64dp**（当前 ListRow 的 64dp 是偏差项）。
- 图标规则（E1 `BookmarkAdapter` 常量 + drawable）：文件夹 → `ic_bookmark_folder`；网址 → 站点 favicon（`scheme://host/favicon.ico` 推导，字面量 `://`、`/favicon.ico`）；取不到时 `ic_bookmark_url`。文件夹行的 `descView` 显示「N 个书签」（字面量「个书签」）。
- 选中态（E1 常量：drawable `ripple_disabled_grey` = ripple 色 #FFDFDFDF + 内容同色实心 `color/grey_black`）→ **多选选中行整行背景 #FFDFDFDF**，未选中为白（`ripple_white`）。

### 1.4 面包屑 `item_bookmark_bread` / `item_bookmark_bread_icon`

`.audit/.../res_layout/item_bookmark_bread.txt`、`item_bookmark_bread_icon.txt`（E1，两个 holder 一一对应）：

```
RelativeLayout wrap×wrap
├ TextView id=textView  16sp / #FF222222(black_666) / bg=ripple_trans
│    padding 5dp / maxLines 1 / ellipsize=end / centerVertical
└ (仅 _icon 版) ImageView 24×24dp / toEndOf=textView / centerVertical
     src=ic_arrow_right_gray（vector：#FF666666，strokeAlpha 0.346，24dp 箭头）
```

- 容器：`RecyclerView id=dirSepRecyclerView`，`wrap` 高、左右 10dp；横向滚动；首段为「根目录」（E1 字面量）。
- 语义：点第 N 段 → 回退到该层级；点文件夹行 → 追加一段并进入。

### 1.5 文件夹选择弹层 `pop_bookmark_folder` + `item_bookmark_folder`

`BookmarkFolderPopup`（E1 归属）——多选「移动」时选目标文件夹。

```
LinearLayout 纵向 / match×wrap / bg=bg_round_all_rice（全圆角 16dp，#FFF2F2F2） / paddingBottom 16dp
├ LinearLayout 横向
│  └ TextView id=title  20sp / #FF000000 / padding 10dp / weight 1 / 单行
│       XML 文案「文件夹」，运行时改为「选择目标文件夹」/「选择文件夹」
└ RecyclerView id=recyclerView  match × 0dp(weight 1) / paddingTop 10dp / paddingStart·End 5dp
```

条目 `item_bookmark_folder`（E1）：

```
CardView id=item_bg  match×wrap / marginBottom 10dp / marginStart·End 5dp
    cardBackgroundColor=white / cornerRadius 8dp / elevation 0
└ RelativeLayout match×wrap / minHeight 44dp
  ├ ImageView id=item_icon  20×20dp / scaleType=centerInside(6) / centerVertical
  │    marginStart 8dp / marginEnd 3dp
  └ TextView id=item_title  match 宽 × wrap / minHeight 32dp / maxLines 1
       color=#FF222222(blackText) / gravity=start|center_v / paddingStart·End 5dp
       toEndOf=item_icon / centerVertical
```

### 1.6 新建 / 编辑书签弹层 `pop_input_bookmark_add`（`BookmarkEditPopup`）

E1（`.audit/.../res_layout/pop_input_bookmark_add.txt`）：

```
LinearLayout 纵向 / match×wrap / bg=bg_round_all（全圆角 16dp 白）
├ TextView id=title  18sp / bold / #FF222222 / padding 15dp / 单行（「新增书签」/「编辑书签」）
├ EditText id=edit_title 16sp / #222222 / hint「请输入书签标题」#888888
│    marginTop 5dp / marginBottom 10dp / marginStart·End 5dp / maxHeight 80dp
├ EditText id=edit_url  16sp / hint「请输入网页地址」/ marginBottom 10dp
├ EditText id=edit_icon 16sp / hint「请输入图标地址」/ marginBottom 10dp
├ RelativeLayout 44dp / gravity=center / marginBottom 10dp / marginStart·End 5dp
│  ├ EditText id=group_edit_text 44dp 高 / enabled=false / clickable=false
│  │    hint「文件夹」/ inputType=0 / textIsSelectable=false
│  │    paddingStart 10dp / paddingEnd 54dp
│  └ ImageView id=group_img_view 44×44dp / alignParentEnd / src=ic_action_menu_drop_bar
├ CheckBox id=checkbox_shortcut 16sp / 「添加到主页」/ visibility=gone / marginBottom 10dp
├ View id=xpopup_divider  match 宽 × 0.5dp / #FFEEEEEE
└ LinearLayout 50dp / gravity=bottom|center_h
   ├ TextView id=tv_cancel  「取消」16sp #FF222222 / weight 1 / 居中
   ├ View  0.5dp 竖线 #FFEEEEEE
   └ TextView id=tv_confirm 「确认」16sp #FF222222 / weight 1 / 居中
```

> 另有 `view_dialog_bookmark_add`（hint「网站名称 / 网站地址 / 标签/分组」）用于浏览器「加书签」入口，与书签页内弹层不是同一套；本页复刻用 `pop_input_bookmark_add` 的字段结构。

### 1.7 多选底栏与排序提示

- 多选底栏（见 §1.1）：44dp、四项等分、16sp `#FF222222`、白底 + 0.8dp `#EEEEEE` 顶线（`shape_top_border` = layer-list：整块 `#EEEEEE` + 顶部偏移 0.8dp 的白色块，E1 `aapt2 dump res/iO.xml`）。
- 排序提示：44dp 高、`cornerRadius 25dp`、`marginBottom 15dp`、底部居中；文字 16sp `#FF109D58`；背景 `gradient_black_ripple` = ripple 色 `greenAction` + `gradient_black`（`angle=270`，`#F0E6F3E6` → `#09000000`，E1 `res/UH.xml`）→ 浅绿渐变胶囊。

### 1.8 空态

- **布局里没有空态 View**（E1：`activity_bookmark` 全树已列，无 empty 控件；`BookmarkAdapter` 只 inflate `item_bookmark`）。
- DEX 明确有字面量「**还没有书签哦**」，且只被 `BookmarkActivity` 引用（E1 const-string 反查）→ 空列表时以代码方式提示（Toast 或临时 TextView，实现形态未解码，E4 → §7 U1）。
- 因此 **原版空态是「一句灰字」，没有大图标、没有按钮**。

### 1.9 页面配色小结

| 元素 | 值 | 来源 |
|---|---|---|
| 页面底 | `#FFFFFFFF` (color/white) | `activity_bookmark.txt:4` + resources.txt 0x7f06033e |
| 搜索框底 | `#FFF5F5F5` (gray_rice) | 0x7f0600d2 |
| 搜索正文 / 提示 | `#FF222222` / `#FF888888` | 0x7f060030 / 0x7f060320 |
| 条目标题 / 副标题 | `#FF333333` / `#FFA4A4A4` | 0x7f06008f / 0x7f0600d9 |
| 图标容器 | `#FFF5F5F5` | 0x7f0600d2 |
| 分隔线 | `#FFEEEEEE`（0.8dp） | layout 硬编码 |
| 多选文字 | `#FF222222` | 0x7f060325 (color/text) |
| 排序提示文字 | `#FF109D58` (greenAction) | 0x7f0600db |
| 选中行 | `#FFDFDFDF` (grey_black) | 0x7f0600de |

---

## 2. 收藏页原版结构树

膨胀入口：`CollectionListActivity`（theme `TranslucentFullScreenTheme`，`AndroidManifest.xmltree.txt:256-259`）。这是 **面板页（sheet 页）**，也是 lead 外壳的原型。

### 2.1 结构树（`activit_collection`，`.audit/.../res_layout/activit_collection.txt`）

```
RelativeLayout id=ad_list_window  match×match
    background=color/transparent #00000000
    contentDescription=「背景，点击返回上一级」            (activit_collection.txt:3-8)  ← 遮罩/点击返回
└ LinearLayout id=ad_list_bg  纵向 / match×match / marginTop 90dp
     background=shape_top_border_radius（顶部 1.2dp 灰渐变边 + 16dp 顶部圆角白面板）
     paddingTop 15dp / paddingBottom 10dp / paddingStart·End 5dp   (同:9-19)          ← 白色面板
  ├ RelativeLayout  44dp 高                                                    (同:20-22) ← 页头
  │  ├ Button id=ad_list_add  66×28dp / alignParentEnd / marginEnd 10dp / centerVertical
  │  │    background=button_layer（白底 + 8dp 圆角 + 1dp #FFF2F2F2 描边）/ text「清空」  (同:23-31)
  │  ├ TextView id=ad_list_title_text  20sp / #FF333333(black_third) / marginStart 5dp
  │  │    centerVertical / 单行 / XML 文案「历史记录」，运行时「我的收藏」        (同:32-43)
  │  └ ImageView id=menu_icon  32×32dp / padding 4dp / toEndOf=标题 /
  │       centerVertical / marginEnd 5dp / src=all_home(PNG)                   (同:44-52)
  ├ RecyclerView id=group_recycler_view  match 宽 × 44dp / paddingStart·End 5dp  (同:53-58) ← 分组行
  ├ CardView 搜索条  match 宽 × 36dp / cornerRadius 8dp / elevation 0
  │    marginTop 5dp / marginBottom 5dp / marginStart·End 5dp                  (同:59-68)
  │  ├ EditText id=search_edit  14sp / #FF222222 / hint「搜索标题、链接」#FF888888
  │  │    bg=#FFF5F5F5 / paddingStart 12dp / paddingEnd 37dp / 单行             (同:69-83)
  │  └ ImageView id=search_clear 32×32dp / gravity=end|center_v / padding 4dp
  │       marginEnd 5dp / src=close_circle / visibility=invisible / desc「清空」  (同:84-93)
  └ RecyclerView id=ad_list_recycler_view  match×match                         (同:94-97) ← 列表
```

**与外壳的差异（要写进实现注意）**：收藏页的 **分组行在搜索条之上**（页头 → 44dp 分组行 → 36dp 搜索条 → 列表）；lead 外壳是 页头 → 搜索条 → body。落地时把分组行放进 `body` 顶部（不随列表滚动），或让 `SheetPageView` 支持 body 内 header，二者都可，但要保证视觉顺序仍是「分组在上、搜索在下」。书签页则是 页头 → 搜索条 → 面包屑（与外壳顺序一致）。

### 2.2 面板与边框（drawable 取值，E1）

| 部件 | 实现 | 值 |
|---|---|---|
| 面板背景 `shape_top_border_radius` (`res/Mo1.xml`) | layer-list：底层 `shape_corners_top_grey` 铺满，上层 `shape_corners_top` 下移 `top=1.2dp` | 灰边层 = `shape_corners_top_grey`(`res/Ob.xml`)：gradient `startColor #1F000000` → `endColor #FF99999999`，`angle 0`；白色层 = `shape_corners_top`(`res/sA.xml`)：solid `#FFFFFFFF`，`topLeftRadius/topRightRadius 16dp` |
| 顶部动作按钮 `button_layer` (`res/aF.xml`) | shape | corners 8dp / stroke 1dp `#FFF2F2F2` / solid `#FFFFFFFF` |
| 搜索条/卡片底 `gray_rice` | color | `#FFF5F5F5`（**注意：不是 #F2F2F2**；历史页搜索条才是 `gray_rice_deep #FFF2F2F2`） |
| 遮罩 | `TranslucentFullScreenTheme` 的 `android:windowBackground=@color/half_transparent`（`resources.txt` 0x7f0600df = `#80000000`）+ 根布局 `background=transparent`（E1） | **原版 = `#80000000`（50% 黑）**；lead 外壳定为 `#66000000`（40% 黑）→ 已知偏差，见 §7 U9 |
| 页头按钮文字色 | Button 未设 `textColor` → 继承主题（E1 未设，实际值需真机确认 → E4） | 实现用 `#FF222222` 与标题一致，安全 |

### 2.3 条目规格：**列表，不是网格**

E1 归属：`CollectionListAdapter` inflate `item_history`（无缩略图）与 `item_history_pic`（有缩略图）两种，`RecyclerView` 单列（`match×match`，`LinearLayoutManager` 推断自单列满宽卡片）。

```
item_history（无图版，.audit/.../res_layout/item_history.txt）
CardView id=item_ad_bg  match×wrap / marginTop 6dp / marginStart·End 5dp / radius 8dp / elevation 0  (:3-11)
└ RelativeLayout id=item_bg  match×wrap / background=ripple_white                                    (:12-16)
  ├ CardView id=item_result_img_bg  wrap×wrap / marginTop 10dp / bottom 8dp / start 10dp / end 5dp
  │    cornerRadius 8dp / elevation 0                                                                (:17-26)
  │  └ ImageView id=item_reult_img  80×110dp / scaleType=centerCrop / background=ripple_white        (:27-33)
  └ RelativeLayout id=title_bg  match 宽 × wrap / padding 5dp / toEndOf=图片                          (:34-39)
    ├ TextView id=item_ad_title  16.5sp / #FF222222(blackText) / maxLines 1 / marginBottom 5dp        (:40-48)
    ├ CardView id=item_video_card  wrap×wrap / below=标题 / alignParentEnd / radius 8dp               (:49-56)
    │  └ TextView id=item_video  paddingTop·Bottom 3dp / paddingStart·End 5dp / maxLines 1（类型标签）(:57-67)
    ├ TextView id=item_ad_url  match 宽×wrap / below=标题 / toStartOf=标签 / centerVertical / 1 行    (:68-76)
    ├ TextView id=item_status  visibility=gone（预留）                                                (:77-85)
    └ TextView id=item_history visibility=gone（预留）                                                (:86-94)

item_history_pic（有图版，.audit/.../res_layout/item_history_pic.txt）
CardView 缩略图容器 marginTop 8dp / bottom 8dp / start 8dp / end 5dp；ImageView 70×96dp centerCrop   (:17-33)
文本容器 minHeight 96dp / alignTop=图片 / padding 5dp；标签卡 item_video_card 默认 gone              (:34-41,75-83)
```

**图片比例**：`80×110` ≈ 1 : 1.375（≈8:11）；`70×96` ≈ 1 : 1.371（≈3:4.11）。统一按 **竖版约 3:4、`centerCrop`** 落地。
**标题行数**：标题 **1 行**（`maxLines=1`，尾部省略）；第二行网址 1 行；右侧类型标签 1 行。
**类型标签**（E1 `CollectionListAdapter` 字面量 + 颜色常量）：`二级列表` / `二级详情` / `续播视频`；可用色取自 `gray_rice / greenAction / little_green / redColor / white`（具体色-类型映射未解码 → E4）。
**条目间距**：上 6dp、左右 5dp（卡与卡之间视觉间距 6dp，无下边距 → 相邻卡之间仍为 6dp）。

### 2.4 收藏页空态

- 原版 **没有空态布局**，也没有「还没有收藏」类字面量（E1：DEX 中文串里书签/历史/下载/插件都有空态文案，收藏没有）→ 空列表就是白面板 + 空白列表。
- 落地建议：显示 `EmptyView` 但 `showIcon(false)`、文案「还没有收藏」（复用 olfact 现有文案），不与原版冲突（原版为空白，属可接受的弱差异，验收按「不出现大图标/大按钮」把控）。

---

## 3. 原版交互（E1 文案/枚举 + E3 代码阅读）

### 3.1 书签页

| 交互 | 行为细节（文案为 E1 原始字面量） |
|---|---|
| 进入 | 主菜单「书签」格 / 首页「书签」快捷入口 / 首页统计卡「收藏书签」→ 打开 `BookmarkActivity`，标题「我的书签」 |
| 返回 | 系统返回键（页内无返回控件，E4）；若在文件夹内返回上一层由面包屑/系统返回处理 |
| 新建书签 | 溢出菜单「新建书签」→ `pop_input_bookmark_add`（标题/网址/图标地址/文件夹/添加到主页/取消·确认），成功提示「保存成功」；校验「请输入完整信息」 |
| 新建文件夹 | 菜单「新建文件夹」→ 输入名称；校验「请输入文件夹名，不能为空」「文件夹名称不能包含/字符」「还没有文件夹，先新建一个吧」 |
| 编辑 | 条目「编辑书签」→ 同一弹层回填；备注文案「编辑完保存后请手动忽略错误，否则删除全部时依然会删掉该书签」 |
| 进入文件夹 | 点文件夹行 → 面包屑追加一段（`item_bookmark_bread_icon`），列表刷新为该 `folder` 内容 |
| 返回上级 | 点面包屑任一段（首段「根目录」）→ 回到该层 |
| 多选 | 长按条目进入批量态：选中行底色 `#FFDFDFDF`，底部出现 44dp「全选 / 移动 / 删除 / 完成」；已在批量态时「批量操作中，不支持此操作」 |
| 移动 | 批量态「移动」→ `pop_bookmark_folder`「选择目标文件夹」→ 移动；空列表提示「待移动列表不能为空」；异常「含有不可移动的文件夹」「当前文件夹不支持移动」 |
| 删除 | 批量态「删除」→「确认删除所选内容？注意删除后无法恢复！」→「删除成功」/「已删除」；单条「删除书签」；另有「删除全部」→「是否删除全部书签？注意删除后无法恢复，请谨慎使用！」→「成功删除全部书签！」 |
| 排序 | 菜单「排序方式」→ 5 档：`DEFAULT / NAME / NAME_REVERSE / TIME / TIME_REVERSE`（E1 `SortMode` 枚举）；提示「当前排序方式为…」，完成后底部「排序完成」浅绿胶囊 |
| 拖拽排序 | 菜单「拖拽排序」→ 长按拖拽（「长按拖拽排序哦」），需手动保存（「已保存排序结果」）；未保存退出提示「正在排序中，建议先保存再退出页面，是否立即退出该页面？」「正在排序中，请先保存哦」 |
| 导出 | 「书签导出」→ 生成 `share-bookmarks.html`，可「复制分享 / 转存」，提示「导出成功，请选择操作，点击转存会保存到Download目录…」 |
| 导入 | 「书签导入」→ 选择文件，提示「成功导入 N 条书签」「文件内容为空，或者格式有误」 |
| 失效检测 | 「失效检测」→「点击确定按钮后软件会开始校验所有书签链接，列出已失效的书签地址」「校验中，请稍候」→「已失效书签(长按可批量删除)」「无失效书签」，可「忽略错误」 |
| 秘密空间 | 「秘密空间 / 加入秘密空间 / 移出秘密空间」— olfact 已明确裁剪，不复刻 |

### 3.2 收藏页

| 交互 | 行为细节（E1 原始字面量） |
|---|---|
| 进入 / 返回 | 面板页；点遮罩（`contentDescription=「背景，点击返回上一级」`）或系统返回 → 回上一级 |
| 清空 | 页头「清空」→「温馨提示 / 确认要清空吗？」→「确认」→ 清空全部（「已删除」） |
| 搜索 | 36dp 搜索条，hint「搜索标题、链接」，实时过滤标题/链接 |
| 分组 | 44dp 分组行横向滚动，含「全部 / 网页浏览 / 二级列表 / 二级详情…」；点分组切换过滤 |
| 分组长按 | 「请选择操作」→「重命名分组」/「清除该分组所有内容」→「确认删除整个分组所有内容？」；校验「请输入分组，不能为空」「还没有分组信息哦，请稍候再试」 |
| 条目点击 | 按类型打开：`网页浏览`（打开网页）/ `二级详情` / `续播视频`（续播）/ `二级列表` |
| 条目长按 | 「请选择操作」菜单：`分享链接` / `复制标题` / `删除该收藏` / `重命名标题` / `快速搜标题`（「标题为空，无法搜索」「请输入标题，不能为空」） |
| 改分组 | 不支持：「当前收藏不支持修改分组，请用书签保存网址实现分组」（收藏无 `folder` 概念） |
| 排序 | 布局/代码均未见排序入口 → 收藏按时间倒序（推断，E4） |

---

## 4. 当前实现差异清单

现状：书签页 = `BookmarksFragment`（`fragment_entry_list` + `PageHeader` + `ListRow`）；收藏页 = `FavoritesFragment`（同模板，**且当前无任何入口，是死代码**）。

### 4.1 结构

| # | 原版 | olfact 现状 | 证据 |
|---|---|---|---|
| S1 | 书签=独立全屏 Activity（白底，无遮罩）；收藏=面板页（90dp 遮罩 + 16dp 圆角面板） | 两者都是全屏 `fragment_entry_list`，无遮罩/无面板/无进入动画 | `app/src/main/java/cn/olfact/app/ui/bookmark/BookmarksFragment.kt:16`、`app/src/main/java/cn/olfact/app/ui/player/FavoritesFragment.kt:16`、`app/src/main/res/layout/fragment_entry_list.xml:2-35` |
| S2 | 页头 44dp；标题 20sp `#222222`；右侧 66×28 描边按钮 + 溢出菜单 | `PageHeader`：返回箭头 24dp + 24sp 粗体标题 + 上下 16/28dp padding + 44dp 动作图标 | `core/src/main/java/cn/olfact/core/uikit/PageHeader.kt:26-56,73-78` |
| S3 | 常驻搜索条 36dp（书签上下 10dp / 左右 15dp；收藏四周 5dp） | 书签搜索是「点图标 → 弹 `Dialogs.input` 对话框」；收藏 **完全没有搜索** | `BookmarksFragment.kt:28-33`、`FavoritesFragment.kt:21-60` |
| S4 | 书签有面包屑行（16sp/5dp padding/24dp 箭头）；收藏有 44dp 分组行 | 两者都没有面包屑/分组行 | `BookmarksFragment.kt:22-44`、`FavoritesFragment.kt:21-60` |
| S5 | 书签页无 actionBar（`select_bg` + 排序提示） | 无多选底栏、无排序提示 | `activity_bookmark.txt:36-86`（原版）vs `BookmarksFragment.kt` 全文 |
| S6 | 溢出菜单 8 项（新建书签/新建文件夹/排序方式/拖拽排序/导出/导入/秘密空间/失效检测） | 只有两个图标动作：新增书签、搜索 | `BookmarksFragment.kt:27-33` |
| S7 | 收藏页可达（播放页「收藏」→ 我的收藏） | `FavoritesFragment` 全仓无 `Nav.*` 调用 → **不可达** | 全仓 grep 只有 `PlayerFragment.kt:371` 的「收藏」写入动作，无列表入口 |

### 4.2 尺寸

| # | 元素 | 原版 | olfact | 证据 |
|---|---|---|---|---|
| D1 | 条目外形 | 书签=平铺行（无卡/无圆角/0.8dp 分隔线）；收藏=8dp 圆角白卡 | `ListRow` 无卡片背景，靠 `InsetDivider` 1dp 线 | `core/src/main/java/cn/olfact/core/uikit/ListRow.kt:55-72`、`core/src/main/java/cn/olfact/core/uikit/InsetDivider.kt:20-46` |
| D2 | 行高 | 书签 ≈52dp（图标 32+上下 10），自然高 ≈58dp | `minimumHeight = 64dp` | `ListRow.kt:58` |
| D3 | 行内边距 | 书签 左 15dp / 右 15dp，图标与文字间 10dp | 左右 16dp、上下 10dp、图标 22dp + marginEnd 14dp | `ListRow.kt:25,59` |
| D4 | 图标 | 32dp 正圆容器（16dp 圆角，`#F5F5F5`）+ 20dp 图标 | 22dp 图标、无容器 | `ListRow.kt:23-27`、`BookmarkAdapter.kt:29` |
| D5 | 列表外边距 | 收藏 左右 5dp / 上 6dp；书签行内 15dp | RecyclerView padding 16dp | `fragment_entry_list.xml:24-27` |
| D6 | 分隔线 | 0.8dp `#EEEEEE`，从图标右侧起、右留 15dp | 1dp，左缩进 52dp、右到边 | `InsetDivider.kt:23-24,40` |
| D7 | 搜索条 | 36dp / 8dp 圆角 | 无（用对话框代替） | 同上 S3 |
| D8 | 收藏条目 | 卡片 8dp 圆角 + 缩略图 80×110dp（centerCrop）+ 类型标签卡 | 纯 `ListRow`（22dp 图标 + 标题 + 网址） | `app/src/main/java/cn/olfact/app/ui/player/FavoritesAdapter.kt:25-38` |
| D9 | 收藏行删除 | 长按弹操作菜单 | 长按直弹确认框 | `FavoritesAdapter.kt:34-37`、`FavoritesFragment.kt:62-74` |

### 4.3 颜色

| # | 元素 | 原版 | olfact | 证据 |
|---|---|---|---|---|
| C1 | 页面底 | 白 `#FFFFFFFF`（书签）；收藏=白面板 | `page_bg` = `#FFF2F2F2` | `fragment_entry_list.xml:5`、`core/src/main/res/values/uikit_colors.xml:7` |
| C2 | 搜索条底 | `#FFF5F5F5`（gray_rice，书签/收藏都是） | 外壳 `uikit_sheet_search` = `#FFF2F2F2`（取自历史页 gray_rice_deep） | `uikit_colors.xml:50`、`res_layout/activit_collection.txt:75` |
| C3 | 条目标题 | 书签 16.5sp `#FF333333`；收藏 16.5sp `#FF222222` | 16sp `#FF212121`（`uikit_text_row` / `uikit_text_primary`） | `ListRow.kt:28-33`、`core/src/main/res/values/uikit_colors.xml:12`、`core/src/main/res/values/uikit_dimens.xml` `uikit_text_row=16sp` |
| C4 | 条目副标题 | 书签 12sp `#FFA4A4A4`；收藏网址 13sp 灰 | 13sp `#FF616161`（`uikit_text_secondary`） | `ListRow.kt:34-40` |
| C5 | 选中行 | `#FFDFDFDF` 整行 | 无多选 | `BookmarkAdapter` drawable `ripple_disabled_grey` |
| C6 | 页头标题 | 20sp `#FF222222` | 24sp bold `#FF212121` | `PageHeader.kt:49-56` |
| C7 | 排序提示 | 浅绿渐变 `#F0E6F3E6→#09000000` + 字色 `#FF109D58` | 无 | `res/UH.xml` + `activity_bookmark.txt:23-24` |

### 4.4 交互

| # | 原版 | olfact 现状 | 证据 |
|---|---|---|---|
| I1 | 新建/编辑书签（弹层四字段 + 文件夹 + 添加到主页） | 只有「新增书签」：一个 URL 输入框，标题=URL，folder 固定「默认」 | `BookmarksFragment.kt:27,46-52` |
| I2 | 文件夹 + 面包屑 + 新建文件夹 + 移动 | `BookmarkStore` 有 `folder` 字段但 UI 完全不用 | `app/src/main/java/cn/olfact/app/data/BookmarkStore.kt:10,50`、`BookmarksFragment.kt:71-74` |
| I3 | 多选（全选/移动/删除/完成） | 无；删除=行尾垃圾桶图标 + 确认框 + Snackbar 撤销 | `BookmarkAdapter.kt:30-38,51`、`BookmarksFragment.kt:54-66` |
| I4 | 5 档排序 + 拖拽排序 + 导出/导入/失效检测 | 无排序，按存储顺序（新增插入头部） | `BookmarkStore.kt:52`、`BookmarksFragment.kt:71-74` |
| I5 | 收藏：清空 / 搜索 / 分组 / 长按菜单（分享/复制标题/删除/重命名/快速搜标题）/ 续播 | 只有「取消收藏」（长按确认框 + Snackbar 撤销）；无搜索/清空/分组 | `FavoritesFragment.kt:62-74` |
| I6 | 收藏为「影剧/网页收藏」，标题可重命名、有来源页与续播 | olfact 收藏是播放页的**音视频直链**（`title/url/sourcePage/mediaType/mimeType`） | `app/src/main/java/cn/olfact/app/data/FavoriteStore.kt:20-28` |
| I7 | 打开方式：面板页以 `add` 叠在上一层（底层页面仍可见） | 书签 `Nav.push`（replace，底层被销毁）；收藏无入口；历史页已改 `pushOverlay`/`toggleOverlay` | `app/src/main/java/cn/olfact/app/menu/MainMenuSheet.kt:87`（书签仍 `toggle`）vs `:88`（历史已 `toggleOverlay`）、`app/src/main/java/cn/olfact/app/ui/HomeFragment.kt:352`（书签 `push`）vs `:362`（历史 `pushOverlay`）、`app/src/main/java/cn/olfact/app/nav/Nav.kt:84,114` |

---

## 5. 复刻方案

**总原则**：只动 UI 层与资源；**数据层（`BookmarkStore` / `FavoriteStore` / 备份格式 / JSON key / 字段）一律不动**。凡原版交互需要数据层新增能力（编辑、移动、排序持久化、分组）的，本轮 **不实现该动作** 或降级为只读展示，并把「需要数据层」的项记在 §7，交给 lead 决定是否另开一次数据层改动。

### 5.1 统一外壳（复用 lead 已写的，不改）

| 复用件 | 位置 | 用在本页 |
|---|---|---|
| `SheetPageView`（遮罩/面板/页头/搜索/body/底栏/进入动画/90dp 换算） | `core/src/main/java/cn/olfact/core/uikit/SheetPage.kt:41-178` | 两页都用 |
| `SheetPageHeader.addTextAction`（66×28 / 8dp / 1dp `#F2F2F2`） | 同上 `:224-244` | 书签=「⋮」菜单或文字动作；收藏=「清空」 |
| `SheetPageHeader.addIconAction`（32dp 图标动作） | 同上 `:247-263` | 书签右上「新建」/「排序」 |
| `SheetSearchBar`（36dp/8dp/14sp/#888） | 同上 `:285-365` | 两页搜索条 |
| `SheetActionBar`（44dp 四等分 16sp） | 同上 `:371-398` | 书签多选底栏「全选/移动/删除/完成」 |
| `sheetCard()` + `applySheetCardMargins()`（8dp 白卡 / 5dp 外边距 / 6dp 间距） | 同上 `:403-427` | 书签行可选用；收藏条目必用 |
| `uikit_bg_sheet_edge/card/button/search`、`uikit_sheet_*` 4 色 | `core/src/main/res/drawable/uikit_bg_sheet_*.xml`、`uikit_colors.xml:44-52` | 全部复用 |
| `EmptyView` | `core/src/main/java/cn/olfact/core/uikit/EmptyView.kt:17-80` | 空态（`showIcon(false)`） |
| `Nav.pushOverlay / toggleOverlay` | `app/src/main/java/cn/olfact/app/nav/Nav.kt:84,114` | 两页入口 |

**外壳对齐表（验收用，均来自 §1/§2 取证）**

| 外壳参数 | 原版来源 | 本页取值 |
|---|---|---|
| 遮罩 90dp + 点击返回 | 面板 `marginTop 90dp` + `contentDescription「背景，点击返回上一级」`；遮罩色来自主题 `windowBackground=color/half_transparent=#80000000` | 保持 lead 方案；色值差见 U9：外壳 `#66000000` vs 原版 `#80000000` |
| 面板 16dp 顶圆角 + 1.2dp 灰边 | `shape_top_border_radius`（`res/Mo1.xml`） | 保持 |
| 页头 44dp / 标题 20sp / 动作按钮 66×28 / 8dp / 1dp `#F2F2F2` | `ad_list_title_text`(20sp `#333333`) + `button_layer` | 保持；标题色原版 `#333333`、外壳 `uikit_sheet_title #222222`（1 级灰差，接受或按页覆盖） |
| 搜索 36dp / 8dp 圆角 / 14sp / hint `#888888` | 书签/收藏搜索条 | 保持；**底色本页改 `#FFF5F5F5`**（见 5.3） |
| 卡片 8dp 圆角 / 左右 5dp / 间距 6dp | `item_history`（`marginTop 6dp / start·end 5dp / radius 8dp`） | 保持 |

### 5.2 书签页改动点

**文件清单**

| 文件 | 动作 | 关键改动 |
|---|---|---|
| `app/src/main/java/cn/olfact/app/ui/bookmark/BookmarksFragment.kt` | 重写 | 从 `Fragment(R.layout.fragment_entry_list)` 改为 `onCreateView` 自建 `SheetPageView`（照抄 `HistoryFragment.kt:49-119` 的骨架）；`header.title="我的书签"`；`addTextAction("新建")` 或 `addIconAction`；`search.visibility=VISIBLE`、`hint="搜索书签标题、链接"`、`setCornerRadiusDp(8)`、**搜索条外边距覆盖为 上下 10dp / 左右 15dp**；`body` 放「面包屑条 + RecyclerView」；`actionBar.setActions(listOf("全选","移动","删除","完成"))`；`onBack` 先退多选再 `Nav.pop()`；`onViewCreated` 注册 `OnBackPressedCallback`（同 `HistoryFragment.kt:121-137`） |
| `app/src/main/java/cn/olfact/app/ui/bookmark/BookmarkAdapter.kt` | 重写 | 两种 viewType：`Folder`（`ic_bookmark_folder` + 「N 个书签」）/ `Bookmark`（favicon + 标题 + 网址）；行结构按 §1.3 手写（`RelativeLayout`：32dp 圆形图标容器 + 文字列 + 0.8dp 分隔线）；`selecting` 状态 + 选中行 `#FFDFDFDF`；`onLongClick` 进入多选 |
| `app/src/main/java/cn/olfact/app/ui/bookmark/BookmarkBreadcrumb.kt`（新增） | 新增 | 横向 `RecyclerView` + 面包屑 adapter；item = `item_bookmark_bread` 规格（16sp `#222222` / padding 5dp）与 `_icon` 变体（24dp 箭头 `#666666` 34.6%） |
| `app/src/main/java/cn/olfact/app/menu/MainMenuSheet.kt:87` | 改 1 行 | `Nav.toggle(BookmarksFragment())` → `Nav.toggleOverlay(BookmarksFragment())`（与 `:88` 历史页一致） |
| `app/src/main/java/cn/olfact/app/ui/HomeFragment.kt:352` | 改 1 行 | `Nav.push(BookmarksFragment())` → `Nav.pushOverlay(...)`（与 `:362` 一致）；`:661` 统计卡入口同改 |
| `core/src/main/res/values/uikit_colors.xml` | 可选新增 1 色 | `uikit_sheet_search_soft = #FFF5F5F5`（书签/收藏用）；**不改** `uikit_sheet_search #F2F2F2`（历史页在用） |
| `core/src/main/java/cn/olfact/core/uikit/SheetPage.kt` | 可选新增 1 方法 | `SheetSearchBar.setBackgroundColorRes / setMargins`（书签需要 15/10dp 外边距、收藏需要 `#F5F5F5`）——若不想动共享外壳，就在页面里 `(search.layoutParams as LinearLayout.LayoutParams).apply{...}` + 自建 `GradientDrawable` 覆盖（`HistoryFragment.kt:62` 已有改高的先例） |

**数据层边界（现有 API 足够的部分）**：打开条目、搜索过滤、按 `folder` 字符串过滤/进入文件夹、删除（`BookmarkStore.remove`）、撤销（`BookmarkStore.restore`）、新建（`BookmarkStore.add(ctx,title,url,folder)`）。
**需要数据层改动的动作 → 本轮不做**：编辑（无 `update`）、移动文件夹（无 `setFolder`）、新建空文件夹（无 folders 表）、排序持久化（无 order 字段）、导入导出/失效检测/秘密空间（裁剪或另轮）。

### 5.3 收藏页改动点

**文件清单**

| 文件 | 动作 | 关键改动 |
|---|---|---|
| `app/src/main/java/cn/olfact/app/ui/player/FavoritesFragment.kt` | 重写（并建议迁包到 `app/.../ui/favorite/`） | `SheetPageView` 骨架；`title="我的收藏"`；`addTextAction("清空")`（→ 确认框 → 逐条 `FavoriteStore.remove`）；`search` 36dp，`hint="搜索标题、链接"`，**外边距 5dp / 底色 `#F5F5F5`**；`body` = 「分组行占位 + RecyclerView」；分组行本轮**隐藏**（数据层无分组，见边界） |
| `app/src/main/java/cn/olfact/app/ui/player/FavoritesAdapter.kt` | 重写 | 按 `item_history` 规格：`sheetCard()` + `applySheetCardMargins`；标题 16.5sp `#222222` 单行；第二行 `sourcePage`/`url` 13sp `#888888` 单行；右侧类型标签卡（8dp 圆角，文案用 `mediaType` 映射 HLS/MP4/AUDIO → 「流媒体/视频/音频」，色 `greenAction`/`gray_rice`）；`selecting` 预留 |
| `app/src/main/java/cn/olfact/app/ui/player/PlayerFragment.kt` | 小改 | 「收藏」动作旁边（或播放页更多菜单）增加「我的收藏」入口 → `Nav.pushOverlay(FavoritesFragment())`，否则页面不可达 |
| 资源 | 复用 | 不新增 layout XML；全部代码构建（与历史页一致的做法） |

**数据层边界**：只能 `FavoriteStore.items`（含 `title/url/at/sourcePage/mediaType/mimeType`）+ `remove` + `restore`。**不做**：清空 API（用循环 `remove` 实现，不改 store）、分组、重命名标题、修改分组、续播（`PlaybackQueue` 只在打开时用现有实现）。

### 5.4 落地顺序建议

1. 抽 2 个可复用件到 `core/uikit`（不改既有签名）：`SheetPageView.insertAboveBody(view)`（收藏页把分组行插到搜索条与 body 之间）、`SheetSearchBar` 支持「底色 + 外边距」覆盖。
2. 书签页改造 + 面包屑（可用 `folder=""` 与「根目录」列表，先不做新建文件夹/移动）。
3. 收藏页改造 + 播放页入口。
4. 入口从 `push/toggle` 切到 `pushOverlay/toggleOverlay`（3 处，见 5.2）。

---

## 6. 验收点（可量化）

**外壳/几何**
1. 面板顶边距屏幕顶 **90dp ± 1dp**（含状态栏口径，`SheetPageView.resolvePanelTop` 已按窗口坐标换算）；面板顶部圆角 **16dp**；顶部灰边 **1.2dp**。
2. 遮罩色：原版取证为 `#80000000`（`theme windowBackground=color/half_transparent`）；olfact 外壳为 `#66000000`。**二者择一并写进实现注释**；点击遮罩 1 次即返回上一级；系统返回键行为一致。
3. 页头高 **44dp**；标题 **20sp `#FF222222`**；右侧动作按钮 **66×28dp**、圆角 **8dp**、描边 **1dp `#FFF2F2F2`**、文字 14sp。

**书签页**
4. 搜索条高 **36dp**、圆角 **8dp**、hint **14sp `#FF888888`**；外边距：上/下 **10dp**、左/右 **15dp**；底色 **`#FFF5F5F5`**；清除图标 **32dp**，右侧 5dp，空输入时 `INVISIBLE/GONE`。
5. 条目：图标容器 **32×32dp、圆角 16dp、底色 `#FFF5F5F5`、左 15dp、右 10dp、上下 10dp**；标题 **16.5sp `#FF333333` 单行 ellipsize END**；副标题 **12sp `#FFA4A4A4` 单行**；分隔线 **0.8dp `#FFEEEEEE`**，起点 = 图标右边缘、右留 15dp；行高落在 **52–60dp**。
6. 面包屑：文字 **16sp `#FF222222`、padding 5dp**；箭头 **24dp、`#FF666666`、alpha≈0.35**；点第 2 段后列表只显示第 2 层内容，点第 1 段「根目录」回全量。
7. 多选：长按任一条进入；底栏高 **44dp**、四项等宽、文字 **16sp `#FF222222`**、白底 + **0.8dp `#FFEEEEEE`** 顶线；选中行背景 **`#FFDFDFDF`**；「完成」退出且清空选中。
8. 「删除」→ 确认框 → 选中项消失且 `BookmarkStore.items` 条数减少对应数量；空态（`showIcon(false)`）显示「还没有书签」，无大图标、无按钮。
9. 搜索输入「zzz」→ 列表空 + 无结果文案；清空输入 → 恢复全量。

**收藏页**
10. 页头「清空」→ 确认框（「确认要清空吗？」语义）→ `FavoriteStore.items` 为空、列表空态可见；「取消」不清空。
11. 条目：卡片 **8dp 圆角**、**左右 5dp、上 6dp** 外边距；标题 **16.5sp `#FF222222` 单行**；第二行 1 行；右侧标签卡 8dp 圆角。
12. 搜索框与书签页同规格，但外边距 **四周 5dp**、底色 **`#FFF5F5F5`**、hint「搜索标题、链接」。
13. 从播放页可进入「我的收藏」，系统返回回到播放页（覆盖式返回栈，底层页面未被销毁）。

**工程**
14. `git diff` 只含本页 UI/资源/入口文件；`BookmarkStore.kt`、`FavoriteStore.kt`、`AppBackup.kt`、JSON key 无改动。
15. 不新增 layout XML（与历史页一致，代码构建）；新增资源只限 `core` 的 1 个颜色/1 个方法（可选）。
16. 列表 200 条（可用脚本灌数据）滚动无卡顿、无 ANR；旋转屏幕后不崩溃（多选态允许重置但需清空选中集合）。

---

## 7. 不确定项

| # | 不确定点 | 为什么不确定 | 建议验证 |
|---|---|---|---|
| U1 | 书签页空态的实际呈现（Toast？列表内 TextView？居中？字号/颜色？） | 布局无空态控件，只有 DEX 字面量「还没有书签哦」 | 真机（原版 6.82）清空书签后截图 |
| U2 | 书签页是否有返回箭头 / 标题字号字重 | 布局无返回控件、代码无导航图标 drawable 引用；`contentInsetStartWithNavigation=0` 只是暗示；标题字号由 Toolbar style 决定（`style/Toolbar` 未定义 titleTextAppearance） | 真机截图 + `aapt2 dump resources` 查 `Theme.AppTheme` 的 `actionBarSize/titleTextStyle` |
| U3 | 收藏页页头 32dp 图标（`id/menu_icon`，`drawable/all_home`）的作用 | 只有 PNG，代码里无文案/无明确分支 | 反编译 `CollectionListActivity` 方法体（jadx）或真机点按 |
| U4 | 收藏条目类型标签的颜色映射（`gray_rice/greenAction/little_green/redColor/white`）与文案对应（二级列表/二级详情/续播视频） | 只能证明 Adapter 引用这些色与字面量，映射在未解码的方法体里 | jadx 反编译 `CollectionListAdapter` |
| U5 | 书签选中行是否整行 `#FFDFDFDF`（`ripple_disabled_grey` 作为背景） | 形如「ripple 色 = 内容色」的 drawable 通常只做按压反馈；是否常驻取决于代码 | 真机长按/勾选截图 |
| U6 | 「排序完成」提示的触发位置、停留时长、是否可点击 | 只有布局与字面量 | 真机排序一次看动画/时长 |
| U7 | 收藏页分组行 item 布局（是 `item_tab` 还是代码自建 chip） | `group_recycler_view` 的 adapter 未在类清单中定位到独立 layout 常量 | jadx 反编译 `CollectionListActivity` 初始化段 |
| U8 | 收藏页「二级列表 / 二级详情 / 网页浏览」的确切语义（收藏类型？来源分组？） | 只有字面量，无枚举 | jadx + 真机 |
| U9 | 遮罩色取 `#80000000`（原版）还是 `#66000000`（当前外壳） | **已取证**：`TranslucentFullScreenTheme` 的 `windowBackground=@color/half_transparent=#80000000`；属设计取舍而非信息缺失 | 由 lead 定；若严格对齐改 `uikit_sheet_scrim` 为 `#80000000`（历史页会一起变） |
| U10 | 书签条目点击涟漪的具体色/范围 | `ripple_white` 内容白 + ripple `grey_black #DFDFDF`；是否为整行 | 真机按压截图 |
| U11 | 收藏页是否有排序能力 | 布局/代码未见到排序入口 | 真机溢出菜单/长按查看 |
| U12 | Toolbar 溢出菜单图标颜色（AppBar `AppBar_dark_theme` 是深色 overlay，Toolbar 自己又套 Light overlay） | 两处 theme 叠加，最终 colorControlNormal 取决于合并顺序 | 真机截图 |

## 第二轮深度落地

> **最终状态见 [README](README.md)「收口审查中修掉的真实问题」及最终源码。** 下文是第二轮施工记录：
> 之后书签失效检测改为仅 404/410 可确认删除，补 HTML 实体解码、文件夹时间排序、原位撤销与取消处理；
> 收藏补齐搜索/复制地址/队列 Referer/搜索框状态与返回已有浏览器；非空媒体 URL 即使 MIME 未知也保留「续播视频」入口。下文旧差异表以最终源码为准。

> 本轮角色：实现者（只改 `app/src/main/java/cn/olfact/app/ui/bookmark/**`，不碰 `BookmarkStore`/`FavoriteStore`/`Nav.kt`/`Menu*`/`HomeFragment`/`core/uikit`/测试）。
> 取证方式：`dexdump -d` 文本按 class_def 逐方法读（`.audit/olfact-parity-20261219/dex/classes2.txt`），
> 布局/菜单取 `orig/res_menu/bookmark_options.txt` 与 `orig/res_layout/*.txt`。以下事实均为 E1（方法体字节码 + const-string）。

### 1. 本轮改动的文件

| 文件 | 动作 | 内容 |
|---|---|---|
| `app/src/main/java/cn/olfact/app/ui/bookmark/BookmarksFragment.kt` | 重写 | 溢出菜单 6 项、5 档排序 + 持久化、拖拽排序 + 「排序完成」胶囊、面包屑、多选三项、导入/导出/失效检测、条目/文件夹长按菜单 |
| `app/src/main/java/cn/olfact/app/ui/bookmark/BookmarkAdapter.kt` | 重写 | 两种行模型（`BookmarkNode.Folder/Entry`）、多选/排序态、拖拽换位、长按分发 |
| `app/src/main/java/cn/olfact/app/ui/bookmark/BookmarkRow.kt` | 扩展 | 文件夹行（`ic_folder` + 「N个书签」）、书签行（favicon 回退图标）共用 `item_bookmark` 结构 |
| `app/src/main/java/cn/olfact/app/ui/bookmark/BookmarkBreadcrumb.kt` | 新增 | 横向面包屑：16sp `#222222` / padding 5dp / 24dp 箭头（#666666、alpha≈0.346） |

### 2. 反编译确认的关键事实（E1）

| 项 | 结论 | 证据 |
|---|---|---|
| 溢出菜单顺序 | `新建书签`→`新建文件夹`→`排序方式`→`拖拽排序`→`书签导出`→`书签导入`→`秘密空间`→`失效检测`；8 项全部 `showAsAction=0`（never） | `orig/res_menu/bookmark_options.txt`；`BookmarkActivity.onCreateOptionsMenu` inflate `R.menu.bookmark_options` |
| 菜单动作映射 | `onOptionsItemSelected` 的 sparse-switch 分别调 `addBookmark` / `showSortModeSelect` / `sortRules`(拖拽) / `exportRuleToHtml` / `importRuleFromHtml` / 秘密空间 / `checkBookmarks`；`isSelecting` 时排序类动作提示「批量操作中，不支持此操作」 | `BookmarkActivity.onOptionsItemSelected`（classes2.txt:6558 起） |
| 排序枚举 | `SortMode` 5 档且名称与 code 明确：`DEFAULT 0=默认排序`、`NAME 1=按名称排序`、`NAME_REVERSE 2=按名称倒序`、`TIME 3=按时间排序`、`TIME_REVERSE 4=按时间倒序` | `SortMode.<clinit>`（classes2.txt:235587 起），`const-string/jumbo` 字面量 |
| 排序持久化 | `PreferenceMgr.getInt(ctx, "sortMode", 0)`；排序选择后 Toast「已设置为」+名称，然后 `sortBookmarks(list/showList)+notifyDataSetChanged` | `showSortModeSelect` / `lambda$sortModeSelect$42` |
| 排序比较器 | 名称/时间 4 档都 **先文件夹后书签**；名称：`PinyinUtil.getPinyin(title).toLowerCase()` 比较，相等时比 `getId()`；时间：直接比 `getId()`（TIME 升序 / TIME_REVERSE 降序） | `lambda$sortBookmarks$43..46`；`sortBookmarks(Context,List)` 的 switch |
| 拖拽排序 | `sortRules()`：`sortMode!=0` → Toast「当前排序方式为…，不支持拖拽排序」；`isSelecting` → 「批量操作中，不支持此操作」；否则 `sort_ok_bg` 可见 + `isSorting=true` + Toast「长按拖拽排序哦」。`saveRulesPosOrder()` 把 `showList` 逐行写 orderMap（书签 key=url，文件夹 key=`dir:标题`），存 DB key `bookmark_order`，提示「已保存排序结果」 | `sortRules` / `saveRulesPosOrder` / `loadOrderMapValue`（DB key `bookmark_order`） |
| 面包屑 | `groupSelected` 是 `A/B/C` 路径串；根层 `title="我的书签"`、首段固定 `根目录(path="")`；进入文件夹后 `setTitle(最后一段)`；非末段 `isWithSep=1`（`item_bookmark_bread_icon`，末尾 24dp 箭头），末段 `isWithSep=0`；`updateDirList` 末尾 `scrollToPosition(size-1)` | `updateDirList(ZZ)`（classes2.txt:3611 起）、`BookmarkDirAdapter.getItemViewType` 返回 `isWithSep` |
| 返回键 | `isSelecting` → 触发「完成」；`isSorting` → Toast「正在排序中，请先保存哦」；`groupSelected` 非空 → 砍掉最后一段并刷新列表/标题；否则 `super.onBackPressed` | `BookmarkActivity.onBackPressed` |
| 多选底栏 | 布局四项「全选/移动/删除/完成」，44dp 四等分；「全选」是 `setSelected(!isSelectingAll)` 的取反式全选；「完成」清空全部 `selected/selecting` 并隐藏 `select_bg` | `activity_bookmark.xml` + `lambda$initView$2` / `lambda$initView$5` |
| 批量删除 | 空集合 Toast「待删除列表不能为空」；确认框「温馨提示 / 确认删除所选内容？注意删除后无法恢复！」；`batchDelete` 过滤 `!isDir` | `batchDelete()`（classes2.txt:1302 起） |
| 条目长按菜单 | 普通书签（url 非空且非 `file://`）8 项：`后台打开 / 新窗口打开 / 编辑书签 / 拖拽排序 / 删除书签 / 加到主页 / 分享文件 / 批量操作`；`file://`/空 url 另有一组含「添加到 / 复制分享 / 加入(移出)秘密空间」 | `chooseLongClickOption`（classes2.txt:1639 起）数组顺序 |
| 文件夹长按菜单 | `重命名文件夹 / 移动文件夹 / 删除文件夹 / 添加到主页 / 批量操作` | `manageGroup`（classes2.txt:3132 起） |
| 条目渲染 | 文件夹行：`ic_bookmark_folder` + `descView = getChildSize() + "个书签"`；书签行：favicon（`scheme://host/favicon.ico`，回退 `ic_bookmark_url`）+ `StringUtil.getDom(url)`；选中行背景 `ripple_disabled_grey`(#DFDFDF)，未选中 `ripple_white` | `BookmarkAdapter.onBindViewHolder` / `updateImg` |
| 失效检测 | 确认框「温馨提示 / 点击确定按钮后软件会开始校验所有书签链接，列出已失效的书签地址」；校验中「校验中，请稍候」；结果弹层标题「已失效书签(长按可批量删除)」；无失效「无失效书签」 | `checkBookmarks` / `showBrokenBookmarks` |
| 导入 / 导出 | 导出 `share-bookmarks.html`，成功提示「导出成功，请选择操作…」；导入 `ACTION_GET_CONTENT`+`text/html`+`OPENABLE`，结果「成功导入 N 条书签」/「文件内容为空，或者格式有误」 | `exportRuleToHtml` / `importRuleFromHtml` / `onActivityResult` |

### 3. 最终形态

**溢出菜单（⋮ 锚定浮层，顺序=原版去掉隐藏项后的相对顺序）**
`新建书签 / 排序方式 / 拖拽排序 / 书签导出 / 书签导入 / 失效检测`

**排序**：`默认排序 / 按名称排序 / 按名称倒序 / 按时间排序 / 按时间倒序`；
存 `bookmark_ui` SharedPreferences 的 `sortMode`（与原版 Preferences key 一致）。
名称排序用 `Collator(Locale.CHINA)` 近似原版 `PinyinUtil`（中文本就按拼音序）；
时间排序用 `Bookmark.id`（olfact 的 id 单调递增，与 createdAt 同序）。文件夹行在所有模式都排在书签前。
拖拽排序：默认排序下进入；`ItemTouchHelper` 长按拖动，底部「排序完成」浅绿渐变胶囊（44dp/25dp/16sp #109D58/bottom 15dp）
保存 `bookmark_order`（JSON：`url` 或 `dir:路径` → 顺序号）。

**面包屑**：首段「根目录」，进入文件夹追加一级；点任意一段回退；页头标题同步为当前文件夹名；
返回键先退多选 → 再按「排序中提示」→ 再退上一级 → 最后关页面。

**多选底栏**：`全选 / 删除 / 完成` 三项（原版「移动」需要 `setFolder`，数据层没有 → **隐藏而不是改名**）；
「全选」取反式；选中行整行 #DFDFDF；批量删除文案照抄原版。

**条目长按**：`拖拽排序 / 删除书签 / 分享文件 / 批量操作`；
**文件夹长按**：`删除文件夹 / 批量操作`（删除会连带子树内全部书签，文案照抄）。

### 4. 明确落地 / 仍缺

**已落地**
- 溢出菜单 6/8 项（新建书签、排序方式、拖拽排序、书签导出、书签导入、失效检测）；
- 5 档排序 + 选择持久化 + 刷新；拖拽排序 + orderMap 持久化；
- 面包屑（根目录聚合 + 点击进入/回退 + 标题同步 + 进入层级持久化 `bookmarkSelectedGroup`）；
- 多选（全选/删除/完成、确认文案、选中底色）；条目/文件夹长按菜单；
- 文件夹聚合行（`ic_folder` + 「N个书签」）与书签行（favicon 回退图标）；
- 导入（Chrome/原版 HTML，解析 H3 层级后走既有 `BookmarkStore.importAll`）、
  导出（内存拼 HTML → cache 文件 → FileProvider 分享）、失效检测（HTTP GET 5s 超时只读探测 → 二次确认后删除）。

**仍缺（全部因数据层/口径，已在 UI 隐藏，不显示伪入口）**
1. **新建文件夹**：`BookmarkStore` 无文件夹表，无法保存空文件夹 → 隐藏。
2. **秘密空间**：原版 `privacy://` 体系，项目已明确裁剪 → 隐藏。
3. **移动（多选底栏第四项）**、**移动文件夹**：无 `setFolder`/`update` API → 多选栏隐藏「移动」，文件夹菜单隐藏「移动文件夹」。
4. **编辑书签 / 重命名文件夹**：无 `update` API（改写 title/folder 属于数据层）→ 长按菜单隐藏。
5. **后台打开 / 新窗口打开**：本 App 单窗口浏览器，无对应入口 → 隐藏。
6. **加到主页 / 添加到主页**：olfact 无桌面快捷方式服务 → 隐藏。
7. **添加到主页/桌面、分享文件**：原版「分享文件」走 `ShareUtil`，此处实现为系统分享文本（URL），不是文件分享。
8. **失效检测弹层**：原版是 `CustomBottomRecyclerViewPopup`（可长按批量删）；本轮用确认框列出前 10 条 + 「删除失效」，语义一致、交互形态简化。
9. **新建书签弹层**：原版四字段（标题/网址/图标/文件夹 + 添加到主页）；本轮保留「网址 → 当前文件夹」，标题沿用网址（无编辑 API/图标字段）。

### 5. 验收 / 构建

- 编译：`.\gradlew.bat --offline :app:compileDebugKotlin` → **BUILD SUCCESSFUL**（唯一 tmpdir：`olfact\build\tmp-gradle-deep-bookmark`）。
- 本地 Robolectric `PrimaryPagesRenderTest` 的 bookmarks 页截图作为渲染冒烟（本轮结果见提交说明；该测试只截图不断言，未改测试文件）。
- 破坏性检查：`git diff` 只含 `ui/bookmark/**` 与本文件；`BookmarkStore.kt`、JSON key、`core/uikit/**`、`Nav.kt`、`Menu*`、`HomeFragment.kt` 无改动。

---

## 第二轮深度落地（收藏）

> **最终状态见 [README](README.md)「收口审查中修掉的真实问题」及最终源码。** 下文是第二轮施工记录；
> 之后补齐了返回已有浏览器、整行开启来源后的搜索/复制/队列和菜单细节，并列出了仍缺的数据字段。

> **角色**：实现者。只改 `app/src/main/java/cn/olfact/app/ui/player/FavoritesFragment.kt`、`FavoritesAdapter.kt`、`FavoriteRowView.kt`；数据层 / `core/uikit/**` / `Nav.kt` / `Menu*` / `HomeFragment.kt` / 测试未改。
> **取证**（E1，全部为 `dexdump -d` 方法体 + 布局/resources 直证）：`classes2.dex`
> `ui/setting/CollectionListActivity`（`initView2` / `initData` / `loadData` / `updateGroups` /
> `updateGroupRules` / `updateGroupClick` / `lambda$new$8`）、`CollectionListActivity$1..$4`、
> `CollectionListAdapter`（`getItemViewType` / `onBindViewHolder` / `onCreateViewHolder` / `RuleHolder.<init>`）。

### 1. 反编译确认的关键事实 → 落地

**条目绑定**（`CollectionListAdapter.onBindViewHolder`；holder 的 8 个 id 已用 `RuleHolder.<init>` 的 `findViewById` 常量逐一对上）

| 项 | 原版 | 本轮落地 |
|---|---|---|
| viewType | `getPicUrl()` 为空或不以 `http` 开头 → `noPicType=1` inflate `item_history`(0x7f0d00c0)；否则 `picType=2` inflate `item_history_pic`(0x7f0d00c1, 70×96dp) | olfact `Favorite` 无封面字段 → 只有无图形态 |
| 缩略图 | 无图时 `item_result_img_bg`(0x7f0a035e) `setVisibility(GONE)`：**原版没封面就完全不画缩略图** | 已删除第一轮自造的 80×110 占位块，不渲染任何缩略图 |
| 标题 | `getMTitle()` → `item_ad_title`(0x7f0a0345)：16.5sp `blackText #FF222222`、maxLines 1、ellipsize END、marginBottom 5dp | 一致 |
| 第二行 | `getCUrl()`：`length>150` 先 `substring(0,150)`；`MITitle=="二级列表"` 时前缀「规则标题 \| 」。`item_ad_url`(0x7f0a0346) 布局**未设 textSize/textColor** → 主题默认 14sp + `text_color_primary #FF212121`，单行 | 显示 `sourcePage`（回落媒体地址），14sp `#FF212121`；第一轮的 13sp `#888888` 是自造 |
| 右侧标签 | `item_video_card`(0x7f0a0368)+`item_video`(0x7f0a0367)，CardView 8dp 圆角：`二级列表` → `lastClick.split("@@")[0]`（空则「二级详情」），底 `little_green #F0E6F3E6` + 字 `greenAction #FF109D58`；否则 `videoUrl` 非空 → 「续播视频」，底 `redColor #FFFF8A65` + 字 `white`；`videoUrl` 空 → 标签 GONE | 用 `mediaType/mimeType` 等价 `videoUrl`：媒体收藏 → 「续播视频」橙底白字（8dp 圆角、14sp、padding 3/5dp）；其它无标签。第一轮「流媒体/视频/音频/网页」四文案已删 |
| 按压态 | `item_bg` = `drawable/ripple_white`（内容白 + ripple `grey_black #FFDFDFDF`），外套 CardView 8dp/elevation 0 | 8dp 白卡 + `#FFDFDFDF` 涟漪（RippleDrawable mask 同圆角） |
| 列表 | `initData`：`GridLayoutManager(context,1)`；`ad_list_recycler_view` **无 background**（白面板透出） | `LinearLayoutManager` 单列、列表透明；改正第一轮铺的 `uikit_sheet_list_bg #EEF2F5` |

**点击与长按**（`CollectionListActivity$2`）

- 整行 `onClick`：`MITitle=="二级列表"` → `FilmListActivity`（title/picUrl/data/fromHistory）；
  **其它类型 `WebUtil.goWeb(cUrl)` 后 `finish()`**。`WebUtil.goWeb` 方法体（classes2.dex）=
  「关掉夹在中间的 Activity（非 `WebViewActivity`）+ `EventBus.post(OnUrlChangeEvent(url))`」，
  即**让当前浏览页跳转到来源页并收起面板**（不是新开标签，也不是播放）。
  落地：有 `sourcePage` → 先 `Nav.pop()` 再 `Nav.openBrowser(sourcePage, reuseCurrent = true)`；
  早期收藏没记来源页时回落为播放（原版 cUrl 必存在，无此分支）。
- 标签 `item_video_card.onClick` → `onVideoPlay` → `WebUtil.goWebFromHistoryVideo(cUrl, mTitle, videoUrl)`（续播）。
  落地：标签点击 → `PlayerFragment`（整份收藏作播放队列）。
- 长按 `onLongClick` → XPopup `asCenterList("请选择操作")`，数组顺序固定：
  `快速搜标题 / 重命名标题 / 重命名分组 / 分享链接 / 复制标题 / 删除该收藏`。
  - 重命名标题：`asInputConfirm`（回填当前标题、校验「请输入标题，不能为空」，空值 toast「不能为空」）→ `setMTitle+save`，无成功 toast。落地：`Dialogs.inputValidated`；`FavoriteStore` 无 update，用「remove + restore(原 id/at)」等价实现，排序不变。
  - 分享链接：**实际是 `ClipboardUtil.copyToClipboardForce(cUrl)`，即复制链接**（不是系统分享）。落地：复制 `sourcePage ?: url`。
  - 复制标题：`copyToClipboard(mTitle)`。落地：复制 title。
  - 删除该收藏：直接从 `rules`/`allRules`/`groupRules` 移除 + `delete()` + toast「已删除」，**无确认框、无撤销**。落地：直接删 + toast，删除第一轮的确认框 + Snackbar 撤销。
  - 未落地：重命名分组（`MITitle=="网页浏览"` 时原版也只 toast「当前收藏不支持修改分组，请用书签保存网址实现分组」）、快速搜标题（原版拼 `hiker://search?...&s=<title>` 走 `RouteBlocker.isRoute`，olfact 无该路由）。

**页头**（`CollectionListActivity.initView2`）

- 标题 `ad_list_title_text.setText("我的收藏")`；右上 `ad_list_add` 是 66×28dp Button，文案「清空」→
  `PromptDialog`「温馨提示」/「确认要清空吗？」/「确认」→ `deleteAll` + 重置分组，**无成功 toast**。
  落地：`SheetPageHeader.addTextAction("清空")` + 同文案确认框（`Dialogs.confirm`，positive「确认」）。
- 布局里的 `menu_icon`（`all_home` PNG，32dp）在代码中**从未被引用** → 原版没有排序 / 多选 / 其它溢出入口，不加。
- 搜索：`search_edit` 36dp/8dp、四周 5dp、底色 `gray_rice #FFF5F5F5`、hint「搜索标题、链接」；
  `TextWatcher` 过滤「标题 contains」或「cUrl contains」。落地一致（外壳搜索条覆盖底色/边距）。

**多选**：`activit_collection` 里没有 `select_bg`/`select_*`，`CollectionListAdapter` 也没有选中态字段
（`select_*` 属于书签页 `activity_bookmark`）→ **原版收藏页不支持多选**，本页保持「长按菜单删除」，不加底栏。

**空态**：布局全树无空态 View，DEX 中文串里也没有「还没有收藏」类字面量 → 原版为空即白面板 + 空白列表；
本轮已移除第一轮自造的 `EmptyView`。

**分组行**：`updateGroups` 恒插入「全部」「网页浏览」再拼各 `getGroup()`，`group_recycler_view` 44dp 横向
`ArticleListRuleGroupAdapter` + `MySnapHelper`，点选走 `updateGroupClick`，`网页浏览` 组额外过滤
`二级列表`。**本轮未实现**：`FavoriteStore` 没有 `group` 字段，而本轮约束禁止改数据层，
不伪造分组数据（记为数据层缺口，不做假 tab）。

### 2. 落地 / 仍缺

**已落地**：无图条目（标题 16.5sp/单行、第二行 14sp 来源页、续播标签橙底白字、8dp 白卡 + #DFDFDF 涟漪、
6/5dp 外边距）；整行点击开来源页并关面板；标签点击续播；长按 4/6 项菜单（重命名标题/分享链接/复制标题/删除）；
页头「我的收藏 + 清空（温馨提示/确认要清空吗？/确认）」；36dp 搜索过滤（标题 + 链接）；无多选、无空态。

**仍缺（全部因数据层/路由不在这 3 个文件的能力内）**：
1. 分组行 + 分组筛选（`FavoriteStore` 无 `group`）；
2. 重命名分组（同上，且原版对「网页浏览」本来也只 toast 不支持）；
3. 快速搜标题（无 `hiker://search` 规则搜索路由）；
4. 「二级列表 / 二级详情」形态（`ViewCollection.mITitle/params/lastClick/picUrl` 与 `FilmListActivity` 在 olfact 无对应物）；
5. 有封面形态（`Favorite` 无封面字段 → 缩略图恒定 GONE，与「无封面」原版一致）。

### 3. 验收 / 构建

- 编译（唯一 tmpdir `olfact\build\tmp-gradle-deep-fav`）：`.\gradlew.bat --offline :app:compileDebugKotlin` → **BUILD SUCCESSFUL**。
- 渲染冒烟：`.\gradlew.bat --offline :app:testDebugUnitTest --tests cn.olfact.app.ui.sheet.PrimaryPagesRenderTest`
  → BUILD SUCCESSFUL，`app/build/preview/page-favorites.png` 出图（3 张卡：标题/来源地址/「续播视频」橙标签、
  页头「我的收藏 + 清空」、36dp 搜索条），`failures.txt` 未生成（该测试只截图不断言，未改测试文件）。
- 改动面：`git diff --stat` 只含上述 3 个 `ui/player/Favorites*` / `FavoriteRowView.kt` 与本文件；数据层、
  JSON key、`core/uikit/**`、`Nav.kt`、`Menu*`、`HomeFragment.kt`、`PlayerFragment.kt` 无改动。
