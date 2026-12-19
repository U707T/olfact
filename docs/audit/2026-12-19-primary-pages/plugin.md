# 网页插件页面（原版 `activit_js_list`）逐项复刻规格

> **任务**：一级菜单页面 UI 复刻 · 网页插件（脚本列表）页前期规格提取（只读分析，未改任何源码/测试/构建文件）。
> **原版基线**：嗅觉浏览器 6.82（`com.hiker.youtoo`，业务包 `com.example.hikerview`），APK 见 `..\.tools\tmp\parity_orig.apk`。
> **当前实现基线**：`olfact` 工作树（2026-12-19 08:30 读取）。此时 lead 正在实现一级页共享外壳，`git status` 显示
> `?? core/src/main/java/cn/olfact/core/uikit/SheetPage.kt`、`M core/src/main/res/values/uikit_colors.xml`、
> `M app/.../nav/Nav.kt`、`M app/.../menu/MainMenuSheet.kt`、`M app/.../ui/HomeFragment.kt`、`M app/.../ui/history/*` 等；
> `ScriptFragment.kt` 尚未改动。本文第 3 节行号按这份工作树文件计。
> **证据等级**：`E1` = aapt2 / `resources.txt` 资源表直接可证；`E3` = 原版 DEX 字节码静态反编译（dexdump 读 `JSListActivity` /
> `JSListAdapter` 等类的方法、常量、调用序列，可复核）；`E4` = 推断 / 需真机或截图确认。
> **关联规格**：共享外壳（遮罩/面板/页头/搜索条/条目卡片）的通用差异已在 [history.md](history.md) §3 记录；
> 本篇只写与插件页不同或新增的部分，避免重复。

---

## 0. 证据与口径

| 证据 | 位置 | 说明 |
|---|---|---|
| 布局文本 dump | `.audit\olfact-parity-20261219\orig\res_layout\*.txt` | aapt2 `xmltree`；`E:` 视图、`A:` 属性；dp/sp 原值 |
| 资源表 | `...\orig\resources.txt` | `resource 0x7f0dxxxx layout/xxx` 下一行 `(file) res/xx.xml`；`0x7f06xxxx color` 下一行是 ARGB |
| drawable 细节 | 本篇用 `aapt2 dump xmltree --file res/xx.xml <apk>` 现场 dump | 见 §0.2、附录 C |
| 图标像素 | 从 APK 取 `res/L3.png`（`all_home`）、`res/PH.png`（`close_circle`）取样 | 见 §1 |
| 原版类/方法 | `classes2.dex` 反编译 | `JSListActivity`、`JSListAdapter`、`JSListActivity$1/$2/$2$1/$2$1$1`、`CustomRecyclerViewPopup`、`CustomRecyclerViewAdapter`、`UserScriptOptions*` |
| 中文文案 | DEX 常量（`const-string`）+ `...\orig\dex_cn_strings.txt` / `layout_texts.tsv` | 交叉验证菜单项/Toast/弹层标题 |

### 0.1 布局资源 → APK 文件

| layout | APK 文件 | 用途 |
|---|---|---|
| `activit_js_list` | `res/fR.xml` | 网页插件页面本体（面板页） |
| `item_js_rect_radius` | `res/eB.xml` | **本页列表条目**（`JSListAdapter.onCreateViewHolder` 实际 inflate） |
| `pop_xiu_tan_result` | `res/0v.xml` | 长按条目「请选择操作」底部弹层的外壳（`CustomRecyclerViewPopup.getImplLayoutId`） |
| `item_rect_radius` | `res/0T.xml` | 上述弹层的 chip 行（`CustomRecyclerViewAdapter` center=true/rippleWhite=false 分支） |
| `pop_js_update` | `res/7O.xml` | 「脚本插件更新」弹层（检查脚本更新结果） |
| `_xpopup_attach_impl_list` | `res/dQ.xml` | `asAttachList`（插件库 / 检查脚本更新）所用库内布局 |
| `shape_top_border_radius` | `res/Mo1.xml` | 白色面板（16dp 顶部圆角 + 1.2dp 顶边） |
| `button_layer` | `res/aF.xml` | 页头「新增 / 插件库」按钮背景 |
| `ripple_white` / `ripple_disabled_grey` | `res/2Z.xml` / `res/bC2.xml` | 条目启用 / 停用底色（内层 `btn_bg` 运行时切换） |
| `shape_corners_top_grey` / `shape_corners_top` | `res/Ob.xml` / `res/sA.xml` | 面板顶边两层（渐变+白底） |
| `all_home` / `close_circle` | `res/L3.png` / `res/PH.png` | 页头 `menu_icon` / 搜索清空按钮 |

### 0.2 关键取值（资源表实值）

| 资源 | 值 | 用在本页哪里 |
|---|---|---|
| `color/blackText` (0x7f06002c) | `#FF222222` | 条目标题 16sp |
| `color/black_666` (0x7f060030) | `#FF222222` | 条目第二行 12sp / 搜索输入文字 / 弹层 chip 文字 |
| `color/black_third` (0x7f060034) | `#FF333333` | 页头标题「网页插件」20sp |
| `color/tabText2` (0x7f060320) | `#FF888888` | 搜索 hint「搜索插件名、域名」 |
| `color/card_bg` (0x7f060040) | `#FFEEF2F5` | 列表容器（RecyclerView）背景 |
| `color/gray_rice_deep` (0x7f0600d4) | `#FFF2F2F2` | 搜索输入条底色 / 文字按钮 1dp 描边 |
| `color/white` (0x7f06033e) | `#FFFFFFFF` | 按钮实底、面板白底、弹层 chip 卡底（CardView 默认白） |
| `color/whiteblack` (0x7f06033f) | `#99999999` | 面板顶边渐变终点色 |
| `color/grey_black` (0x7f0600de) | `#FFDFDFDF` | 停用条目卡底色 / 条目 ripple 色 |
| `color/gray_rice` (0x7f0600d2) | `#FFF5F5F5` | 长按弹层 chip 底（`ripple_grey` 内层） |
| `color/half_transparent` (0x7f0600df) | `#80000000` | 面板外遮罩（`TranslucentFullScreenTheme` 的 `windowBackground`） |
| `color/text` (0x7f060325) | `#FF222222` | 更新弹层按钮文字 |
| `color/_xpopup_title_color` (0x7f060005) | `#FF444444` | xpopup 中心列表条目（本页未用） |

> 面板顶边 = layer-list：底层 `shape_corners_top_grey`（`#1F000000 → #99999999` 水平渐变、顶部 16dp 圆角）+ 上层白色
> `shape_corners_top` 偏移 `top=1.2dp`（`res/Ob.xml`、`res/sA.xml`、`res/Mo1.xml`）。遮罩色与共享外壳 `uikit_sheet_scrim`
> 已一致（`#80000000`，见 `core/res/values/uikit_colors.xml:46`）。

### 0.3 条目布局判定（本任务的关键取证）

用「DEX 里 `LayoutInflater.inflate` 的 int 常量 ↔ `resources.txt` 的 layout id」逐个对号，排除候选：

| 候选 | 资源 id | 谁 inflate 的（DEX） | 结论 |
|---|---|---|---|
| `activit_js_list` | `0x7f0d003b` | `JSListActivity.initLayout`（`const v1, 0x7f0d003b; return v1`） | ✅ 本页页面布局 |
| `item_js_rect_radius` | `0x7f0d00d0` | `JSListAdapter.onCreateViewHolder`（`LayoutInflater.inflate(0x7f0d00d0, parent, false)`） | ✅ **本页列表条目** |
| `item_js_update` | `0x7f0d00d1` | `JSUpdateAdapter.onCreateViewHolder` | ❌ 「脚本插件更新」弹层行，不是本页列表 |
| `item_userscript_option` | `0x7f0d0113` | `UserScriptOptionsAdapter.onCreateViewHolder` | ❌ 浏览器「运行中的插件」浮层行（`pop_userscript_option` 配套），不是本页 |
| `pop_userscript_option` | `0x7f0d0175` | `UserScriptOptionsPopup.getImplLayoutId`（浏览器包 `ui/browser/view`） | ❌ 浏览器「运行中的插件（N）」底部弹层，不是本页操作菜单 |
| `item_txt_title` / `item_txt` / `item_list_key` | `0x7f0d0111` / `0x7f0d0110` / `0x7f0d00d5` | 通用条目（下载/设置等页面），本页 DEX 无引用 | ❌ 与脚本列表无关 |
| `item_rect_radius` | `0x7f0d00f3` | `CustomRecyclerViewAdapter.onCreateViewHolder`（`center=true, rippleWhite=false, dark=false`） | ✅ 本页长按「请选择操作」弹层的 chip 行 |

> 复核方式（不用 jadx）：
> `dexdump -d classes2.dex | Select-String 'const v\d+, #float .*#7f0d00d0' -Context 8,2`，再在 `resources.txt` 查
> `resource 0x7f0d00d0 layout/item_js_rect_radius` → `(file) res/eB.xml`；`aapt2 dump xmltree --file res/eB.xml <apk>` 即可对照。

### 0.4 页面归属类

- Activity：`com.example.hikerview.ui.js.JSListActivity`（`BaseSlideActivity` 子类，面板页；manifest `theme=@style/TranslucentFullScreenTheme`，`windowSoftInputMode=0x23`）。
- 列表：`JSListAdapter` + `JSListAdapter$ArticleListRuleHolder`（子项字段 `item_rect_text` / `desc` / `btn_bg`）。
- 条目 ViewModel：`com.example.hikerview.ui.js.model.JsRule`（`getName/isEnable/…`，`Comparable`，按 `order` 排序）。

---

## 1. 原版结构树

```
RelativeLayout  (id/js_list_window, match×match；**无背景**，遮罩来自窗口 windowBackground #80000000)
│                点击 → finish()（DEX lambda$initView2$0）
└ LinearLayout  (id/js_list_bg, vertical, match×match, bg=shape_top_border_radius,
│                paddingTop=15dp, paddingBottom=10dp, marginTop XML=90dp / **运行时=状态栏高度+86dp**)
  ├ RelativeLayout  页头 (match×44dp, marginStart/End=5dp)
  │ ├ Button        (id/js_list_add, "新增", 66×28dp, centerVertical, alignParentEnd, marginEnd=5dp,
  │ │                bg=button_layer: 白底/8dp 圆角/1dp #F2F2F2 描边)
  │ ├ Button        (id/js_list_store, "插件库", 66×28dp, centerVertical, marginEnd=5dp, toStartOf「新增」)
  │ ├ TextView      (id/js_list_title_text, "网页插件", 20sp, #FF333333, maxLines=1, ellipsize=end,
  │ │                centerVertical, marginStart=5dp)
  │ └ ImageView     (id/menu_icon, 32×32dp, padding=4dp, src=drawable/all_home(#666666 四竖条 PNG),
  │                  centerVertical, toEndOf 标题)  → 点击：锚定弹层「检查脚本更新」
  ├ CardView        搜索条 (match×36dp, marginTop=5dp, marginBottom=5dp, marginStart/End=10dp,
  │                 cardCornerRadius=8dp, cardElevation=0, layout_scrollFlags=0x5)
  │ ├ EditText      (id/search_edit, 14sp, textColor=#FF222222, textColorHint=#FF888888,
  │ │                 bg=@color/gray_rice_deep #FFF2F2F2, gravity=center_vertical,
  │ │                 paddingStart=12dp, paddingEnd=37dp, maxLines=1,
  │ │                 hint="搜索插件名、域名", textCursorDrawable=et_cursor)
  │ └ ImageView     (id/search_clear, 32×32dp, padding=4dp, gravity=END|CENTER_VERTICAL, marginEnd=5dp,
  │                  src=drawable/close_circle(#F4A7B9 圆底 X PNG), contentDescription="清空",
  │                  初始 INVISIBLE → 有输入时 VISIBLE，清空后 INVISIBLE)
  └ RecyclerView    (id/js_list_recycler_view, match×match, bg=#FFEEF2F5, padding=5dp)
                    · 运行时 LayoutManager = GridLayoutManager(context, **2**) → 两列网格
                    └ item_js_rect_radius × N
```

