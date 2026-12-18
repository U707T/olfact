# 2026-12-18 · Linux.do 原生 ECH / 浏览器指纹加速（rc23）

## 结论与起因

rc22 的 `LinuxDoAcceleration.kt` 只用公共路由表改 DNS 候选，再走明文 SNI 的普通隧道。实际在 SNI
被拦的网络里，即使拿到正确 Cloudflare IP 也无法建立 TLS；用户实测无法访问。本版将实际生效路径
替换成 CFluxDo 的完整原生连接层，而不是继续在路由表上打补丁。

参考版本：

- CFluxDo：`e5b8ea9ee43cd64469760fa99b99ed0c4e2f772e`；其 `core/doh_proxy` 子模块实际提交为
  fluxdo_doh `f584d0e4ac06d82d6927f81e0460bc9481f4dc7d`（我们固定并 vendoring 源码的版本）。
- 许可证：`native/doh-proxy/LICENSE` 保留 CFluxDo 根 GPL-3.0；`OLFACT_CHANGES.md` 记录固定提交、
  最小改动与边界。没有复制 GPL 之外的未授权代码。

## 实现（最小接入面）

1. **Rust 原生库** `native/doh-proxy/`：完整 vendoring fluxdo_doh `src/`、`presets/`、`vendor/h2`、
   `Cargo.toml/Cargo.lock`、构建脚本；上游连接逻辑不改。
   - `ech = rustls/aws_lc_rs + aws-lc-rs`：解析 ECHConfigList，按 ECH/HPKE 生成真实加密握手；
     `server_name` 的 SNI 不再明文，失败时处理 retry_configs。
   - `browser-tls = rama-tls-boring + rama-tls/net/core`：BoringSSL 回放浏览器 ClientHello
     （套件、扩展、GREASE、ALPS）；连接前窥探本机 WebView 的真实握手存为模板，冷启动按 UA
     选 Android Chrome/WebView 预置；HTTP/2 的 SETTINGS/窗口/优先级/头顺序用相同模板，
     保留 WebPKI 证书校验。
   - `select.rs`：`local_atlas` 本地选择器并发从 atlas、公共 DoH 解析的大厂/社区域名、随机
     CF 边缘收候选（8 并发，4 秒预算），对每个候选做 **真实 ECH 握手 + `/cdn-cgi/trace`
     的 `h=linux.do` 校验**，首个通过后给更快候选 400ms 宽限，失败有边界重赛；结果回灌
     EdgePin，覆盖域名统一先连赢家与赢家地址族，60 秒内失败 2 次解除钉住并重测。
   - `doh_routes_url` 保留为候选路由表的补充（默认 `edge.1molchuan.top/v1/routes`）；
     `atlas_routes_url=https://atlas.1molchuan.top/v1/routes`。上报/测量分享保持关闭。
2. **薄 JNI** `src/android_jni.c` + `build.rs`（`cc` 仅 Android 目标编译）+ `src/lib.rs`
   的 `android_jni` 模块：Rust 侧 `#[no_mangle] pub unsafe extern "system"` 提供 9 个
   `Java_cn_olfact_web_doh_NativeDohProxy_*` 导出，转调 C 的字符串/整数 marshalling 助手；
   `cn.olfact.web.doh.NativeDohProxy` 的 start/stop/isRunning/selectStatus/selectRerace/
   networkChanged/clearDnsCache/netStats/takeAccelUpdate 最终转发给已有 `doh_proxy_*` C ABI，
   返回 C 字符串转成 JVM 字符串并由 `doh_proxy_free_string` 释放。ECH/TLS/竞速上游代码不改。
