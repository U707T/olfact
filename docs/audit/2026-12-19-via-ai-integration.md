# Via 7.6.1 AI 集成取证 → olfact AI 重设计映射（2026-12-19）

本文件只记录**本地取证结果**与 olfact 的映射决策，不含原版代码。取证对象是用户提供的本地 APK：

| 项 | 值 |
|---|---|
| APK | `C:\Users\Qdzx\.dsh\mobile-inbox\2026-12-19\Via_7.6.1.apk` |
| 包名 / 版本 | `mark.via.gp`，versionCode `20261210`，versionName `7.6.1` |
| 大小 / SHA-256 | 4,339,007 B / `F52F210F32EF103AA786F80F3592C69308DFD0B3793B5D0FCE04513BB683C461` |
| 资源工具 | `.tools\android-sdk\build-tools\36.0.0\aapt2.exe`（`dump resources` / `dump xmltree`）、`aapt.exe`（`dump --values resources`） |
| 代码工具 | `.tools\android-sdk\build-tools\36.0.0\dexdump.exe -d`（单 dex，用于查资源引用落在哪个类/方法） |

原 APK 不随仓库分发；下面的资源 id、APK 内路径、类名（Via 已混淆）都可回查该包。

复现命令（Windows PowerShell，从工作区根目录执行）：

```powershell
$aapt2 = '..\.tools\android-sdk\build-tools\36.0.0\aapt2.exe'   # 工作区根目录下为 .tools\...
$aapt2 dump resources <apk> > via_resources.txt
$aapt2 dump xmltree <apk> --file 'r/d/ao.xml'      # 图标矢量
$aapt   dump --values resources <apk> > via_values.txt
dexdump -d classes.dex > via_dex_dump.txt         # 资源引用定位
```

> Via 的资源文件被整体改名为 `r/<type>/<name>.xml`（`drawable` → `r/d/`、`layout` → `r/f/`），
> 资源项名也按字母序重排（`drawable/ai`、`layout/a0` 都不是语义名）。**判断语义只能看被引用的
> 字符串资源（如内容描述 `ic_menu_ai`）与实际使用位置**，不能按资源项名猜。

---

## 1. 关键资源清单

| 资源 | id | APK 内文件 | 关键内容 |
|---|---|---|---|
| `drawable/ao` | `0x7f080034` | `r/d/ao.xml` | **Via 真正的 AI 图标**：24dp 聊天气泡描边 + 两个圆点；内容描述 `string/wh`（`0x7f11037c`）= `"ic_menu_ai"` |
| `drawable/ai` | `0x7f08002e` | `r/d/ai.xml` | 四角星形描边；内容描述 `string/wi`（`0x7f11037d`）= `"ic_bookmark"`，是书签星标，**不是 AI 入口图标** |
| `string/c1` | `0x7f110067` | — | `"AI"` |
| `string/c2` | `0x7f110068` | — | `"AI prompt"` / `"AI 提示词"` |
| `string/c3` | `0x7f110069` | — | `"AI service provider"` / `"AI 服务提供商"` |
| `string/c4` | `0x7f11006a` | — | `"AI settings"` / `"AI 设置"` |
| `string/pa` | `0x7f110268` | — | `"Open AI panel"` / `"打开 AI 面板"` |
| `string/o5` | `0x7f11023d` | — | `"New thread"` / `"新主题"` |
| `string/cn` | `0x7f11007f` | — | `"Assistant"`（会话里助手消息的角色标签） |
| `color/ai` | `0x7f060039` | — | `#FFFFFFFF`（AI 图标/前景的白色 tint 槽位） |
| `dimen/ai` | `0x7f07004a` | — | `10dp` |
| `attr/ai` | `0x7f040038` | — | 自定义 attr（`<bag>`） |
| `dimen/c / d / e` | `0x7f070004/6/7` | — | `13dp / 48dp / 54dp`：Via 顶部工具条的触控尺寸/内边距 |
| `color/n` | `0x7f060013` | — | `#30808080`：AI 面板输入框/气泡容器的半透明灰 |

