# 2026-12-23 · rc40 全量审计修复

基线：`5388a23`（rc39 之后未发布改动）。本轮按 18 条功能链并行只读审计六个模块
（app / core / web / player / download / ai）与构建配置，修复后统一回归。

## 修复范围

- **安全**：移除随仓库/APK 分发的共享代理 CA 私钥与 `proxy_ca.der`，网络安全配置只信任系统根；
  Linux.do 原生 TLS 加速停用（不再启动本地 TLS 终结代理）。
- **GM 桥**：document-start 锁定原生桥与回包入口，避免页面脚本替换 `__olfactGmBridge` /
  `__olfactGmResolve` 窃取 capability 或 `GM_xhr` 回包。
- **下载/HLS**：系统下载器产物转存与 APK 清理；手动规则 `**` 通配；广告区间结束时间缺失时
  不吞后续分片；未合并本地列表保留初始化段、真实时长与分片目录；删除时只清理本任务生成的
  分片文件，不递归误删同名目录。
- **播放**：片头按钮边界、倍速文案、换集倍速、单条循环、投屏前暂停本地播放。
- **页面/导航/设置**：叠层返回后的浏览器刷新、护眼按新地址计算、intent 去重纳入 extra、
  下载/文件管理返回层级、首页恢复布局、设置值回显、历史导入计数、书签同 URL 判重、
  壁纸导入后台化、SSDP 描述长度上限、设置搜索定位。
- **广告拦截/DoH**：启用未下载订阅补拉、失败原因可见、ABP 首字符规则、DoH 负缓存与
  仅排除模式粘性、总开关关闭时不联网更新。
- **构建/文档**：应用内更新日志由 Gradle 生成；web lint 恢复 error 拦截；补充安装包与
  TTS 查询声明；同步 README/CHANGELOG。

## 本地验证

- `./gradlew --offline :app:assembleDebug testDebugUnitTest lintDebug`：**BUILD SUCCESSFUL**
- 单测：app 504 / core 301 / web 235（2 跳过）/ player 88 / download 157 / ai 79，0 失败 0 错误。
- Debug APK：arm64-v8a 16,513,101 字节；armeabi-v7a 16,511,671 字节。
- 轻量脚本：`test-core-ai`、`test-web`、`test-app-data`、`test-ui-pure`、`test-download-player`
  在中间阶段均通过（最终以 Gradle 六模块单测为准）。

## 未在本机覆盖

- 真机交互：WebView 实际渲染、系统安装器、投屏、PiP、通知、SAF 转存与原生 DoH 库的
  设备行为需在真机/CI 验证；本机仅完成 JVM 单测、Lint 与 Debug 构建。
- Release 签名、R8 与双 ABI APK 由 tag CI 生成，结果以对应 GitHub Actions run 为准。
