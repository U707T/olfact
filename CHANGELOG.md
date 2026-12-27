# 更新日志

本项目遵循「版本号 + CHANGELOG 顶部段落」的发版约定；`release` job 会把对应版本段落
原样贴进 GitHub Release。

## [1.0.0-rc43] - 2026-12-27

### 实用功能

- **下载**：HLS 外置音轨（`EXT-X-MEDIA TYPE=AUDIO`）下载并与视频合轨；新增 DASH 静态 MPD 下载
  （SegmentTemplate / SegmentList / BaseURL，多轨合轨）。合轨失败会明确报错，不会保存只有视频的成品。
  原生播放页/嗅探页不再提前拒绝 DASH。
- **AI 供应商**：编辑框支持「拉取模型」列表并回填模型、「测试连通性」显示首字与完整用时；
  连通性测试提示词可在 AI 设置页自定义。
- **AI 长文上下文**：长文摘要成稿成为后续追问的页面上下文（带原页标题/地址，换页自动失效），
  AI 会话最近几轮本地持久化。
- **脚本**：`GM_download` 支持 `onloadstart` / `onprogress` / `onload` / `onerror` / `onabort` 与 `abort() 取消；
  GM 值纳入备份/恢复（格式 v6，兼容读取旧备份）。
- **浏览**：多窗口支持按标题/域名搜索标签与「最近关闭」恢复；站点配置新增自定义 CSS 注入。

### 验证与边界

- 本地轻量回归：core/AI 422、web 279、download/player 265、app data 347、app UI-pure 18、
  secure-http 21 用例通过；Kotlin PSI 语法检查 0 错误。
- 完整 Android 编译、Lint 与签名发布由 tag CI 完成；多轨 Mp4Muxer 真实封装、WebView 注入与
  真机 UI 仍需设备验收。

## [1.0.0-rc42] - 2026-12-25

### 全量审计修复

- **备份恢复不再覆盖设备绑定设置**：`backup.ident`、SAF 转存授权、本机壁纸路径在导出/导入两侧
  都排除，换机恢复或共用同一 WebDAV 目录时互不干扰。
- **备份/导出/恢复/定时备份共用互斥门**：同一时刻只允许一个长操作，恢复中界面入口给出提示，
  周期任务忙时跳过本次而不是重试。
- **进程重启后系统下载补做完成收尾**：应用在系统下载完成前被杀，重新进入时仍会执行
  自动转存、安装包登记、完成通知/强提示，且只执行一次。
- **GM 桥与脚本**：页面加载中途开启 GM 也会先锁住原生桥；`GM_getValue` 区分「未设置」与
  存入的 `null`；`@require` 的 `const/let/class` 与脚本体同一作用域。
- **手动过滤/元素隐藏规则**：写盘失败回滚内存并返回失败；`*.example.com` 只命中子域；
  批量编辑改为一次原子写盘，不再清空后逐条写失败留下半截。
- **Web 内核与 DoH**：隐私脚本部分注册失败不再误判为全部成功；响应头文件名可替换
  URL 末段标题；网络日志「耗时」改为准确的「拦截处理」；DoH「今日查询」按设备本地日界；
  非法点分 IPv4 不再触发系统 DNS 解析。
- **界面与 AI**：渲染进程崩溃恢复后响应头嗅探继续工作；边缘手势返回遵守「返回不重载」；
  阅读模式与 AI 会话页 JS 回调加 4 秒超时；AI 入口连点不再叠会话；图片/源码/二维码回退
  请求走应用 DoH 解析；首页固定入口连点不再叠重复覆盖层；嗅探浮条只在主界面显示。

### 验证与边界

- 本地离线六模块单测：1384 用例通过（0 失败 / 2 跳过）。
- 完整编译、Lint 与签名发布由 tag CI 完成；真机 WebView/系统下载/转存行为仍需设备验收。

## [1.0.0-rc41] - 2026-12-24

### 隧道稳定性与 Linux.do 加速范围收紧

- **隧道不再因切网/换规则/看门狗反复重建**：旧实现每次都是
  `detach → tunnel.stop() → bind(0)`，端口一变，WebView 还指着已经关闭的监听，这段时间
  每次导航都拿 `ERR_TUNNEL_CONNECTION_FAILED`。现在只要监听还在跑就只就地替换解析/委派
  函数，端口保持不变；确需重建时也优先沿用上一次的端口。
- **DoH 答案不可用时隧道侧兜底解析**：主解析候选全部连不上时，再用系统 DNS 解析一次
  （半个连接预算），避免一次污染/黑洞的 DoH 答案把整条 CONNECT 判成 502。
- **补 Cloudflare 备用 HTTPS 端口**（2052/2053/2082/2083/2086/2087/2095/2096）到隧道
  白名单；挂在备用端口的站点不再直接 403。
- **Linux.do 加速默认开启，且只覆盖 `linux.do` 及其子域**：`ldstatic.com`、
  `challenges.cloudflare.com` 等不再进入原生 MITM 范围，继续走普通 DoH 分流与透明隧道。
  设置页恢复「Linux.do 加速」开关与原生线路状态行，开关变化会重建引擎。
- **不恢复 rc40 移除的共享 CA**：原生代理每次进程启动现场生成配对 CA（私钥只在本进程
  内存），新增 `nativeLeaf` JNI 取回本实例签发的叶子证书；WebView 的
  `onReceivedSslError` 只对「该主机 + 该张叶子证书」精确匹配的请求放行，其余一律 cancel，
  不写 `network_security_config`，也不信任用户安装的证书。
- **竞速就绪才接管**：只有原生选择器选出并验证过边缘（`phase=ready`）才把 `linux.do:443`
  的 CONNECT 交给它；冷启动、切网重测期间保持透明隧道，避免把未就绪的代理请求变成
  隧道错误。就绪状态由后台轮询自动刷新，不需要重进设置页。

### 验证与边界

- 本地：`web/tools/test-web.ps1`、`core/tools/test-core-ai.ps1`、`app/tools/test-app-data.ps1`
  纯 JVM 回归；Android 编译、Lint、双 ABI 原生构建与真机行为以 CI 和真机验收为准。
- 原生侧新增的 JNI 入口已加入 `ci.yml` 的 `llvm-nm` 与 DEX 断言；BoringSSL/ECH 的实际
  握手仍需真机确认（`ech_accepted` 增长、设置页显示已就绪）。
- 本地 MITM 只用于 `linux.do` 子域；Cloudflare 人机验证仍需用户自行完成，本功能不绕过它。

## [1.0.0-rc40] - 2026-12-23

### 全量审计修复

- **安全边界**：移除随 APK 分发的共享代理 CA 私钥与 `proxy_ca.der`，`network_security_config`
  只信任系统根证书；Linux.do 原生 TLS 加速停用，相关域名改走普通 DoH 分流。
- **GM 桥**：document-start 锁定原生桥与回包入口，页面脚本无法再替换 `__olfactGmBridge` /
  `__olfactGmResolve` 窃取 capability 或 GM_xhr 回包。
- **下载**：系统下载器完成后的公开目录转存与 APK 清理恢复；`**` 手动规则不再被吞；
  广告区间缺结束时间时不再吞掉后续分片；关闭自动合并的本地列表保留初始化段、真实时长与
  分片目录，删除时只清自己生成的 `.segments` 文件，不误删同名目录。
- **播放与投屏**：片头时长不小于视频时隐藏跳片头按钮；倍速文案修正为 `×1.0`；连播换集沿用
  当前倍速；投屏前暂停本地播放，避免双声道；单条队列的列表循环生效。
- **页面与导航**：设置/网站配置返回浏览器后真正刷新；护眼按新地址计算；下载通知与小部件
  intent 在进程重建后不再被去重丢弃；下载页/文件管理返回键回到正确层级；首页面板返回刷新，
  全部入口移除后仍可恢复默认布局。
- **设置与数据**：恢复默认设置同步日志阈值；网站配置摘要补 UA 预设/悬浮嗅探/护眼；设置
  搜索关键词能滚动到子页命中行；历史导入计数不再把本机已有条目算作恢复；书签编辑阻止同 URL
  重复；壁纸导入移出主线程并避免半截图；SSDP 设备描述读取有上限。
- **广告拦截与 DoH**：启用未下载订阅时补拉规则，失败原因持久可见；`**` 规则、以 `-_.~`
  开头的 ABP 规则正常解析；DoH 合并窗口未返回的地址族不再写 30 秒负缓存；仅排除模式粘性
  不再绕过排除规则；总开关关闭期间不发起订阅更新。
- **构建与文档**：应用内更新日志改由 Gradle 从根 `CHANGELOG.md` 生成；web 模块恢复 lint
  error 拦截；补充 `REQUEST_INSTALL_PACKAGES` 与 TTS 服务包可见性声明。

### 上一轮复核遗留的体验修复

- 图片查看器：放大后拖动被夹在边界内（不再能把图推出屏幕只剩黑底）；1× 下慢速横拖按位移翻页
  （以前只有带速度的 fling 有效，慢拖是完全的空手势）。
- 「拦截网页元素」点选态加常驻顶部提示条（含 44dp「退出」），不再只靠一闪而过的 toast；
  双击取消的第一击延迟 260ms 提交，取消路径真正可达。
- 阅读器底栏：「朗读全文」固定在左侧，字号改为 A- / A+ 双向调节（以前只能单向循环，想调小要点三次），
  胶囊最小高度 44dp。
- 脚本列表：卡片右侧新增启停开关（写盘失败会回滚到真实状态），停用脚本标题降透明度；
  临时启停不必再长按翻 20 项菜单。
- 嗅探列表「按大小」排序改用「首次看到时的大小」做键：探测补全不再让行在用户眼前重排。
- 源码页：取不到源码时不再把错误塞进 `<!-- -->` 混在正文里，改为「中文说明 + 重试」的失败态；
  HTTP 404/403、DNS、超时、证书分别给对应提示；顶栏动作缩短为「复制 / 外部打开」，标题不再被挤没。
- 嗅探页头：两个开关与排序胶囊压到 12sp / 自适应宽度，标题拿回可读宽度。
- 书签多选态下的文件夹行不再是「死行」：点按可进入目录（进入即退出多选）。
- 设置首页补「← 设置」页头与右侧「返回」：以前整页唯一出口是顶部灰遮罩，用户常找不到怎么退。
- 下载列表：行尾新增 40dp「⋯」入口（多选态隐藏），打开行操作菜单不必再靠长按发现。
- 源码页：新增页内查找（36dp 搜索条、命中高亮 + 滚到第一处，清空还原），2MB 源码不用再靠手滚。
- CI：unit tests job 缓存 `~/.m2/repository/org/robolectric`，避免 Maven 拉取抖动让整批 Robolectric 用例一起失败。
- AI 供应商编辑框按钮改为「取消 | 删除（危险色） | 保存」：删除不再落在最左误触位，也不再缺取消；
  「设为当前」由列表顶部入口承担。
- 下载详情大小行补百分比（进度条只有 3dp，细线看不出进度）。
- 首页剪贴板候选：同一份内容 60 秒内不重复读（避免反复弹系统「已读取剪贴板」），过窗口后重新聚焦还能再看一次；
  以前是「同一份内容整个进程只提示一次」，用户中途拒绝过一次就再也看不到。
- 历史 / 收藏删除支持撤销：删除后提示条给「撤销」（历史按原访问时间写回、收藏按原收藏时间写回），
  不再出现「书签能撤销、历史和收藏一删就没」的手感分裂。
- 文件管理：文件行不再画成「进入子页」的箭头，点按直接打开文件、长按弹操作菜单（分享/重命名/删除/复制路径），
  摘要里写明「长按：分享 / 重命名 / 删除」。
- 嗅探预览弹层：不可播放的资源点画面不再「关掉就没了」，改为明确提示；关闭按钮热区补到 44dp。
- 嗅探详情弹层：操作按钮统一 44dp 高；下载入队后提示「已加入下载队列」，不再静默成功。
- 嗅探分类 / 范围胶囊补到 34dp 最小高度（原 28dp 拇指容易点空）。
- 播放器手势：双击左右快进/快退不再顺带显隐控制条（单击判定改用 onSingleTapConfirmed），
  以前「双击快进」会同时把控制条切走。
- 历史撤销的返回条数改为「真正留下来的条数」：超出历史上限时提示「已恢复 37/50 条」而不是报总数。
- UA 切换提示补「返回页面刷新后生效」，与其它需要重载的开关一致。
- 嗅探「按大小」排序对「首次大小未知」的条目也走快照（未知排最后），不再因探测补全二次重排。
- 站点配置：DataStore 读失败时不再拿空缓存整表覆盖（此前可能把其它站点配置一起抹掉）；
  `update`/`remove`/备份导入都会如实返回失败，界面提示重试而不是假装保存成功。
- 恢复备份里的「日志级别」立即生效：`importSettings` 直写 DataStore，绕过了设置写入的派生钩子，
  以前要重启应用才按新级别采集。
- 嗅探响应探测：网络失败（超时/DNS/连接拒绝）不再把该 URL 永久拉黑，下一次嗅探可重试补全；4xx/5xx 仍不重复探测。
- 设置搜索补关键词：基本设置/外观手势/下载相关/嗅探和播放器/隐私与安全 五个入口此前没有 keywords，
  搜「夜间、护眼、多窗口、画中画、无痕、线程」都命中不了，现在能搜到对应页面。
- 修好 `tools/test-download-player.ps1`：`PlaybackDownload.kt` 加入后脚本源文件清单没跟上，
  连编译都过不了（188 例的下载/播放定向复核实际上一直没跑成）。补齐后 **OK (232 tests)**。
- 新增下载回归用例：命中「已暂停的同地址任务」时复用同一条记录并恢复，不产生第二条（锁住 rc38 的修复）。
- 无障碍：列表/设置里的装饰图标（历史缩略图、书签图标、缩略图占位、设置行图标、目录图标、折叠箭头）标为
  `IMPORTANT_FOR_ACCESSIBILITY_NO`，读屏不再逐行念「图片」。
- `ChunkDownloaderTest` 的进度断言改用原子累加取最大值：并发回调下普通 `maxOf` 会丢更新，偶发失败。
- 阅读器字号展示块改为纯展示（不再被读屏当成点不动的按钮）。

## [1.0.0-rc39] - 2026-12-22

### rc38 的兼容性修正（重新发布）

- 首页剪贴板候选的去重不再直接调用 `ClipDescription.getTimestamp`：该 API 需要 Android 8.0，
  而本应用 minSdk 是 24。Android 7.x 改为按文本内容去重，8.0+ 仍用时间戳（行为不变）。
- 其余改动与 rc38 完全相同（审计修复、多窗口重做、UI/UX 复核），详见下一节。
- rc38 的 tag 因 `lintDebug` 报上述 NewApi 错误没有产出 Release；本版是修完后的正式发布。
- 验证：main CI（unit tests + assembleDebug）通过；本版 tag 会额外跑六模块 lint、两个 native
  库构建与签名发布，结果以对应 run 为准。

## [1.0.0-rc38] - 2026-12-22

### 审计修复、多窗口重做与 UI/UX 复核

本版先按 `docs/audit/2026-12-22-rc38-ui-fixes.md` 里记录的 11 条可定位缺陷逐条修复，随后继续做
「发现即修」的稳定性补强与一轮 UI/UX 全量复核；多窗口列表按使用反馈重做。

**操作逻辑**

- 链接长按「新窗口打开」真的切到新标签；「后台打开」不抢当前页，并补刷底栏标签计数。
- 网站配置编辑加入「未保存」保护：返回键 / 点遮罩 / 切换站点前先问一句再丢草稿。
- 首页随机壁纸：无壁纸时勾选不再出现「勾着但没生效」，导入成功后落到「随机」而不是「自定义」。
- AI 会话被系统重建时不再丢正在流式输出的回答：保留问题与已收到片段，给「上次回答被中断 · 重试」。
- 站点级护眼冷启动生效：站点配置读盘完成后重算一次，不再先按全局值渲染。
- 添加下载输入 `xxx.apk` 后直接点「下载」也会出现 APK 安全提示。
- 播放页「当前播放」默认折叠时箭头朝右，首次展开箭头正常旋转；「上一个 / 下一个」换片后直接起播。
- 悬浮嗅探球拖动被夹在屏幕内，位置跨页面沿用，不再拖到屏幕外找不回。
- 底栏上滑手势隐藏底栏前补发 ACTION_CANCEL，按钮不再残留按下高亮 / 水波纹。
- 嗅探节流跨线程加锁，多标签并发不再丢提示或并发扩容。

**稳定性与数据**

- 长按「拦截网页元素」的双击取消不再自递归（此前主线程消息队列会被塞满、页面点击被吞）。
- UserScript 的 `GM_openInTab` 切回主线程再改标签，避免跨线程改 UI / 标签会话。
- 进程被杀后从外部链接再次拉起不再丢链接（会补处理新的 intent）。
- 嗅探响应探测遇到跨主机 302 时不再把 Cookie / Authorization 发给第三方域。
- 书签导入限 4MB / 5000 条并流式读取，单独处理内存不足；支持 Firefox 的单引号 / 无引号 HREF，
  重复导入提示「已存在」而不是「格式有误」。
- 下载命中「已暂停」的同地址任务会自动继续，不再提示已入队却永远停在 0%。
- 设置写入在退出前尽力刷盘；WebDAV 凭据写入不再因页面销毁被取消。
- HLS 任务按分片显示进度（列表与详情），不再恒为 0%。
- 阅读器旋转 / 分屏后保留正文与滚动位置，不再重新抓取。

**多窗口**

- 行内显示站点首字母、标题与域名；关闭热区与整行点击分离，长按可直接关标签 / 关闭其它 / 复制链接；
  顶部显示标签数，底部「清空 / 新建 / 完成」带文案，关闭后保留列表滚动位置。

**界面与手感**

- 系统返回键兜底：面板 / 子页没有各自回调时先收一层，不再一划返回就退出应用；同类页面连点不再叠两层。
- 子页返回不再重建下层面板（滚动与排序状态保留）；面板不再等模糊底图才出现，退场补 180ms 淡出。
- 触控热区：面板页头动作 44dp、搜索清除 36dp、锚定菜单 44dp、多窗口关闭 40dp、首页编辑角标 32dp、
  主菜单底部 44dp、阅读器返回 48dp、设置子页返回 44dp、地址条图标 40dp、行尾动作 44dp。
- 信息可读：下载行补进度条与百分比；九宫格大字号下标签不再被裁；设置值列封顶并省略；
  网络日志长 URL 中间省略；加载失败给中文提示。
- 空态与出口：下载空态给说明与「新增下载」；图片查看器有加载 / 失败态与重试；首页编辑态有「完成」；
  主菜单退出软件二次确认；清除数据对话框可滚动，大字号下按钮不再被顶出屏幕。

**已知限制与验证边界**

- 本机没有 Android SDK：本地只运行了四组纯 JVM 回归（core/AI 361、web 256、app-data 335、
  app-ui-pure 18）与全量 Kotlin 语法解析；Android 编译、Robolectric 单测与 lint 以 CI 结果为准。
- 未做真机回归。建议真机验收：返回手势 × 面板 / 子页 / 多窗口 / 网页全屏 / 首页编辑态 /
  站点配置未保存确认；从嗅探结果直接起播；悬浮球拖到四角；系统字号 1.3×–1.5× 下的九宫格与面板页头。
- 仍待办：图片查看器放大后的边界回弹与 1× 慢速拖动翻页、源码页页内查找、元素点选常驻提示条、
  嗅探页头芯片挤压标题、阅读器底栏主按钮排序、下载行常显「⋯」入口。


## [1.0.0-rc37] - 2026-12-21

### 嗅探总开关、嗅探缩略图与图片/视频预览，以及未提交改动的复核收口

- **嗅探总开关**：嗅探结果页头右上角新增「嗅探开/关」开关，紧邻原有「悬浮开/关」浮球开关；
  设置 → 嗅探和播放器里的「启用媒体嗅探」改名「嗅探总开关」并补充说明，两处读写同一个
  `sniff.enabled`。关闭后立即停掉网络层嗅探、页面钩子、响应头探测、浮球与底部提示并清空
  未查看角标，面板显示空态与「开启嗅探」快捷动作；重新开启立即给当前文档补注入页面钩子
  （脚本幂等，无需刷新页面），没有活动渲染器时标记回浏览器重载。新增统一生效点
  `SnifferControl`；`ResponseProbe` 关闭时清空排队探测并让运行中结果失效；关闭页面钩子时
  真正从 WebView 移除 JS 接口，而不是只清 Kotlin 引用。
- **嗅探缩略图**：嗅探列表每行左侧新增 64×48dp 缩略图——图片按目标尺寸降采样下载显示；
  可播放视频（HLS/DASH/MP4）用系统 `MediaMetadataRetriever` 抽靠前一帧并叠播放角标；
  音频尝试内嵌封面；脚本/文档/接口/blob 流显示类别占位图标。缩略图异步加载、12MB LRU +
  同 URL 并发去重，按行绑定键丢弃复用后的迟到结果；请求只带默认 UA、来源页 Referer 与
  WebView Cookie（重定向到其它主机不再带 Cookie），不发送嗅探到的 Authorization。
- **图片/视频预览**：点缩略图打开预览弹层——视频显示大图 + 中央播放角标，点画面或「播放」
  直接带整页队列起播；图片显示大图并可进全屏查看（复用 `ImageViewerActivity`）；音频显示
  封面并可播放；抽帧/下载失败时保留占位与说明，仍可播放或看详情。嗅探详情弹层新增「预览」
  入口（仅图片/视频/音频显示）；多选态下点缩略图与点行一致（切换选中），不打开预览。
- **复核收口**：首页移除小程序入口后遗留的「5 列」注释与测试方法名改为 4 列；站点配置里
  「悬浮嗅探」说明此前写着「全局关闭时仍显示」，与 `shouldShowFloatingSniff` 的交集口径
  不符，改为明确「仍需全局开启悬浮嗅探浮球与嗅探总开关」；帮助中心补充总开关、缩略图与
  预览说明。
- **验证**：本地离线 `testDebugUnitTest` 六模块全量通过（含新增总开关/空态/缩略图/预览/
  ResponseProbe 取消/预览分类等回归），`:app:lintDebug` 0 error，`:app:assembleDebug` 成功。
  缩略图抽帧、真实站点防盗链图片/视频加载与手势预览未在真机复验（本机无已连接设备），
  以 CI 结果与后续真机验收为准。

## [1.0.0-rc36] - 2026-12-21

### 全量审计与真机 UI 复核：P0 安全/数据修复、站点配置与新窗口、首页五入口编辑态

- **全量审计**：静态盘点原版 6.82 的 114 个页面/组件、107 个设置项（10 分区）、60 组菜单；
  真机遍历 78 屏，产出 `docs/audit/2026-12-21-full-parity/`（逐模块报告、完整 UI 目录、
  71 条 findings 与 1153 条单测基线）。
- **P0 安全**：`network_security_config.xml` 的代理 CA 从 `base-config` 移入只覆盖
  `linux.do` / `ldstatic.com` / `challenges.cloudflare.com` 的 `domain-config`；
  新增 `NetworkSecurityConfigTest` 防回归，`certs/SECURITY.md` 标明私钥等同公开值。
- **P0 数据**：无痕 Cookie 容器切换会全局清 Cookie 并丢第三方/SSO/PATH 限定 Cookie；
  rc36 移除容器交换，无痕只保留“不写历史/URL/最近嗅探”，入口首次弹窗说明，新增
  `IncognitoCookiePolicyTest` 守卫。
- **P0 备份**：备份格式升 v5，新增首页快捷方式、手动网址过滤、元素隐藏规则、站点配置
  四段；旧 v4 兼容，恢复合并而非覆盖；恢复后 WebDAV 密码为空时暂停自动备份并提示。
- **P1 浏览**：站点配置改到主框架导航/刷新时重算（JS/无图/UA 变化补一次重载）；
  `target=_blank`/`window.open` 恢复新标签并过滤无手势弹窗；图片长按按内核命中类型判定；
  工具箱增加“查看当前页源码”；网络日志空态一键开启；恢复默认设置保留
  WebDAV 凭据/SAF 授权/协议同意等。
- **站点配置 16/17**：新增站点级广告拦截、用户脚本、嗅探提示、悬浮嗅探、下载确认、
  唤起应用、定位、护眼、返回不重载、强制新窗口 10 项，全部接真实消费点；
  编辑页分「浏览 / 功能与权限」两组。
  主菜单「网站配置」直接打开当前域名编辑器（无页面时才落回列表）。
- **保存网页 / 离线页面**：工具箱新增“保存当前网页 / 离线页面 / 标记广告 / 开发调试”；
  HTML 快照存 `filesDir/offline`（上限 100 页、坏记录跳过、原子写），离线页以原 URL 为 base 打开。
- **播放器控制条**：顶栏“更多”提供下载 / 投屏 / 选集列表 / 定时停止 / 画面比例；
  定时显示剩余时间，比例循环并写回设置。
- **在线搜索联想**：地址栏按“搜索建议来源”请求百度/必应/Google 联想词，
  超时或失败静默回退本地候选。
- **全局字体缩放**：阅读器/图片查看/源码/网络日志/扫码页统一生效。
- **死键清理**：删除 `more.notify`、`ad.count_day`。
- **搜索引擎管理**：新增列表页（增删改 / 排序 / 设默认），`ui.search_engines` 存 JSON；
  空/坏档回退内置三家，旧自定义模板自动迁移；地址栏切换条与搜索行读动态列表；
  列表页顶部增加「全部 / 分组」筛选条。
- **AI 整页双语对照**：浏览器 AI 悬浮按钮/工具箱新增入口，段落 JSON 一次翻译后按同长度
  注入原文段落之后，再次点击清除；上限 60 段/12k，空译文/长度不足/非 JSON 都有提示。
- **AI 划词翻译浮层**：网页选区变化时在选区下方显示「译」按钮（避开系统选择工具栏），点击复用划词翻译会话；
  滚动/换页/空选区自动隐藏。
- **AI 长文分块总结**：`WebSummarizer` 接入「AI 总结本页」，正文 >6000 字时分段摘要并
  合并成稿，状态行显示「分段摘要 N/M」，成稿可继续追问，失败可重试；单次最多 12 块，
  超长文只总结前 12 块并在末尾标注。
- **站点级护眼**：网站配置新增「护眼模式」三态，当前页按域名覆盖全局遮罩；JSON 短键 `ec`、
  备份记录同步。
- **下载默认转存公开目录**：默认开启，完成后复制到系统「下载/olfact」（MediaStore，
  Android 10+）；不选 SAF 目录也会执行，私有原文件保留。
- **长按菜单对齐原版**：图片/链接一级菜单各固定 7 项；下载、书签、收藏、分享、源码、
  AI、查找、刷新收进「更多」二级 Sheet。
- **首页「最近访问」默认关闭**：新增 `ui.home_recent` 开关（外观/手势 → 主页），
  默认首页与原版一致，不再被历史记录撑出额外区块。
- **悬浮嗅探浮球**：设置→嗅探和播放器新增开关，站点配置可覆盖；发现媒体后页面右侧显示
  可拖动的「嗅 N」浮球，点击打开嗅探结果并清零角标。
- **P1 媒体**：播放链路补最近嗅探的进程内 Cookie/Authorization；DASH 下载不再假成功；
  连播默认生效、定时停止换集不重置；下载详情展示完成降级信息。
- **首页 UI**：固定 5 圆（书签/下载/历史/设置/小程序）；自定义快捷方式移到统计卡下方；
  长按进入编辑态（右上角 ×、底部绿色＋、恢复默认布局）；长按搜索框 6 项壁纸菜单；
  设置首页恢复 3 卡 10 项（含小程序）。
- **小程序**：新增本地“网页小程序”列表（常用网页收藏、点按浏览器打开）；原版 hiker
  规则运行时仍不提供，页面内明确说明。
- **验证**：本地 `testDebugUnitTest` 1301 用例 0 失败（2 skipped），`:app:lintDebug` 0 error，
  `:app:assembleDebug` 成功；真机复验首页 5 圆、编辑态、搜索长按菜单、设置首页、小程序页、
  离线页面、站点配置、搜索引擎列表与悬浮嗅探浮球。

## [1.0.0-rc35] - 2026-12-20

### 真机复查与修复：嗅探分类 chip 高亮、AI 总结漏掉短正文

- **真机复验 rc34**（Redmi Note 7 / Android 12 / WebView 100）：在
  `https://m.bjnews.com.cn/detail/1756872866129887.html` 上点「AI 总结本页」成功进入 AI 助手并生成完整回答，
  全程无 `WebViewMethodCalledOnWrongThreadViolation`；嗅探面板「当前页 35 条」逐行可见（图片 15、视频 1、脚本 12 等），
  「详情」正常打开，视频筛选出 M3U8。记录在 `docs/audit/2026-12-20-rc35-device-verification.md`。