Via 的界面基本是**代码构建**的：全包只有 **31 个 layout**（`layout/a`…`layout/a4`，文件 `r/f/*.xml`），
AI 设置页、AI 会话面板都没有对应 layout XML，这一点与 olfact 现在用代码拼 UI 的方式一致。

图标描边宽度不是写死的：`r/d/ao.xml`、`r/d/ai.xml` 的 strokeWidth 都是 `?0x7f04002c`。
在 `aapt dump --values resources` 里该 attr 在基础主题 `style/b`、`style/c`、`style/e` 中引用
`dimen/a6 = 7.0`，另有主题引用 `dimen/af = 5.923`。viewport 是 96，所以 24dp 下实际描边约
**7 / 96 × 24 ≈ 1.75dp**（另一套约 1.48dp）——细描边、单色、随主题 tint。

### 1.1 两个候选图标的实际用法（重要修正）

- `drawable/ao`（气泡）：在 `Lls;.a(Context,int)` 的「设置项图标」分支里与 `string/c1 = "AI"` 成对出现；
  在 AI 会话面板 `Lv90;.X2` 里作为「新主题」按钮图标；在 `Lg62;.a(Context,int)`（菜单项图标表）里与
  `string/wh = "ic_menu_ai"` 成对。结论：**它才是 Via 的 AI 图标**。
- `drawable/ai`（四角星）：`Let0;.l3` 在「已添加书签」toast 中使用；菜单图标表里与
  `string/wi = "ic_bookmark"` 成对；`Lm93;<clinit>` 的图标选择表里也以 `ic_bookmark` 名称登记。
  结论：它是**书签星标**，不是 AI 图标。任务线索里「`drawable/ai` = AI 图标」按资源名推断，
  经使用位置核对不成立。

两者都是 `stroke-only`（`strokeColor=#ff000000`、`strokeLineCap/Join=round`、无 fill），
显示时由 `Lt93.a(Context, drawableId, contentDescId)` 这类工具按主题 tint，所以原色不是写死的绿色/彩色。

---

## 2. AI 设置界面结构（Via）

资源引用定位到的类（Via 混淆名，括号内是职责判断）：

| 类 | 职责 |
|---|---|
| `Lda0;` | 「AI 设置」页（Fragment）：标题 `string/c4`，两行入口 |
| `Lsb0;` | 「AI 服务提供商」列表页（Fragment）：工具条 + 空态 + 列表 |
| `Lvw0;` | provider / model 编辑页：`string/bf = "Add model"`、`string/nr = "Model ID"`、`string/t_ = "Select model"` |
| `Lra0;` | 「AI 提示词」页：`string/c2 = "AI prompt"`、`string/vl = "System prompt"` |
| `Lg62;` | 菜单项 → 图标 + 标题映射（含 `string/pa = "Open AI panel"`） |
| `Lv90;` + `Ll80;` | AI 会话面板 + 消息列表 Adapter（也负责模型选择菜单 `M3`，见第 3 节） |

### 2.1 设置入口页（`Lda0;`）

- 标题由 `gl3.a(fl3, string/c4)` 设置 → **“AI 设置”**。
- `j3(Lb60;)` 构建两行设置项（`Lxi3` 模型）：
  1. 类型 1：标题 `string/c3 = "AI 服务提供商"`，值是当前供应商名；没有时用 `string/oh = "None"`；
  2. 类型 2：标题 `string/c2 = "AI 提示词"`。
- `k3(Context)` 同时注册这两行到设置搜索索引（父项 `string/c4`）。
- `V1` 里 RecyclerView + LinearLayoutManager + ItemAnimator，并接入
  `mark.via.settings.search.SettingsSearchLocator` —— 与项目现有的「设置页 = 列表 + 搜索」结构同构。