> 来源：`res_layout/activit_js_list.txt:3-99`（根 :3-6、面板 :7-15、页头 :16-20、「新增」:21-29、「插件库」:30-38、
> 标题 :39-50、`menu_icon` :51-58、搜索 CardView :59-68、EditText :69-83、清空 :84-93、RecyclerView :94-99）；
> 面板 topMargin 覆盖见 §1.2；两列网格见 `JSListActivity.initView2`（DEX：`GridLayoutManager.<init>(Context, 2)`）。
>
> 说明：
> - 页头是**一个** 44dp RelativeLayout，标题在左、两个文字按钮靠右；没有返回箭头（返回靠点遮罩 / 系统返回键）。
> - 「插件库」在「新增」左侧，两按钮间距 5dp；两按钮到底板右缘各 5dp（页头自身 marginEnd 5dp）。
> - 搜索条在**页头下方独立一行**（不像历史页内联在页头里）。
> - 列表区域底色是浅蓝灰 `#FFEEF2F5`（不是白色），条目白卡浮在其上。

### 1.1 条目结构（`item_js_rect_radius`，逐层）

```
RelativeLayout   match×wrap                                    (item 根，无背景)
└ androidx.cardview.CardView  match×wrap, margin=5dp(四边), minHeight=50dp,
│                             cardCornerRadius=8dp, cardElevation=0
  └ LinearLayout  (id/btn_bg, vertical, match×wrap, padding=5dp)
    │              · 点击 & 长按目标都挂在它身上
    │              · 运行时背景：启用 = ripple_white（白底 + ripple #FFDFDFDF）
    │                            停用 = ripple_disabled_grey（底 #FFDFDFDF + ripple #FFDFDFDF）
    ├ TextView    (id/item_rect_text, 16sp, #FF222222, maxLines=1, ellipsize=end, match×wrap)
    └ TextView    (id/item_rect_text_desc, 12sp, #FF222222, maxLines=1, ellipsize=end,
                   match×wrap, marginTop=3dp)
```

> 来源：`res_layout/item_js_rect_radius.txt:6-37`（CardView :6-12：margin :9、minHeight :10、radius :11、elevation :12；
> 内层 :13-18：id :15、padding :16；标题 :19-27；第二行 :28-37）。启用/停用背景切换见 DEX
> `JSListAdapter.onBindViewHolder`（`isEnable()` → `getDrawable(0x7f08033f 或 0x7f080337)` → `btn_bg.setBackground`）。

**「图标 / 名称 / 版本 / 域名 / 开关 / 更多按钮」逐项回答**（原版条目里只有两块文字）：

| 项 | 原版是否有 | 控件与规格 |
|---|---|---|
| 图标 | ❌ 没有 | 条目内无 ImageView；条目是纯文字卡 |
| 名称（标题行） | ✅ | `TextView id/item_rect_text`，16sp `#FF222222`，单行、尾部省略；`attrs` 无 padding，靠外层 5dp |
| 版本 | ❌ 没有 | 条目布局无版本控件；版本只在 `activity_js_edit` / 更新弹层出现 |
| 域名（第二行） | ✅ | `TextView id/item_rect_text_desc`，12sp `#FF222222`，单行、尾部省略，与标题间距 3dp |
| 开关 | ❌ 无 Switch 控件 | 「启用/停用」由**整卡底色**表达（白=启用、`#DFDFDF`=停用）；切换入口在长按菜单「启用插件 / 禁用插件」 |
| 更多按钮 | ❌ 没有 | 无「⋮」按钮；操作入口 = **长按** → 「请选择操作」弹层 |
| 一行多高 | — | 卡片 `minHeight=50dp`（内容 ≈ 5+20+3+15+5 ≈ 48dp，50 生效）；卡片四边各 5dp 外边距 → **行占位 ≥60dp**，两列纵向卡片间距 10dp |

**文字内容规则**（DEX `JSListAdapter.onBindViewHolder`，`JsRule.name` 形如 `域名_插件名`）：

1. `parts = name.split("_")`；
2. 标题：`parts.length <= 1 ? parts[0] : StringUtil.arrayToString(parts, 1, "_")`（即「域名_」之后的部分；无下划线时整名为标题）；
3. 第二行：`parts[0]`；若 `parts[0].equals("global")` → 固定显示 **「全局插件（global）」**；
4. 无下划线时标题与第二行都是整名（原版如此，视觉上两行重复）。

> olfact 数据模型（`core/script/UserScript.kt`）没有「域名_名称」命名约定：`name` 是脚本名、域名在 `matches` 里
> （`ScriptLibraryFilter.domainsOf`，`core/.../ScriptLibraryFilter.kt:53`）。映射规则见 §4.3。

**条目尺寸推导**（360dp 宽屏，`xxhdpi`）：

- 每列卡片宽 = `(屏宽 − 2×5(列表 padding) − 4×5(卡片左右 margin)) / 2` = `(360−10−20)/2` = **165dp**；
- 卡片左右可见内缩 = 列表 padding 5dp + 卡片 margin 5dp = **10dp**（历史页是 3+5=8dp，不同页不同）；
- 卡片间纵向间距 = 上卡 marginBottom 5 + 下卡 marginTop 5 = **10dp**；横向列间距同理 10dp；
- 列表最后一行到面板底 = 5(列表 paddingBottom) + 10(面板 paddingBottom) = **15dp**。

### 1.2 面板与搜索条的共享外壳口径

- 面板 `js_list_bg` 的 `marginTop`：XML 声明 **90dp**，但 `JSListActivity.initView2` 运行时改成
  `MyStatusBarUtil.getStatusBarHeight() + DisplayUtil.dpToPx(86)`（DEX 常量 `#int 86`）。即**面板顶 = 状态栏高度 + 86dp**。
  与历史页完全一致；共享外壳 `SheetPageView.panelTopDp = 86` + `statusBar` 叠加（`core/.../uikit/SheetPage.kt:76,218-229`）
  已按此实现 → **插件页直接用默认值，不要改 `panelTopDp`**。
- 搜索条：原版 36dp 高 / 8dp 圆角 / 左右 margin 10dp / 上下 margin 5dp；共享外壳已有
  `SheetPageView.searchBelow(hint, heightDp=36, radiusDp=8)`（`SheetPage.kt:179-196`）→ **直接调用**。
- 面板内 `paddingTop=15dp / paddingBottom=10dp`；历史页是 10dp/0（不同模板写法）。
  共享外壳当前**没有**面板内容 padding 能力（历史页那批 `panelContentTopDp` 建议见 history.md §4.2，尚未落地）；
  插件页需要 **top 15dp + bottom 10dp**，建议同批加到 `SheetPageView`（见 §4.2）。
- 页头左右内边距：原版 = 页头自身 margin 5dp + 标题 marginStart 5dp = 标题左 10dp；
  按钮右缘 = 页头 marginEnd 5 + 按钮 marginEnd 5 = 10dp。共享外壳 `SheetPageHeader` 现为
  `setPadding(5,0,10,0)` + 标题 `marginStart=5`（`SheetPage.kt:270-277`）→ 标题左 10dp ✅、按钮右缘 10dp ✅，已对齐。

---

## 2. 原版交互与状态

### 2.1 进入 / 退出 / 动画

- 入口：主菜单「插件」→ `JSListActivity`（`BaseSlideActivity` 面板页）；首页统计「网页插件」也进这里。
- 退出：点面板外遮罩（根 `js_list_window` 点击 → `finish()`）；系统返回键同样 `finish()`（**排序未保存时先弹确认**，见 §2.8）。
- 动画：`BaseSlideActivity.initView` → `showAnimation()`：面板 `translationY` 从 **120dp → 0**，时长 **300ms**，
  `DecelerateInterpolator`；退出 `showCloseAnimation()`（同参数反向），窗口转场 `overridePendingTransition(0, anim)`。
  遮罩不是单独 View，来自窗口背景 `#80000000`。
- `onResume()` → `refreshData()`：从编辑页/插件库返回会重新读列表。

### 2.2 页头「新增」/「保存排序」（同一个按钮，二态）

`lambda$initView2$1`（DEX）：

- 按钮文字 == `"新增"` → `startActivity(JSEditActivity)`（不带 `dom`，即新建）。
- 按钮文字 != `"新增"`（排序模式，文字为 **「保存排序」**）：
  1. 若 `rules.size != allRules.size`（正在搜索过滤）→ Toast **「当前正在搜索模式，无法保存排序结果」** 并 return；
  2. 按钮文字复位为「新增」；
  3. 把当前列表顺序写成 `name -> index+1` 的 `orderMap`，持久化到 LitePal `BigTextDO(key="js_list_order", value=JSON)`；
  4. Toast **「排序结果已保存」**。

### 2.3 页头「插件库」

`showStores(view)` / `showStoresNow(view)`（DEX）：

1. 读取 `PreferenceMgr.getInt(context, "version", "jsPluginMsg", 0)`，先 `showStoresNow(view)` 弹出站点列表；
2. 若首次（<1），再叠加一个 XPopup `asConfirm`：标题 **「使用协议」**，正文
   「以下插件库来自TamperMonkey官网（https://www.tampermonkey.net/scripts.php）推荐，插件库网站以及网站内的插件均不是本软件提供和维护，
   不要随意导入不清楚的插件，由插件引起的财产损失或权益纠纷需自行承担」，确认后写 `jsPluginMsg=1`（下次不再提示）；
3. `showStoresNow` 用 `asAttachList` **锚定在「插件库」按钮**上，7 项（顺序即代码顺序）：

| # | 文案 | 打开地址 |
|---|---|---|
| 1 | Greasy Fork | `https://greasyfork.org/zh-CN` |
| 2 | Script Cat | `https://scriptcat.org/zh-CN/search` |
| 3 | GFMirror | `https://greasyfork.zh-cn.eu.org/` |
| 4 | GFork | `https://gf.qytechs.cn/` |
| 5 | OpenUserJS | `https://openuserjs.org/` |
| 6 | Userscript Zone | `https://www.userscript.zone/` |
| 7 | Github | `https://gist.github.com/search?l=JavaScript&o=desc&q=%22%3D%3DUserScript%3D%3D%22&s=updated` |

选择后 `WebUtil.goWeb(context, url)`（应用内浏览器打开），不关闭当前面板。

### 2.4 页头图标 `menu_icon` → 「检查脚本更新」

`lambda$initView2$6`（DEX）：XPopup `asAttachList` 锚定 32dp 图标，单条 **「检查脚本更新」** → `HeavyTaskUtil.executeNewTask`：

