# 代理 CA 安全说明（重要）

rc40 起，旧版共享代理 CA 已从仓库和发布产物中移除，`network_security_config.xml`
也不再信任它。历史记录：旧 `ca.crt` / `ca.der` / `ca.key` 曾随仓库分发并编译进
`libdoh_proxy.so`，因此：

- `ca.key` 等同公开值，任何人都能从 APK 或本仓库提取；
- 不能再把它作为 TLS 信任锚或重新加入 `network_security_config.xml`；
- rc41 恢复原生加速时按此约束实现：`CertManager::new` 在**每次进程启动**现场生成唯一 CA，
  私钥只存在于本进程内存（不落盘、不入库、不编译进通用 `.so`）；WebView 通过
  `onReceivedSslError` 只放行该实例给对应主机签发的叶子证书，`network_security_config.xml`
  仍只信任系统根证书。