### 2.2 供应商列表页（`Lsb0;`，纯代码构建）

`A1(LayoutInflater, ViewGroup, Bundle)` 返回的视图树（按构建顺序）：

```
RelativeLayout (root, MATCH_PARENT)
├─ LinearLayout (header, MATCH_PARENT × wrap, horizontal)
│   ├─ ImageView 返回（54dp 触控位；drawable/p 圆形按压背景；padding 13dp）
│   ├─ TextView 标题（string/c4 “AI 设置”，粗体；layout_weight=1）
│   ├─ ImageView 添加（drawable/a3 + string/vo="ic_add"）
│   ├─ ImageView 设置（drawable/dl + string/xx="ic_settings"）
│   └─ ImageView 关闭（drawable/am + string/vs="ic_close"）
├─ TextView 空态（q0；列表为空时 VISIBLE，否则 GONE；string/i5 “未配置 AI 服务提供商”）
└─ RecyclerView 供应商列表（p0）
```

- 空态文本 `string/i5 = "No AI service provider" / "未配置 AI 服务提供商"`；
  未正确配置时还有 `string/i3 = "AI service provider invalid"`。
- 列表数据来自 `q3/t3`（`s70` ViewModel + `qy1` 列表 Adapter），行内是供应商名/模型，
  点击进入编辑页；工具条三个按钮分别是添加、设置、关闭。
- 工具条尺寸证据：`dimen/e = 54dp`（触控位）、`dimen/d = 48dp`、`dimen/c = 13dp`（内边距）、
  `drawable/p`（圆形按压背景）、标题 16sp 粗体。

### 2.3 provider/model 编辑

- 字段字符串：`string/nr = "Model ID"`、`string/t_ = "Select model"`、`string/bf = "Add model"`、
  `string/c2 = "AI prompt"`、`string/vl = "System prompt"`。
- 结构是「供应商 → 模型列表 → 选择/添加模型」，AI 提示词是独立一页（可多条）。
- 与 olfact 的差距：olfact 的 `ProviderStore` 一个供应商只有一个 `model` 字符串，且没有模型列表接口。
  本轮不改存储结构，因此**不伪造“选择模型/添加模型”按钮**，只保留“供应商 + 模型字段”的编辑。

---

## 3. AI 会话面板（Via `Lv90;` + `Ll80;`）

`Lv90` 是 Fragment（`superclass Loc;`），`A1` 里用 771 条指令搭出整个面板：

```
RelativeLayout (root)
├─ LinearLayout (header)
│   ├─ ImageView 返回/主题列表（drawable/p 背景，string/yd = "Threads" / “所有主题”）
│   ├─ TextView 标题（粗体、单行、省略号；默认 string/o5 = "New thread" / “新主题”）
│   └─ ImageView 更多（drawable/cl = ic_overflow，string/nt = "More"）
├─ RecyclerView 消息列表（p0；Adapter = Ll80）
├─ TextView 空态（w0；无消息时显示）
├─ RecyclerView 主题/横向列表（r0）
└─ LinearLayout 输入条
    ├─ EditText（t0；hint string/mz = "Message" / “消息”；multiline、maxLines=5、minLines=1；
    │   gravity=TOP|START；圆角背景 = color/n + 主题描边）
    └─ ImageView 发送/停止（u0）
```

关键行为（方法级证据）：