- **真机复查新发现**：在「嗅探结果」点「视频 1」后列表正确筛到 1 条、摘要也显示「筛选出 1 条」，
  但分类芯片仍高亮「全部 35」，没有切到「视频」。
- **根因**：`SnifferFragment.renderCategoryChips` 的缓存只比较计数标签（`labels == lastChipLabels`）；
  筛选只改变 `category` 不改变计数标签时提前 return，芯片选中态没有重绘。
- **修复**：缓存同时比较当前分类（新增 `lastChipCategory`，`onDestroyView` 重置），
  分类或计数变化都会重建芯片。`SnifferFragmentRenderTest` 增加回归断言：点「图片」后该 chip 选中、
  「全部」取消选中（修复前失败，修复后通过）。
- **AI 总结漏掉正文（用户真机复查指出）**：同一页的总结只说「网页正文仅包含视频播放器界面元素、
  未提供正文」，但页面明明有「转存！骄傲！」「今天的中国」「江山壮丽、人民豪迈」等 7 句短正文。
  `ReadabilityExtractor` 只用 20 字以上段落，video.js 插进 `<p class="videoP">` 的 406 字播放器控件文本
  与 68/21 字弹窗文案反而被当正文，5–11 字的文章段落全被丢掉。
- **修复**：`ReadabilityExtractor` 段落门槛 20 → 4 字（只丢 1–3 字杂项）；识别并跳过 Video.js 的
  `video-js` / `vjs-*` 容器和控件/弹窗无障碍文案，不再让播放器界面挤掉正文。
  `ReadabilityExtractorTest` 新增同结构短段落 + 播放器噪声回归；用该页真实渲染 HTML 验证保留 7 句正文、
  剔除控件文本；真机重装后总结已包含「转存！骄傲！」「今天的中国」等正文。

## [1.0.0-rc34] - 2026-12-20

### 修复：AI 总结/翻译无法启动（WebView 跨线程）与嗅探有计数但列表空白

- **AI 总结/整页翻译/划词翻译无法启动**：`AiActions.capturePageContext` 在
  `withContext(Dispatchers.Default)` 里读取 `surface.url()`。`WebView.getUrl()` 只能在创建 WebView 的主线程调用，
  后台协程调用抛 `WebViewMethodCalledOnWrongThreadViolation`，又被 `runCatching` 吞成 null，
  最终只提示「没有读取到网页正文」，会话永远打不开。现在先在协程所在主线程取页面地址，再把 HTML 与地址
  一起交给后台 `ReadabilityExtractor`；地址/标题访问器也加线程门：主线程读实时 WebView，
  后台只读主线程回调缓存的 `@Volatile lastUrl/lastTitle`（`WebBrowserSurface` 与 `DefaultBrowserSurface` 同口径）。
- **嗅探面板有数量（分类计数正常）但列表下面一条都不显示**：`SnifferRowView` 原把只有 mask 层的
  `uikit_ripple_row` 当作自身背景并 `clipToOutline = true`。`RippleDrawable.getOutline` 会跳过 mask 层，
  没有内容层时 outline 为空，整行内容被裁成透明。改为「`uikit_sheet_surface` 圆角实色内容层 + 圆角 mask」
  的 `RippleDrawable`，outline 来自内容层，日/夜都取主题卡色。
- **回归测试**：新增 `AiCaptureThreadTest`（取地址在主线程、总结与整页翻译正文可抽取）、
  `SurfaceThreadAccessTest`（两套渲染器后台读地址不触 WebView）、`SnifferRowRenderTest`
  （背景有内容层且 outline 可裁剪、实际绘制不透明像素、日/夜卡色）。

## [1.0.0-rc33] - 2026-12-20

### 改进：全资源嗅探（深度参考 cat-catch）、去扩展名白名单、嗅探面板重做与全量复核修复

