# 2026-12-24 · rc41：隧道稳定性与 Linux.do 加速范围（只保 linux.do）

## 现象

日常浏览（DoH 开启）频繁出现 `net::ERR_TUNNEL_CONNECTION_FAILED (-11)`：页面、图片、
接口一起失败，重试有时能好；切 Wi-Fi/移动网络、改规则、切上游后更容易出现。

## 定位

`ERR_TUNNEL_CONNECTION_FAILED` 表示 WebView 发出的代理 CONNECT 没拿到 200。本项目的
CONNECT 由本地 `TunnelProxy` 处理，能产生它的路径只有三类：

1. **代理指向已关闭的监听**：`DohManagerImpl.rebuildTunnel()` 每次都是
   `bridge.detach() → tunnel.stop() → bind(0)`（随机端口）。切网、看门狗、改配置都会走这里；
   `ProxyController` 的 `clearProxyOverride`/`setProxyOverride` 都是异步的，重组期间导航正好落在
   「旧端口已关、新端口未挂」的窗口里，每次都是隧道错误。切网信号（尤其 Wi-Fi/蜂窝抖动）把
   这个窗口反复放大。
2. **CONNECT 回非 200**：端口不在白名单（403，例如 Cloudflare 的 2053/2083）、
   解析/连接上游失败（502）。DoH 偶尔给出被污染/黑洞的答案时，所有候选都会失败。
3. **原生 Linux.do 代理未就绪仍被委派**：冷启动竞速（1–4 s）期间把 CONNECT 交给它只能 502；
   回落普通隧道后又要重新经历被拦的明文 SNI。

## 修复

- **就地换路由，不再停监听**（`TunnelProxy.updateRoutes`）：切网/改规则只替换解析与委派函数，
  端口与已建连接都不动；确需重建时沿用 `lastTunnelPort`，避免端口漂移。看门狗只在监听真的
  死亡时走完整重建。
- **隧道侧兜底解析**：主解析候选全部失败后，用系统 DNS 再试一次（半个连接预算），
  不让一次污染答案把整条 CONNECT 判成 502。
- **补 Cloudflare 备用 HTTPS 端口**（2052/2053/2082/2083/2086/2087/2095/2096）。
- **Linux.do 加速范围收紧到 `linux.do` 及子域**：`mitm_hosts=["linux.do"]`、
  `shouldDelegate` 只认该域；`ldstatic.com` 与 `challenges.cloudflare.com` 回到普通 DoH 分流
  与透明隧道。UI 恢复「Linux.do 加速」开关（默认开）与原生线路状态行。
- **不恢复共享 CA**：rc40 移除的 `certs/*` 与 `proxy_ca.der` 不再回到仓库；原生代理由
  `CertManager::new` 每次进程启动现场生成 CA，私钥只在本进程内存。新增
  `doh_proxy_mitm_leaf_pem` → `nativeLeaf` JNI，WebView 的 `onReceivedSslError` 只在
  「错误类型=SSL_UNTRUSTED、host 在范围内、发行者 CN=DOH Proxy CA、主体 CN=host、
  原生代理确实为该 host 签发过叶子证书」时 `proceed()`，其余一律 `cancel()`。
  `network_security_config.xml` 仍只信任系统根证书。
- **就绪才委派**：`linuxNativeReady` 由 `selectStatus()` 解析（`phase=ready` 且有赢家），
  冷启动/切网重测期间保持透明隧道；后台每约 3 秒刷新一次，竞速完成后自动接管，无需重进设置页。
- 委派前在隧道工作线程预热叶证书（`leafFor`），WebView 的证书回调只做内存查找。

## 验证

- 真实 Android 环境（本机 JDK 21 + Android SDK 37 + Gradle 离线）：
  - `:web:testDebugUnitTest :app:testDebugUnitTest`：**BUILD SUCCESSFUL**
    （web 237 用例 / 2 跳过 / 0 失败；app 504 用例 / 0 失败）。
  - `:web:lintDebug`、`:app:lintDebug`：**0 error**（web 30 / app 460 warning，均为既有项）。
  - `:web:compileDebugKotlin :app:compileDebugKotlin`：通过。
- 轻量 JVM 回归：`web/tools/test-web.ps1` **OK (261)**、`core/tools/test-core-ai.ps1`
  **OK (375)**、`app/tools/test-app-data.ps1` **OK (336)**。
- 新增/更新用例：`LinuxDoHosts` 只匹配 linux.do 子域（含 `.linux.do`、`a..linux.do` 反例）、
  原生配置的 `mitm_hosts`/`extra_covered_hosts`、委派范围；隧道就地换路由后端口不变、
  主解析失败走兜底解析、2053 不再 403；适配层默认开启并跟随开关。
- 未在本机覆盖：Rust 双 ABI 构建与 JNI 符号（CI `native-doh-proxy`，已把 `nativeLeaf` 加入
  `llvm-nm` 与 DEX 断言）、真实 ECH/指纹握手与证书放行（需真机：`ech_accepted` 增长、
  设置页显示已就绪、linux.do 可登录）。

## 边界

- 加速只覆盖 `linux.do`；静态资源域与 Cloudflare 挑战域不走这条链路，被 SNI 阻断的网络里
  这些子资源/验证框可能仍失败。Linux.do 的人机验证需要用户自行完成。
- 本地 CA 只在进程内存在，代理重启后证书会换，WebView 的放行判定也随之更新（旧证书不再匹配）。
- 隧道仍是 TCP 代理，HTTP/3 不经此处；自检失败时整层 L2 不挂载，页面回退直连。
