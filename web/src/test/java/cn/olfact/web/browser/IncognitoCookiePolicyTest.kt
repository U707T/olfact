package cn.olfact.web.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

/**
 * 无痕 Cookie 策略回归（审计 P0-1 / rc36 止血）。
 *
 * 历史实现 `CookieJar.swapContainer` 在进出无痕时执行「快照 → 全局清空 Cookie → 按主框架 host
 * 回填 path=/ 的 Cookie」：
 * - 快照只取 `getCookie("https://host/")`，`Path=/user` 这类限定路径 Cookie 直接丢；
 * - 回填只覆盖主框架访问过的 host，第三方 / SSO / 子资源域 Cookie 永久丢失；
 * - `removeAllCookies` 是异步的，页面可能先用空 Cookie 加载一次。
 * 结果是用户只要进一次无痕，普通标签的多个站点就会静默掉登录。
 *
 * 修复后无痕标签只「不写历史 / URL 不落盘」，Cookie 与普通标签共用，进出无痕不做任何全局清空
 * 或回填。这个用例是**源码级不变量守卫**（旧代码放回时会失败，已在修复前实测）：
 * 1. 浏览器壳的无痕生命周期不得碰 CookieManager，也不得做容器交换；
 * 2. 全仓只允许「设置 → 隐私与安全 → 清除 Cookie」这一条用户显式入口全局清 Cookie。
 */
class IncognitoCookiePolicyTest {

    /** 仓库根目录：由测试类所在 artifact 向上找 `settings.gradle.kts`，兼容 Gradle 与轻量 JVM 运行器。 */
    private val repoRoot: File = run {
        val codeLocation = IncognitoCookiePolicyTest::class.java.protectionDomain?.codeSource?.location
        var dir: File? = codeLocation?.let { File(it.toURI()) } ?: File(System.getProperty("user.dir") ?: ".")
        while (dir != null && !File(dir, "settings.gradle.kts").isFile) dir = dir.parentFile
        requireNotNull(dir) { "找不到仓库根目录（缺少 settings.gradle.kts）" }
        dir
    }

    private fun source(relativePath: String): String = File(repoRoot, relativePath).readText()

    private fun sourcesIn(module: String): List<File> =
        File(repoRoot, "$module/src/main/java")
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .toList()

    /** 只保留代码行：注释里可以自由写 `removeAllCookies` 等历史说明，不参与判定。 */
    private fun codeOnly(text: String): String = text.lineSequence()
        .filterNot {
            val trimmed = it.trimStart()
            trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")
        }
        .joinToString("\n")

    @Test
    fun `无痕进出不清空 Cookie 也不做容器交换`() {
        val surface = codeOnly(source("app/src/main/java/cn/olfact/app/ui/browser/WebBrowserSurface.kt"))
        assertFalse(
            "WebBrowserSurface 不得调用 removeAllCookies（P0-1：会清掉普通会话的 Cookie）",
            surface.contains("removeAllCookies")
        )
        assertFalse(
            "WebBrowserSurface 不得操作 CookieManager 做无痕隔离（Android 没有独立 profile）",
            surface.contains("CookieManager")
        )
        assertFalse(
            "WebBrowserSurface 不得再做 Cookie 容器交换 / 回填",
            surface.contains("swapContainer")
        )
    }

    @Test
    fun `只有用户显式清除数据才允许全局清 Cookie`() {
        val allowed = "core/src/main/java/cn/olfact/core/backup/PrivacyCleaner.kt"
        val offenders = listOf("app", "core", "web")
            .flatMap(::sourcesIn)
            .filter { "removeAllCookies" in codeOnly(it.readText()) }
            .map { it.relativeTo(repoRoot).path.replace('\\', '/') }
            .toList()
        assertEquals(
            "全局清 Cookie 只允许出现在「设置 → 隐私与安全 → 清除 Cookie」的用户显式入口；" +
                "无痕进出等其他路径如果清 Cookie 会静默掉普通会话的登录态",
            listOf(allowed),
            offenders
        )
    }
}