- **全资源嗅探原理重做（对齐 cat-catch `findMedia` / `CheckExtension` / `CheckType` 思路）**：
  - 去掉旧的「只嗅探固定扩展名 GET 媒体」白名单：`BrowserClient.shouldInterceptRequest` 现在把页面发出的所有
    http(s) 请求（视频/音频/图片/文档/脚本/样式/字体/XHR/fetch/其他、GET/POST 等）交给嗅探器；被广告拦截的请求仍排除。
  - 新增纯 Kotlin `ResourceClassifier`：按「有意义的响应 MIME > Content-Disposition 文件名 > URL 扩展名 >
    请求用途（Sec-Fetch-Dest/Accept）> 页面资源类型」归类为 video/audio/image/document/script/style/xhr/font/other，
    并给出 MediaType（HLS/DASH/MP4/AUDIO/OTHER）、扩展名、文件名、大小。通用 MIME（octet-stream/binary 等）不直接当结论；
    推不出类型时归「其他」仍展示，不丢弃。.ts/.m4s 等分段保留为「其他」（可见、不自动播放）。
  - 新增 `ResponseProbe`：异步、有界（2 线程/64 队列/单 URL 去重/5-6s 超时）的 HEAD→Range GET 探测，
    用真实 Content-Type / Content-Disposition / Content-Length / Content-Range 补全无扩展名地址（如 /play?id=123）
    的类型与大小；绝不阻塞 WebView 请求线程、不读响应体、只带本次请求的 Referer/UA/Cookie 到同一地址。
  - 新增 `PageSnifferScript` + `PageSnifferBridge`（cat-catch `catch-script` 的 Android 版）：document-start 注入（含 iframe），
    hook XMLHttpRequest.open/send 与 fetch 拿 responseURL/MIME/状态；定期扫描 `performance.getEntriesByType('resource')`
    获取所有已加载子资源；扫描 DOM 的 video/audio/source/img/iframe/embed/a[download] 与 MutationObserver 动态节点；
    hook URL.createObjectURL 识别 MediaSource/MediaStream 的 blob: 地址（标记 mse/stream）；批量节流上报（600ms、每批 64 条、
    待发上限 400），带一次性 capability 与随机接口名；document-start 不可用时由 onPageStarted/onPageFinished 兜底注入。
  - `SnifferFeed` 改为全资源合并去重（同 tab+page+URL 合并 MIME/大小/类型/extras，后到请求头优先；上限 500 条）；
    最近嗅探 30 条带分类元数据（仍不含请求头）；`SnifferSink` 只对可播放媒体触发浮条提示与时长/大小探测，避免刷屏。
- **嗅探面板 UI 重做（原生 View，统一一级面板 `SheetPageView`）**：新增 `SnifferFragment`（标题「嗅探结果」）：
  当前页 / 最近嗅探范围切换、分类页签（全部/视频/音频/图片/文档/脚本/接口/其他，带计数）、搜索（标题/地址/类型）、
  排序（最新/大小/类型，点页头按钮循环）、RecyclerView 列表（类型角标、标题、MIME/ext/大小/时长/加密/探测标签、host/path、详情按钮）、
  实时刷新（resumed 时 900ms 轮询、签名不变不重建）、空态与筛选清除、返回键先退出多选。
  点可播放项直接进内置播放器并带整页连播队列；非媒体进 `SnifferDetailSheet`：完整地址可选、元信息表、
  请求头脱敏（Cookie/Authorization 等显示隐藏长度）、复制链接、复制为 cURL（仅用户点击时把完整请求头写剪贴板）、下载、播放。
  长按进入多选：全选 / 取消 / 复制链接 / 下载 / 删除 / 完成（blob 流跳过下载并提示）；删除走 SnifferFeed.remove/removeRecent。
  `SnifferSheet.show(activity)/dismiss()` 保留为入口薄包装（Nav.toggleOverlay/pop）；嗅探浮条文案更新为「发现可播放资源 · …」。
- **全量复核修复**：
  - 「检查更新」在预发布（全部 release 带 -rc）下 GitHub `/releases/latest` 返回 404 导致永远失败：404 时回退 `/releases?per_page=30`，
    跳过 draft 按 semver 取最高版本；修正 null release body 显示成 "null"。
  - 夜间模式：新增 `NightPalette`，修复历史/书签/收藏/脚本/下载弹层与多选栏、播放/下载页若干纯代码构建视图在夜间仍亮白的问题；
    新增 `values-night/colors_media.xml`。
  - 内存：`MainActivity.onTrimMemory` 达到 TRIM_MEMORY_MODERATE 时释放离屏渲染缓存（前台页不动，标签仍在会话里，切回重建）。
  - `DefaultBrowserSurface` 兜底渲染器在 loadUrl/reload 前就应用当前页 UA（原来 onPageStarted 才设导致本次导航 UA 滞后）。
  - README 已知限制与帮助中心同步：UserScript 已实现 @require/@resource、GM_download、GM_registerMenuCommand、原生 GM_openInTab、
    XHR 进度/取消/二进制等；如实列出仍未实现项（GM_download abort/onprogress、GM_openInTab options、@grant 逐项限权、@connect 限制）。
    新增全资源嗅探帮助条目并修正「网页视频嗅探不到」FAQ；应用内 CHANGELOG 补 rc32 摘要。
- **验证**：本地六模块 `testDebugUnitTest` 1071+ 用例通过（新增 ResourceClassifierTest 14、ResponseProbeTest 9、
  SnifferClientAllResourcesTest 3、SnifferUiTest 24、SnifferFragmentRenderTest 1、UpdateCheckTest +4）；`web/tools/test-web.ps1`
  纯 JVM 回归 215 用例通过；Node 冒烟验证页面钩子语法与 performance/fetch 上报；`:app:lintDebug` 0 error。
  真机 WebView 的钩子注入时机、iframe、blob/MSE、下载/播放队列与夜间配色仍需设备验收。

## [1.0.0-rc32] - 2026-12-20

### 改进：WebRTC 默认关闭、Via 式 UA 切换、油猴兼容增强、系统密码填充修复与一级/二级页面统一

- **关闭 WebRTC（默认关闭，对齐 Via「Disable WebRTC」）**：新增 `WebRtcGuard`（`web/browser/WebRtcGuard.kt`），
  在 document-start 移除页面里的 `RTCPeerConnection`（含 webkit/moz/ms 前缀）、`RTCSessionDescription`、
  `RTCIceCandidate`、`RTCDataChannel`、`RTCRtpSender/Receiver/Transceiver` 等 17 个 RTC 接口，包装
  `HTMLIFrameElement.prototype.contentWindow` 并递归处理 `window.frames` 中的 iframe（幂等标记
  `__olfactWebrtcDisabled`），同时把 `navigator.mediaDevices.getUserMedia / getDisplayMedia / enumerateDevices`
  改为拒绝的 Promise、旧式 `getUserMedia` 置空；`BrowserChromeClient.onPermissionRequest` 在原生层再次
  拒绝采集请求（EME/DRM 的 `RESOURCE_PROTECTED_MEDIA_ID` 与 WebRTC 解耦，默认仍放行，避免误伤正版视频）。
  设置项 `privacy.webrtc_enabled` 默认 `false`；用户显式开启后申请摄像头/麦克风权限（manifest 补
  `RECORD_AUDIO`），拒绝授权不回关开关，仅提示无法采集；「请勿跟踪（DNT）」死键接上（默认开启，
  页面内声明 `navigator.doNotTrack='1'`）。document-start 不可用时由 `onPageStarted/onPageFinished`
  补注入（幂等）；`BrowserView.privacyRegisteredAtStart` 避免 document-start 已成功时重复注入。
  真机行为（iframe 重定义、开启后取流、DRM）仍需设备复核。
- **Via 式简洁「UA 切换」页**：新增 `UaFragment`（一级面板页，入口：设置首页「UA 管理」、主菜单第 7 格
  「UA标识」、外观/手势页「UA 切换」行），一屏完成 8 个预设（跟随系统 / Android 手机 / Android 平板 /
  iPhone / iPad / 桌面 Windows / 桌面 macOS / 自定义）点选即生效 + 当前 UA 可选中复制 + 按站点设置入口；
  自定义 UA 校验非空、≤1024 字符、拒绝换行控制符，允许空格/括号/分号；`UaSettings` 兼容旧键
  （`web.desktop` / `web.custom_ua`）不会让旧安装升级后换 UA，并同步旧桌面开关与回前台刷新标记。
  `BrowserConfig.uaPreset` → `BrowserView.applyUserAgent` → `UaManager.uaFor` 全链透传；`SiteConfig` 新增
  `uaPreset`（JSON `uap`）并在站点编辑器加入「UA 预设」行，优先级：站点自定义 UA > 站点 UA 预设 >
  全局预设 / 旧桌面三态；`DefaultBrowserSurface` 同步口径。旧「外观/手势 → 桌面模式」开关与新预设
  同一状态（勾选写 `windows`，取消写 `system`），不再出现假开关。
- **油猴 / UserScript 兼容增强**：`GM_xmlhttpRequest` 支持 `onloadstart` / `onprogress`（流式读取，每
  32KB 与最终一次 `{loaded,total,lengthComputable,readyState:3}`）/ `onloadend` / `onabort` / `onerror` /
  `ontimeout`、`abort()` 取消（含请求未开始就 abort 与 pending 竞态）及 `responseType=arraybuffer/blob`
  （Base64 回传 + 页面 `atob` 还原，自带纯 Kotlin `Base64Codec` 兼容 minSdk 24，避免 `java.util.Base64`
  API 26 lint 错误）；`GM.xmlHttpRequest` Promise 版支持 `promise.abort()` 与 onprogress 透传；
  `GM_openInTab` 接原生 `openTab` 钩子（仅 http/https，未接线/失败回退 `window.open`；`WebBrowserSurface`
  默认后台开新标签）。`@include/@exclude` 支持 `/正则/flags`（i/m/s/x，非法/超长安全忽略，有界缓存）；
  `@grant none` 时 `hasGmApi=false`。`ScriptStore` 增加脚本体 LRU 缓存（mtime+size 校验、64 条/4MB）与
  按 URL 的匹配结果缓存，元数据/写操作即失效。脚本页新增真实「立即检查更新 / 检查全部更新 / 分享插件地址」：
  按 `@updateURL`（优先）或 `@downloadURL` 下载、semver 风格比较版本、仅新版安装并保留原启用状态、清旧
  菜单命令并提示刷新；「设置更新地址」如实置灰（地址来自脚本头）。
- **系统密码填充器 / Autofill 修复**：根因是渲染器由 Application Context 构造，`WebView` 没有 Activity/
  窗口关联，`AutofillManager` 关联不到 Activity，系统密码管理器不弹建议、点了填充没反应。新增
  `BrowserSurface.withHostContext(Context)`，`BrowserFragment.buildSurface` 在首次 `createView` 前注入
  Activity Context（缓存页保留原 Activity）；`WebBrowserSurface`/`DefaultBrowserSurface` 拆分 `appContext`
  与 `hostContext`，后者只用于创建 WebView/底栏刷新；`BrowserView` 显式
  `ViewCompat.setImportantForAutofill(YES)`（走 ViewCompat 兼容 minSdk 24）并保留 `saveFormData`、
  `requestFocusFromTouch`+输入法重试；`surfaceContainer` 声明 `importantForAutofill=yes`；地址栏、
  首页搜索框、页内查找框排除自动填充（`NO_EXCLUDE_DESCENDANTS`），避免密码建议出现在网址栏。
  同时核查其它 WebView 与原生密码框（均为 Activity Context/可填充）。真机需 Bitwarden/Google 密码管理器
  实测弹出与填充。
- **一级 / 二级页面 UI 与操作逻辑**：历史页搜索 160ms 防抖 + 日期分组标签按自然日缓存（LRU 64、跨午夜
  刷新）；「删除→时间范围」改为对全部历史计算（原实现只删搜索过滤后的可见子集）；历史/书签适配器
  状态 setter 幂等并一次提交，避免每次刷新 4 次整表重绑；书签「全选」改为按当前可见集现算（旧翻转标志
  在手动取消一项后会全取消），目录跳转清空搜索、View 重建恢复搜索词；「返回不重载」关闭时改为后退
  落定后在 `onPageFinished` 重载上一页（旧实现 `goBack()` 后同步 `reload()` 重载的是当前页）。下载器/
  播放器选择器修复「单选假勾选」（旧选中项不取消），点选只刷新勾选与当前值不整页重建；设置首页/子页
  文本输入保存只就地更新该行；「关于」页去掉品牌大图 hero 恢复原版首卡位置、新版本弹窗带 Release notes
  摘要、长 URL 移入副标题；帮助中心正文入卡、加清空按钮与搜索键收键盘；运行日志入口不再依赖开发者
  模式、日志页夜间选中胶囊对比度修复；协议页补充 WebRTC/麦克风/定位/通知说明与开源许可按实际依赖修正；
  二维码页无地址时隐藏复制/分享；工具箱、收藏、书签搜索框/图标底、Sheet 一级面板与底栏/按钮/卡片补
  `values-night` 深色语义色（新增 `uikit_sheet_surface`），修复夜间白底刺眼。
- **性能**：`HistoryDayLabels` 按自然日整数键缓存（旧实现每条记录每次渲染都 `SimpleDateFormat.format`）；
  `ScriptStore` 正文与 URL 匹配缓存；`GmValueStore` 等不变；`ScriptSourceImpl.store` 公开供更新检查复用。
- **验证（2026-12-20 本机 Windows，离线 Gradle）**：全模块 `testDebugUnitTest` **1020 用例，0 失败，
  0 错误，2 跳过**（app 303 / core 272 / web 168 / ai 77 / player 55 / download 145；跳过为 web 既有库用例）；
  新增 `UaSettingsTest`(15)、`UaPageTest`(14)、`UaManagerPresetTest`(6)、`WebRtcGuardTest`(5)、
  `WebViewAutofillWiringTest`(8)、`GmBridgeCompatTest`(20)、`HistoryListModelTest`(4)、
  `SettingsPagesRenderTest`(20)。六模块 `lintDebug` 全部 0 error（app 321 / core 34 / web 28 / ai 7 /
  player 15 / download 16 warnings）；`:app:assembleDebug` 通过（rc32 版本，arm64-v8a 15,931,866 字节 /
  armeabi-v7a 15,930,436 字节）；`web/tools/test-web.ps1` 纯 JVM 回归 **189 用例通过**。
  真机未验证：WebRTC 关闭/开启实际取流与 DRM、UA 实际请求头与页面 JS 读取、系统密码管理器填充、
  输入法/返回手势、夜间面板配色与搜索防抖手感；详见 `docs/audit/2026-12-20-rc32.md`。

## [1.0.0-rc31] - 2026-12-19

### 改进：轻量背景模糊、AI 入口补齐、图标/设置对齐与广告拦截

- 背景模糊：新增 `core/uikit/BackdropBlur.kt`（1/8 小图 + 两轮可分离盒式模糊），主菜单与所有
  `SheetPageView` 一级面板（历史/书签/插件/下载/收藏/工具箱/网络日志/网站配置/设置首页等）共用；
  真机 API 26+ 走 `PixelCopy` 异步路径，Android 7.x / Robolectric 走同步降级。等待取图期间新面板
  暂时隐藏，避免把面板自身拍进底图；320ms 超时/失败退回原纯色遮罩。`SheetBackdrop` 用请求令牌
  一次性交付，关闭/换页/迟到回调按 token 回收，不误清新面板；常驻只保留约 150KB 小位图。
  设置「外观/手势 → 高斯模糊背景」默认开启。主菜单保留原 0.45 压暗，面板遮罩保持原色，不再
  误以为“底图已经压暗”而把背景调亮。
- AI 入口：`ai.translate` 默认开启（此前默认 false 导致「AI 翻译本页」从长按菜单消失）；浏览器右下角
  新增 44dp 圆形实底 AI 悬浮按钮（浅色卡片底 + 细描边 + 轻阴影，深色网页上可见），点按/长按弹出
  「AI 总结本页 / AI 翻译本页 / 翻译选中文字 / AI 助手对话 / AI 设置」；地址条、查找条、空白页、
  错误页时自动隐藏，同一 Fragment 换标签/缓存命中/回前台都会重新同步可见性。工具箱新增 AI 工具卡；
  原版主菜单 15 格不变。工具箱/设置首页图标保留原版矢量与 30dp 盒子，但改为 3dp 内边距、
  24dp 视觉图形；设置首页行尾换成细 chevron（30dp 盒子内约 6.5×11dp），不再是大号粗箭头。
- AI 快速配置：新装预置供应商缺 Key 时点总结/翻译直接弹「填写 API Key」密码框；没有供应商时弹
  「添加 AI 供应商」表单（DeepSeek/OpenAI/本机 Ollama 预置），远端空 Key 被拦、本机 loopback 可留空。
  保存后自动继续原动作（进入总结/翻译、发送或重试），会话空态按钮也可「立即配置」；密钥仍只写
  Keystore。会话里「翻译选中」不再把整页正文当选区，无选区时不发请求；抓正文期间离开页面/切标签/
  URL 变化会丢弃旧快照，空正文/空选区留在原页提示，不再进入必败会话。
- 设置视觉对齐：设置首页前 3 卡恢复原版结构（5 / 2 / 2，小程序按裁剪省略），项目自有入口全部
  移到第 4 卡；「关于」文案与原版一致。基本设置首卡补回「搜索引擎管理」第 5 行，第三卡恢复
  「历史记录限制 → 历史继续播放提示 → 强制新窗口打开」顺序。首页搜索条与 15 行结构仍为有意保留的差异。