3. **Kotlin 生命周期** `web/.../doh/LinuxDoNative.kt` + `DohManagerImpl.kt`：
   - `DohConfig.linuxAcceleration` 开启后，`DohManagerImpl` 在应用 IO scope 启动原生代理，
     传 gateway=true（激活本地 Selector）、prefer_ipv6=false + ipv6_auto=cfg.enableIpv6
     （有 IPv6 路由才优先，过慢让位 IPv4）、browser_tls=true、h2_mitm=true、select_mode=local_atlas、
     extra_covered_hosts=ldstatic.com、preconnect_hosts=linux.do、browser TLS 模板缓存路径、
     WebView 默认 UA、两个国内公共 DoH 种子和上游 DoH。gateway 仅作为本地代理实现，不变成
     其它网页的全局反向代理。
   - `stop()`/配置切换/网络变化会停掉或通知原生选择器；手动「立即重新竞速」同时触发原 DoH
     上游竞速和原生边缘重赛；清缓存也清原生 DNS 缓存。原生停止用端口匹配的串行化，避免
     切换中的旧任务误杀新启动的库实例。
   - `TunnelProxy` 仍处理所有普通域名的透明 CONNECT/HTTP。构造函数新增 `delegatePort` 回调：
     只有 HTTPS 443、`LinuxDoNativeHosts.shouldDelegate`（linux.do、*.linux.do、ldstatic.com、
     *.ldstatic.com、challenges.cloudflare.com）且用户没有明确「仅排除」时，才把 CONNECT
     二次发给 `127.0.0.1:<nativePort>` 并等待其 200；后续字节仍是 WebView 到原生代理的 TLS
     流。非目标域名不经过原生代理、不解析/改写 TLS。
   - `DohAdapter` 状态改为真实赢家 IP、延迟、ECH 钥匙来源/钥匙数、指纹来源/preset、H2 支持、
     ECH accepted/rejected/retry 计数和上游请求数；失败原因直接展示并回退原有透明隧道。
     `linuxAccelerationActive` 只在原生端口有效且该 host 被委托时为真，避免虚假徽标。
4. **仅本应用信任的本地 CA**：
   - `native/doh-proxy/certs/ca.crt|ca.key|ca.der` 和 `app/src/main/res/raw/proxy_ca.der`
     是一次性为本项目生成的 ECDSA P-256 本地代理 CA（有效期至 2036-12-15），证书/私钥编译进
     `.so`，DER 资源与证书同源；它是应用本地代理凭据，不是用户/发布签名密钥，不进系统证书库。
   - `app/src/main/AndroidManifest.xml` 指向新增 `res/xml/network_security_config.xml`：
     `base-config` 只信任 system 与 `@raw/proxy_ca`（不信任 user CA），因此只有本应用 WebView
     接受原生代理为这些域名签发的叶子证书。其它应用不受影响；卸载即清除。
5. **CI 交付链**：`.github/workflows/ci.yml` 新 job `native-doh-proxy`（手动/PR/tag）在 Ubuntu
   安装 Rust 双 Android target、cargo-ndk、cmake/ninja、NDK `28.2.13676358`，用已锁 Cargo.lock
   执行 `cargo ndk -t arm64-v8a -t armeabi-v7a --platform 28 build --release --features
   ech,browser-tls --lib`，并 `file`/`ls` 后再上传 artifact。`release` 的 needs 增加该 job，
   下载 artifact 到 `app/src/main/jniLibs` 后才会 `assembleRelease`、签名校验与发布。
   原生失败/缺一个 ABI 即阻止 tag Release。首轮 CI 产物检查发现仅导出 Rust 的 `doh_proxy_*`，
   没有 JVM 需要的 Java_* 符号：`cc` 的静态 JNI shim 默认被 --gc-sections 丢弃；加 anchor 后
   CI 再次实测确认 rustc cdylib 的 version script 仍会隐藏纯 C 全局。最终由 Rust 侧
   `#[no_mangle] pub extern "system"` wrapper 拥有 JNI 导出名并直接调用 C helper（见上），
   ci job 用 NDK `llvm-nm -D` 逐个断言 9 个 JNI 入口、`llvm-readelf` 检查 ELF class/machine
   且动态依赖不得含 `libc++_shared`；任何一项失败都不上传/不发布。
   R8 方面在 `app/proguard-rules.pro` keep `cn.olfact.web.doh.NativeDohProxy` 全体成员，
   tag release job 在两个 APK 的真实 `classes*.dex` 字符串中断言类描述符与全部 JNI 方法名，
   防止 Release 重命名导致 `UnsatisfiedLinkError`。

## 验证

### 本地定向（Windows/JVM，平台边界替换）

- `pwsh -NoProfile -File web/tools/test-web.ps1`：**OK (153 tests)**。原 148 + 新增 5：
  native config 的 gateway/ECH 竞速/browser-tls/种子/UA/extra hosts；IPv4 强制；native 状态与
  指纹/ECH 计数解析；失败原因与 CF challenge 委派范围；`TunnelProxy` 将 linux.do:443 的
  CONNECT 发给回环替身（检查真实 CONNECT 头、双向回显、本地 resolver 没被调用）。