1. 先筛出「有更新地址（GreasyUpdateDTO.url 非空）」的脚本；若为空 → XPopup confirm：标题 **「温馨提示」**，正文
   「没有一个插件有设置更新地址，当前功能仅适用于检测有设置更新地址的插件，请先在GreasyFork等网站安装插件或者手动设置更新地址」；
2. 有则 XPopup `asLoading` 文案 **「检查更新中，请稍候 1/N」**，并发 `JSUpdaterKt.checkUpdate(name, url, …)`；
3. 全部完成：无更新 → Toast **「检查更新完毕，没有更新」**；有更新 → `CustomBottomPopup` 文案
   「“检测到有 N 个插件更新”」，点击弹 **`JSUpdatePopup`**（`pop_js_update`，标题 **「脚本插件更新」**，
   右上角按钮 **「静默更新」/「一键更新」**，14sp #FF222222）。

> 同一「修」能力在条目长按菜单里是 **「立即检查更新」**（只查单个脚本），见 §2.7。

### 2.5 搜索

`JSListActivity$1`（TextWatcher.afterTextChanged，DEX）：

- 空输入：清空图标 → `INVISIBLE`；`rules = allRules`（全量）；
- 非空：清空图标 → `VISIBLE`；`rules = allRules.filter { name 非空 && name.contains(输入) }`
  —— **只按 `JsRule.name` 做大小写敏感的 `contains`**（域名因为包含在 name 里所以“能搜域名”，并没有单独匹配 `matches`）；
- 过滤后 `notifyDataSetChanged()`，**没有**空态视图。
- 清空图标点击 → `search_edit.setText("")`（`lambda$initData$16`）。
- 支持 Intent extra `"search"` 预填（`initData` 里 `getStringExtra("search")`）。

### 2.6 条目点击

`JSListActivity$2.onClick`（DEX）：`startActivity(Intent(context, JSEditActivity).putExtra("dom", rule.getName()))`
—— **点条目 = 打开该插件的编辑页**（不是启用/停用）。

### 2.7 条目长按 → 「请选择操作」

`JSListActivity$2.onLongClick`（DEX）：

- 排序模式（`isSorting`）中长按直接 return（交给 `ItemTouchHelper` 拖拽）；
- 否则弹 `CustomRecyclerViewPopup`：标题 **「请选择操作」**，`height = 0.6 × 屏幕高`，XPopup `borderRadius=16dp`，
  `span=2`（**两列 chip 网格**）。外壳布局 `pop_xiu_tan_result`：白底、顶部圆角 16dp（`bg_round` + XPopup 圆角），
  标题 20sp `#000000`、padding 15dp；RecyclerView padding 10dp、`marginBottom=10dp`、背景 `shape_top_border`
  （白底 + 顶部 0.8dp `#FFEEEEEE` 细线）；chip = `item_rect_radius`：CardView 40dp 高、margin 5dp、8dp 圆角、
  elevation 0、白底，文字 `#FF222222` 居中单行（字号未声明，主题默认，见 U4）。
- 选项**按启用状态二选一**（17 项，顺序即代码顺序）：

| # | 启用中的插件 | 已停用的插件 |
|---|---|---|
| 1 | 编辑插件 | 编辑插件 |
| 2 | Web编辑 | Web编辑 |
| 3 | 外部打开 | 外部打开 |
| 4 | 分享插件 | 分享插件 |
| 5 | **禁用插件** | **启用插件** |
| 6 | **禁用全部** | **启用全部** |
| 7 | 删除插件 | 删除插件 |
| 8 | 拖拽排序 | 拖拽排序 |
| 9 | 分享云剪贴板 | 分享云剪贴板 |
| 10 | 分享云剪贴板2 | 分享云剪贴板2 |
| 11 | 分享云剪贴板5 | 分享云剪贴板5 |
| 12 | 分享云剪贴板6 | 分享云剪贴板6 |
| 13 | 分享插件地址 | 分享插件地址 |
| 14 | 修改加载时机 | 修改加载时机 |
| 15 | 设置更新地址 | 设置更新地址 |
| 16 | 设置静默更新 | 设置静默更新 |
| 17 | 立即检查更新 | 立即检查更新 |

逐项动作（`JSListActivity$2$1.click`，DEX 分支）：

| 选项 | 行为 |
|---|---|
| 编辑插件 | `JSEditActivity` + `dom=name` |
| Web编辑 | 复制 `http://<本机IP>:端口/ruleEdit#/js?name=…` 到剪贴板并启动 `RemoteServerManager`，Snackbar「已复制链接，请在同一WiFi下的电脑上打开链接：…」；取不到 IP → Snackbar「出现错误：获取不到本机IP！」 |
| 外部打开 | `ShareUtil.findChooserToDeal(context, "file://" + getFilePathByName(name))`（用外部应用打开 .js 文件） |
| 分享插件 | 正文为空 → Toast「插件内容为空！」；过长 → Toast「插件内容过长，使用文件形式分享」并分享 .js 文件；否则复制 `名称@base64://…` 并 `AutoImportHelper.shareWithCommand(context, "js_url", …)` |
| 禁用插件 / 启用插件 | `JSManager.enableJsByFileName(name, false/true)` → `refreshData()` → Toast「已禁用插件 / 已启用插件」 |
| 禁用全部 / 启用全部 | XPopup confirm「确定禁用全部插件吗？/ 确定启用全部插件吗？」→ 全部循环后 Toast |
| 删除插件 | `PromptDialog`：正文「您是否想要删除{name}下的JS插件？」，按钮「确定删除」→ 删除 .js 文件并刷新 |
| 拖拽排序 | 搜索中 → Toast「当前正在搜索模式，不支持排序」；否则 confirm（正文「确定后长按插件名即可拖拽排序，此排序结果仅作为显示使用，不会作为网页里面加载顺序的依据，插件之间不要通过加载顺序来相互依赖，可以分模块然后eval(fetch('hiker://files/rules/js/g-parse-list.js',{}))」）→ 进入排序模式，按钮文字「保存排序」 |
| 分享云剪贴板 / 2 / 5 / 6 | `RuleImporterManager.share(不同 Importer, activity, name, …)`——四个不同剪贴板导入端 |
| 分享插件地址 | 更新地址为空 → Toast「当前插件未保存最新版更新地址，无法分享」；否则复制更新地址 + confirm「插件地址已复制到剪贴板，分享给他在浏览器访问链接即可快速导入插件」 |
| 修改加载时机 | confirm：「当前插件加载时机为“仅页面加载完成 / 页面加载中和页面加载完成”，是否修改为“…”」→ 改 `pageEnd` |
| 设置更新地址 | `PromptDialog`：「当前未设置更新地址，下面输入框中地址为自动提取，点击下方确定按钮才生效保存」 |
| 设置静默更新 | confirm：「当前已开启/未开启静默更新，确定关闭/开启静默更新？」→ 写 `su`，标题「后台静默更新」 |
| 立即检查更新 | `JSUpdaterKt.checkUpdate(name, url, …)` → 单条结果（弹层同 §2.4） |

### 2.8 拖拽排序（排序模式）

- 进入：长按 → 「拖拽排序」→ confirm（见上）→ `isSorting=true`，页头按钮文字改 **「保存排序」**。
- `ItemTouchHelper.Callback`：`isLongPressDragEnabled()` 返回 `isSorting`，`getMovementFlags` 支持上下拖动；
  `onMove` 交换 `rules` 并 `notifyItemMoved`；`onSelectedChanged` 震动（Vibrator）。
- 保存：点「保存排序」（§2.2）；退出：先复位按钮文字。
- 返回键/遮罩：排序模式未保存时 XPopup confirm，标题「温馨提示」，正文
  「排序结果还没有保存哦，建议先点击右上角保存按钮来保存排序结果再退出当前页面，当然也可以选择不保存，确定不保存强制退出该页面？」。

### 2.9 启停（“开关”）表达

- 没有 Switch/CheckBox 控件；`JSListAdapter.onBindViewHolder` 依据 `isEnable()` 只改 `btn_bg` 背景：
  启用 = `ripple_white`（白底 + `#FFDFDFDF` ripple），停用 = `ripple_disabled_grey`（`#FFDFDFDF` 底）。
- 启用/停用入口只有长按菜单（单个：启用插件/禁用插件；全部：启用全部/禁用全部）。
- 数据落地：`JSManager.enableJsByFileName`（本项目对应 `ScriptStore.setEnabled`，`core/.../script/ScriptStore.kt:275`）。

### 2.10 空态 / 加载 / 刷新 / 分页

- **无空态视图**：`refreshData()` 只有「清列表 → 重新枚举 `JSManager.listAllJsFileNames()` → 应用排序 → 搜索过滤 → notify」；
  插件为空 / 搜索无结果时就是「列表区域空白 + `#FFEEF2F5` 底色」，没有图标/文案/按钮。
- 无下拉刷新、无分页；`onResume` 重读一次全量（`listAllJsFileNames` 读 js 目录）。
- 排序数据源：`BigTextDO(key="js_list_order")` 存 `name→order` JSON；读回后逐条 `setOrder`，缺失的设 `Integer.MAX_VALUE`
  再 `Collections.sort`（新插件排最后）；保存时按**当前展示顺序**写 index+1。

### 2.11 弹层清单与 `pop_*` 归属（回答“pop_userscript_option 是不是本页菜单”）

| 交互 | 实现 | 布局 |
|---|---|---|
| 长按条目「请选择操作」 | `CustomRecyclerViewPopup`（2 列 chip） | `pop_xiu_tan_result` + `item_rect_radius` |
| 插件库 / 检查脚本更新 | XPopup `asAttachList` | `_xpopup_attach_impl_list`（库内） |
| 检查更新结果 | `JSUpdatePopup` | `pop_js_update` |
| 使用协议 / 删除确认 / 全部启停 / 排序 / 返回确认 | XPopup `asConfirm` | 库内 |
| 删除插件 | `PromptDialog` | `layout_promptdialog`（通用） |
| **浏览器「运行中的插件」** | `UserScriptOptionsPopup`（`ui/browser/view`） | **`pop_userscript_option` + `item_userscript_option`** |

**结论**：`pop_userscript_option` / `item_userscript_option` **不是**网页插件列表页的操作菜单，而是浏览器里「运行中的插件（N）」
底部弹层（标题 20sp、32dp 图标、GridLayoutManager、`item_userscript_option` 为 32dp 图标 + 16sp 标题 + 32dp 更多图标、minHeight 44dp）。
它属于浏览器页规格，不应放进本页复刻范围。

---

## 3. 当前实现差异清单

> 基线：2026-12-19 08:30 工作树。`ScriptFragment.kt` 仍是「设置页风格」，未接入 lead 的 `SheetPageView`。
> `SheetPageView` 已具备：`panelTopDp=86`+状态栏、`searchBelow(36dp/8dp)`、44dp 页头、`addTextAction(66×28)`、
> `addIconAction(32dp)`、`sheetCard()`（8dp 白卡）。

### 3.1 结构

