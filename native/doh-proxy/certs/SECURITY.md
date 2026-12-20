# 代理 CA 安全说明（重要）

本目录的 `ca.crt` / `ca.der` / `ca.key` 是 Linux.do 加速链路本地回环代理使用的
自签名 CA。它们**随仓库分发并编译进 `libdoh_proxy.so`**，因此：

- `ca.key` 等同公开值，任何人都能从 APK 或本仓库提取；
- 它只能用于 `linux.do` / `*.linux.do` / `ldstatic.com` / `*.ldstatic.com` /
  `challenges.cloudflare.com` 的本地回环 TLS 终结；
- **绝不能**把该 CA 放进 `network_security_config.xml` 的 `base-config`，
  否则拿到 APK 的人可以为任意域名签发证书并解密应用内 HTTPS；
- 当前 `app/src/main/res/xml/network_security_config.xml` 已把信任范围限制到上述域名。

长期修复（尚未完成）：在 CI/构建时生成一次性 CA，私钥只注入构建产物、不入库，
并让 `app/src/main/res/raw/proxy_ca.der` 与同一次构建的 `libdoh_proxy.so` 匹配。
在此之前，任何「轮换 CA」的改动都必须同时更新 raw DER 与 native 库。