- 广告拦截：请求按 `Sec-Fetch-Dest` / `Accept` / 后缀推断类型，并把 `isForMainFrame` 纳入判断：
  子框架 document/iframe 归一为 `SUBDOCUMENT`，`$document` 不再误中 iframe；`fetch` 的 empty、
  JSON/SSE/表单编码 Accept、`xhr`/`fetch` 选项别名均归 `XMLHTTPREQUEST`；`$script/$image/$xmlhttprequest`
  等类型选项规则不再永远失配。EasyList China 默认启用（真实样本 17,981 行 → 11,093 网络规则 +
  6,123 元素规则），旧安装 `subscriptions.json` v1→v2 会一次性启用已存在的 EasyList（旧版无法区分
  默认关闭与刻意关闭，之后再关不复活；已删除不重建）。启动先装内置节选建引擎，再在后台更新；
  总开关关闭不联网；启用的在线订阅都在 12 小时内检查过则跳过；手动「立即更新」不受节流。
  新增订阅只拉新增一条；全部 304/未变更不无谓重建引擎。Kotlin 降级引擎上限统一 20,000 → 30,000
  （`FilterListParser.DEFAULT_RULE_LIMIT` 单点定义；真实默认三源合计 17,345 条不截断，但未用
  AdGuard 真实大清单验证）；原生 `libadblock_ffi.so` 仍由手动 CI job 构建、不随默认 Release 打包。
  广告页标题对齐「广告拦截与订阅」，开关/元素隐藏/网址过滤/元素拦截同卡；白名单保存和拦截开关
  会标记刷新已打开页面；订阅增删改的计数延迟 2.5s 重绘一次（不发网络）；引擎状态文案改为真实表现。
- 验证（2026-12-19 最终工作树）：全模块 `testDebugUnitTest` **928 用例，0 失败，2 跳过**
  （app 236 / core 252 / web 163 / ai 77 / player 55 / download 145）；新增
  `MainMenuBlurRobolectricTest`（2）、`BackdropBlurRobolectricTest`（5）、`SheetVisualAlignmentTest`（4）、
  `AiEntryDiscoverabilityTest`（7）、`AiQuickConfigTest`（4）、`AdBlockAuditTest`（9，含真实 EasyList
  China 样本与 30k 上限）、`AdBlockStartupUpdateTest`（11）、`SubscriptionStoreMigrationTest`（6）。
  `lintDebug` 六模块 0 error（app 312 warning、core 33、web 27、ai 7、player 15、download 16）；
  `:app:assembleDebug` 通过（16,283,911 / 16,282,481 字节）。真机 PixelCopy 实际画面、WebView
  请求头（是否回传 Sec-Fetch-Dest）、输入法/手势与 6000 字以上 AI 长文分块仍需后续处理/真机复核。

### 改进：「加书签」与首页快捷方式按原版表单端到端补齐

- 主菜单「加书签」不再直接入库：打开完整的新增书签弹窗，预填标题和地址，可改图标地址、文件夹，
  只有点「确认」才保存；取消不写数据。历史长按「加入书签」、网页长按「加入书签」、书签页「新建书签」
  与「编辑书签」共用这套弹窗，保存后回到原页面刷新；同网址再次确认会更新原书签而不是叠重复条目。
- 新增书签可勾选「添加到主页」，与书签长按「加到主页」、文件夹长按「添加到主页」共用落库入口：
  同地址不重复，提示「已加到主页」/「已经在主页啦！」；未填图标时给圆底色，书签的图标地址与文件夹
  快捷方式一并保存，重启后仍可用。
- 首页「添加快捷方式」改成原版形态的单页居中弹窗「编辑快捷方式」：名称、地址、图标地址、可点选的
  「显示样式」（默认 / 统计 / 诗词），底部取消 / 确认。支持填图片地址、内置图标名、`#RRGGBB` 或
  `color://` 纯色；不再通过三个连续系统输入框添加，也不会用网址覆盖名称。
- 默认样式可添加多个，按原版首页 5 列换行（4 个固定入口 + 自定义 + 「添加」格），不再受旧
  `MAX_CUSTOM=1` 限制；统计、诗词样式追加成整行卡片。长按自定义快捷方式可编辑或删除；
  统计卡仍是原有书签/下载/插件三行，诗词卡点按可复制。文件夹快捷方式点击直接打开对应书签目录。
- 数据兼容：书签图标与快捷方式样式随 JSON 保存，旧快捷方式缺 `type` 时按默认样式读取；应用备份升至
  v4 并保留书签图标，v1–v3 旧备份按空图标恢复。
- 验证（本工作树）：全模块单元测试通过，app/core lint 0 error，`assembleDebug` 通过；
  新增 Robolectric 回归覆盖真实主菜单点按与取消/确认、书签/快捷方式弹窗、同址判重、文件夹快捷方式
  重启后重读、5 列换行及统计/诗词卡渲染。需设备复核输入法/系统返回和网络图片，本轮未做原版桌面
  启动器快捷方式（`DesktopShortcutHelper`），只做首页快捷方式。

## [1.0.0-rc30] - 2026-12-19

### 改进：九个一级菜单页统一为原版面板浮层

- 新增共用面板外壳，按原版 6.82 对齐遮罩、圆角与页头、搜索条、卡片/选中态和多选底栏。
  历史、网页插件、书签、收藏、下载、工具箱、网络日志、网站配置、设置首页都通过同一浮层入口打开；
  底层页面保留，点遮罩或返回会收起面板并恢复底栏和状态栏图标。播放器「更多功能」补上收藏入口。
- 历史记录：日期分组、普通长按菜单和多选/按时间范围删除；全选/反选按当前可见条目计算，
  批量删除一次落盘、失败回滚。网页插件：两列卡片、启停、编辑/导入导出、可用操作菜单、
  拖拽排序并等待排序结果保存成功；补齐 `@include/@exclude/@run-at` 展示与重命名同步 `@name`。
- 书签：平铺白卡、文件夹面包屑与递归计数、搜索/排序/拖拽、多选删除和原位撤销、
  HTML 导入导出；失效检测只对明确 404/410 删除，其余结果不误删。
  收藏：无封面列表、续播入口、搜索、清空与可用长按操作；从来源页返回时先回到已有浏览器。
- 下载：默认「下载中」与已下载切换、真实时间/速度/大小文案、多选删除、分类筛选与行菜单；
  系统下载的 `content://` 地址可分享，后缀改为读取任务名，不再从不透明地址推断。
  设置首页改为原版灰面卡片行布局；工具箱、网站配置和网络日志保留现有真实能力并统一面板外壳。
- 边界：工具箱是原生能力适配，网站配置只编辑已有六项后端，网络日志是本应用请求采样的诊断页；
  小程序历史、收藏分组/封面、插件库与更新渠道、书签独立文件夹表/秘密空间等未伪造入口，
  完整逐页结果与差异见 `docs/audit/2026-12-19-primary-pages/README.md`。
- 验证：全模块 864 条单测通过（2 条跳过为既有库用例），app/core lint 0 error，
  Debug APK 构建通过；真机手势、输入法、真实系统下载目录与逐像素比较仍需设备复核。

## [1.0.0-rc29] - 2026-12-19

### 修复：网页定位开关此前只改意愿、实际拿不到坐标

- 「允许网页获取位置」打开时会申请系统定位权限（`ACCESS_FINE_LOCATION` /
  `ACCESS_COARSE_LOCATION`）；用户拒绝后自动把开关关回去并提示，不再留下一个
  看起来已开启、实际无效的状态。
- WebView 的 `onGeolocationPermissionsShowPrompt` 现在同时检查用户开关与系统权限：
  未授权时明确拒绝，页面不会一直悬着等定位回调。
- 其余功能与 rc28 相同。

## [1.0.0-rc28] - 2026-12-19

全量复刻轮：按 `docs/audit/2026-12-19-parity-matrix.md` 的 102 条对标矩阵逐条收口
（P0 6 条、P1 20 条全部落地），并补实现原版此前列为裁剪的阅读模式、朗读、DLNA 投屏、
ZIP 解压等能力；21 个「定义但没人用」的死设置键清零。

### 设置面：原版 78 项对齐，死键清零

- 新增 30+ 设置键：地址栏沉浸、搜索切换条、高斯模糊、标签栏样式、主页壁纸/图标颜色、
  底栏上滑、片头/片尾秒数、长按倍速、双击秒数、画面比例、循环方式、定时停止、
  播放器/下载器后端、外部包名、M3U8 线程数、下载免确认/强提示/转存/安装包清理、
  更新检查等。
- 设置首页 14 个入口（新增「更多设置」「帮助中心」）；新增 5 个页面：
  播放器选择、下载器选择、网站配置、帮助中心、开发者选项。
- 基本设置五项原死键全部接线：返回不重载、搜索建议来源、允许网页获取位置、
  历史继续播放提示、强制新窗口打开。
- 下载设置补齐：M3U8 独立线程数、自动合并、自动重命名、转存公开目录（SAF）、
  安装包清理、下载免确认、完成强提示。
- 嗅探与播放器设置补齐：嗅探提示、片头/片尾秒数、长按倍速、双击快进秒数、重力横屏、
  画面比例、循环方式、定时停止、播放器选择。
- 更多设置：语言（明示仅中文）、开发者模式、日志级别、网页日志、网站配置、
  内部文件管理、清除数据多选、AI 翻译接口。
- 隐私与数据：清除数据可多选（缓存/历史/Cookie/本地存储/标签会话/播放断点/最近嗅探）；
  WebDAV 增加「备份文件标识」「每 12 小时」「使用说明」，恢复只列同标识备份。

### 浏览与页面交互

- **长按菜单 7 项补齐**：全屏查看、保存图片、看图模式、复制链接、识别二维码、
  拦截网页元素（JS 点选元素 → 元素隐藏规则）、拦截过滤网址（→ 手动 URL 规则）。
- **网络日志**：`shouldInterceptRequest` 采样（类型/方法/URL/状态码/耗时，300 条环形），
  主菜单第 8 格直连；**查看源码**：动态 `outerHTML` 优先，回落按 URL 重抓。
- **网站配置真正生效**：按域名覆盖 JS / 无图 / 夜间 / 桌面 UA / 自定义 UA / DoH；
  主菜单第 15 格与设置入口一致。
- **无痕隔离**：普通/无痕双内存 Cookie 容器 + 前台切换，最后一个无痕标签关闭即丢弃。
- **行为开关全部接线**：返回不重载、强制新窗口（`target=_blank`/`window.open` 走新标签）、
  允许网页定位、强制页面缩放、双击缩放、全屏滚动、左边缘右滑返回、底栏上滑开多窗口、
  地址栏沉浸、搜索切换条、主菜单高斯模糊近似、标签栏卡片/紧凑样式、继续播放提示。
- **主菜单 15 格语义对齐**：悬浮嗅探（嗅探结果）、网络日志（请求日志）、
  阅读模式（real 阅读页）、网站配置（站点配置页）。
- 首次启动协议同意页；桌面搜索小部件（点击直达首页搜索）。
- 首页：主页壁纸四件套（默认/自定义/随机/管理）、图标颜色、自定义快捷方式（第 5 个入口，
  可增删改）。

### 嗅探与播放器

- 嗅探命中提示（同 URL 30s 节流，可关闭）；嗅探结果显示标题/类型/时长/大小/完整地址，
  可复制、下载、整页队列播放。
- 播放队列与连播：上一个/下一个/播放列表/选集/竖屏全屏，换片保留 Cookie/Referer；
  收藏页也可整体作为播放列表。
- 片头/片尾秒数可设（0 = 不显示按钮）；定时停止、画面比例（适应/填充/拉伸/16:9/4:3）、
  循环（关/单集/列表）、长按倍速、双击快进秒数、重力横屏、PiP 开关全部可配。
- 外部播放器手动选择（`player.backend=external` + 包名），未装/启动失败回退内置。
- **DLNA/UPnP 投屏**：SSDP 发现 MediaRenderer + AVTransport 投直链，失败原因明确
  （无设备/设备不支持/网络不可达/SOAP 错误码）；同时保留外部 Cast 应用与复制直链。

### 下载与广告拦截

- 网页下载先确认、文件名可编辑；「免确认」开关；添加下载显示文件大小、可切换下载器。
- 外部下载器委派（ADM/1DM/FDM/Aria2/迅雷等 12 种，Android 11+ 用 `<queries>` 放行），
  未指定时走系统选择器，唤起失败回退内置。
- 下载设置生效：M3U8 独立线程数、自动合并/自动重命名、转存公开目录（SAF + MediaStore 兜底）、
  安装包清理（安装完成广播）、完成强提示。
- 内置文件管理页：浏览/进目录/打开/分享/删除/改名/复制路径 + 解压 ZIP
  （Zip Slip、压缩炸弹、条目数上限防护）。
- 广告拦截新增：手动网址过滤（域名/通配/前缀/路径/uBO 语法）、网页元素隐藏规则管理页，
  长按菜单点选元素即可加规则并立即生效。

### 脚本能力

- `@require` / `@resource`：按声明顺序下载缓存并注入，缺失依赖本次跳过 + 后台补下载。
- `GM_download` 接入下载队列（支持 onerror、文件名清洗、无服务降级返回错误）；
  `GM_registerMenuCommand`/`GM_unregisterMenuCommand` 注册与执行；`@grant` 记录与提示。
- 脚本库：按名称/域名/@match/描述多词搜索、启停、编辑、删除、导入（粘贴/网址）、导出。

### 原版裁剪项补实现

- **阅读模式**：Readability 抽正文重排，字号三档、亮/暗背景、阅读进度、返回来源页；
  抽取失败明确提示「本页无法进入阅读模式」。
- **朗读 TTS**：分段朗读、当前段高亮自动跟滚、语速可调、暂停/继续/停止、朗读选中文本；
  无引擎/缺语音包引导去系统设置，不做后台常驻服务。
- **DLNA 投屏**与 **ZIP 解压**见上。

### 仍未实现（如实说明，不留空壳入口）

- 规则引擎（`hiker://` 列表/节点/订阅/校验）、迅雷 SDK、磁力/BT、网页小程序/奇妙工具箱、
  秘密空间/应用密码、后台播放/音乐/耳机按键、弹幕/字幕/音轨、悬浮嗅探/极速播放/隧道播放、
  自更新静默安装、网页投屏/遥控投屏、外挂字幕与亮度音量手势、表单记忆、多语言资源。
- 以上条目在设置页/菜单里都不再出现「同名不同事」的假入口。

### 验证

- 本地：`:app:assembleDebug --offline` 通过；`testDebugUnitTest` 全部通过；
  定向纯 JVM 脚本 core/AI 291、web 184、download/player 188、app data 228、UI 纯逻辑 5。
- CI：`unit tests` + `assembleDebug` 见对应提交/标签的运行结果；真机验收项见
  `docs/audit/2026-12-19-rc28-report.md`。

## [1.0.0-rc27] - 2026-12-19

### AI 助手：参考 Via 7.6.1 重做图标与会话体验

- **AI 图标统一**：不再使用与系统割裂的彩色字标，改为本地 Via 7.6.1 `ic_menu_ai`
  同几何的 24dp 单色聊天气泡图标，随主题 tint；主菜单、设置入口、AI 页共用同一枚。
- **会话式 AI 助手**：新增 `AiAssistantFragment`，把「网页总结 / 整页翻译 / 划词翻译」
  从一次性结果面板改成可追问的会话页——标题栏与当前供应商/模型 chip、用户/助手消息气泡、
  流式正文、快捷动作（总结本页 / 翻译本页 / 翻译选中）、底部输入框、停止/重试/复制/清空，
  打开会话前先抓取当前页正文快照，导航后仍可带着上下文多轮提问。
- **多轮上下文**：新增纯 JVM `AssistantConversation`（系统提示 → 页面正文 6000 字截断 →
  最近 24 条历史 → 本轮输入，代理对不截断），带 13 个单测；`ChatClient` 既有消息列表 API
  不变。划词翻译、整页翻译、总结入口全部保留旧函数签名。
- **AI 供应商设置页**：按系统设置样式重做，保留增删改、启用、当前选择、Key 掩码与
  Token 校验；不新增“测试 / 模型列表”等无后端的假按钮。
- 取证与映射记录见 [`docs/audit/2026-12-19-via-ai-integration.md`](docs/audit/2026-12-19-via-ai-integration.md)。

### 界面复刻：首页 / 设置 / 浏览器壳层 / 播放与下载

