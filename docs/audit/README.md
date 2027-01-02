# 审计与修复文档

最新改动：[`2027-01-02-rc50.md`](2027-01-02-rc50.md) —— rc50：主菜单底部电源/背景模糊图标由 32dp 收到 24dp，
热区仍 44dp；新增尺寸回归断言。

上一轮：[`2027-01-02-rc49.md`](2027-01-02-rc49.md) —— rc49：首页 5 列/药丸搜索/夜间修复/单行编辑条、
标签抽屉自适应、主菜单图标化、顶栏左右滑动切标签，以及历史/浏览请求/导航热路径优化与回归。

上一轮：[`2026-12-27-rc43.md`](2026-12-27-rc43.md) —— rc43：HLS 外置音轨合并 / DASH 下载 /
AI 供应商模型列表与连通性测试 / 长文摘要回灌上下文 / GM_download 补全与 GM 值备份 /
多窗口标签搜索与最近关闭 / 站点自定义 CSS。

上一轮：[`2026-12-25-rc42-fixes.md`](2026-12-25-rc42-fixes.md) —— rc42：六模块全量审计修复
（备份/恢复互斥与设备键、系统下载完成收尾、GM 桥、规则写盘、隐私脚本、DoH 统计、JS 超时与 AI 并发）。

上一轮：[`2026-12-24-tunnel-stability-linuxdo.md`](2026-12-24-tunnel-stability-linuxdo.md) —— rc41：
隧道不再因切网反复重建（就地换路由、端口不变、DoH 失败兜底）、Cloudflare 备用端口，
以及只覆盖 `linux.do` 子域的加速链路（每次进程现场生成 CA + 逐主机放行叶子证书）。

上一轮：[`2026-12-23-rc40-full-audit.md`](2026-12-23-rc40-full-audit.md) —— rc40：六模块全量审计修复
（共享 CA 移除、GM 桥、下载/HLS、播放、导航、设置、DoH/广告拦截）。

上一轮：[`2026-12-22-rc38-ui-fixes.md`](2026-12-22-rc38-ui-fixes.md) —— rc38：三轮审计修复
（11 条 UI/操作逻辑缺陷、多窗口交互重做、并发与数据链路修复）+ 一轮 UI/UX 全量复核
（返回栈、转场、热区、信息可读性），并把本地四组轻量回归修到全绿。

上一轮：[`2026-12-21-full-parity/README.md`](2026-12-21-full-parity/README.md) —— rc36 全量审计与
真机 UI 复核：114 页面/107 设置项/78 屏原版取证，P0 安全（代理 CA 信任范围）、无痕 Cookie
数据丢失、备份缺四类数据，以及站点配置/新窗口/首页五入口编辑态等 P1 修复。

上一轮：[`2026-12-18-followup-small-fixes.md`](2026-12-18-followup-small-fixes.md) —— rc24 之后的
日常小问题修复：失败导航不写历史、暂停撤常驻通知、DoH L2 看门狗真正按 10 秒重试、AI 当前
供应商与生效项一致、备份恢复后的重载提示跨页面保留。

上一轮：[`2026-12-18-rc24-everyday-fixes.md`](2026-12-18-rc24-everyday-fixes.md) —— 日常使用修复：
DoH 慢加载与回退、对话框输入法、历史可见删除、下载通知与失效入口清理。

更早：[`2026-12-18-linuxdo-acceleration.md`](2026-12-18-linuxdo-acceleration.md) —— 参考 CFluxDo
的路由表 + 原生 ECH 加速演进记录（rc23 起范围后来在 rc40/rc41 两次收紧）。

同轮功能链审查：[`2026-12-18-userscript-browser-audit.md`](2026-12-18-userscript-browser-audit.md)
—— rc21 基线的主要功能链分诊与多子智能体定向修复：GM 原生桥接线与 UserScript 兼容、
浏览器 URL/缓存切换、备份恢复、DoH、下载/播放/AI 与轻量测试基础设施。

上一轮修复记录：[`2026-11-28-browser-shell-fixes.md`](2026-11-28-browser-shell-fixes.md) —— rc17 之后的定向审计：
网页全屏的暂停/恢复与离开页面收尾、标签会话快照、撤销删除的插回位置、WebDAV 备份的
临时名 + MOVE。

上一轮改进记录：[`rc17-improvements.md`](rc17-improvements.md) —— 网页视频全屏、收藏信息补全与验证边界。

上一轮修复记录：[`2026-11-27-rc16-fixes.md`](2026-11-27-rc16-fixes.md) —— rc15 基线审计确认问题的 rc16 修复对照、集成验证和发布边界。

上一轮汇总：[`2026-11-21-full-audit.md`](2026-11-21-full-audit.md) —— `7796c71` 基线六模块源码审计、
本轮已修复问题、功能优化、可复现轻量测试与未完成的平台验证。

历史全量审计：[`2026-11-07-rc12-audit.md`](2026-11-07-rc12-audit.md)，作为 rc12/rc13 的修复背景保留。

上一轮：[`2026-11-05-post-rc11-fixes.md`](2026-11-05-post-rc11-fixes.md)（rc11 之后的修复轮：
下载删文件 / 备份顺序 / 设置不生效 / 启动默认值，含真机复核清单）。

再往前：[`2026-11-01-rc11-status.md`](2026-11-01-rc11-status.md)（rc11 的逐屏对齐记录，保留作对照）。

`archive/` 是历史证据（rc4 / rc6 / rc8 基线），不再更新：

| 文件 | 基线 |
|---|---|
| `archive/2026-10-30-merge-audit.md` | 四分支首次合并 |
| `archive/2026-10-31-full-audit.md` | rc4 全功能 |
| `archive/2026-10-31-runtime-audit.md` | rc6 性能/线程/进程 |
| `archive/2026-10-31-ui-audit.md` | rc6 UI/观感 |
| `archive/2026-11-01-ux-audit.md` | rc6 操作逻辑 |
| `archive/2026-11-01-fix-round1.md` | 第一批修复 |
| `2026-11-01-rc8-status.md` | rc8 状态（保留作历史对照） |