| # | 差异 | 原版 | 当前 | 位置 |
|---|---|---|---|---|
| S1 | 页面外壳 | 遮罩 + 白色面板 + 44dp 页头 + 独立搜索行 + 列表 | `PageHeader` + `ScrollView` 纵向设置页（大标题 + 分组卡） | `app/.../ui/settings/pages/ScriptFragment.kt:49`；`app/.../res/layout/fragment_page.xml:8-34` |
| S2 | 标题 | 「网页插件」20sp `#333333` | 「脚本管理」 | `ScriptFragment.kt:56` |
| S3 | 页头动作 | 文字按钮「插件库」「新增」（66×28） | 两个 32dp 图标动作（搜索、加号） | `ScriptFragment.kt:58-59` |
| S4 | 搜索 | 页头下方独立 36dp 搜索条（hint「搜索插件名、域名」） | 无内联搜索条；点图标弹 `Dialogs.input` | `ScriptFragment.kt:247-257` |
| S5 | 列表形态 | RecyclerView **两列网格**，浅蓝灰底 `#EEF2F5` | 单列 `SettingGroup`（10dp 圆角白卡容器 + `ListRow`） | `ScriptFragment.kt:118-130`；`core/.../uikit/SettingGroup.kt:29-34`；`ListRow.kt:55-60` |
| S6 | 条目内容 | 两行纯文字（标题/域名），无图标、无版本、无开关、无箭头 | `ListRow`：标题 + 副标题（`v版本 · 域名 · 授权 N · 依赖 x/y`）+ `chevron` + 右侧 `UiSwitch` | `ScriptFragment.kt:160-192`（`showChevron` :180、`addTrailing(sw)` :190） |
| S7 | 页头图标 | 标题右侧 32dp 图标（检查脚本更新） | 无 | `SheetPage.kt:237-338`（无标题后图标 API） |
| S8 | 额外区块 | 原版没有（只有列表） | 注入开关、依赖、脚本菜单、导入/导出、说明共 5 块 | `ScriptFragment.kt:78,80-91,93,132,134-143` |
| S9 | 空态 | 无空态视图（空白列表） | 列表内一行 `ListRow`「还没有脚本 / 没有匹配…」 | `ScriptFragment.kt:119-127` |
| S10 | 排序 | 长按「拖拽排序」→ 按钮「保存排序」+ `js_list_order` 持久化 | 无 | — |
| S11 | 插件库 / 更新检查 | 「插件库」7 个站点 + 「检查脚本更新」 | 无 | — |

### 3.2 尺寸

| # | 项 | 原版 | 当前 | 位置 |
|---|---|---|---|---|
| D1 | 面板顶 | 状态栏 + 86dp | `fragment_page` 是普通页（无面板） | `SheetPage.kt:76,218-229`（新外壳已就绪，未用） |
| D2 | 面板内边距 | `paddingTop=15dp` / `paddingBottom=10dp` | 内容区 `paddingStart/End=16dp`、`ScrollView paddingBottom=24dp` | `fragment_page.xml:18-34` |
| D3 | 搜索条 | 36dp 高 / 8dp 圆角 / 左右 10dp / 上下 5dp | 无 | `SheetPage.kt:179-196`（已有，未用） |
| D4 | 列表内缩 | 列表 padding 5dp + 卡片 margin 5dp = 10dp | 内容区 16dp | `fragment_page.xml:32-33` |
| D5 | 条目高 | 卡片 minHeight 50dp（行占位 60dp） | `ListRow` minHeight 64dp、行间 1px 分隔 | `ListRow.kt:58-59` |
| D6 | 条目圆角 / 卡片边距 | 8dp / 四边 5dp | 容器卡 10dp、行无外边距 | `SettingGroup.kt:29` |
| D7 | 标题字号 | 16sp | 16sp（`uikit_text_row`） | `ListRow.kt:29` |
| D8 | 第二行字号 | 12sp | 13sp（`uikit_text_small`） | `ListRow.kt:35`；`uikit_dimens.xml` |
| D9 | 右侧控件 | 无（开关用底色） | `UiSwitch` 44×26dp + 16dp chevron | `UiSwitch.kt:36-37`；`ListRow.kt:47-51` |
| D10 | 列数 | 2 列（GridLayoutManager span=2） | 1 列 | `ScriptFragment.kt:118-130` |

### 3.3 颜色

| # | 项 | 原版 | 当前 | 位置 |
|---|---|---|---|---|
| C1 | 列表区域底 | `#FFEEF2F5`（card_bg） | `page_bg` 设置页底色（白/浅灰），无列表底色 | `fragment_page.xml:5` |
| C2 | 条目标题 | `#FF222222` | `#FF212121`（uikit_text_primary） | `uikit_colors.xml:12`；`ListRow.kt:30` |
| C3 | 第二行 | `#FF222222` | `#FF616161`（uikit_text_secondary） | `uikit_colors.xml:13`；`ListRow.kt:36` |
| C4 | 停用条目 | 卡底 `#FFDFDFDF` | 无（仍白卡） | — |
| C5 | 搜索 / 按钮 | `#F2F2F2` 底 + 1dp `#F2F2F2` 描边 | 新外壳已对齐 | `uikit_colors.xml:50`；`uikit_bg_sheet_button.xml` |
| C6 | 页头标题 | `#FF333333` | 新外壳已对齐 `#FF333333` | `uikit_colors.xml:48` |

### 3.4 交互

| # | 项 | 原版 | 当前 | 位置 |
|---|---|---|---|---|
| I1 | 点条目 | 打开 `JSEditActivity`（带 `dom`） | 弹 `AlertDialog` 编辑框 | `ScriptFragment.kt:181,420-497` |
| I2 | 条目启停 | 长按菜单「启用插件/禁用插件」，卡底色变化 | 行尾 `UiSwitch` 直接切换 | `ScriptFragment.kt:188-190,291-316` |
| I3 | 长按条目 | 「请选择操作」17 项菜单 | 直接弹「删除脚本」确认 | `ScriptFragment.kt:182-187` |
| I4 | 新增 | 页头文字按钮「新增」→ 编辑页 | 页头 `ic_plus` 图标 → 编辑弹窗 | `ScriptFragment.kt:59` |
| I5 | 插件库 | 7 个站点 attach list | 无 | — |
| I6 | 检查更新 | 页头图标 → 检查有更新地址的脚本 | 无 | — |
| I7 | 搜索 | 实时过滤（内联）；大小写敏感、仅 name | 弹窗输入后重绘；多关键词、忽略大小写、匹配名称/域名/@match/描述 | `ScriptFragment.kt:247-257`；`ScriptLibraryFilter.kt:25-27` |
| I8 | 排序 | 拖拽 + 保存「保存排序」 | 无 | — |
| I9 | 空态 | 空白列表 | 一行提示（标题+副标题） | `ScriptFragment.kt:119-127` |
| I10 | 空列表点删除 | — | Toast「没有选中的记录」等（本页无此路径） | — |
| I11 | 返回键 | 排序未保存 → 确认；否则 finish | `Nav.pop()` | `ScriptFragment.kt:57` |
| I12 | 进入方式 | 面板页覆盖在上一层之上 | `Nav.toggle` → 默认 `Nav.push`（左右滑入，无遮罩） | `MainMenuSheet.kt:90` |
| I13 | 删除 | 确认后删除、无撤销 | 确认后删除 + Snackbar 撤销 | `ScriptFragment.kt:318-354,499-505` |

### 3.5 现有功能块盘点（必须保留，不能丢）

| 功能块 | 现状位置 | 是否原版 | 建议去处 |
|---|---|---|---|
| 注入开关（启用 UserScript / GM_* 原生桥） | `ScriptFragment.kt:146-158`，`render` 里 :78 | ❌ 原版无 | 「更多」→ 二级页「脚本设置」 |
| 依赖缓存状态 + 刷新（@require/@resource） | `ScriptFragment.kt:80-91`，实现 :356-375；`ScriptSourceImpl.dependencyStatus/refreshDependencies` | ❌ 原版无 | 条目长按「刷新依赖」+「更多」→「脚本依赖」二级页 |
| 脚本菜单命令（GM_registerMenuCommand） | `ScriptFragment.kt:194-224`，执行 :377-401；`ScriptMenuStore/ScriptMenuRunner` | ❌ 原版无 | 「更多」→「脚本菜单」二级页 |
| 导入（粘贴/URL）/ 导出（全部/单个） | `ScriptFragment.kt:226-243,259-289,536-572`；`ScriptBundle` | 部分（原版分享插件/导入收藏） | 「更多」菜单：导入脚本、导出全部；条目长按：导出该脚本 |
| 删除撤销（Snackbar） | `ScriptFragment.kt:499-505` | ❌ 原版无（可保留为增强） | 保留 |
| 实现说明长文 | `ScriptFragment.kt:134-143` | ❌ 原版无 | 「更多」→「关于脚本注入」二级页 |
| 编辑弹窗（替代编辑页） | `ScriptFragment.kt:420-497` | 原版是 `JSEditActivity` 二级页 | v1 可保留弹窗，入口改「新增」/点条目；后续做编辑页 |
| 搜索扩展匹配 | `ScriptLibraryFilter` | 原版仅 name contains | 保留扩展（可搜域名），但提示语与原版一致 |

---

## 4. 复刻方案

### 4.1 原则

1. **外壳复用，不另立一套**：页面由 `SheetPageView` 组装（默认 `panelTopDp=86` 即原版口径），搜索用 `searchBelow()`，
   页头用 `addTextAction()`，条目用 `sheetCard()`；只在 `SheetPageView` 上补「面板内边距」「标题旁图标」两个小能力。
2. **原版条目只有两行文字**：去掉 `UiSwitch` / chevron / 版本 / 依赖计数；启停与全部操作进长按菜单，符合原版交互。
3. **不丢功能**：现有 5 个非原版功能块整体搬到「更多」二级页（页头右侧 32dp 图标 → 锚定菜单 → 二级 `SheetPageView`），
   主页面保持原版形态；二级页沿用设置页现有控件（`ListRow`/`SettingGroup`/`UiSwitch`）。
4. **数据契约不变**：`ScriptStore`/`ScriptSourceImpl`/`ScriptBundle` 不改；只在需要时新增「排序持久化」小存储（§4.9，可选）。
5. **明确不做的原版能力**：插件库站内检索、更新检查/静默更新、Web 编辑、云剪贴板分享、外部打开等依赖原版数据层/网络层，
   在 §4.8 列缺口，不在本轮塞假实现。

### 4.2 页面骨架（`SheetPageView` 小步扩展）

| 改动点 | 做法 | 影响面 |
|---|---|---|
| 面板内边距 15dp/10dp | `SheetPageView` 增加 `var panelContentTopDp: Int = 0`、`panelContentBottomDp: Int = 0`，作用在 `column` 的 top/bottom padding；插件页设 15/10（历史页设 10/0，见 history.md §4.2） | 仅 `SheetPage.kt`，默认 0 不影响其他页 |
| 标题旁 32dp 图标 | `SheetPageHeader` 增加 `fun setTitleIcon(iconRes, description, onClick)`：塞进 `inlineSlot`（标题之后的 weight=1 槽），`gravity=START`、`LayoutParams(32,32)`、`padding=4dp`；`SheetPageView` 透传 `header.setTitleIcon(...)` | `SheetPage.kt`；只有插件页用 |
| 列表区底色 | `SheetPageView.body` 可设背景（`body.setBackgroundColor(#FFEEF2F5)`），或页面内自建 RecyclerView + 背景；不新增 API 也可 | `ScriptFragment.kt` |
| 面板背景 / 遮罩 / 页头 / 搜索 / 卡片 | **已就绪**：`uikit_bg_sheet_edge`、`uikit_sheet_scrim #80000000`、44dp 头 + 66×28 按钮、`searchBelow(36/8)`、`sheetCard()` 8dp 白卡 | 无需改 |