- **首页**：按 6.82 截图实测（px÷3=dp）重做搜索框、四个圆形入口、诗词卡、统计卡、
  壁纸卡与最近访问：42dp 圆底、10dp 卡片圆角、原版半透明卡片色、1:1 壁纸裁剪；
  mock 同尺度叠加误差 ≤2dp。搜索/剪贴板候选/统计/历史等真实功能保留。
- **设置**：设置首页与子页统一为原版白卡 + 56dp 行高 + 16sp 标题 + 15sp 灰值 + 箭头，
  布尔项改为原版勾选框；`PageHeader` 改为 24sp 粗体标题；选择/确认/输入弹窗改为
  85% 宽圆角卡片、48dp 列表行与 50dp 按钮行；41 处旧调用 API 不变。
- **浏览器壳层**：主菜单改成原版 5×3 十五格九宫格（行距/图标/文字/底部电源·收起·设置
  按截图实测）；长按菜单改为原版锚定浮层并补齐真实可用的「保存图片」「识别二维码」，
  无后端的「全屏查看 / 看图模式 / 拦截网页元素 / 拦截过滤网址」不放空壳；标签页改为
  原版多窗口卡片；地址条/查找条按原版 44dp 结构与图标重排。
- **播放与下载**：播放详情页重做预览区 + 当前播放/选择操作/快速投屏/更多操作四卡，
  补上真实的上/下一个、列表、竖屏全屏、片头片尾、定时停止；播放器控制条对齐原版深色
  两层结构与尺寸；下载列表、下载行、添加下载弹窗、网页下载确认（先确认再入队，
  文件名可改）、下载详情全部按原版视觉重做，排序/删除/清空/文件入口均真实可用。

### 全量对标矩阵

- 新增 [`docs/audit/2026-12-19-parity-matrix.md`](docs/audit/2026-12-19-parity-matrix.md)：
  从本地 6.82 APK 与 20 张实机截图提取 102 条界面/功能/逻辑条目，标注已实现 30、
  部分 33、未实现 35、明确裁剪 4；P0 6 / P1 20 / P2 14，另列 21 个死设置键、
  6 处“已写但零入口/半实现”和 17 组 TECH-PLAN 裁剪项。本轮覆盖其中 4 个 P0 与
  2 个 P1；剩余条目的文件位置与验收标准已写入矩阵，供后续迭代。

### 验证与边界

- 本地静态验证：Kotlin PSI 解析 **40 个改动/新增 Kotlin 文件，语法错误 0**；
  `aapt2 compile` **58 个改动 XML 全部通过**；跨模块 `R.*` 与 XML `@drawable/@color/
  @dimen/@string/@id` 引用 **0 缺失**；`AssistantConversation` 13 个纯 JVM 单测通过
  （kotlinc 2.4.10 + JUnit，非 Gradle）；`git diff --check` 通过。
- 按项目约定本机不跑 Gradle：类型解析、资源链接、六模块 Lint、签名 Release 与真机
  渲染以对应提交/tag 的 GitHub Actions 为准；本机无 Android 设备，未做真机逐屏验收。
  菜单行距、弹窗圆角等由截图反向推算，允许 ±1dp 误差；夜间模式仅按原版半透明色推导。

## [1.0.0-rc26] - 2026-12-19

### 原版图标还原

- **109 个图标槽位改用嗅觉浏览器 6.82 的原版素材**：app / core / player 分别还原 50 / 50 / 9 个，
  包括 100 个原版矢量（来自 50 个原 drawable）和 9 个原版 xhdpi PNG（全屏、锁定、解锁三图，
  各用于三个模块）。位图直接替换同名矢量，资源名和调用入口不变；没有再重画轮廓。
- **矢量保留原几何，原颜色引用在本地解析**：100 个槽位的路径数据逐项核对，仅改目标名与必要的
  色彩表示；`close`、`plus`、core `back` 的原始 `tint` 固化为原色，原黑色资源引用恢复为
  `#FF000000`。未改页面布局、图标尺寸、现有主题着色或业务行为。逐项来源、映射和改动边界见
  [`docs/icon-restoration.md`](docs/icon-restoration.md)。
- **未硬凑不确定的图标**：`bell`、`browser`、`incognito`、`key`、`phone`、`qr`、`speed`
  在 app / core 各保留自绘矢量，播放器 `open_external` 也继续保留（共 15 个槽位）。

### 验证与边界

- 本地 `aapt2 compile` 对三个模块的 109 个还原资源全部成功（50 / 50 / 9 个条目）；100 个矢量
  路径几何与原素材一致，9 个 PNG 与原 APK 内条目 SHA-256 一致；静态预览复核了 59 格 app /
  player 素材，未见空图标。单元测试、六模块 Lint、两 ABI 原生代理、签名 Release 与附件验收
  以候选提交及 `v1.0.0-rc26` 标签的 GitHub Actions / Release 为准。
- 本机无 Android 设备，尚未逐屏核对不同主题下的最终着色、留白与真机显示；静态预览不等同
  真机 UI 验收，本轮不宣称与原版每个界面像素一致。

## [1.0.0-rc25] - 2026-12-18

### 输入法与日常可靠性修复

- **网页输入框点击后恢复输入法**：`BrowserView` 触摸时主动取得 Android View 焦点，
  普通点击后等 Blink 处理完再有限次确认 `showSoftInput`，覆盖登录页 `autofocus`
  已聚焦输入框、点击不再触发 `focus` 的情况；拖动、多指、取消手势不触发确认。
  `WebTapTracker` 判断触摸序列是否为普通点击，并带 4 个回归用例。
- **失败的主文档导航不再写入历史**：主框架 `onReceivedError` 后 Chromium 仍会回调
  `onPageFinished`，现在跳过该次 `onPageVisited`，断网、错域名、连接被拒绝不再留在历史
  和地址栏候选中；子资源失败、HTTP 错误正文页与无痕模式行为不变。
- **暂停下载会撤掉 ongoing 进度通知**：`DownloadQueue.pause` 与取消/删除一致调用通知
  `cancel`，不再留下无法划掉的旧百分比通知；通知器抽出 `DownloadNotificationSink` 窄接口
  供队列依赖，Android 实现不变。
- **DoH L2 隧道真的按 10 秒重试**：修正自检失败把 `tunnel` 置空后看门狗直接返回、
  监听线程退出熔断后不再重建的问题；重建尝试与 `bridge.attach` 结束时记录时间戳，
  重试从真正尝试后等待完整间隔，不再每个 1 秒 tick 重复重建。决策抽成纯策略
  `tunnelWatchdogAction`，新增 6 个用例覆盖无隧道、死隧道、挂载回调缺失等状态。
- **AI 当前供应商与实际生效项一致**：禁用当前供应商会改选另一个启用项，删除同样优先
  保留启用项，禁用的供应商不能被设为当前；对禁用项点「设为当前」会先启用再选中。
  列表 `activeId` 读取实际生效的 `selected()`，旧数据中残留的禁用 `selectedId` 不再显示错
  「当前」。新增 ProviderStore 5 例、AiAdapter 2 例。
- **恢复备份后的“重新载入应用”入口不再丢失**：待重载状态改用独立 SharedPreferences
  持久化（不进设置导出/备份包）；离开备份页或 Fragment 重建后仍显示入口，恢复到一半离开时
  Toast 会提示回到备份页。冷启动已重新应用设置后清除标记。恢复后的夜间模式与字体缩放
  仍需用户点「重新载入应用」重建 Activity 才生效。

### 验证与边界

- 本地轻量回归：web **173**、core/AI **194**、download/player **153**（含
  `-CheckRemuxTypes`）、app data/integration **168**、app UI 纯逻辑 **5**，全部通过。
  `main@f778ee3` 的普通 CI（单测 + `assembleDebug`）通过；发版标签运行额外执行六模块 Lint、
  两 ABI 原生代理构建、签名 Release 与附件上传，结果以对应 tag 的 Actions 为准。
- 本机无 Android 设备：输入法弹出手感、暂停后通知是否真正撤销、恢复后的重载入口与
  DoH 真实网络下 10 秒重试时序仍需真机验收；轻量脚本替换 Android 边界，不等同于真机结果。

## [1.0.0-rc24] - 2026-12-18

### 日常使用修复

- **DoH 不再为一个迟到的地址族拖住整页**：A 已可用时只给 AAAA 80ms 合并窗口，并暂时
  抑制超时/空结果的 A 或 AAAA（短期负缓存），后续 30 秒不再重复启动必超时的查询；
  已有一个族命中缓存时也不会等待排队中的另一族。工作线程从 32 提到 64，慢网络首屏
  同时解析更多域名时不再排长队。取消“所有探测目标顺序跑完”的自检，改为真实并发，
  单个目标 2 秒宽限内拿到 200 即挂载；隧道自检失败/连接丢失后每 10 秒自动重试，
  不必等用户切网或重启。
- **DoH 失败时回退，而不是直接 502**：Linux.do 原生代理启动失败、被停止或不再存活时，
  当前连接回退到普通 DoH 隧道；隧道的原生存活判断改为查询真正 JNI 服务状态，不再只比
  端口号。原生竞速赢家、ECH 钥匙、已验签节点列表与路由表经 750ms 轮询原子写入应用私有
  文件（限制 2MB、坏档当缓存未命中），下次冷启动可直接复用；网络签名随配置传入，
  真正换网时复用失效。DoH 客户端复用连接失败时允许有限重试，预连接同时覆盖
  WebView 实际使用的 MITM 与 Gateway 两条通道，隧道等待队列从 64 提到 256。
- **输入框会真正打开输入法**：通用输入弹窗、历史搜索、设置文本项、AI 供应商、脚本编辑、
  下载新增与页内查找不再依赖一次性的 `requestFocus`/`showSoftInput`；显示后在仍持有焦点
  的约 1 秒窗口内补发请求，并设置对话框 `SOFT_INPUT_STATE_ALWAYS_VISIBLE|ADJUST_RESIZE`。
  地址栏使用触摸聚焦修复 WebView 抢焦点；长表单可滚动，AI 的 URL/模型等字段强制单行，
  下载地址留空时留在弹窗并标错，不再静默丢弃已填内容。
- **历史可管理，且不会假装保存成功**：每条记录增加可见“删除”（长按仍可删），删除、清空、
  撤销在后台等待 SharedPreferences 的 commit 回执，失败恢复内存并提示。撤销不覆盖删除后
  新访问的同一网址；启动/导入时排序并执行上限，“不限”不再于 10 万条处截断；旧日期
  带年份，跨日返回重新分组；只记录 http/https/file、限制超长 URL。去掉开始导航就写一条
  无标题历史（失败导航也留脏记录）的双重写入。
- **默认系统下载器也尊重“下载通知”开关**：关闭通知时新任务改走内置引擎，已持久化但尚未
  交给系统下载器的旧 SYSTEM 任务执行前也转换；已交给系统的任务继续跟踪以免重复下载，
  系统下载器同时请求隐藏通知。
- **清理重复/失效入口**：首页移除“小程序”占位；设置移除仅重复关于页法律链接的“更多设置”、
  假的按站点“网站配置”页和无效“开发者模式”；浏览器菜单的“网站配置”改为直达“网页设置”；
  日志统一叫“运行日志”并说明仅内存、不承诺记录崩溃；关于页不再显示初始化期间会误报的
  内部“模块状态”，授权返回后刷新默认浏览器状态。无痕首页的“全部打开”继承无痕标记。
- **说清边界并修小故障**：隐私开关改名为“返回键退出时清除数据”，明确划掉/系统杀进程不触发；
  隐私政策更正 DoH 默认与权限说明；备份恢复后的“重新载入应用”同步恢复夜间模式；
  “前进后退”底栏在首页显示刷新的正确图标/行为，浏览器内有可用前进或刷新语义；
  修复退出清数据时 `onPause` 仍先刷新历史的问题。

### 验证与边界

- 本地定向 JVM：web **158**（新增快 IPv4、慢 AAAA/缓存命中等待、原生状态合并/损坏、
  原生失败回退测试）、core/AI **189**、download/player **152**、app data/integration **165**、
  app UI 纯逻辑 **5**。Android/Kotlin 编译、Gradle 单测、R8、Lint 签名与 APK 以同提交 CI 为准。
- 本机无 Android SDK/adb：输入法弹起/切换、历史可见删除与确认、底部栏图标、系统下载
  通知和真实 WebView 回退仍需设备验收；本轮没有把上述定向替身测试当成真机证据。

## [1.0.0-rc23] - 2026-12-18

### Linux.do 加速：从路由表改为可握手的原生链路

- rc22 的公共路由表只能改 DNS 候选，WebView 仍直接做明文 SNI TLS；在 SNI 被拦的网络中
  即使拿到 Cloudflare IP 也无法打开 Linux.do。本版把它替换为 **CFluxDo / fluxdo_doh 原生
  代理链路**，固定上游提交 `f584d0e4ac06d82d6927f81e0460bc9481f4dc7d` 并随仓保留完整源码：
  其 ECH/HPKE、TLS/HTTP2 指纹、本地竞速算法均直接复用参考实现，不是又一层路由表猜测。
- **ECH/HPKE**：启用 rustls + aws-lc-rs，按 Linux.do 的 HTTPS 记录或 Cloudflare ECH 配置构造
  ClientHello，真正加密内层 ClientHello/SNI；ECH 被拒绝时采纳 `retry_configs`，失败保留错误。
- **浏览器 TLS/HTTP2 指纹**：Android 原生库以 `ech,browser-tls` 特性构建。上游经 BoringSSL/rama
  复刻 WebView 的 ClientHello 扩展、TLS1.3 套件、GREASE、HTTP2 SETTINGS/窗口/伪头与请求头顺序；
  支持采样本机 WebView 握手并按 Chrome 大版本选用 Android 预置模板，同时保留证书校验。
- **本地边缘延迟竞速**：`local_atlas` 模式在本机并发收集 atlas、公共 DoH 的 Cloudflare 大厂
  域名/社区域名候选及随机 CF 边缘，每个候选做真实 ECH 握手与 `/cdn-cgi/trace` 校验，
  在 8 并发、4 秒预算内取最快通过者；同一边缘与地址族固定给 Linux.do、子域和 ldstatic，
  60 秒内连续失败的赢家自动解除重赛。首次冷启动最多等约 4 秒，不用先向被污染的 DNS 查询
  目标站；本次不启用社区测量上报。
- **接入方式最轻**：WebView 仍连接 olfact 现有 `TunnelProxy`。只有 Linux.do 主域/子域、
  ldstatic 与 `challenges.cloudflare.com` 的 HTTPS CONNECT 会二次转给仅监听
  `127.0.0.1` 的原生代理，由它做本地 TLS 终结并按指纹/ECH 重新连上游；其他域名的 DoH
  隧道完全不变。原生代理本地 CA 只放入本应用 `network_security_config`（仅本应用信任），
  不写入系统/用户证书库；没有新增 VPN、系统代理或外部进程。
- **发布构建必须包含原生库**：CI 新增原生 job，只对 `workflow_dispatch` / PR / tag 运行，
  `cargo ndk` 为 arm64-v8a 与 armeabi-v7a 构建 release `.so` 并上传；`assembleRelease`
  必须等原生 job 成功并下载产物到 `app/src/main/jniLibs` 才会启动。构建特性、两个 ABI、
  JNI 导出或 ELF 打包任一失败都会阻止 tag 发布，不再出现“界面说有加速、APK 里没有库”。
  `app/proguard-rules.pro` 明文保留 `NativeDohProxy` 与全部 native 方法；tag release job
  解包两个 APK 的 DEX 字符串逐项检查类描述符和 9 个 JNI 入口，再由 R8 产物进入签名与上传。
- 设置页把「Linux.do 线路」改为真实状态：显示经 ECH 验证的赢家 IP、握手延迟、ECH 钥匙来源、
  浏览器指纹来源及是否启用 HTTP/2；启动失败/目标不可达显示具体原因并回退普通隧道。移除
  “不做 MITM/ECH”的旧说明，明确本地 CA 只供本应用加速代理使用。

### 验证与边界

- 本机 Windows/JVM 定向回归：web **153**（新增原生配置 JSON、状态/错误解析、Linux CONNECT
  委派握手与回显 5 例）、app data/integration **165**；其余模块同轮未改，前一版定向结果保持。
- 真实网络探针：下载 CFluxDo 官方 1.3.4 Windows 包中的 `doh_proxy.dll`
  （SHA256 `e0d63c07c67eae1485ba1d5670fd2f21473f749593154f202193d5d26b0b6463`，该桌面包只编了
  `ech`，不含 `browser-tls`）以与本版相同的 gateway/ECH/竞速参数启动：本机拿到两张 ECH 配置，
  4–5 个候选过真实握手校验，分别选中 `172.64.229.22` / `104.25.180.116`，日志 `ECH status:
  Accepted`；curl 经本地 MITM 完成了对 Linux.do 的 HTTPS 请求，拿到 Cloudflare 的
  `Just a moment…` 验证页（HTTP 403，6,847 字节）。因此原故障“连 TLS 都到不了”已变为可访问并
  进入正常 Cloudflare 验证；没有自动绕过人机验证，真实 WebView 完成验证/登录仍需 Android 设备。