| 交互 | Via 实现证据 |
|---|---|
| 消息行 | `Ll80.v()`：竖向 LinearLayout + 角色标签 `Ll80.m()`（`string/cn = "Assistant"`，粗体、全大写）+ 正文 TextView（`Ll80.o()`：`setTextIsSelectable(true)`、链接 movement、自定义文本选择菜单） |
| 自定义选择菜单 | `Ll80.o()` 注册 3 项：`string/f0 = "Copy all"`、`string/ar = "Preview"`、`string/y = "Delete"` |
| 复制的长按菜单 | `Ll80.t()` 给消息挂点击/长按监听；`Lv90.O3(jx1, View)` 弹出 Copy all / Preview / Delete |
| 流式跟随 | `Lv90.w3()`：`RecyclerView.q1(adapter.g()-1)`，滚动到最后一条 |
| 发送/停止切换 | `Lv90.R3(boolean)`：发送键在 `drawable/dk`（`string/xw="ic_send"`，`string/ta="Send"`）与 `drawable/dq`（`string/xz="ic_stop"`，`string/uv="Stop"`）之间切换；`Lv90.z3()` 控制输入框无焦点时按钮显隐 |
| 空态/状态 | `Lv90.i3(TextView)` 设置空态颜色/文本外观；`Lv90.p3(TextView)` 单行粗体标题样式 |
| 模型选择 | `Lv90.M3()`：`string/t_ = "Select model"` + `string/iu = "Export thread"`（同一入口的更多菜单） |
| 清空会话 | `Lv90.F3()`：`string/e_ = "Clear messages"`（清空消息）+ 二次确认 `string/er = "Confirm to clear"` |
| 复制提示 | `Lv90.q3()`：`string/z6 = "Text copied successfully"` toast |
| 新建主题 | `Lv90.X2()`：`drawable/ao`（AI 气泡图标）+ `string/o5 = "New thread"` |
| 主题标题 | `Lv90.I3()`：无标题时用 `string/a0j = "Untitled"` / “无标题” |

会话面板的视觉尺寸证据：

- 消息行：`16dp` 内边距（`ku3.F(1,16)`），角色标签 4dp 上/下间距，正文容器 8dp 内边距；
- 气泡容器圆角由 `cs0` 圆角背景构建（`color/n = #30808080` 做底/描边，描边宽度取主题 `Lk50/ok3` 值）；
- 输入条背景同一套圆角 drawable（`color/n` 半透明灰 + 主题色描边），EditText 无边框；
- 工具条：54dp 触控位（`dimen/e`）、48dp（`dimen/d`）、13dp 内边距（`dimen/c`）。

**Via 没有多轮“追问”之外的复杂对话管理**：主题（thread）列表 + 消息列表 + 输入框 + 发送/停止 + 清空/导出，
没有附件、没有工具调用、没有 markdown 渲染。olfact 的会话按这个范围实现，不引入 Material3 或新依赖。

---

## 4. olfact 映射决策

### 4.1 AI 图标

| 决策 | 内容 |
|---|---|
| 几何 | 采用 Via **`drawable/ao`（AI 气泡）** 的路径数据：24dp / 96 viewport、气泡描边 + 两个圆点 |
| 着色 | 改为项目其它动作图标的 `#FF222222` 单色、`strokeColor` 可被 `ImageView.imageTintList` 着色；**不用 Via 的彩色**，也不保留原 `?attr` 引用 |
| 描边 | 保留 Via 的 `7/96` 比例（24dp 下约 1.75dp），`round` cap/join |
| 不采用 | `drawable/ai`（书签星标）不用于 AI；原 olfact `ic_ai`（绿色 “AI” 字标）替换掉 |
| 新增 | `ai_ic_send.xml`（发送箭头）、`ai_ic_stop.xml`（圆角方块），对应 Via 的 `ic_send` / `ic_stop` 状态切换 |

> 跨范围提示：主菜单 `MainMenuSheet` 与 `SettingsFragment` 目前仍引用 `orig_m_ai`（6.82 的绿色 AI 字标，32dp，`tint=false`）。
> 这两个文件不在本次写权限内，需要 `browser-menu` 接线时把入口图标换成新的 `R.drawable.ic_ai`（并按普通动作图标 tint）。
> 否则会出现「设置页/菜单仍是绿色字标、AI 会话里是单色气泡」的割裂。