页面骨架示意（实现时按此顺序）：

```
SheetPageView（默认 panelTopDp=86 → 面板顶 = 状态栏+86dp）
├ header.title = "网页插件"
├ header.addTextAction("插件库") { showStores() }     // 先加 = 在左
├ header.addTextAction("新增") { openEditor(null) }   // 后加 = 最右
├ header.setTitleIcon(ic_menu_bar, "更多") { showMoreMenu() }   // 标题右侧 32dp
├ searchBelow("搜索插件名、域名")                      // 36dp / 8dp / 10dp 边距 / 上下 5dp
├ body → FrameLayout
│   ├ RecyclerView（GridLayoutManager(2)、bg #EEF2F5、padding 5dp、clipToPadding=false、overScroll IF_CONTENT_SCROLLS）
│   └ EmptyView（可选，原版没有；建议仅搜索无结果时展示，并在文档标为增强）
└ onBack = { if (sorting) confirmExitSorting() else Nav.pop() }
```

### 4.3 条目（两列网格，`ScriptCardAdapter`）

```
RecyclerView.LayoutParams(MATCH, WRAP)  // GridLayoutManager 里每列宽自动 = (W-10-20)/2
  卡片 = sheetCard(ctx)                     // 8dp 圆角白卡（内部就是 RippleDrawable 白底）
  LP: topMargin=5, bottomMargin=5, marginStart=5, marginEnd=5     ← 原版四边 5dp（不是 6dp！）
  orientation=VERTICAL, padding=5dp
  ├ 标题 TextView  16sp #FF222222  maxLines=1 ellipsize=END
  └ 域名 TextView  12sp #FF222222  maxLines=1 ellipsize=END  marginTop=3dp
  · 卡片底色：script.enabled ? 白底(ripple #DFDFDF) : #FFDFDFDF —— 用 background 切换（不要 Switch）
  · 点击 → openEditor(script)；长按 → showActions(script)（排序模式下不弹）
```

内容映射（原版 `域名_名称` → olfact 字段）：

| 原版 | olfact 取值 | 说明 |
|---|---|---|
| 标题 | `script.name` | olfact 的 name 已是纯脚本名，无需再 split；若想兼容导入的 `域名_名` 命名，可对 name 做「首个 `_` 之后」的兜底解析（可选） |
| 第二行 | `ScriptLibraryFilter.domainsOf(script.matches.firstOrNull()).firstOrNull()`；无域名（`*://*/*`/`<all_urls>`）→ **「全局插件（global）」** | 原版同理：`parts[0]=="global"` 显示该文案 |
| 版本 / 依赖 / 授权 | 不进条目 | 移到长按菜单「详情」或编辑页 |

> `ScriptLibraryFilter.domainsOf`（`core/.../ScriptLibraryFilter.kt:53`）已具备域名抽取；全局脚本判断用「matches 含 `*://*/*` / `<all_urls>` 或 domainsOf 为空」。

### 4.4 长按「请选择操作」弹层

- 组件：`core/uikit/Sheet.kt`（底部 Dialog，白底 + 圆角 16dp + 遮罩 0.45）——`Sheet.title("请选择操作")` + 2 列 chip 容器
  （`GridLayoutManager`/`GridLayout` + 40dp 高白卡 chip：8dp 圆角、margin 5dp、文字 16sp 居中、`#FF222222`）
  或先用 `AnchoredMenu`（1 列，40dp 行/15sp）做 v1，再升级两列。**原版是 2 列 chip + 0.6 屏高**，建议直接做 2 列。
- 选项按启用状态给两套（§2.7 表），**必须先做**：编辑插件 / 启用(禁用)插件 / 删除插件 / 拖拽排序 / 分享插件 / 导出脚本；
  其余（Web编辑、外部打开、云剪贴板×4、分享插件地址、修改加载时机、设置更新地址、设置静默更新、立即检查更新）按 §4.8 降级或不做。
- 拖拽排序：`ItemTouchHelper`（`isLongPressDragEnabled = sorting`）+ 页头「新增」按钮文字切「保存排序」；
  排序模式保存/退出语义照 §2.2/§2.8。

### 4.5 原版动作 → olfact 落点映射

| 原版动作 | olfact 落点 | 可做性 |
|---|---|---|
| 点条目 → JSEditActivity(dom) | `openEditor(script)`（现 `edit(script)`，`ScriptFragment.kt:420`） | 已可（弹窗版） |
| 新增 → JSEditActivity | `openEditor(null)` | 已可 |
| 插件库 → 7 站点 | `AnchoredMenu.show(插件库按钮, listOf(7 站名))` → `Nav.openBrowser(url)`；首启使用协议可省略（olfact 无内建商店，不做导入协议） | 可（仅打开网页） |
| 搜索 | `SheetSearchBar.onQueryChanged` → `ScriptLibraryFilter.filter`（保留扩展匹配） | 已可 |
| 长按菜单：启用/禁用 | `ScriptStore.setEnabled`（`ScriptStore.kt:275`） | 已可 |
| 长按菜单：删除 | 现 `deleteScript` + 撤销 Snackbar | 已可 |
| 长按菜单：分享/导出 | 现 `shareOne`/`ScriptBundle` | 已可 |
| 长按菜单：拖拽排序 | 新 `sorting` 状态 + `ItemTouchHelper` + 顺序持久化 | 可（§4.9） |
| 长按菜单：Web编辑/外部打开/云剪贴板/更新地址/静默更新/立即检查更新 | 依赖原版导入器、更新服务、本机 Web 服务 | 本轮不做（§4.8） |
| 页头图标：检查脚本更新 | 需要「按 updateUrl 拉取并比较版本/内容」的网络层 | 本轮不做（§4.8），入口先做成「更多」菜单 |

### 4.6 现有功能块 → 新位置（不丢功能）

主页面只保留原版元素；以下全部经「页头右侧 32dp 图标 → 锚定菜单」进入二级 `SheetPageView`：

| 原版没有的功能 | 新入口 | 新页面（二级 SheetPageView） |
|---|---|---|
| 注入开关 ×2 | 更多 → 脚本设置 | 「注入」：两行 `ListRow` + `UiSwitch`（启用 UserScript / GM_* 原生桥） |
| 依赖缓存状态 + 刷新 | 更多 → 脚本依赖；条目长按 → 刷新依赖 | 「脚本依赖」：总缓存数 + 每个脚本 requires/resources 状态 + 刷新按钮 |
| 脚本菜单命令 | 更多 → 脚本菜单 | 「脚本菜单」：现有列表行（执行 / 长按移除） |
| 导入（粘贴/URL）+ 导出全部 | 更多 → 导入脚本 / 导出全部 | 不再单独开页：直接动作（弹窗/分享） |
| 导出单个脚本 | 条目长按 → 导出脚本 | 直接动作 |
| 实现说明长文 | 更多 → 关于脚本注入 | 「说明」：`note()` 文本（可整段搬 `ScriptFragment.kt:134-143`） |
| 删除撤销 | 长按 → 删除 | 保留 Snackbar |

> 入口收敛后主页面恢复原版形态，同时 5 个 olfact 自有能力都在 2 次点击内可达（页头图标 → 菜单 → 二级页）。

### 4.7 需要改 / 新增的文件与关键代码点

**修改**

1. `app/src/main/java/cn/olfact/app/ui/settings/pages/ScriptFragment.kt`（重写，保留全部动作函数）
   - 改 `onCreateView` 返回 `SheetPageView`；删掉 `binding`/`FragmentPageBinding`/`render()` 的设置页渲染（:49-144）；
   - 页头：`title="网页插件"` + `addTextAction("插件库")` + `addTextAction("新增")` + `setTitleIcon(更多)`；
   - `searchBelow("搜索插件名、域名")`，`onQueryChanged` → 重算列表（保留 `ScriptLibraryFilter`）；
   - 列表：`RecyclerView + ScriptCardAdapter`（2 列 Grid）；样式见 §4.3；
   - 保留并复用：`edit()`(:420-497)、`toggleScript()`(:291-316)、`deleteScript()`(:318-354)、`refreshDependencies()`(:356-375)、
     `runMenuCommand()`(:377-401)、`importScript()`(:259-289)、`shareAll()/shareOne()`(:536-572)、`showDeletedScriptUndo()`(:499-505)；
   - 新增：`showStores()`、`showMoreMenu()`、`showActions(script)`、`enterSorting()/saveSorting()`；
   - 删除：`renderInjectionSwitches()`(:146-158)、`renderMenuCommands()`(:194-224)、`renderImportAndExport()`(:226-243)、
     `promptSearch()`(:247-257) 的设置页渲染路径（逻辑搬到二级页/内联搜索）。
2. `core/src/main/java/cn/olfact/core/uikit/SheetPage.kt`
   - 增加 `panelContentTopDp/panelContentBottomDp`（默认 0；插件页 15/10）；
   - `SheetPageHeader.setTitleIcon(...)`（塞 `inlineSlot`，标题后 32dp 图标；`iconTint=#333333`，`padding=4dp`，`contentDescription="更多"`）。
3. `app/src/main/java/cn/olfact/app/menu/MainMenuSheet.kt:90`
   - `Nav.toggle(ScriptFragment())` → `Nav.toggleOverlay(ScriptFragment())`（与历史页 :88 一致，一级菜单页走 add 叠层 + 遮罩）。
4. `app/src/main/java/cn/olfact/app/ui/HomeFragment.kt:666`、`app/.../ui/settings/SettingsFragment.kt:142`
   - 入口保持可用；建议同样改 `Nav.toggleOverlay(...)`，让三处进入都是面板页观感（原版从首页统计进也是面板页）。
5. `app/src/main/res/drawable/`（可选）
   - 补 32dp「更多」图标（原版 `all_home` 是 4 竖条 `#666666` PNG，可直接用 `res/L3.png` 的风格自绘 vector）；
   - 搜索清空图标原版是 `#F4A7B9` 圆底 X PNG；现外壳用 `uikit_ic_close`（灰）→ 记偏差或换色（见 U7）。

**新增**

6. `app/src/main/java/cn/olfact/app/ui/script/ScriptCardAdapter.kt`
   - `RecyclerView.Adapter`；`GridLayoutManager(2)`；卡片见 §4.3；卡片背景启用/停用切换；点击/长按回调给 Fragment。
7. `app/src/main/java/cn/olfact/app/ui/script/ScriptActionsSheet.kt`
   - 长按「请选择操作」：`Sheet` + 2 列 chip；选项构造按 §2.7（先做 6 项核心动作）。
8. `app/src/main/java/cn/olfact/app/ui/script/ScriptMoreSheetPage.kt`
   - 「更多」二级 `SheetPageView`：分组入口（脚本设置 / 脚本依赖 / 脚本菜单 / 导入脚本 / 导出全部 / 关于注入）；
   - 各二级叶子页复用现有设置控件（`ListRow`/`SettingGroup`/`UiSwitch`/`note`）。
9. （可选，§4.9）`core/src/main/java/cn/olfact/core/script/ScriptOrderStore.kt`
   - 排序持久化（`id -> order` JSON，存 `AppSettings`/DataStore），配 JVM 单测。

**不必改**

