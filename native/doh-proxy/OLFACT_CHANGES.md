# olfact 对 fluxdo_doh 的固定集成

- 上游：[1molchuan/fluxdo_doh](https://github.com/1molchuan/fluxdo_doh) `cfluxdo` 分支，
  固定提交 `f584d0e4ac06d82d6927f81e0460bc9481f4dc7d`（CFluxDo `e5b8ea9` 的实际子模块版本）。
- 许可证：随目录保留 CFluxDo 根目录的 GPL-3.0 `LICENSE`；不复制上游 GPL 之外未授权的源码。
- 保留完整 Rust 实现以启用 `ech,browser-tls` 特性：rustls/aws-lc-rs 的 ECH/HPKE 密钥与加密握手、
  BoringSSL（经 rama）的 WebView ClientHello/HTTP2/头顺序模板、harness 的本地 Cloudflare
  边缘延迟竞速与 ECH 校验、EdgePin 同边缘/同地址族固定、CF 挑战域名绕行。
- olfact 只加了三处薄胶水：
  1. `src/android_jni.c` 与 `src/lib.rs` 的 `android_jni` 薄 wrapper 把已有 FFI 的字符串/整数
     交给 Kotlin `NativeDohProxy`；Rust 侧拥有 JVM 可见的 `Java_*` 导出名，C 侧只做 JNI
     marshalling（否则 rustc cdylib 的符号可见性脚本会隐藏纯 C 导出）；
  2. `build.rs`/`Cargo.toml` 在 Android 目标用 `cc` 编译该 JNI shim；
  3. `doh_proxy_mitm_leaf_pem` 经新增的 `nativeLeaf` JNI 暴露给 Kotlin：WebView 的
     `onReceivedSslError` 按「主机 + 精确叶子证书」放行。CA 由 `CertManager::new` 在每次
     进程启动现场生成，私钥只在本进程内存，不再入库、不再写进 `network_security_config`。
- 未修改上游的 ECH、TLS、HTTP2、竞速算法；未开启上行代理、社区上报或测量分享。
- 构建入口见仓库 `.github/workflows/ci.yml` 的 `native-doh-proxy` job：
  `cargo ndk -t arm64-v8a -t armeabi-v7a --platform 28 build --release --features ech,browser-tls --lib`。

## 在 olfact 中的职责边界

原生库只被用于 `linux.do` 及其子域（`mitm_hosts=["linux.do"]`）。这些域名先到
olfact `TunnelProxy`，再二次 CONNECT 到
本机 `127.0.0.1` 的原生代理；它对 WebView 终结本地 TLS（CA 仅本应用信任），
并以浏览器指纹、ECH 对 Cloudflare 上游重新握手。其他域名继续走 olfact 原有 DoH 与透明隧道。

本地优选启停需要运行一轮并发测速；同一进程内重建 TunnelProxy 时会复用运行中的原生选择器。
网络切换由 `DohManagerImpl` 的 `NetworkWatcher` 通知原生选择器重测。没有 ECH 指纹或某个网络完全阻断
Cloudflare 边缘时仍会失败并明确上报原因；它不记录或绕过 Cloudflare 的人机验证。