- 另用**仓库提交的项目本地 CA 证书/私钥**（不是临时生成）重跑同一探针：上游再次
  `ECH status: Accepted`，赢家 `172.64.229.22` / 272ms，curl 经本地 CA 成功校验，HTTPS 403
  验证页 6,851 字节（挑战页长度动态变化）。证明嵌入 APK 的证书/key 格式可被原生 MITM 加载。
- 上述桌面 DLL 不是 Android 产物、不含浏览器指纹特性；Android 两个 ABI 的 `ech,browser-tls`
  编译、JNI 导出、APK 内 `.so` 与签名/Release 验收以同一候选/标签提交的 Actions 和 APK
  ZIP 实测为准。本机没有 Android SDK/adb，不能把桌面探针称为真机通过。

## [1.0.0-rc22] - 2026-12-18

### 脚本与浏览

- **UserScript 的原生 GM 桥真正接入 WebView**：`GM_getValue` / `GM_setValue` / `GM_deleteValue` /
  `GM_listValues`、`GM_xmlhttpRequest`、`GM_addStyle` / `GM_addElement`、剪贴板与通知回调现在有
  原生通道；补 `GM.*` Promise 接口、`GM_info` 与 `GM_legacy`，支持 `@noframes`。原生对象使用
  每个 WebView 独立的随机 capability 和每文档 nonce 路由回包，销毁/渲染进程回收后轮换，迟到
  回包不会串到别的页面。GM 值损坏时先归档再重建，写入失败回滚内存。
- 脚本编辑以真实元数据头为准：删除 `@match` / `@exclude` / `@grant` / `@run-at` 会真正撤销旧值，
  缺省不再强行 document-start；删除撤销恢复完整元数据、启用状态、时间和正文，不再把仅
  `@include` 的脚本变成全站匹配。GM 值不随撤销恢复。
- **重定向、SPA `pushState` 与 hash 路由后地址栏跟随实际页面 URL**，书签/分享、会话与缓存复用
  也使用当前地址；正在编辑的地址文本不被覆盖，后台无宿主时只追赶仍停在旧地址的标签。
- 切回最久未用的离屏标签时先预占缓存项再释放旧页，不再把目标自身淘汰而丢失滚动或表单状态。

### Linux.do 路由加速与 DoH

- 参考 CFluxDo 新增可关闭的 **Linux.do 路由加速**：开启加密 DNS 后默认从公共路由表选择
  `linux.do` / `*.linux.do` / `ldstatic.com` / `*.ldstatic.com` 的同一 Cloudflare 边缘与同一
  地址族，优先使用路由表候选；首次最多等待 1.5 秒，TTL 过期后台刷新，`max_stale` 内仍可使用，
  拉表失败保留旧表并回落原有 DoH/系统 DNS。切网/手动重测刷新，关闭全局 DoH 不启动加速。
- 设置页新增「Linux.do 加速」与线路状态；「仅排除」模式中明确排除的站点优先直连。内置规则
  加入 Linux.do / ldstatic.com，设置页和 README 明确边界：**这是路由层，不含 ECH/HPKE、
  TLS/HTTP2 指纹模拟或本地延迟竞速**；明文 SNI 仍可能受网络环境影响，不等价完整 CFluxDo。
- DoH 会话粘性归属当前标签/文档，导航、关闭标签、切模式或改规则会清理旧粘性，不再把一个标签
  的第三方 host 带到所有标签；解析池改为有界 32 线程，超时从任务实际开始执行计，Shutdown
  回收线程。

### 备份与恢复

- 恢复先完整校验源 ZIP，再生成「恢复前快照」并应用，裁剪保护新快照和用户刚选的源文件；无效
  备份不再轮换可用回滚点。
- 冷启动模块未就绪时按缺失依赖重建备份流水线，不再把降级状态永久钉住；v3 备份中脚本声明存在
  但缺 `scripts/<id>.user.js` 正文时明确拒绝，v1/v2 保留旧兼容语义。

### 下载、播放与 AI

- **DASH 不再假成功**：入队、恢复、执行和选择引擎都明确拒绝 `.mpd`，提示仅支持 HLS 与普通文件。
- HLS `EXT-X-DATERANGE` 不再把 `broadcast` / `download` 等普通 ID 中的 `ad` 子串当广告；只匹配
  `X-AD` 或明确广告词，避免静默截短成片。
- 带 Cookie / Authorization 的播放源严格校验 206 的 Content-Range 格式、起止、总长与
  Content-Length，缺失或不匹配抛错；提前 EOF 报错交给 Media3 重试。
- 长文总结非流式请求对可重试的 408/429/5xx/网络超时最多额外重试两次（0.9 / 1.8 秒退避，可取消），
  不再因一块瞬时失败丢掉全部已完成内容。整页与划词翻译在输出达到上限时保留已收到译文并提示
  可能截断，不再静默显示普通完成。

### 验证与已知边界

- 本轮 Windows 轻量 JVM 回归：core/AI 189、web 148（2 个 LiveDoH 默认跳过）、
  download/player 152（含真实 Media3 1.9.0 type-check）、app data/integration 165、
  app UI 纯逻辑 5、secure HTTP 21，全部通过。这些入口替换 Android 平台边界，不等于 Android
  编译或真机通过；完整单测、六模块 lint、debug 与签名 release 以同一提交的 Actions 为准。
- UserScript 仍是常用子集：不自动下载 `@require` / `@resource`，未实现 `GM_download` /
  `GM_registerMenuCommand` / 原生多标签 `GM_openInTab` / `onprogress` / `abort` /
  `arraybuffer` / `blob`；`@grant` 不逐项限权、`@connect` 不限制目标，同一 WebView 内脚本
  共享 capability，只应安装可信脚本。GM 值不进入备份。
- 同轮审计仍列出未在此版解决的问题：备份合并的 `preferIncoming` 与界面“按时间取新”不一致、
  普通书签/历史/收藏持久化失败无同步回执、恢复设置后夜间模式未即时重算、带链接图片长按仍混合
  href/src、书签撤销/导入排序不统一；以及 DoH 残余并发边界和 `SecureHttpDataSource` 对动态
  Range 总长变化的严格限制。详见[审计与真机复核清单](docs/audit/2026-12-18-userscript-browser-audit.md)
  和 [Linux.do 加速实现边界](docs/audit/2026-12-18-linuxdo-acceleration.md)。

## [1.0.0-rc21] - 2026-12-12

- 脚本索引 / 白名单 / 订阅清单：三份 JSON 索引解析失败时不再「当空内容继续」，而是先把坏档改名成 `<原名>.corrupt.<时间戳>` 保留现场（最多留 3 份，避免反复启动无限堆积）再重建（脚本按空索引、白名单按空、订阅按内存里已有条目或内置订阅），并在应用内日志留一条记录。此前坏档后的第一次写入会整份覆盖：脚本正文变成界面外孤儿、白名单与内置订阅静默归零。
- 备份保留策略：排序键从「文件名里的本地时间」改为「文件名时间与 mtime 取较大者」，且本次刚写出的那份永不进入删除候选（普通备份与「恢复前快照」各自按自己的前缀适用）；本地裁剪后确认文件仍在，WebDAV 侧按**条目路径**保留并在同一份 PROPFIND 里复核刚上传的那份还在，否则返回失败。时钟回拨 / 跨时区不再出现「刚备份完就被自己删掉、界面仍报成功」。
- 设置存储：`preferences_pb` 损坏时先归档再重建，并写一条应用内日志（此前损坏后所有设置永久回到默认值、`set()` 永不落盘且无任何提示）；初次读失败也会把「已加载」置位，`awaitLoaded()` 不再白等 3 秒。
- 设置页「退出时清除数据」补上 summary：会清除全部网站登录状态（实际清理范围以 rc20 的隐私清理实现为准）。

> 跨源敏感头与退出清理顺序两条不重复实现：rc20 已用更好的方式解决（播放器逐跳跟随并剥离、系统下载器对敏感头强制改走分块引擎、退出时隐私项先清而缓存删除移出主线程），本版沿用 rc20 的实现。

本轮本地验证：`core/tools/test-core-ai.ps1` 与 `app/tools/test-app-data.ps1` 全绿（含 rc18/rc20 新增的 WebDAV MOVE、取消态重试等用例）；另用一次性 runner 验证了「时钟回拨后刚写出的备份仍保留且 retention 仍为 N」「WebDAV 上传后列表里没有那份即报失败」与「三份索引坏档都归档且归档份数受限」。Android 编译、lint、单测与真机验收仍以同一提交的 Actions 结果为准。

## [1.0.0-rc20] - 2026-12-06

### 安全与隐私

- **跨源重定向不再带出凭据**：播放器改为逐跳跟随并重算请求头，跨源后剥离
  Cookie / Authorization 且跳回原域也不恢复；系统下载器路径对含敏感头的普通文件
  强制改走分块引擎，下载队列不再把敏感头写进 `queue.json`。
- **外部播放器兜底讲清限制**：带请求头时提示「外部播放器无法继承 Cookie/Referer」，
  不再让用户误判成两个播放器都坏了。
- 「退出清数据」补上**最近嗅探**记录，`document-start` 脚本按站点 origin 注入，
  不再进入跨源子框架。

### 加密 DNS（DoH）

- **地址栏按站点显示 DNS 走向**：左侧图标按当前 host 显示走 DoH 还是系统 DNS；
  长按标题胶囊新增「本站启用加密 DNS / 本站直连」，一键增删本站规则并持久化，改不动时
  明确说明原因（例如 SMART 模式下国外域名默认走 DoH）。
- **失败原因不再一闪而过**：面板保留「上次失败 + 时间 + 自检试过的探测目标」，
  当前错误与历史失败分开显示。
- 忽略注册默认网络回调时的启动基线，避免隧道被重建两次；自检改为依次尝试多个目标。

### 嗅探与播放

- **嗅探行信息更全**：副标题补「HLS（加密）/ MP4 · 大小 · 时长」，下载前就能看出
  加密资源；**最近嗅探跨页/重启保留**（最近 30 条，不含 Cookie 等请求头，可随时退出清理）。
- 播放页控制条常驻「用其他应用打开」：优先列出已安装播放器，没有则弹系统选择器。
- 网页总结达到输出上限时不再静默完成，会提示已保留前面内容并可调高最大 Tokens。

### AI 与地址栏

- AI 结果面板失败时左侧按钮变为「重试」，复用同一次请求参数（正文/选中文本），
  不用关面板再点菜单。
- 地址建议候选尾部标注「链接 / 历史 / 搜索」，来源一眼可分。

### 下载

- 失败项聚合：「下载中」顶部显示「N 个失败 · 全部重试」，行内原因截断、详情页可
  查看并复制完整错误，行尾「重试」直接重新入队。
- 下载完成通知新增「打开」动作，文件就绪后直接打开；列表菜单新增「筛选类型
  （全部 / 视频 / 音频 / 其他）」。
- HLS 直播不再「假成功」；hosts 格式的广告订阅不再被更新校验拒绝。

### 备份与稳定性

- 备份/导出/测试连接不再随页面销毁而静默取消，恢复前快照单独命名与保留，
  导出失败不再误删已有文档。
- 退出清数据/清缓存把重活移出主线程，并清理播放断点；网页总结、备份列表等
  长任务有了明确结果提示。

## [1.0.0-rc19] - 2026-12-03

### 备份与恢复

- **备份不再被可选模块拖死**：`AppBackup.install` 去掉了对脚本/拦截模块的两个
  `checkNotNull`（任一模块初始化失败会把整条备份链在本进程内静默停摆，页面却只显示
  "还没有备份过"）。现在缺哪段就少导哪段，降级原因写入备份状态并在备份页显示；打开
  备份页时还会兜底重试一次 `install`。
- **恢复不再随页面销毁**：恢复改在应用级 scope 执行（View 生命周期一变就静默取消的
  问题没了），结果回调主线程；**恢复前先落一份 `pre-restore` 本地快照**，误选旧备份
  还能从列表里恢复回来；快照失败则中止，绝不在半保护状态下覆盖设置。

### AI 翻译

- `max_tokens` 不再是写死的 2048：长文本翻译被截断时提示改为可执行（暴露设置项、
  按 `finish_reason=length` 判失败），不再让用户对着不存在的设置找。
- 长文本分块翻译失败时给出「哪一段超限」的具体信息。

### 下载与播放

- **直播 HLS 不再假成功**：播放列表没有 `#EXT-X-ENDLIST` 时抛错（之前只抓到几十秒
  窗口就写 `COMPLETED` 并通知"下载完成"）。
- 长按菜单「下载」复用页面下载的请求头快照（Cookie / UA / Referer），防盗链站点
  不再下成 403 空文件。
- 播放器请求跨源时剥离 Cookie / Authorization（与下载链路的逐跳剥离口径一致）。

### 退出清理

- 「退出清数据」补上标签会话：之前不清会话，下次启动会以「恢复上次标签」把 URL
  带回来，开关承诺落空。

### 网络与 DoH

- L2 自检不再单点依赖 `www.gstatic.com`：依次尝试配置的 probeHost → 当前上游 host →
  两个通用目标，任一成功即通过；全失败时把「试过哪些目标」写进页面摘要。
- 隧道端口白名单从只有 80/443 扩展到常见备用端口（8080/8443/5000/32400 等），
  并支持 `Upgrade`（ws://）请求；同时拒绝回环/链路本地目标（防 DNS rebinding 兜底）。

### 拦截

- 订阅规则超过上限被截断时可见，并按订阅公平分配额度（之前按加载顺序截断，
  靠后的订阅整份失效且没有任何提示）。

### 文档

- 根 README / `player/README.md` / `web/README.md` 更正实际限制：隧道端口范围、
  L2 自检依赖、外部播放器接线现状。

## [1.0.0-rc18] - 2026-11-28

- 网页全屏：从别的应用切回来（或进过系统文件选择器）不再自动退出全屏 —— 之前 `onResume`
  重新挂宿主时被当成「换了宿主」，正在播的视频会被关掉；切标签 / 离开浏览器页面时才收，
  视频不会再盖在设置页或新标签上。
- 标签会话：默认「手动恢复」下，多开一个空白标签再退到后台不再把上次会话写成空数组；
  只浏览过无痕页同样不会覆盖会话文件。
- 历史「撤销删除」按访问时间插回原位，不再把上周的记录塞进「今天」分组；收藏撤销也按
  收藏时间归位，不再一律跳到列表顶部。
- WebDAV 备份先上传 `<name>.part` 再 `MOVE` 成正式名：上传中断只留下 `.part`，不会让半截
  zip 以正式备份名占住保留窗口、把真正可恢复的旧备份挤掉；服务器不支持 MOVE（405/501）
  时自动退回原来的「直接 PUT」。
- 本地回归：六模块 486 例（479 通过，7 例为 aarch64/Robolectric 环境失败）；新增 18 例
  （app 14：宿主交接 / 插回位置 / 会话快照；core 4：MOVE 成功与不支持、WebDAV 上传顺序、
  上传失败不留正式名）。

详细边界见 [`docs/audit/2026-11-28-browser-shell-fixes.md`](docs/audit/2026-11-28-browser-shell-fixes.md)。
完整 Android 编译、六模块 lint、R8 与签名发布以同一提交的 `v1.0.0-rc18` Actions 结果为准；
网页全屏的旋转/分屏/文件选择器、会话快照与 WebDAV 服务器兼容仍需设备验收。

## [1.0.0-rc17] - 2026-11-27

- 网页视频：接入 HTML5 网页全屏视图，支持返回键退出、页面切换和销毁收尾，退出后恢复浏览界面与原系统栏状态。
- 媒体收藏：重复收藏可补齐旧记录缺失的来源页、媒体类型与 MIME；保留已有标题、收藏时间及排序，提示区分新增、补全和已存在。备份恢复也可补齐同 URL 的缺失信息；撤销删除遇到重新收藏时不再生成重复记录。
- 播放详情：从收藏下载时使用已保存的 MIME 类型；私密媒体回来源页时继续使用无痕标签。收藏列表返回时刷新并在视图销毁时解绑列表。
- 来源页只接受有效 HTTP(S)，持久化时继续剔除账户、查询参数和片段；不保存 Cookie 或认证请求头。

本轮本地轻量回归：web 119（原 112 + 全屏 7）、app 129（原 124 + 收藏 5）项通过，均无失败；详细边界见 [`docs/audit/rc17-improvements.md`](docs/audit/rc17-improvements.md)。完整 Android 编译、六模块 lint、R8 与签名发布以同一提交的 `v1.0.0-rc17` Actions 结果为准；网页全屏、上传选择器、旋转和真实媒体交互仍需设备验收。