- `core/script/ScriptStore.kt`、`ScriptSourceImpl.kt`、`ScriptBundle.kt`、`ScriptMenuStore/Runner`、`ScriptLibraryFilter.kt`；
- `core/uikit/ListRow.kt`、`SettingGroup.kt`、`UiSwitch.kt`（二级页继续用）；
- `Nav.kt`（`pushOverlay/toggleOverlay` 已就绪）。

### 4.8 本轮明确不做（数据层 / 网络能力缺口）

| 缺口 | 需要的能力 | 对本页影响 |
|---|---|---|
| 插件库站内检索/一键导入 | 原版 `JSManager` + 官网接口 + 导入协议 | 只做「打开 7 个站点网页」，不做站内检索 |
| 检查脚本更新 / 静默更新 / 更新地址 | 按 GreasyFork 更新地址拉取的网络层 + 版本比较（原版 `JSUpdaterKt`/`JSUpdateDTO`） | 入口可先隐藏或指向说明；不做假按钮 |
| Web 编辑 | 原版本机 `RemoteServerManager` 网页编辑器 | 不做 |
| 外部打开 .js | `ShareUtil.findChooserToDeal(file://)` | 可用系统分享代替（现 `shareOne` 已是分享文件） |
| 分享云剪贴板 ×4 | 原版 `RuleImporterManager` 四种导入端 | 合并为「分享脚本/复制脚本」 |
| 修改加载时机（pageEnd） | `@run-at` 之外的 pageEnd 开关 | 不做（olfact 用 `@run-at`） |
| 排序持久化 | 新存储（§4.9） | 可选做；不做则「拖拽排序」暂缓 |

### 4.9 排序持久化（可选，P1）

原版：`BigTextDO(key="js_list_order")` 存 `name→order` JSON，保存时按当前展示顺序写 `index+1`，读取时缺失项设 `Int.MAX_VALUE`。

olfact 建议：`ScriptOrderStore`（`core/script`，`@Serializable Map<String,Int>` 存 DataStore/AppSettings），
`ScriptStore.list()` 结果按该 map 排序（缺失项保持 `installedAt` 顺序）；
保存时机 = 点「保存排序」且 `query.isBlank()`；搜索中保存 → Toast「当前正在搜索模式，无法保存排序结果」。
单测：map 缺失/乱序/新增脚本的稳定排序。

---

## 5. 验收点（可量化）

| 组 | 验收项 | 期望值 | 验证方式 |
|---|---|---|---|
| 面板 | 面板顶距屏幕顶 | 状态栏高度 + 86dp（±1dp）；外壳 `panelTopDp=86` 不改 | Robolectric 预览 / 截图量像素 |
| 面板 | 顶部圆角 / 顶边 | 16dp 圆角；顶部 1.2dp 描边（`#1F000000→#99999999` 渐变） | 预览取样（共享外壳问题见 history.md C2） |
| 面板 | 遮罩 | `#80000000`，点遮罩 `Nav.pop()` | 预览/手工 |
| 面板 | 面板内边距 | 上 15dp / 下 10dp | 预览测量 |
| 页头 | 高度 / 左右边距 | 44dp；标题左 10dp；按钮右缘 10dp | 预览 |
| 页头 | 标题 | 「网页插件」20sp `#FF333333`，单行省略 | 预览 + 代码 |
| 页头 | 文字按钮 | 两个 66×28dp、8dp 圆角、1dp `#FFF2F2F2` 描边、14sp；顺序「插件库」在左「新增」在右，间距 5dp | 预览 |
| 页头 | 标题右侧图标 | 32×32dp、padding 4dp、位于标题右侧（非右对齐动作区） | 预览 |
| 搜索 | 尺寸/圆角/底色 | 36dp 高 / 8dp 圆角 / `#FFF2F2F2` / 左右 10dp / 上下 5dp | 预览 |
| 搜索 | 文字 | 输入 14sp `#FF222222`，hint「搜索插件名、域名」`#FF888888`，paddingStart 12 / paddingEnd 37 | 预览 |
| 搜索 | 清空按钮 | 32×32dp、padding 4dp、右 margin 5dp；空→INVISIBLE、有字→VISIBLE、点击清空 | 预览 + 单测 |
| 列表 | 列数/底色/内边距 | 2 列；`#FFEEF2F5`；padding 5dp | 预览 |
| 列表 | 卡片尺寸 | 360dp 屏每列 165dp（±1dp）；卡片 minHeight 50dp；四边 margin 5dp；圆角 8dp | 预览测量 |
| 列表 | 间距 | 列间 10dp、行间 10dp；列表左右可见内缩 10dp | 预览 |
| 条目 | 文字 | 标题 16sp `#FF222222` 单行省略；第二行 12sp `#FF222222` 单行省略，间距 3dp | 预览 |
| 条目 | 无多余控件 | 条目内**没有** Switch / chevron / 版本 / 图标 | 代码检查 + 预览 |
| 条目 | 启停底色 | 启用白底 + ripple `#DFDFDF`；停用 `#DFDFDF` 底 | 预览取样 |
| 条目 | 点击/长按 | 点击进编辑；长按弹「请选择操作」；排序模式长按只拖动 | 手工 |
| 长按菜单 | 结构 | 底部弹层、白底 16dp 圆角、标题「请选择操作」20sp、2 列 40dp chip、8dp 圆角、chip 间距 5dp、高度 0.6 屏可滚动 | 预览 |
| 长按菜单 | 项数 | 启用态 17 项、停用态 17 项（第 5/6 项互换）；核心 6 项可点 | 手工 |
| 排序 | 交互 | 长按「拖拽排序」→ 按钮变「保存排序」→ 拖动 → 保存 Toast「排序结果已保存」→ 重进顺序保持；搜索中保存 Toast「当前正在搜索模式，无法保存排序结果」 | 单测 + 手工 |
| 插件库 | 菜单 | 锚定「插件库」按钮，7 个站名与顺序一致，点开对应 URL | 单测（列表常量）+ 手工 |
| 搜索 | 过滤 | 输入即过滤；清空恢复全量；无结果为空列表（不做原版空态或标注增强） | 单测 |
| 空态 | 行为 | 无插件时列表区空白（原版）；如保留 EmptyView 需在验收单标「增强」 | 手工 |
| 入口 | 进入方式 | 主菜单/首页统计/设置入口均以面板页（`Nav.pushOverlay`）打开，遮罩可见 | 手工 |
| 功能保留 | 5 个自有块可达 | 注入开关、依赖刷新、脚本菜单、导入导出、说明：从本页 ≤2 次点击可达；删除撤销仍生效 | 手工清单 |
| 回归 | 现有测试 | `ScriptLibraryTest`、`ScriptDependencyTest`、`ScriptOriginRulesTest`、`SheetRenderPreviewTest` 全绿 | `gradlew test`（具体任务名以项目为准） |
| 视觉 | 渲染预览 | `SheetRenderPreviewTest` 增 `scriptSheet()`，输出 `app/build/preview/script.png`（1080×2340，w360dp-h780dp-xxhdpi）；两列、间距、圆角、文字可人工比对 | Robolectric 预览图 |

---

## 6. 不确定项（XML / 反编译推不出，需截图或真机）

| # | 不确定 | 依据/原因 | 建议验证 |
|---|---|---|---|
| U1 | **原版是两列网格**，不是单列列表 | DEX `initView2` 明确 `GridLayoutManager(context, 2)`；但 `docs/refs` 没有该页截图，无法排除「仅平板/特定版本」 | 真机 6.82 截图；若为单列则 `span=1`，其余尺寸不变 |
| U2 | 面板顶口径 | XML `marginTop=90dp`，运行时覆盖为 `状态栏+86dp`（与历史页同实现）；外壳已按 `86+statusBar` 实现 | 真机量像素（同 history.md U1） |
| U3 | 页头文字按钮的字号/颜色 | 布局 `Button` 未声明 `textSize/textColor`，继承主题 Button 默认；外壳统一 14sp `#333333` | 真机取色/量字高 |
| U4 | 长按弹层 chip 字号/行高 | `item_rect_radius` 的 TextView 未声明 textSize，继承默认（约 14sp）；CardView 高 40dp 定死 | 截图量字高 |
| U5 | 长按弹层高度基准 | `CustomRecyclerViewPopup.getPopupHeight()` = `getScreenHeight() × height`，`height=0.6` 由调用方传入——**已确认是屏幕高 60%**；但 XPopup 是否再夹 `getMaxHeight()`（0.85 屏）未确认 | 真机看高度 |
| U6 | 拖拽排序 confirm 的标题文案 | 该分支 `asConfirm` 只解到正文长串，标题常量未取到（可能为空或「温馨提示」） | 真机长按 → 拖拽排序 |
| U7 | 搜索清空图标外形 | 原版是 `close_circle` PNG（`#F4A7B9` 粉色圆底 X），外壳用 `uikit_ic_close`（灰）；是否改彩色图标需产品定 | 截图对比 |
| U8 | 页头图标图形语义 | `drawable/all_home` = 4 竖条 `#666666` PNG，文件名与「检查更新」语义不符（历史页同图标被用作「一键续看模式」） | 真机截图；或直接自绘同类图标 |
| U9 | 启停是否还有其它入口 | 除长按菜单外，`JSListAdapter` 只给 `btn_bg` 挂了 onClick（=编辑）与 onLongClick（=菜单），未发现开关控件 | 真机点击卡片背景区域确认 |
| U10 | 「分享云剪贴板 2/5/6」四个导入端差异 | 只解到 `RuleImporterManager.share(Importer…)` 四次分支，具体 Importer 常量/文案未展开 | 反编译 `RuleImporterManager` 或真机菜单对比 |
| U11 | 删除确认弹层标题 | `PromptDialog.setTitleText(...)` 的实参常量未取到（正文「您是否想要删除{name}下的JS插件？」已确认） | 真机删除一条 |
| U12 | `ruleEdit` Web 编辑端口/URL 规则 | 只解到 `/ruleEdit#/js?name=` 拼接与 `RemoteServerManager.getServerUrl` | 真机点「Web编辑」看 Snackbar |
| U13 | 排序结果为「显示序」的做法是否要复刻 | 原版注释「此排序结果仅作为显示使用，不会作为网页里面加载顺序的依据」；olfact `ScriptStore` 的 list 顺序也影响注入顺序吗？（需读 `ScriptStore.list()` 消费方） | 代码确认 `enabledFor()` 是否按 list 顺序 |
| U14 | 页面进入/退出动画参数 | `BaseSlideActivity` 面板 `translationY 120dp→0 / 300ms / Decelerate` 已确认；退出 `showCloseAnimation` 参数未展开 | 真机录屏 |

---

## 附录 A：颜色速查（原版实值 → 建议 uikit 命名）

