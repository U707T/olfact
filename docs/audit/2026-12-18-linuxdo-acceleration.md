# 2026-12-18 · Linux.do 路由加速（参考 CFluxDo）

## 背景与参考

- 参考仓库：[1molchuan/CFluxDo](https://github.com/1molchuan/CFluxDo)（本次核对提交 `e5b8ea9ee43cd64469760fa99b99ed0c4e2f772e`）及其 Rust 子模块 [1molchuan/fluxdo_doh](https://github.com/1molchuan/fluxdo_doh) `cfluxdo` 分支（`e85040f710b381e119162d7e05b16a0257b19632`）。
- 参考实现的关键点：不直接信任 linux.do 的系统 DNS 答案，候选 Cloudflare 边缘来自受控路由表；`linux.do`、`*.linux.do` 与静态资源域共用同一出口边缘和地址族；失败时回落普通线路。CFluxDo 的完整实现还包含 ECH/HPKE、边缘延迟竞速、TLS/HTTP2 指纹模拟与社区优选上报。
- 本轮目标：在 olfact 现有 Kotlin/WebView/OkHttp 栈内做**可维护的路由层重构**，接入 CFluxDo 的公共路由表，让 Linux 相关域名默认走加速链路；不复制 GPL 源码、不引入 Rust/NDK 构建。

## 实现

### 1. 路由表模型与获取

- 新增 `web/.../doh/LinuxDoAcceleration.kt`：
  - `LinuxDoHosts`：默认覆盖 `linux.do`、`*.linux.do`、`ldstatic.com`、`*.ldstatic.com`（`notlinux.do`、`linux.do.evil` 不命中）。
  - `EdgeRouteTable.parse`：解析 `{"generated","serial","ttl","max_stale","routes":[{"name","wildcard","v4","v6","ech","ttl"}]}`；只接受 IP 字面量，忽略非法条目；按「精确路由 > 最长通配」匹配。
  - `EdgeRoute.addresses(preferIpv6)`：只返回一个地址族（优先族为空才用另一族），保持路由表给出的同一候选顺序；所有 Linux 子域拿到同一组 IP，避免 `linux.do` 与 `connect/cdn/ldstatic` 落到不同 Cloudflare 出口或 IPv4/IPv6 出口。
  - `CfluxRouteClient`：HTTPS `GET https://edge.1molchuan.top/v1/routes`，bootstrap 列表固定为 CFluxDo 公共加速节点（`156.239.232.8` / `156.239.232.72` / `203.168.131.145` / `103.199.103.204`）；响应上限 256 KB、3 秒超时、校验 JSON；bootstrap 只用于路由表域名，不查询 `linux.do` 的明文 DNS。
  - `LinuxDoAccelerator`：启动/切网/手动「重新竞速」拉表；首次查询最多等 1.5 秒；TTL 内直接使用，过期在 `max_stale` 内仍可用并触发后台刷新；拉取失败保留旧表并记录错误；网络失败或关闭开关时回落原有分流。
- `DohConfig` 新增 `linuxAcceleration`（引擎默认 `false`，避免未配置的调用者/单测发外网）、`linuxRouteUrl`、`linuxRouteBootstrapIps`、`linuxRouteSeedJson`、`linuxRouteWaitMs`。
- `DohManagerImpl` 在每次 `start` 创建/启动加速器，`stop` 取消，`onNetworkChanged` 与 `rerace` 强制刷新；`RoutingDns` 新增可选加速器，在普通规则之前返回 Linux 路由结果，失败/未命中继续原 DoH/系统 DNS 逻辑。

### 2. 默认分流与用户控制

- `DohAdapter` 把设置 `K.DOH_LINUX_ACCEL`（默认 **true**）传给 web 配置；开启全局 DoH 后，Linux 域名默认使用路由加速，即使当前是「仅指定域名」模式（只要未被明确排除）。
- 「仅排除」模式下，用户通过长按「本站直连」等给 `linux.do` 写的排除规则优先：`linuxAccelerationAllowed` 会让加速层退出，改回普通系统 DNS；其它模式下 Linux 默认例外仍在，不显示误导性的单站直连开关。
- `DohAdapter.shouldUseDoh`、`pageUsesDoh`、地址栏说明与 `DohManagerImpl.explain` 已识别路由加速状态（显示「CFluxDo 路由加速（Linux.do）」）。
- 设置页「加密 DNS」新增：
  - 「Linux.do 加速」开关（默认开启）；
  - 「Linux.do 线路」状态行（路由表条数、IPv4/IPv6 优先、旧表/失败信息）；
  - 底部边界说明：使用第三方公共路由表，不执行 ECH，明文 SNI 仍可能受网络环境影响；关闭全局 DoH 时不会启动加速。
- `DnsRules.BUILTIN` 增加 `+.linux.do`、`+.ldstatic.com`，普通智能分流下 Linux 域名也不会误走系统 DNS。

## 与 CFluxDo 的差异（当前边界）

| CFluxDo | olfact 本轮 |
|---|---|
| 本地并发对候选做 ECH 握手 + `/cdn-cgi/trace` 验证 `h=linux.do`，选最低延迟赢家 | 直接使用 CFluxDo 公共路由表给出的 Cloudflare 边缘候选，按同一主域同一候选顺序连接；不做本地 ECH/延迟竞速 |
| Rust/BoringSSL 实现 ECH/HPKE、TLS/HTTP2 指纹模拟 | Kotlin/OkHttp/WebView 原生栈，不实现 ECH/HPKE 或指纹模拟；路由表里的 `ech` 字段被解析但当前不用于 TLS |
| 本地进程级网关、可配置自定义节点/atlas/社区上报 | 复用 olfact 现有 L1 `RoutingDns` + L2 `TunnelProxy`；不新增自定义节点/上报 |
| 路由表可持久化为种子、跨进程回灌 | 本次仅运行时获取；首次/切网会重新拉取，表不可用时回落普通 DoH/系统 DNS |
| 复杂地址族自动竞速、赢家失败解除与重测 | 固定配置的 IPv4/IPv6 优先族，整组候选按顺序尝试；不做独立赢家健康状态机 |

**重要**：不实现 ECH 意味着在明文 SNI 被 RST 的网络环境中，仅靠 Cloudflare IP 路由仍可能无法完成 TLS；本轮解决的是 DNS 污染、候选路由/同出口一致性，不等价于 CFluxDo 的完整抗 SNI 链路。该限制已写入设置页和 README。

## 验证

- `pwsh -NoProfile -File web/tools/test-web.ps1`：**OK (148 tests)**；新增 `EdgeRoutesTest`（路由匹配、地址族/顺序、TTL/stale、坏 JSON、HTTP 拉表、默认规则/排除优先级）与 `LinuxDoAcceleratorTest`（拉取、失败、关闭）；`RoutingDnsTest` 新增加速层只接管 Linux host 的用例。
- `pwsh -NoProfile -File app/tools/test-app-data.ps1`：**OK (165 tests)**（轻量环境默认关闭 Linux 加速，避免测试访问外网；`DohAdapterIntegrationTest` 覆盖开关进入 manager 配置，设置页 UI 为静态复核，未在此入口编译 Android UI）。
- 真实网络冒烟：用编译后的 `CfluxRouteClient` 拉取 `https://edge.1molchuan.top/v1/routes` 成功（当次返回 9 条路由、fresh=true），`linux.do` / `connect.linux.do` / `cdn.ldstatic.com` 均得到同一组候选，`example.com` 不命中。
- `git diff --check` 需在最终收尾时复核。
- 未执行 Android Gradle 构建/lint/真机（本机无 Android SDK/adb）。真机需复核：设置页显示、Linux.do 在 DoH + L2 下的实际握手/登录态保持、切网后路由刷新、仅排除模式的「本站直连」是否真正回系统 DNS、强制关闭开关是否完全退出。