## [1.0.0-rc16] - 2026-11-27

### 全量复查（资源嗅探 / DoH / 浏览与 UI / 下载播放 / 数据与高级功能）

- 资源嗅探：嗅探结果改为按「标签 + 页面」归属，修掉同一媒体地址在多标签、多页面之间互相覆盖，以及嗅探面板在无结果时显示别的页结果的问题；面板行改为独立「下载」按钮（原先尾部写着「下载」但点击会播放）；识别 `m4a/mp3/aac/ogg/opus/flac/wav` 为音频，只嗅探 GET 请求，并剔除 `Range`、校验类与传输类请求头，不再把已消费的范围头带给下载器。
- 资源嗅探：新增按标签的便捷回调，渲染器销毁或渲染进程退出时清理该标签的结果；设置项「过滤小于 256 KB 的媒体」从未生效（从未写入内容长度），已移除并在页脚说明真实的识别范围（扩展名可见的请求，不含 `blob:`、DRM 与无扩展名地址）。
- DoH：设置应用改为串行读取最新值，关闭不再晚于后续开启执行；Cloudflare 预设不再落进无 bootstrap 的自定义池；切换网络时丢弃旧网络竞速结果并补跑；状态行在异步挂载后刷新，通道状态显示实际挂载与回退原因。
- 浏览与界面：系统恢复 Fragment 前先初始化标签会话；启动占位空白页不再覆盖可手动恢复的上次会话；恢复标签不再复用进程内已退役的 ID。浏览页已打开时，连续外链与菜单新建复用返回栈里的浏览页，不再层层叠 Fragment。地址建议在清空/失焦时收起，显式点「搜索」不再被当作直接导航；页内查找接上匹配计数与无结果提示。底栏 TalkBack 播报实际的返回/刷新动作与标签数量。
- 下载与播放：嗅探到的 HLS 地址在无扩展名时按响应 MIME 判定为 HLS；入队成功提示等到队列真正接收后再显示，失败给出原因。播放器对无法判定为点播的流不再写入续播进度。
- 备份：WebDAV 可直接测试连接并从服务器恢复最近一份备份；密码输入改为密码框，且新密码只在加密成功后才保存（不再回退明文）；更换服务器/账号时在同一次设置事务里清除本机密码，避免继续用错误凭据去 PUT。恢复后的「重启应用」改为重建界面，不再靠定时自杀进程。
- 广告拦截：面板不再在没有订阅时伪造默认订阅列表，模块未就绪时明确提示且不假装成功；每条订阅显示最近一次拉取失败原因；补上「元素隐藏规则」开关（原先只能改设置值，界面上没有入口）。
- UserScript：`@run-at document-body` 与 `document-end` 走同一注入阶段（此前这类脚本永远不会执行）；没有 host 的页面（`data:`/`about:`/`blob:`）不再注入；编辑器里粘贴带 `==UserScript==` 头的完整脚本时，名称/匹配/调度/授权以头部为准，不再被占位元数据覆盖。
- UserScript：GM_* 未接入原生桥时的行为改为如实降级（`GM_getValue` 返回 `undefined` 而不是调用方默认值，写操作在控制台告警且不假装保存），界面与页脚同步说明哪些 API 可用。
- AI：供应商列表增加启用/禁用开关（禁用保留 Key 与配置，不再只能删除）；补上「划词翻译」入口（长按底栏标题）与其开关。
- 日志：接上 core 到应用内日志的桥，拦截/脚本/备份/网络模块的失败现在会出现在「网络日志」页；入口文案改为与实际记录范围一致。

### 2026-11-27 审计修复

- 隐私与地址：长按和地址建议派生标签继承来源无痕属性；完整网址保留合法尾标点，聊天文本提链另做外部标点清理。下载列表在视图销毁时解绑列表与 adapter。
- 网页上传：接入系统文件选择器，支持单选、多选、取消和销毁回调；选择器单飞管理，旧页面的结果不交给新页面，并过滤无效 URI 与应用自有 FileProvider URI。
- 浏览连接：HTTP 403/429 等响应保留服务器正文；隧道使用双向共同活动判定空闲，持续上传不再因下行暂时无数据被关闭；总连接期限内尝试全部候选 IP，并为后续地址预留重试时间。
- 下载：普通网页下载补上目标 URL 的 WebView Cookie；内置 HTTP 链路在初始跨域及后续跨域重定向时剥离敏感头。HLS 初始化片段保存其声明时独立的密钥/IV；成功成品与 COMPLETED 状态落盘后再清任务分片缓存。
- 下载与播放：当前不能完整处理的外置音轨 HLS 明确拒绝，不再把只有视频的文件标记为成功；本版尚未新增外置音轨合并支持。播放结束后按播放会回到起点。
- 收藏：保存来源页与非敏感媒体类型信息，提供回到来源页重新嗅探的操作；Cookie、Authorization 等认证头不持久化到收藏。
- 备份：新增系统文档 ZIP 导入与导出；导出始终生成本地 ZIP，不受 WebDAV 目标影响。操作取消后释放忙碌状态，恢复等待书签/历史/收藏实际 JSON 写入回执，自动备份时间统一读取流水线状态。保留旧 WebDAV 明文密码的加密迁移路径。
- 脚本与规则：订阅索引读取失败不再初始化覆盖；脚本正文/索引写入失败回滚，界面捕获错误并保留输入；仓库未就绪时拒绝假保存。广告订阅更新区分成功、部分失败和全失败，下载失败继续保留旧规则。

本轮本地轻量回归：core/AI 135、web 112、app 124、download+player 134，均无失败；download/player 含真实 Media3 类型检查，备份补充定向测试 19 项通过。完整 Android 编译、六模块 lint、R8 与签名发布以同一提交的 `v1.0.0-rc16` Actions 结果为准；真实设备行为仍需验收。修复对照与设备边界见 [`docs/audit/2026-11-27-rc16-fixes.md`](docs/audit/2026-11-27-rc16-fixes.md)。

## [1.0.0-rc15] - 2026-11-23

- CI：恢复 app lint 的发布阻断。新版 AndroidX Fragment 的递归深度限制仍不足以避免超时，因此仅在 app 中停用同一检测器的三条生命周期规则；其余 lint 错误与超时仍会阻止发布。
- AI：修复流式正文刚收到即断流时的重试竞态，保留已收到内容并报错，不重新发送请求；正文开始前仍允许对可重试错误进行有限重试。

## [1.0.0-rc14] - 2026-11-21

### 全量审计与改进

- 下载：修复系统任务“只删记录”仍删成品、恢复/重试未调度、暂停/删除被迟到回调覆盖；队列写失败保留旧文件并明确报错。分块校验 Content-Range 和实际长度，HLS 支持字节范围并隔离续传缓存，合并只在成功后发布且不覆盖已有文件。
- 播放：修复后台返回的会话进度、私密播放/不记忆进度、倍速/暂停状态和非法启动崩溃；HLS/DASH 的类型不再被服务器的通用 MIME 覆盖；修正 remux 样本 offset，关闭封装失败不再报成功。
- 浏览器：新增按标签独立的有界渲染缓存；修复宿主回调被创建参数捕获、无痕标签复用普通渲染器、网页设置对离屏标签不生效、关闭脚本后旧 document-start 注册仍执行；主/兜底渲染器进程退出后提供重试重建路径。
- 标签与地址输入：恢复所选标签，手动恢复时保留当前页并重分配冲突 ID；“不恢复”不再保存会话。多链接按原文顺序打开，不再把 URL 路径/查询的大小写当成重复；修复建议弹层更新时改变上下方向，长按下载预填目标链接。
- DoH：修复 IPv4 ECS 地址族、CNAME 与 A/AAAA 缓存、切网后旧答案回填、过期代理回调、隧道关闭时连接泄漏；统一自定义上游的 IPv6/本地 HTTP 解析。共享会话粘性与应用内默认 HTTP DNS 入口，补齐下载/AI/备份/订阅/脚本的 L1 接线。
- 备份与数据：原子替换保留旧件；ZIP 目录也计入解压限额、缺少脚本正文不覆盖当前脚本；恢复流式读取并报告已完成分段。共享实际订阅/白名单仓库，离线本地自动备份不再要求联网；不导出或恢复设备绑定的 WebDAV 密码。
- 设置与脚本：设置按序保存，恢复等待持久化回执，错误类型回退默认；修复历史负限制和收藏并发快照，编辑脚本/供应商时保留未展示的元数据。普通 UserScript 可用；GM 原生桥未接入的限制在界面和说明中明确显示。
- AI：取消/关闭/替换结果面板会取消任务，并中断正在读取的流式/非流式连接；SSE 区分断流和结束，保留 usage；本机无需鉴权的服务可空密钥，供应商保存失败保留表单并提示。
- 发布前复核：修复 AI 供应商编辑器删除回调的局部变量初始化引用，下载取消会等待响应消费者退出，避免清理/续传与旧写入并发。
- 工程：新增可复现的 Windows 轻量验证入口与覆盖记录；tag 发版须等单测、lint、debug 构建通过，写权限仅给 release job。本版发布以 GitHub Actions 完整检查和签名结果为准，原生设备行为仍需真机验收。

本轮验证与已知限制见 [`docs/audit/2026-11-21-full-audit.md`](docs/audit/2026-11-21-full-audit.md)。

### 浏览器

- **切标签后进设置再返回会跳回原标签**：`BrowserFragment.onViewCreated` 无条件用 Fragment
  参数里的标签 id 覆盖 `boundTabId`。`showTab()` 切到标签 2 之后 View 被销毁重建，返回时
  又回到标签 1；`SurfaceCache` 按 id 取缓存也会 miss，刚做好的「返回不重载」在这条路径上
  等于没生效。现在只在首次创建时取参数，之后保留当前绑定，并写入 `onSaveInstanceState`
  供进程重建时恢复（新增 `BoundTabIdTest` 3 例，全量 288 例 0 失败）。

## [1.0.0-rc13] - 2026-11-07

rc12 之后的一轮全量分诊审计（12 个提交，报告见 `docs/audit/2026-11-07-rc12-audit.md`）。
本地 `testDebugUnitTest` 285 例 0 失败；core / web / player / ai / download 的 lint 全部 success。

### 下载

- **队列不再把正在下的任务改回「排队中」**：`processQueue()` 有两个入口（WorkManager 与界面 kick），
  旧实现把所有 RUNNING 一律改写成 QUEUED，第二次进入时踩的是**本进程正在跑**的那条，
  而 `runOne` 又因 `activeIds` 占用跳过它 —— 记录整个下载期与真实进度脱节。
- 删除记录后迟到的失败不再把任务「复活」（`remove()` 先删记录再取消 Job，阻塞中的请求仍会抛异常）。
- 删除产物移出调用线程：分片目录可能上千个文件，主线程 `deleteRecursively` 就是一次 ANR。
- 「清空已下载」改批量：一次落盘、一次推列表（原来 200 条历史要写 200 次 `queue.json`）。

### 拦截 / DoH

- **建引擎串行化**：刷新有 7 个入口且无互斥，并发时会 `close()` 掉别的协程正在 `check()` 的引擎
  （use-after-close，轻则漏拦、重则崩在 native）。
- 「没有可用规则」的提示不再被拨开关之类的操作抹掉。
- **DoH 隧道多 A 记录重试真正生效**：之前复用同一个 `Socket` 连两次，第二个地址必失败 ——
  「第一条被墙、第二条可用」的场景等于整站打不开。
- 上行转发超时会取消任务，不再挂着往已关闭的流里写。

### 数据与安全

- **GM 存储文件名清洗**：脚本 id 来自页面上的 `.user.js`（外部输入），带 `../` 会把 JSON
  写到 `filesDir` 外面；上一轮只加固了脚本仓库这一条路径。
- 本地备份先写 `.tmp` 再改名：写到一半被杀不会留下截断却出现在备份列表里的 zip。

### AI

- **取消流式回答时真的断连**：之前只是停止读，连接不断、服务端继续生成并按 token 计费。
- SSE `last-event-id` 跨事件保留（为将来的断流续传留锚点）。

### 浏览器

- 主框架 4xx/5xx 走 `onError`：之前 404/502 是「加载完了但一片空白」，没有错误面板也没有重试入口。
- **per-tab surface 池**：进设置再返回不重新加载网页。单槽缓存、`tabId` 不匹配即销毁退回重载，
  不会把 A 标签的页面挂给 B；`onDestroyView` 会先断开宿主回调，避免缓存期间回调打到已销毁的 View。
- 删除 425 行从未接线的第二套浏览器内核（`TabManager` 版），避免后来者照着死代码改。

### 应用层

- `ModuleBackends.kt` 655 行 8 个类型按子系统拆成 9 个文件，调用方零改动。
- 添加下载失败不再静默（日志 + Toast）。
- 脚本列表不再每次渲染把全部脚本体读进内存（`ScriptStore.code(id)` 按需取）；
  保存空正文时保留原文件，删除撤销不会清空脚本。
- AI 供应商列表不再携带明文 key（`ProviderStore.apiKey(id)` 按需取）。
- 底栏四种变体改成槽位表 + 顺序数组（`BottomBarSlots`），带 6 例测试。
- Android 9 及以下的默认浏览器判定改用 `resolveActivity`（之前恒为「未设置」）。
- 播放器回前台不再无条件自动播放（暂停着切出去，回来还是暂停）。

### 工程

- lint 拆成按模块并行的 matrix：core / web / player / ai / download 各自 2–3 分钟出报告，
  app 单独给 180 分钟（AGP 9 的 lint 模型是工程级的，app 仍会分析全部依赖模块）。

## [1.0.0-rc12] - 2026-11-07

rc11 之后的修复轮：重点是「删除/清空会动到文件」「设置改完不生效」两类会伤数据或
让人以为功能坏了的问题。本地验证：`testDebugUnitTest` 267 例（rc11 时 218 例）0 失败、
`:app:assembleDebug` 通过。

### 下载：不再误删文件，删除就是删除

- **清空已下载不再删文件**：`clearFinished()` 之前走 `remove()`（连成品一起删），
  与确认框写的「不删除文件」相反。现在 `remove(id, deleteFile)` 统一由队列处理：
  false 只删记录、保留成品，临时目录总是清理。
- **删除记录真的会消失**：之前 `remove(id, false)` 被映射成 `cancel()`，记录留在列表里
  并显示成「失败」。现在按预期从列表移除。
- **实时速度**：新增 `SpeedMeter`（采样 + 指数平滑 + 7 个单测），
  下载列表/详情不再永远显示 `0 B/s`。
- **进度不再卡在 99%**：UI 推送节流到 200ms（原来每次分片回调都重建整张列表），
  终态仍走 `publish()`；列表/详情改用 `collect`（`sample()` 会丢最后一条）。
- **防盗链与文件名**：网页下载透传 Referer / UA / MIME / 自定义头（含嗅探到的 Cookie），
  解析 `Content-Disposition` 取文件名；`/download?id=1` 这类地址也能拿到正确后缀。
- **不再出现 `video.mp4.mp4`**：文件名已带扩展名时不重复追加，
  「添加下载」里填过后缀的路径之前必踩。
- 新增「优先使用系统下载器」开关：之前 `preferSystemDownloader` 恒为 true，
  普通文件永远交给 DownloadManager，「单任务线程数 / 分块大小」对它们毫无作用；
  关掉后走内置多线程分块引擎。
- **探测真的用 HEAD**：之前为了看响应头发了一次完整 GET。
- 分块下载失败不再留下「看起来已完成」的坏文件：服务器谎报 Range 时每块都写整份数据，
  合并后大小不符、旧代码把坏文件留在目标路径；现在删掉再报错，并新增回归用例。
- 通知按任务分别节流：同时下多个文件时每条通知都会刷新，不再只有一条动。

### 备份恢复：保留时间与顺序

- 历史恢复保留原始 `visitedAt`：之前逐条 `record()` 把时间重置成「现在」，
  恢复后全部堆在今天、日期分组失效。
- 书签/收藏改为批量导入：保留创建时间，顺序不再反转（逐条 `add(0, …)` 会倒序）。
- 脚本恢复不再要求 `==UserScript==` 头：内置编辑器保存的纯 JS 之前会「提示恢复成功、
  实际没导入」；同时保留备份里的 `updatedAt`，按时间合并才有意义。
- 清缓存不再删除 `cache/downloads`（正在下载的分片）与 `cache/backup-work`。

### 设置：改完立即生效