| 用途 | 原版值 | 建议 |
|---|---|---|
| 页面遮罩 | `#80000000`（窗口背景 `half_transparent`） | 已有 `uikit_sheet_scrim`（已对齐） |
| 面板白底 | `#FFFFFFFF` | 已有 `uikit_white` / `uikit_bg_sheet_edge` |
| 面板顶边渐变 | `#1F000000 → #99999999` | 修 `uikit_bg_sheet_edge.xml` 终点（见 history.md C2） |
| 页头标题 | `#FF333333`（black_third） | 已有 `uikit_sheet_title`（已对齐） |
| 条目文字（两行同色） | `#FF222222` | 可直接用字面值或新增 `uikit_sheet_card_text` |
| 停用条目底 / ripple | `#FFDFDFDF` | 新增 `uikit_sheet_card_disabled` / 复用 `uikit_ripple_row` |
| 列表容器底 | `#FFEEF2F5` | 新增 `uikit_sheet_list_bg`（历史页也需要） |
| 搜索底 / 按钮描边 | `#FFF2F2F2` | 已有 `uikit_sheet_search`（已对齐） |
| 搜索 hint | `#FF888888` | 已有 `uikit_sheet_hint`（已对齐） |
| 弹层 chip 底 | `#FFF5F5F5` | 新增 `uikit_pill` 已有近似 `#FFF5F5F5` ✅ |
| 更新弹层按钮字 | `#FF222222` | 复用 |

## 附录 B：原版文案清单（用于字符串比对/验收）

| 场景 | 文案 |
|---|---|
| 页面标题 | 网页插件 |
| 页头按钮 | 插件库 / 新增 / 保存排序 |
| 搜索 hint | 搜索插件名、域名 |
| 搜索清空 contentDescription | 清空 |
| 条目 | （无固定文案；标题 = 名称、第二行 = 域名 / 全局插件（global）） |
| 长按菜单标题 | 请选择操作 |
| 菜单项 | 编辑插件 / Web编辑 / 外部打开 / 分享插件 / 禁用插件 / 启用插件 / 禁用全部 / 启用全部 / 删除插件 / 拖拽排序 / 分享云剪贴板 / 分享云剪贴板2 / 分享云剪贴板5 / 分享云剪贴板6 / 分享插件地址 / 修改加载时机 / 设置更新地址 / 设置静默更新 / 立即检查更新 |
| 插件库 | 使用协议 / Greasy Fork / Script Cat / GFMirror / GFork / OpenUserJS / Userscript Zone / Github |
| 更新 | 检查脚本更新 / 脚本插件更新 / 静默更新 / 一键更新 / 检查更新完毕，没有更新 / 检查更新中，请稍候 1/N / 温馨提示 |
| 启停 Toast | 已禁用插件 / 已启用插件 |
| 删除 | 您是否想要删除{名称}下的JS插件？ / 确定删除 |
| 排序 | 当前正在搜索模式，不支持排序 / 当前正在搜索模式，无法保存排序结果 / 排序结果已保存 / 排序结果还没有保存哦，… |
| 分享 | 插件内容为空！ / 插件内容过长，使用文件形式分享 / 插件地址已复制到剪贴板，分享给他在浏览器访问链接即可快速导入插件 / 当前插件未保存最新版更新地址，无法分享 |
| Web编辑 | 已复制链接，请在同一WiFi下的电脑上打开链接： / 出现错误：获取不到本机IP！ |

## 附录 C：复核方式（不改任何文件）

```powershell
$aapt2 = 'D:\Documents\deepseek-harness\default-workspace\.tools\android-sdk\build-tools\37.0.0\aapt2.exe'
$apk   = 'D:\Documents\deepseek-harness\default-workspace\.tools\tmp\parity_orig.apk'
$orig  = 'D:\Documents\deepseek-harness\default-workspace\.audit\olfact-parity-20261219\orig'

# 布局 / drawable
& $aapt2 dump xmltree --file res/fR.xml $apk   # activit_js_list
& $aapt2 dump xmltree --file res/eB.xml $apk   # item_js_rect_radius（本页条目）
& $aapt2 dump xmltree --file res/0v.xml $apk   # pop_xiu_tan_result（请选择操作弹层）
& $aapt2 dump xmltree --file res/0T.xml $apk   # item_rect_radius（弹层 chip）
& $aapt2 dump xmltree --file res/Mo1.xml $apk  # shape_top_border_radius

# 资源取值：在 resources.txt 搜 `0x7f0600xx`，下一行即 ARGB
Select-String -Path "$orig\resources.txt" -Pattern 'resource 0x7f06002c '
```

DEX 侧复核（无需 jadx）：把 APK 里的 `classes2.dex` 取出后用 `dexdump -d` 定位类
`Lcom/example/hikerview/ui/js/JSListActivity;` / `JSListAdapter;`，用
`Select-String 'const v\d+, #float .*#7f0d00d0' -Context 8,2` 找到 `inflate` 的 layout id，
再到 `resources.txt` 反查 layout 名（本文 §0.3 的判定链即可复现）。

---

## 第二轮深度落地

> **最终状态见 [README](README.md)「收口审查中修掉的真实问题」及最终源码。** 下文是第二轮施工记录：
> 之后又修复排序草稿被刷新清空、搜索/排序视图重建、批量启停校验、真实落盘回执、命令移除、
> include/exclude 展示与头 `@name` 重命名；新增的数据字段与存储实现以最终源码为准。

> 本轮把卡片绑定、长按菜单、启用/停用、排序按原版 6.82 的实现补齐。改动范围：
> `app/.../ui/settings/pages/ScriptFragment.kt`（重写渲染/交互）+ 同目录新增
> `ScriptActionsSheet.kt`（「请选择操作」弹层）、`ScriptOrderStore.kt`（显示顺序持久化）。
> 未改 `core/uikit/**`、`Nav.kt`、`Menu*`、`HomeFragment.kt`、`app/src/test/**` 或其它页面。
> 证据续用 `E3`（dexdump）与 `E1`（aapt2 资源/布局），复核命令见附录 C。

### 1. 反编译确认的关键事实（本轮新增/复核）

