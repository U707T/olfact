package cn.olfact.core.script

import cn.olfact.core.api.DownloadCenter

/**
 * 与 app 装配层的最小反向绑定。
 *
 * **为什么用反射**：脚本模块要在 `GM_download` 里把下载交给 `OlfactServices.downloads`，
 * 但 `core/api/Services.kt` 聚合了 `BrowserSurface` 等带 `android.view.View` 的契约，
 * 纯 JVM 测试集（core/tools/test-core-ai.ps1）不编译它；直接 import 会让脚本单测整包编译失败。
 * 反射只在这一处读一个单例的 getter，找不到时按「下载服务未接入」降级。
 * release 构建有 `-keep class cn.olfact.core.api.** { *; }`（app/proguard-rules.pro），
 * R8 不会改名这个装配点。
 */
internal object ScriptPlatform {

    fun downloadCenter(): DownloadCenter? = runCatching {
        val cls = Class.forName("cn.olfact.core.api.OlfactServices")
        val instance = cls.getField("INSTANCE").get(null)
        cls.getMethod("getDownloads").invoke(instance) as? DownloadCenter
    }.getOrNull()
}