### 4.2 会话界面：Fragment 而不是 bottom sheet

选择 **`AiAssistantFragment`**（`Nav.push` 进入页面），理由：

1. 多轮对话是持续状态：需要完整高度、返回栈、IME `adjustResize`（Activity 已配置）与 View 重建后的恢复；
   项目现有 `Sheet` 是 Dialog + `WRAP_CONTENT`，用于一次性结果，键盘弹出与返回栈都不适合会话；
2. 会话要能滚动历史、输入框保持焦点、发送/停止切换——这些是页面级行为；
3. 复用项目现有导航（`Nav.push`）与 `ChromeAware`（隐藏底栏），不新增依赖，不改 `AndroidManifest`。

Via → olfact 结构映射：

| Via AI 面板 | olfact `AiAssistantFragment` |
|---|---|
| 返回/主题 + 标题 + 更多 | 关闭按钮 + “AI 助手”标题 + 当前供应商/模型 chip（点击切换供应商）+ “清空” |
| 消息 RecyclerView + 角色标签 + 可选中正文 | ScrollView + 消息列表：用户右侧气泡、助手左侧卡片（“AI”标签 + 可选中的流式正文） |
| 发送/停止按钮 | 输入框右侧按钮：`ic_send`/`ai_ic_stop` 随流式状态切换，tint 用主题色 |
| 空态 TextView | 自定义空态：AI 图标 + 引导文案；无供应商时给“去设置” |
| 清空消息 + 二次确认 | 标题栏“清空” + `AlertDialog` 二次确认 |
| 消息长按 Copy all / Delete | 助手消息卡片底部“复制”；失败时“重试”；整条消息文本可长按选中复制 |
| 流式滚动跟随 | `ScrollView` 仅在用户停留在底部时自动跟随（8.4 节） |
| 新建主题 / 选择模型 | 快捷动作 chips：总结本页 / 翻译本页 / 翻译选中 / 新对话；供应商 chip 切换当前供应商 |

### 4.3 入口与模式

`AiMode` 固定为 `CHAT / SUMMARY / TRANSLATE_PAGE / TRANSLATE_SELECTION`：

- `CHAT`：空会话，可输入问题或用快捷动作；
- `SUMMARY` / `TRANSLATE_PAGE`：打开后自动读取当前页正文并发出第一轮请求；
- `TRANSLATE_SELECTION`：优先用 `seedText`，否则读取 `window.getSelection()`。

旧入口 `summarize/translatePage/translateSelection` 签名保留，内部转调 `openAssistant`。
页面正文仍然通过 `ActiveSurface` 的 `evaluateJavascript` 获取：
总结走 `document.documentElement.outerHTML` + `ReadabilityExtractor`（复用旧逻辑），
翻译/问答走 `document.body.innerText`（复用旧逻辑），划词走 `String(window.getSelection())`。

**注意生命周期顺序**：会话页用 `Nav.push` 替换浏览器页后，浏览器页 View 被销毁，
`WebBrowserSurface.attachHost(null)` 会 `ActiveSurface.clear(...)`；因此 `openAssistant` 在导航**之前**
先把正文快照抓完并随 Fragment 参数带进会话（`pageContext`），之后每轮追问都注入这份快照。
否则会话页里再取 `ActiveSurface.current` 只会得到 null（旧实现用 Dialog 面板，没有这个时序问题）。

### 4.4 多轮上下文

`ai` 模块新增纯 JVM 的 `AssistantConversation`（`ai/src/main/java/cn/olfact/ai/assistant/`）：

- 每次请求固定顺序：**系统提示（供应商提示词 + 本任务指令）→ 网页正文 system 上下文 → 历史 user/assistant → 本轮输入**；
- 正文默认截断到 6000 字符并加省略号（不拆代理对）；
- 历史只保留最近 24 条 user/assistant，丢弃空白与 system 消息，截断后若以 assistant 开头则丢掉该条（保证以 user 开头）；
- `ChatClient` 本身已支持 `List<ChatMessage>`（`stream/complete` 的第一个参数就是消息列表），
  因此**没有改 `ChatClient` API**，只在它上面做上下文拼装；`ProviderStore` / 加密语义未动。