- **DoH**：切换分流模式、保存规则之前只写 DataStore，引擎仍在用旧规则（要重启）；
  现在保存即重建规则表。「导入/导出」从一句 toast 变成真实剪贴板导入导出，
  规则编辑区在页面重建时也不再丢失未保存内容。
- **网页设置**：无图 / 夜间网页 / 字号 / 桌面 UA / JS 只在 `createView` 时应用一次，
  改完返回浏览器虽然 reload 了但仍是旧配置；新增 `BrowserSurface.refreshConfig()`。
- **广告拦截**：「上次更新」不再被拨开关、加白名单刷新成当前时间。
- **自定义搜索模板**：必须包含 `%s`，缺占位符时回退默认引擎，不再拼出废链接。
- **恢复默认设置**：除了 DataStore 复位，还会把广告拦截开关、DoH 引擎、定时备份排程
  一起拉回默认（之前界面显示已恢复，后台模块仍按旧值跑）。
- 「整页双语对照」改名为「整页翻译」：实际实现是把正文翻译到结果面板，
  不再暗示「逐段注入译文」（`BilingualInjector` 仍未接入，已在代码里标注）。

### 浏览器与播放器

- UserScript 的 document-start 脚本改为**导航前**注册：之前永远慢一页，
  点链接进的新页面不执行。
- 地址条/页内查找的可见状态在 View 重建时重置，返回键不会第一次无效。
- 播放器 `onStop` 释放后回前台会按进度重建（之前只剩黑屏）；换片前先保存进度。
- 播放页起播保留嗅探到的 Cookie / Authorization / UA（之前只补了 Referer，受保护的媒体仍会 403）。
- 「用其他播放器打开」补上 `<queries>` 并去掉 `resolveActivity` 门禁：
  Android 11+ 之前会误报「没有可用的外部播放器」。
- 无痕标签不再写浏览历史（之前只有渲染层判断了 incognito，地址栏/书签导航照样落记录）；
  标签列表给无痕标签加「无痕 ·」前缀。
- 无痕标签不再落盘（`BrowserSession.save` 过滤，恢复时也丢弃旧版本存下的无痕条目）。
- 地址栏输入 IP（`192.168.1.1:8080`）或 `localhost:3000` 直接打开，不再被当成搜索词。
- 「纯图标」底栏把标题胶囊收缩成一个搜索图标：之前这一模式完全没有输入网址的入口。
- 二维码分享：地址过长或为空时给出提示，不再显示空白方块。
- 下载「文件管理」：改成「复制目录路径 / 尝试打开系统文件管理器」，不再是一个大概率失败的动作。
- 首页「文件下载」只统计已完成任务。

### 启动与内部

- 启动时等待设置真正加载（`awaitLoaded`）：之前 `Application.onCreate` 读到默认值，
  用户设的「强制夜间」会变回跟随系统、字体缩放不生效、关掉的广告拦截又打开。
- DoH 隧道线程池拆分（处理池 64 + 独立转发池），每条隧道少占一个线程。
- 上游竞速用 CAS 收口，避免并发跑两场。
- 网络回调只在传输类型真的切换时才清缓存/重建隧道（之前信号变化也会触发）。
- **lint 修到 0 error**（`core / download / player / web / ai / app` 六个模块全部跑过）：
  - Android 14+ 前台服务补 `foregroundServiceType="dataSync"`：之前长下载会被系统掐断；
  - TS remux 的 `TsExtractor(MODE_HLS)` 实际传的是 payload flags（模式仍是 SINGLE_PMT），
    改为显式 `(MODE_HLS, 0, searchBytes)`；
  - 通知前检查 `POST_NOTIFICATIONS`，无权限不再抛 SecurityException；
  - player 的 Media3 `@UnstableApi` 用 `@androidx.annotation.OptIn` 标注。
- 新增单测：`SpeedMeterTest`(7)、`FilesNameTest`(6)、`DownloadNamesTest`(8)、
  `MediaProbeTest`(4)、`ChunkPartNameTest`(4)、`ScriptBackupSectionTest`(4)、
  `ScriptStorePathTest`(3)、`SearchEnginesTest`(10)、`BrowserSessionTest`(11)。

## [1.0.0-rc11] - 2026-11-01

这一版把 UI 与操作流程逐屏对照原版 6.82（`_archive/olfact-repack/decode` 的 `res/layout`
与 `WebViewActivity.smali`）重做了一遍，重点修「三个入口都进标签页」「首页统计/最近访问消失」
「切标签把首页和返回栈一起清掉」。

### 底栏：按原版五槽 + 四种布局重做

- 逐项照抄原版 `view_stub_browser_bottom.xml` 的尺寸与间距：栏高 54dp、槽位 36dp、
  图标 26dp、间距 10/15/18/5/5/18/15/10，胶囊 `#F5F5F5`、文字与图标 `#444444`。
- 去掉自造的「选中槽位高亮」：原版 `updateBottomBarColor` 给五个图标统一上色，
  点完刷新/菜单不会让首页图标变灰。
- 补上原版的 4 个底栏变体（`getBottomBarLayoutId` 对应 bottom1..4）：
  **标题胶囊 / 纯图标 / 前进后退 / 标签在左**，设置里即时切换。
- 补上原版「五个槽位都有长按」：胶囊→回到主页/复制链接/分享链接/二维码分享/粘贴前往；
  标签数→新建窗口/清除其它窗口/清除全部窗口；首页→回顶部；刷新→强制重载。
- 长按菜单改成原版 `asAttachList` 形态的锚定白色浮层（新增 `uikit.AnchoredMenu`），
  不再是底部 Sheet。

### 浏览器：恢复原版「无顶栏 + 覆盖条」

- `fragment_browser.xml` 重写：网页铺满，地址条（52dp）与页内查找（48dp）都是贴在
  底栏上方的覆盖条，默认隐藏——原版就是 `search_bg` / `view_stub_main_search`。
- 点底栏胶囊展开地址条并聚焦，候选层向上弹（`UrlSuggestPopup(above = true)`）；
  返回键依次收地址条 → 收页内查找 → 网页后退 → 回首页。
- 顶栏那套「标签数 + 菜单」删掉：原版顶栏不存在，这两个入口在底栏已经有了。
- `BrowserSurface` 新增 `clearHistory()`，切标签时清掉上一个标签的网页历史，
  避免在 A 标签里后退回到 B 标签。

### 标签页：原版覆盖层，切标签不再重建首页

- 布局改成原版 `pop_multi_window_text.xml` 形态：大标题 + 「共 N 个」、单列白卡片
  （站点图标 + 标题 + 关闭）、底部三等宽动作（清空 / 新增 / 完成，均用原版 drawable）。
- 覆盖层不再挂主底栏（原版多窗口自带底部动作），系统返回 = 收起覆盖层。
- **切标签不再 `Nav.root`**：`Nav.switchToTab()` 先 pop 掉覆盖层，底下是浏览器就
  `showTab()` 换绑标签（返回栈、首页、滚动位置全部保留），底下是首页才 push 一层浏览器。
  这是「新建标签再返回，首页 UI 消失」的直接原因。
- 「新建窗口」按原版语义**每次真的新建**（`openBlank(reuseBlank = false)`）；
  只有隐式路径（外部链接、冷启动）才复用空白页，避免叠一串空标签。
- `Nav.root` 改 `commitNow()`、`Nav.pop` 改 `popBackStackImmediate()`：消除「容器空一拍」
  导致的底栏闪 GONE；`setChrome` 在容器真为空时也不再隐藏底栏。

### 首页：统计卡和最近访问不再消失

- 根因仍是「签名是 Fragment 字段，View 重建后签名还在」；现在 `onViewCreated` 重置签名并
  强制构建一次，`refreshHomeData` 额外把「容器为空」当成需要重建。
- 搜索框去掉左侧地球图标（原版是空白框），右侧换原版 `scan_light`；快捷入口「小程序」
  换原版 `icon_app3`；边距恢复 16dp。
- 首页搜索 / 最近访问在**当前标签**里导航；已经在浏览器页时直接换地址，不再叠一层浏览器。

### 下载列表 / 主菜单

- 下载列表补左上返回箭头（原版有），右上 ⋮ 换成原版六项锚定浮层
  （排序方式 / 批量删除 / 文件管理 / 显示时间 / 分类显示 / 更多设置），
  六项全部有实现，不再有占位文案。
- 主菜单固定 15 格、顺序与原版 `view_browser_menu_popup.xml` 一致，
  不再因为「开发者模式 / AI 总结」开关导致九宫格错位；「无痕模式」改 push（返回键可回上一页）。

### 资源与验证

- 新增原版资源（直接取自 decode）：`orig_b_back`(ic_left_circle)、`orig_tab_add`、
  `orig_tab_close`、`orig_tab_done`、`orig_tab_globe`、`orig_home_scan`、`orig_home_miniapp`。
- 新增单测 `BrowserSessionTest`（10 例）锁住标签会话不变式。
- 本地验证：`:app:compileDebugKotlin`、`testDebugUnitTest`（218 例 0 失败）、
  `:app:assembleDebug` 全部通过；四种底栏、地址条上弹候选、覆盖层长按仍需真机复核。

## [1.0.0-rc10] - 2026-11-01

UI 精细化：首页统计卡重排、搜索框/卡片层级、底栏图标统一。

### 首页

- 统计卡从 4 行列表改为 2×2 数字网格，与右侧风景图等高（112dp）。
- 首次进入立即填充统计/最近访问（`onViewCreated` + `onResume` 双保险）。
- 语录卡收紧 padding/字号，作者改为次要色。
- 快捷入口、插画、搜索框保持原版比例。

### 设置

- 搜索框改白底 + 搜索图标 + 22dp 圆角，与卡片间距 12dp。
- 分组卡片加 1dp 阴影，白卡片在浅灰页面上更有层次。

### 底栏 / 通用

- 地址栏/搜索框边框 1.5dp→1dp、圆角 16→22dp。
- 底栏胶囊改用 soft 底色，日间/夜间都更柔和。
- 标签图标从位图换成矢量 `ic_tabs`，避免缩放模糊。
- 标签计数框改用 1dp 次要色描边。

## [1.0.0-rc9] - 2026-11-01

这一版专门清「重复叠层 / 重复重建 / 破坏输入」类问题。

### 导航不再叠层

- 新增 `Nav.toggle` / `Nav.popIfPreviousIs`：同一入口点一下进入、再点退出。
- 底栏：标签 / 胶囊 / 刷新（非浏览器页）/ 菜单全部 toggle；已在首页时回顶部。
- 主菜单：书签 / 历史 / 下载 / 插件 / 工具箱 / 日志 / UA / 网站配置 / 设置全部 toggle。
- 浏览器顶栏的标签数、菜单按钮同样 toggle。
- 标签页点当前标签：从浏览器进来直接 pop 回浏览器（保留滚动/表单），不再重建。
- 标签切换 / 无痕 / 新建标签走 root，不再往返回栈叠浏览器。
- 首页地址栏复用当前标签；收藏 → 播放 → 「我的收藏」pop 回收藏。

### 标签页 UI

- 两列小卡片改为单列列表：选中指示条 + 标题/URL + 40dp 关闭按钮。
- 当前项浅色圆角背景 + 绿色加粗标题。
- 关闭全部移到 header（带确认），底部新增 48dp「+ 新建标签页」。
- 底栏高度 52dp、图标 28dp、计数框 24dp、胶囊 15sp。

### 不再重复构建

- 下载详情订阅 changes（500ms 采样），进度/状态实时刷新。
- 首页统计 / 最近访问按数据签名重建，不再每次 onResume 全量 removeAllViews。
- 设置搜索 150ms 防抖；日志页 200ms 合并重绘、最多 200 条。
- 日志时间格式化共享 formatter。

### 弹层与生命周期

- 主菜单 / 嗅探 / 添加下载 / 长按浮层 / 下载菜单重复触发先收起旧的。
- Activity 销毁时清理静态弹层引用，避免持有已销毁的 Activity。
- AiSheet 单实例；ScanActivity 改 singleTop。
- 页面标题更新不再覆盖用户正在输入的地址栏文本。

### 修复

- 标签页增删后底栏标签数角标同步。

## [1.0.0-rc8] - 2026-11-01

rc7 之后的收尾：设置搜索更完整、下载详情更好用、危险操作都加了确认。

### 设置

- 设置搜索会索引子页里的具体设置项，命中时在入口下显示「包含：xxx」；
  关键词覆盖广告拦截、DoH、脚本、AI、备份、关于等没有声明式 Spec 的页面。
- 恢复默认设置后：夜间模式回到「跟随系统」，已打开网页下次回前台自动刷新。
- 开启「退出时清除数据」时提示影响范围。

### 下载

- 详情页 URL / 文件路径最多两行、中间省略，点击即可复制。
- 列表「清空」前二次确认，避免误删进行中的任务。
- 「排序方式 / 显示时间」记在本地，下次进页面不再重置。
- 前台服务通知点击可回到应用；已完成任务的主按钮直接打开文件。

### 隐私

- 清除 Cookie 前二次确认（会导致所有网站退出登录）。

### 界面

- 历史 / 书签 / 收藏 / 下载空态使用各自图标；收藏空态补「去嗅探」。
- 首页统计卡新增「媒体收藏」入口。
- 长按浮层菜单项之间补 1dp 分隔线。

## [1.0.0-rc7] - 2026-11-01

这一版重点不是加功能，而是把「设置改了不生效 / 点了没反应 / 长列表卡」这三类问题清掉。

### 交互可信度

- **删除 19 个无实现开关**（返回不重载、侧滑返回、双击缩放、DNT、语言、日志级别等），
  接上 6 个真实逻辑（护眼、允许打开应用、画中画、默认倍速、小媒体过滤、第三方 Cookie）。
- **下载设置合一**：设置页与队列共用一份 DataStore，不再出现「关掉仅 Wi-Fi 仍在限制」；
  下载通知开关、线程数、并发数真正生效。
- **即时生效**：夜间模式、字体缩放、底栏样式、护眼模式改完不用重启；
  网页字号/无图/夜间网页/UA/JS 改完，浏览器回到前台自动刷新。
- **清除缓存 / 清除 Cookie** 接 `PrivacyCleaner`，回显真实释放体积。
- 自定义 UA 真正保存并生效；历史限制调小立即裁剪；新增「恢复默认设置」与设置搜索。

### 断头路

- 网页加载失败显示错误页（错误码 + 重试 + 复制网址），不再白屏。
- AI 未配置时对话框直达供应商页；AI 总结/翻译开关控制入口显示。
- 广告规则更新回显结果；脚本支持从 `.user.js` 直链安装；脚本/供应商/订阅可删除。
- 备份恢复后提供「立即重启应用」；下载通知点击进详情。
- 书签/历史/收藏删除可撤销；加书签前判重。
- 播放页不再进入即拉起播放器，隐藏不可用的进度条/全屏/PiP 按钮。
- 已下载文件可打开（FileProvider）。
- 主菜单「工具箱」落地：扫一扫、二维码分享、网络日志。
- 长按菜单改为锚定手指位置的浮层；添加下载改为居中对话框（网址/文件名/后缀）。

### 性能

- 历史 / 书签 / 下载三张列表换 `RecyclerView`，1000 条不再一次性建 6000 个 View。
- 历史/书签落盘改后台 + debounce，`onPause` 补写；下载列表进度 250ms 采样。
- 本地备份改流式写 zip；M3U8 分片流式解密；扫码降到 720p 并复用缓冲。
- 隧道固定 32 线程；DoH 停止放 IO；日志加锁；正则预编译。

### 数据与界面

- **修复收藏重启丢失**：`FavoriteStore.init` 之前从未调用；收藏纳入备份（格式 v2，兼容 v1）。
- 色板单一来源（app 颜色指向 core `uikit_*`），对比度达 WCAG AA。
- 首页插画/快捷图标尺寸对齐原版；下载 tab 补绿色下划线；空态统一并居中。
- 资源只保留 `zh`，不再假装支持英文。

## [1.0.0-rc6] - 2026-10-31

设置页图标也换成原版资源，全屏回到主菜单；这轮之后界面图标全部来自安装包。

### 界面

- **设置页 14 个图标全部换成原版**（`orig_s_*`）：滑杆（基本设置）、T恤（外观/手势）、
  下载框、盾牌勾（广告拦截）、播放框（嗅探和播放器）、链条（加密DNS）、地球（网站配置）、
  横屏手机（UA）、云上传（数据备份）、齿轮（更多设置）、信息（关于）；
  脚本管理用原版「插件」拼图，隐私用原版「无痕」图标，AI 供应商保留原版绿色 AI 图标（不做 tint）。
- **全屏回到主菜单**：从 APK 里补出原版四角箭头图标（`orig_s_fullscreen`），
  主菜单 15 格恢复成「…无痕 / AI 总结 / 全屏 / 夜间 / 网站配置」，和原版排布一致；
