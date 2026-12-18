# SecureHttpDataSource 轻量 JVM 回归

`SecureHttpDataSource` 依赖 Media3 datasource/common 与 Android `Uri` 等平台类型，
不在 `tools/test-download-player.ps1` 的编译源清单中。本目录提供独立、可重复的纯 JVM 测试入口，
不改动生产依赖或现有共享脚本。

在仓库根目录运行：

```powershell
./player/src/test/secure-http/run-secure-http-tests.ps1
# 首次缺依赖时：
./player/src/test/secure-http/run-secure-http-tests.ps1 -ResolveDependencies
```

- 测试使用回环 `ServerSocket` 上的真实 HTTP 响应与真实的 Media3 `DataSpec`/`BaseDataSource`/
  `HttpDataSource` 类，验证 `SecureHttpDataSource.open/read/close` 的 206 校验与 200 路径。
- Android 平台仅用 `stubs/` 下最小替身（`Uri`、`Build`、`Bundle`、`SystemClock`、
  `PackageManager.NameNotFoundException`）；它们不进入生产包。
- 依赖缓存在工作区 `.tools/olfact/lib` 与 `.tools/olfact/media3`（`-LibraryDir` 可覆盖前者，
  media3 缓存位于其父目录同级）；下载用 Python，避免 Windows Schannel 沙箱问题。
- 这不等于 Android 编译、Media3/ExoPlayer 运行时或真机验证。Gradle 的 Android 本地单测
  使用 mockable `android.jar`，`Uri.parse` 返回默认值，无法直接运行这些网络用例。