### 4.5 流式刷新与滚动

- 沿用 `AiSheet` 的 **80ms 合并**：每段 delta 先追加到 `StringBuilder`，`Handler.postDelayed(80)` 后再
  `setText`，避免逐 token 重排；
- 滚动跟随：记录 `followScroll`（滚动监听按“距底部 ≤ 24dp”判定），新消息/流式刷新时仅在用户停留底部时 `fullScroll(FOCUS_DOWN)`；
- 停止：取消 Job，保留已收到的部分回答并写入历史（作为“已停止”消息，可继续追问）；
- 失败：在卡片内显示错误 + “重试”，重试复用同一次请求参数与已抽好的正文，不重复用户气泡。

### 4.6 设置页改版（`AiFragment`）

参考 Via「AI 设置」页的分层：先给摘要入口，再给列表/开关：

```
AI 设置
├─ AI 服务提供商
│   └─ 当前 AI 服务提供商：name · model  （点击 → 选择启用中的供应商，真实切换 activeId）
├─ 功能开关：网页总结 / 整页翻译 / 划词翻译
├─ 供应商 N：每行 name/model/baseUrl + Key 尾 4 位掩码或“当前/已禁用” + 启用开关 + 进入编辑
│   └─ 空列表行：“未配置 AI 服务提供商” → 添加
└─ 说明：Keystore 加密、备份不含 Key、localhost 免 Key
```

- 添加/编辑对话框保留原全部字段与校验：名称、Base URL、模型、最大输出 Tokens（400–8192）、API Key（编辑时留空保持）；
- 新增「预置」快捷 chip（OpenAI / DeepSeek / Moonshot / 本地 Ollama）填充名称/地址/模型，对应 Via“添加模型”的快速入口；
- 保留「删除（二次确认）」「设为当前」「启用/禁用」「Key 掩码」「存储失败提示」；
- **没有**伪造“测试连通性 / 选择模型”按钮（Via 有翻译源连通性测试；本项目没有模型列表接口，不做假按钮）。

---

## 5. 实现文件与公开 API

| 文件 | 变更 |
|---|---|
| `app/src/main/java/cn/olfact/app/ui/ai/AiMode.kt` | 新增：`enum class AiMode { CHAT, SUMMARY, TRANSLATE_PAGE, TRANSLATE_SELECTION }` |
| `app/src/main/java/cn/olfact/app/ui/ai/AiActions.kt` | 新增 `fun openAssistant(activity: ComponentActivity, mode: AiMode, seedText: String? = null)`；保留 `summarize/translatePage/translateSelection` 转调；新增内部 `Ready/prepare/currentProvider` 与 JS 常量 |
| `app/src/main/java/cn/olfact/app/ui/ai/AiAssistantFragment.kt` | 新增：会话界面（标题/provider chip/消息/快捷动作/输入/停止/重试/复制/清空/空态/状态恢复） |
| `ai/src/main/java/cn/olfact/ai/assistant/AssistantConversation.kt` | 新增：多轮上下文拼装（截断/顺序/角色） |
| `ai/src/test/java/cn/olfact/ai/assistant/AssistantConversationTest.kt` | 新增：13 个纯 JVM 单测 |
| `app/src/main/java/cn/olfact/app/ui/settings/pages/AiFragment.kt` | 改版：Via 式分层 + 当前供应商选择 + 预置 + 原功能保留 |
| `app/src/main/res/drawable/ic_ai.xml` | 替换：Via 气泡几何、单色可 tint、24dp/96 viewport |
| `app/src/main/res/drawable/ai_ic_send.xml`、`ai_ic_stop.xml` | 新增：发送/停止图标 |