| # | 类/方法（dexdump） | 确认内容 |
|---|---|---|
| A1 | `JSListAdapter.onCreateViewHolder` | `LayoutInflater.inflate(0x7f0d00d0, parent, false)` = `item_js_rect_radius` |
| A2 | `JSListAdapter$ArticleListRuleHolder.<init>` | 只找 3 个控件：`btn_bg`(0x7f0a010b, View)、`item_rect_text`(0x7f0a0359)、`item_rect_text_desc`(0x7f0a035a) |
| A3 | `JSListAdapter.onBindViewHolder` | `name.split("_")`；`len<=1 ? parts[0] : StringUtil.arrayToString(parts,1,"_")` 作标题；第二行 `parts[0].equals("global") ? "全局插件（global）" : parts[0]`；底色只切 `btn_bg`：`isEnable()` → `getDrawable(0x7f08033f ripple_white)`，否则 `0x7f080337 ripple_disabled_grey`；点击/长按都挂在 `btn_bg`（`lambda$onBindViewHolder$0/$1`），holder 内无 Switch/图标/版本控件 |
| A4 | `item_js_rect_radius`（`res/eB.xml`） | root RelativeLayout match×wrap；CardView `margin 5dp`、`minHeight 50dp`、`cardCornerRadius 8dp`、`cardElevation 0`；内层 `btn_bg` padding 5dp vertical；标题 16sp `@color/blackText`(#FF222222) `maxLines=1 ellipsize=end`；第二行 12sp `@color/black_666`(#FF222222) `marginTop=3dp`；两份文字都无 padding |
| A5 | `JSListActivity.initView2` | `GridLayoutManager(getContext(), 2)`；`setItemAnimator(new DefaultItemAnimator())`；面板 `js_list_bg` 运行时 `topMargin = getStatusBarHeight() + dpToPx(86)`；root `js_list_window` 点击 → `finish()`；`js_list_add` 点击 → `lambda$initView2$1`；`menu_icon` 点击 → `asAttachList(["检查脚本更新"])` |
| A6 | `JSListActivity$2.onClick` | 点条目 = `Intent(JSEditActivity).putExtra("dom", rule.getName())` |
| A7 | `JSListActivity$2.onLongClick` | `if (isSorting) return`；按 `isEnable()` 二选一数组（**17 项**，`filled-new-array` 顺序即菜单顺序）；弹层 `CustomRecyclerViewPopup.withTitle("请选择操作").height(0.6f).with(items, 2, listener)`，XPopup `borderRadius(dpToPx(16))` |
| A8 | `JSListActivity$2$1.click` | `sparse-switch`（19 case）。逐项：编辑插件=JSEditActivity(dom)；禁用/启用插件=`JSManager.enableJsByFileName(name,false/true)` + `refreshData()` + Toast「已禁用插件/已启用插件」；禁用全部/启用全部=`asConfirm("温馨提示","确定禁用全部插件吗？"/"确定启用全部插件吗？")` → `enableAllJs` → Toast「已禁用全部插件/已启用全部插件」；删除插件=`PromptDialog` `setDialogType(1)` + 标题「温馨提示」+ 正文「您是否想要删除{name}下的JS插件？」+ 按钮「确定删除」；拖拽排序=搜索框非空则 Toast「当前正在搜索模式，不支持排序」，否则 confirm → `isSorting=true` + 按钮「保存排序」；外部打开=`ShareUtil.findChooserToDeal("file://"+getFilePathByName(name))`；分享插件=空则 Toast「插件内容为空！」、>10240 字符则「插件内容过长，使用文件形式分享」+文件分享、否则剪贴板 `name@base64://…` + `AutoImportHelper`；Web编辑=本机 `RemoteServerManager` + 剪贴板链接；云剪贴板×4=`RuleImporterManager.share(Importer.Num1/2/5/6,…)`；分享插件地址=`JSUpdaterKt.getGreasyUpdateDTO(name).url` 空则 Toast「当前插件未保存最新版更新地址，无法分享」；修改加载时机=pageEnd 翻转；设置更新地址=`PromptDialog`+`findUpdateUrl`；设置静默更新=confirm「后台静默更新」；立即检查更新=`checkUpdate(name,url)` |
| A9 | `JSListActivity$4`（`ItemTouchHelper.Callback`） | `isLongPressDragEnabled()` = `isSorting`；`getMovementFlags`：Grid→`makeMovementFlags(15,0)`、Linear→`makeMovementFlags(3,0)`、其它 0；`onMove` 交换 `rules` 后 `notifyItemMoved(from,to)`；`clearView`→`notifyDataSetChanged()`；`onSelectedChanged` 非 IDLE 时 `Vibrator.vibrate(70)`（catch） |
| A10 | `lambda$initView2$1`（页头按钮） | 文字=="新增" → 新建；否则（保存排序）：`rules.size != allRules.size` → Toast「当前正在搜索模式，无法保存排序结果」并 return；按钮文字复位「新增」；`orderMap.put(rules[i].name, i+1)`；写 `BigTextDO(key="js_list_order", value=JSON.toJSONString(orderMap))`；Toast「排序结果已保存」；`isSorting=false` |
| A11 | `refreshData` + `JsRule.compareTo` | 全量重读后读 `BigTextDO("js_list_order")` → 逐条 `setOrder`，**没有记录的设 `Integer.MAX_VALUE`** → `Collections.sort`（`compareTo`：先 `order` 差，相等再 `name.compareTo`）；没有记录时**完全不排序** |
| A12 | `JSListActivity$1.afterTextChanged` | 空输入 → 清空图标 INVISIBLE、`rules=allRules`；非空 → 图标 VISIBLE、`rules = allRules.filter { name 非空 && name.contains(输入) }`（**大小写敏感，只比 name**）；`notifyDataSetChanged`；**没有空态视图** |
| A13 | `JSListActivity.onBackPressed` | 按钮文字 != "新增" → `asConfirm("温馨提示", "排序结果还没有保存哦…确定不保存强制退出该页面？")`，确认 → `finish()`；否则 super |
| A14 | `res/2Z.xml` / `res/bC2.xml` | `ripple_white` = ripple `#FFDFDFDF` over `@color/white`；`ripple_disabled_grey` = ripple `#FFDFDFDF` over `#FFDFDFDF` |
| A15 | `res/0v.xml` + `res/0T.xml` + `res/R62.xml`/`res/iO.xml`/`res/x-.xml` | 弹层外壳：白底**仅顶部 16dp 圆角**（`bg_round`），标题 20sp `#FF000000` padding 15dp maxLines 1，列表 padding 10dp + marginBottom 10dp + `shape_top_border`（白底 + 0.8dp 顶部 `#FFEEEEEE`），关闭图标 36dp `visibility=2`；chip：CardView 40dp 高 / margin 5dp / 8dp 圆角 / elevation 0 / 文字 `#FF222222` 居中 + `ripple_grey`（`#FFF5F5F5` 底 + `#FFDFDFDF` 波纹）/ 左右 padding 3dp / 无 textSize（主题默认 14sp） |

页头/搜索/面板尺寸与第一轮 §1/§1.2 一致，本轮复核无出入（44dp 页头、66×28dp 文字按钮、36dp/8dp 搜索条、列表 `#FFEEF2F5` + padding 5dp、面板 top = 状态栏 + 86dp）。

### 2. 本轮落地

**2.1 卡片绑定（`ScriptCardAdapter`）** — 按 A1~A4 逐层还原：
```
RelativeLayout (item root, match×wrap)
└ CardView (margin 5dp / minHeight 50dp / radius 8dp / elevation 0 / 白底 + clipToOutline)
  └ LinearLayout btn_bg (padding 5dp, vertical)   ← 背景切换 + 点击 + 长按都在这层
    ├ 标题 16sp #FF222222 maxLines=1 ellipsize=end
    └ 第二行 12sp #FF222222 maxLines=1 ellipsize=end marginTop 3dp
```
- 底色：启用 = ripple `#FFDFDFDF` over 白；停用 = ripple `#FFDFDFDF` over `#FFDFDFDF`（A14 等价，`RippleDrawable` 运行时构造，未新增资源）。
- 点击 → 编辑（原版进 `JSEditActivity`）；长按 → 「请选择操作」；**排序模式长按不弹菜单**（只交给拖动，A7）。
- 内容映射：原版 `name` 是 `域名_插件名`。olfact `name` 是纯脚本名，所以仅在「`_` 前一段确实等于本脚本某个 `@match` 域名」时按原版拆标题/域名；否则标题=`name`，第二行=第一个可解析域名，无域名（全站通配）→「全局插件（global）」。
- 网格：`GridLayoutManager(2)`、列表 `#FFEEF2F5` + `padding 5dp` + `clipToPadding=false`、`DefaultItemAnimator`（A5）。

**2.2 长按菜单（`ScriptActionsSheet`）** — 按 A7/A15 还原：白底顶部 16dp 圆角、标题 20sp `#000000` padding 15dp、2 列 40dp chip（8dp 圆角、四边 5dp、`#FFF5F5F5` + `#FFDFDFDF` 波纹、14sp `#FF222222` 居中单行、左右 3dp）、列表 padding 10dp + 底部 10dp、顶部 0.8dp `#FFEEEEEE` 细线、**高度 = 屏幕高 60%**、遮罩 0.45。

菜单项 = 原版 17 项原位序（第 5/6 项按启用状态二选一）+ 3 项 olfact 增强：

| # | 启用中 | 已停用 | 落地 |
|---|---|---|---|
| 1 | 编辑插件 | 编辑插件 | ✅ 打开编辑弹窗 |
| 2 | Web编辑 | Web编辑 | ⬜ 置灰（原版本机网页编辑服务未移植） |
| 3 | 外部打开 | 外部打开 | ✅ 写缓存 `.user.js` + `ACTION_VIEW` chooser |
| 4 | 分享插件 | 分享插件 | ✅ 导出 `.user.js` 文件分享 |
| 5 | **禁用插件** | **启用插件** | ✅ `ScriptStore.setEnabled` + 原版 Toast |
| 6 | **禁用全部** | **启用全部** | ✅ 原版 confirm 文案 → 逐条 setEnabled |
| 7 | 删除插件 | 删除插件 | ✅ 原版 PromptDialog 文案（标题/正文/「确定删除」） |
| 8 | 拖拽排序 | 拖拽排序 | ✅ 排序模式 + 持久化 |
| 9~12 | 分享云剪贴板 / 2 / 5 / 6 | 同 | ⬜ 置灰（原版 RuleImporter 导入端） |
| 13 | 分享插件地址 | 同 | ⬜ 置灰（api 脚本模型无更新地址字段） |
| 14 | 修改加载时机 | 同 | ⬜ 置灰（olfact 用 @run-at，无 pageEnd） |
| 15 | 设置更新地址 | 同 | ⬜ 置灰（无更新地址存储） |
| 16 | 设置静默更新 | 同 | ⬜ 置灰（无静默更新链路） |
| 17 | 立即检查更新 | 同 | ⬜ 置灰（无更新检查网络层） |
| +1 | 复制代码 | 同 | ✅ olfact 增强（剪贴板，替代原版剪贴板分享） |
| +2 | 重命名 | 同 | ✅ olfact 增强（回读校验：正文带 `@name` 头时如实提示「以正文为准」） |
| +3 | 查看信息 | 同 | ✅ olfact 增强（名称/版本/状态/加载时机/匹配/授权/依赖/来源/正文字数） |

置灰项保留原版位置，点一下用 Toast 说明缺什么，不做静默失效；不再用点击直接弹删除确认。

**2.3 启用/停用** — 与原版一致：无 Switch，卡片底色表达状态；入口只有长按菜单（单个 + 全部）。
单个切换后 Toast「已启用插件 / 已禁用插件」，全部切换前置 confirm 文案同原版，成功 Toast「已启用全部插件 / 已禁用全部插件」（有失败项时追加「N 个未生效」）。

**2.4 排序/拖拽** — 复刻 A9/A10/A11/A13：
- 长按 → 「拖拽排序」：搜索中 Toast「当前正在搜索模式，不支持排序」；否则原版长 confirm → `isSorting=true`，页头「新增」文字变「保存排序」。
- `ItemTouchHelper.Callback`：`isLongPressDragEnabled=isSorting`；Grid `makeMovementFlags(15,0)`、Linear `(3,0)`；`onMove` 交换 + `notifyItemMoved`；`clearView` → `notifyDataSetChanged`；选中震动 70ms。
- 保存：`rules.size != allRules.size` → Toast「当前正在搜索模式，无法保存排序结果」；否则按钮复位「新增」→ 按当前显示顺序写 `id -> index+1` → Toast「排序结果已保存」→ 退出排序模式。
- 返回键/点遮罩：排序未保存时「温馨提示」+ 原版长文案确认，确认后退出（不保存）。
- **数据层缺口（如实记录）**：`core`/`api` 的 `UserScript` 都**没有 `order` 字段**，顺序不能写进脚本元数据。新增 `ScriptOrderStore`：把同一个 `map` 形状（JSON）存进 DataStore 设置项 `script.list_order`，排序规则照 A11（`order` 升序、缺失 `Int.MAX_VALUE`、同序按 `name`，空表则不排序）。这是真实落盘（退出重进保持、随备份走），不是内存假排序；键用脚本 `id`，改名/重装不丢顺序。

**2.5 页头** — 复核行为：原版「插件库」= 7 个站点 attach list（Greasy Fork / Script Cat / GFMirror / GFork / OpenUserJS / Userscript Zone / Github），「新增」= 进编辑页新建。olfact 无内置商店，**保留「导入」文字按钮占「插件库」的位置**（66×28dp，与「新增」同高同款，不缩成图标），「新增」保持最右；「更多」32dp 图标承载原版没有的注入开关/依赖/菜单命令/导入导出/说明。

**2.6 空态与搜索** — 已确认原版**没有空态视图**（`refreshData` 只清列表+重填；布局里也没有空态容器），本轮**删除**第一轮的 `EmptyView`：无脚本或搜索无结果时就是空白列表 + `#FFEEF2F5` 底色。搜索仍用 `ScriptLibraryFilter`（原版只比 `name` 且大小写敏感；olfact 扩展为名称/域名/版本/规则/描述，hint 文案与原版一致，作为增强保留）。

**2.7 删除** — 确认文案完全对齐原版（标题「温馨提示」、正文「您是否想要删除{name}下的JS插件？」、按钮「确定删除」），保留 olfact 的删除撤销 Snackbar（原版没有，属增强）。

### 3. 仍缺（不做假实现）

| 缺口 | 原因 | 现状 |
|---|---|---|
| 插件库（7 站） | olfact 无内置脚本商店与导入协议 | 页头用「导入」占位；站点列表未做 |
| Web 编辑 | 原版本机 `RemoteServerManager` 网页编辑器 | 菜单项置灰 |
| 分享云剪贴板 ×4 | 原版 `RuleImporterManager` 的四个导入端 | 置灰；用「复制代码」替代剪贴板分享 |
| 分享插件地址 / 设置更新地址 / 设置静默更新 / 立即检查更新 | `GreasyUpdate` 更新地址存储 + 拉取比较版本的网络层 | 置灰；页头也没有「检查脚本更新」入口 |
| 修改加载时机 | 原版 `pageEnd` 开关；olfact 注入时机由 `@run-at` 决定 | 置灰 |
| 分享插件的剪贴板形态 | 原版复制 `name@base64://…` 导入命令，olfact 无该导入协议 | 落为文件导出（`.user.js` 分享） |
| 排序写入脚本元数据 | `UserScript` 无 `order` 字段 | 顺序存 DataStore `script.list_order`（见 2.4） |

### 4. 编译与验证

- 本轮验收命令（唯一 tmpdir）：
  ```powershell
  $env:JAVA_HOME='<workspace>\.panelfm-tools\jdk21\jdk-21.0.13.1+2'
  $env:GRADLE_USER_HOME='<workspace>\.tools\gradle-home'
  $env:ANDROID_HOME='<workspace>\.tools\android-sdk'; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
  $env:JAVA_TOOL_OPTIONS='-Djava.io.tmpdir=<repo>\build\tmp-gradle-deep-plugin -Duser.home=<workspace>\.tools\robolectric-home'
  .\gradlew.bat --offline :app:compileDebugKotlin
  ```
  结果：**BUILD SUCCESSFUL**（2026-12-19 09:47 与 09:56 两次实跑 ``:app:compileDebugKotlin`` 均通过；本轮复跑期间同批其它页面
  （download / bookmark / player）的在途未保存改动一度让整模块编译失败，等它们落盘后复跑即通过，与本页三个文件无关）。
- 未执行/未验证：`testDebugUnitTest`、`lintDebug`、真机手势（长按/拖拽/弹层高度观感）。`PrimaryPagesRenderTest` 里 `ScriptFragment` 的预览图（`app/build/preview/page-plugin.png`）未在本轮重跑，空列表下应是一块 `#EEF2F5` 空白 + 面板外壳。
- 视觉不确定性沿用第一轮 U3/U4/U5：页头按钮字号、chip 字号（本轮取 Android 主题默认 14sp）、弹层高度是否被 XPopup 再夹。