- `pwsh -NoProfile -File app/tools/test-app-data.ps1`：**OK (165 tests)**，原适配层回归保持。
- 本轮改动的 Rust 跨编译、JNI 符号、Android manifest/network config、APK 打包和 lint 不能由
  Windows 无 SDK 的轻量脚本代表；由同一提交的 CI 验证。`git diff --check`、actionlint 本地通过。
- 本机未安装 Android SDK/adb，无真机运行；下文桌面探针仅证明原生网络逻辑，不是 Android 验收。

### 真实网络探针（非模拟）

从 CFluxDo 官方 1.3.4 Windows release 包取 `native/doh_proxy.dll`（ZIP SHA256
`c8fbbc5711f7df2d7fd4a7ed89682d891b901558b276721eecf05ff098ea65c3`；DLL SHA256
`e0d63c07c67eae1485ba1d5670fd2f21473f749593154f202193d5d26b0b6463`），以 Python ctypes 调
`doh_proxy_generate_ca` + `doh_proxy_start_with_config_json`，配置与本版 Kotlin 构造器一致
（AliDNS、gateway、local_atlas、atlas/routes 地址、两个公共 DoH 种子、extra/ldstatic、auto IPv6、
browser_tls=true、Windows curl 的 UA）。脚本与日志在仓库外
`D:\Documents\deepseek-harness\default-workspace\.tools\olfact-native-probe.py` / `olfact-native-probe/run2.log`。

- 选择器启动约 2 秒后拿到多个 ECH 配置；首轮实际通过校验的候选 4/5，赢家 `104.25.180.116`
  （延迟 713ms，另一轮为 `172.64.229.22` / 273ms，时间/网络不同会变），日志
  `Connected to linux.do:443 via ... (ECH status: Accepted)`；最终 phase=ready、family=v4。
- 随后 `curl.exe --cacert <runtime CA> --ssl-no-revoke -x http://127.0.0.1:<port> https://linux.do/`
  经本地 MITM dial，连接上游再次 `ECH status: Accepted`；curl exit 0、`http=403`、正文 6847
  字节、`Just a moment...`、HTTP response header `HTTP/1.1 200 OK`（MITM 到 curl），即真实
  HTTPS/HTTP2 已到 Cloudflare，进入正常人机验证页而不是 TLS 失败。日志还显示 curl 首次未
  禁用 Schannel 吊销检查时的客户端证书错误属于本地测试 CA 的 curl 校验，第二次用
  `--ssl-no-revoke` 已解决；Android WebView 不需要该开关（信任 NSConfig 的 raw CA）。
- 另用仓库里提交的项目 CA 证书/私钥（不是 `doh_proxy_generate_ca` 的临时结果）重跑：
  `Runtime CA certificate loaded successfully`，再次 ECH Accepted（赢家 `172.64.229.22` /
  272ms），curl 经本地 CA 校验后得到相同的 Cloudflare 403 验证页（6851 字节，动态页面）。
  这验证了我们随 APK 编译/打包的证书、key 与 NSConfig DER 的确是同一可用 CA。
- **重要限制**：官方 Windows DLL 用 `--features ech` 编译，`netStats.fingerprint.enabled=false`，
  因此这个探针验证的是 ECH/HPKE + 本地竞速 + MITM/网关；没有声称它验证 BoringSSL 指纹。
  BoringSSL/rama 指纹由 Android job 的 `ech,browser-tls` 编译与上游 preset/采样代码保证，
  需检查 CI 原生 job 成功，并在真机上确认验证/登录完成。

## 仍需真机/后续

- 真机安装 rc23 APK 后确认：WebView 接受仅本应用信任的 raw CA、Linux.do 进入验证/登录后
  Cookie/页面正常，`ech_accepted` 增长，`fingerprint.enabled=true` 且 source=sampled/builtin
  含 h2；切网重测、仅排除「本站直连」、关闭开关回归旧透明隧道；ldstatic 图片/挑战域名可用。
- 若网络阻断所有 Cloudflare 边缘/ECH 回退失败，仍会失败并显示原因；本功能不绕过 Turnstile
  或 Cloudflare 人机验证，不保证所有网络环境。没有启用社区测量分享/自定义节点。
- select_state 暂未持久化回灌（每次进程冷启动重新竞速），面板选中的赢家和钥匙只在本进程
  生存；候选/路由表由启动接口拉取，不改变用户浏览器 Cookie。