固定 API（供 `browser-menu` 接线，已与 `MainMenuSheet` / `LongPressSheet` 的调用核对一致）：

```kotlin
enum class AiMode { CHAT, SUMMARY, TRANSLATE_PAGE, TRANSLATE_SELECTION }

object AiActions {
    fun openAssistant(activity: androidx.activity.ComponentActivity, mode: AiMode, seedText: String? = null)
    fun summarize(activity: ComponentActivity)          // = openAssistant(activity, AiMode.SUMMARY)
    fun translatePage(activity: ComponentActivity)      // = openAssistant(activity, AiMode.TRANSLATE_PAGE)
    fun translateSelection(activity: ComponentActivity) // = openAssistant(activity, AiMode.TRANSLATE_SELECTION)
}
```

未改动：`AiSheet.kt`、`AiRequestHandle.kt`、`ChatClient`、`ProviderStore`、`SecretBox`、`core` 资源、
`values/strings.xml`、`values/colors.xml`、`values/dimens.xml`、`themes.xml`、`AndroidManifest.xml`、`build.gradle*`。

---

## 6. 验证记录（本地）

1. **图标资源**：`aapt2 compile -o <zip> <ic_ai.xml> <ai_ic_send.xml> <ai_ic_stop.xml>` → exit 0，
   zip 条目 3 个且非空（`drawable_ic_ai.xml.flat` 2084B、`drawable_ai_ic_send.xml.flat` 716B、
   `drawable_ai_ic_stop.xml.flat` 756B）。XML 内无 `@`/`?` 引用，颜色全部为字面 ARGB。
2. **ai 模块纯 JVM 单测**：用工作区隔离 JDK 21 + kotlinc 2.4.10 直接编译 `ChatMessage.kt` +
   `AssistantConversation.kt` + 测试文件，`org.junit.runner.JUnitCore` 运行：
   `OK (13 tests)`（覆盖正文截断/代理对、历史上限、历史截断后以 user 开头、空白/system 过滤、
   角色 wire 映射、system→context→history→input 顺序、自定义截断上限等）。
3. **引用自检**：`R.drawable.*`（`ic_ai`、`ai_ic_send`、`ai_ic_stop`、`ic_close`、`ic_plus`）、
   `R.color.*`、`R.dimen.*` 均为现有资源；`AiMode`/`openAssistant` 在 `MainMenuSheet`/`LongPressSheet`
   的引用与最终签名一致。
4. **未执行**：本机 Gradle/CI 编译、Lint、真机/模拟器验收（本机 Android 工具链限制）。
   App 模块 Kotlin 编译与仪器化验证交给 CI。

## 7. 风险与未完成项

- **主菜单/设置入口图标仍是 `orig_m_ai`（绿色 6.82 字标）**：跨范围文件，需 `browser-menu` 切换到 `ic_ai` 并 tint；
  否则新旧图标会共存。
- **未复刻 Via 的会话持久化（threads 列表）/ 导出聊天 / 消息预览 / 附件**：这些依赖存储与更多 UI 依赖，
  本轮不引入新依赖，未实现。
- **没有模型列表接口**：Via 的 “Select model / Add model / Model ID” 只能映射成单一 `model` 文本框，
  未伪造选择器。
- **设置页「AI 提示词」页未做**：`core/api.AiProvider` 没有 systemPrompt 字段（ai 模块有），
  改存储会超出本轮写权限；AI 模块仍会使用供应商已有的 `systemPrompt`（如有）。
- 取证基于本地 APK 的静态资源/字节码，未在 Via 真机上截图对照；尺寸/颜色来自资源值与构建代码，
  与真机渲染可能有细微差异。
- Via 混淆类名/方法名仅用于定位证据；文档不记录可复用的原版实现代码，图标只复用几何路径并按项目规范重着色。
