package cn.olfact.web.browser

import android.webkit.CookieManager

/**
 * 普通 / 无痕 Cookie 隔离（原版「无痕模式」= 独立会话，不落盘、与普通会话互不可见）。
 *
 * Android 的 [CookieManager] 是进程级单例，没有「两套 profile」的 API，所以这里用
 * 「两个内存容器 + 前台切换」实现隔离：
 *
 * - 容器：`normal`（普通标签）与 `incognito`（无痕标签），各自记住访问过的域名的 Cookie 串；
 * - 切换：某个标签成为前台时 [activate]，先把当前容器的 Cookie 取回内存、清空全局库，
 *   再把目标容器写回。于是无痕标签永远看不到普通会话的登录态，反之亦然；
 * - 退出：最后一个无痕标签关闭时 [exitIncognito] 丢掉无痕容器并切回普通容器，
 *   无痕 Cookie 不会有落盘机会（`removeAllCookies` + `flush`）。
 *
 * 已知边界（写进 README/报告的诚实限制）：进程被系统杀死时内存容器丢失；此时全局库里
 * 只会残留当前前台容器的 Cookie。普通会话重新登录一次即可恢复。
 */
class CookieJar(private val onLog: (String) -> Unit = {}) {

    private val lock = Any()

    /** 容器快照：host → 该 host 的 Cookie 串（`getCookie("https://host/")` 的原样结果）。 */
    private val normalCookies = HashMap<String, String>()
    private val incognitoCookies = HashMap<String, String>()
    private val normalHosts = LinkedHashSet<String>()
    private val incognitoHosts = LinkedHashSet<String>()

    @Volatile
    private var activeIncognito = false

    /** 还活着的无痕标签数：只有归零才真正丢弃无痕容器。 */
    private var incognitoTabs = 0

    private val manager: CookieManager get() = CookieManager.getInstance()

    fun isIncognito(): Boolean = incognitoTabs > 0

    /** 当前前台容器是否无痕。 */
    fun isIncognitoContainer(): Boolean = activeIncognito

    /** 记录当前容器访问过的 host（切换容器时要按这些 host 取回 Cookie）。 */
    fun recordHost(host: String) {
        val normalized = SiteConfig.normalizeHost(host)
        if (normalized.isEmpty()) return
        synchronized(lock) {
            if (activeIncognito) incognitoHosts += normalized else normalHosts += normalized
        }
    }

    /**
     * 切到某个标签对应的容器。同一容器下是空操作（绝大多数切标签不触发 Cookie 搬迁）。
     */
    fun activate(incognito: Boolean) {
        synchronized(lock) {
            if (incognitoTabs == 0 && !incognito) return
            if (activeIncognito == incognito) return
            swapContainer(incognito)
        }
    }

    /** 新建了一个无痕标签：进入无痕容器（普通容器先暂存）。 */
    fun enterIncognito() {
        synchronized(lock) {
            if (incognitoTabs == 0 && !activeIncognito) swapContainer(true)
            incognitoTabs++
            onLog("进入无痕：已暂存 ${normalCookies.size} 个域名的普通 Cookie")
        }
    }

    /** 关掉一个无痕标签；[remainingIncognitoTabs] 为 0 时彻底丢弃无痕容器并回到普通容器。 */
    fun exitIncognito(remainingIncognitoTabs: Int) {
        synchronized(lock) {
            incognitoTabs = remainingIncognitoTabs.coerceAtLeast(0)
            if (incognitoTabs > 0) return
            incognitoCookies.clear()
            incognitoHosts.clear()
            if (activeIncognito) swapContainer(false)
            onLog("退出无痕：已清除无痕 Cookie，恢复 ${normalCookies.size} 个域名的普通 Cookie")
        }
    }

    /** 关闭全部标签 / 退出应用：两个容器都清掉。 */
    fun clearAll() {
        synchronized(lock) {
            runCatching {
                manager.removeAllCookies(null)
                manager.flush()
            }
            normalCookies.clear()
            incognitoCookies.clear()
            normalHosts.clear()
            incognitoHosts.clear()
            incognitoTabs = 0
            activeIncognito = false
        }
    }

    /** 无痕容器内主动清 Cookie（「清除数据」里勾了 Cookie）。 */
    fun clearIncognito() {
        synchronized(lock) {
            incognitoCookies.clear()
            incognitoHosts.clear()
            if (activeIncognito) runCatching { manager.removeAllCookies(null) }
        }
    }

    /**
     * 容器切换的三步：快照当前 → 清空全局库 → 回填目标。
     *
     * `removeAllCookies` 的完成是异步的，回填写在回调里，避免「刚清完又被写回」；
     * 回调可能同步触发（部分内核实现），synchronized 可重入，不会死锁。
     */
    private fun swapContainer(incognito: Boolean) {
        snapshotInto(activeIncognito)
        activeIncognito = incognito
        val target = if (incognito) incognitoCookies else normalCookies
        runCatching {
            manager.removeAllCookies {
                synchronized(lock) { restore(target) }
            }
        }.onFailure { restore(target) }
    }

    private fun snapshotInto(incognito: Boolean) {
        runCatching { manager.flush() }
        val hosts = if (incognito) incognitoHosts else normalHosts
        val target = if (incognito) incognitoCookies else normalCookies
        target.clear()
        hosts.forEach { host ->
            val cookie = runCatching { manager.getCookie(urlFor(host)) }.getOrNull()
            if (!cookie.isNullOrBlank()) target[host] = cookie
        }
    }

    private fun restore(cookies: Map<String, String>) {
        runCatching { manager.flush() }
        cookies.forEach { (host, cookie) ->
            runCatching { manager.setCookie(urlFor(host), cookie) }
        }
        runCatching { manager.flush() }
    }

    private fun urlFor(host: String): String = "https://$host/"

    companion object {

        @Volatile
        private var shared: CookieJar? = null

        /** 进程级单例：Cookie 容器是全局资源，多份实例会互相覆盖快照。 */
        fun get(onLog: (String) -> Unit = {}): CookieJar =
            shared ?: synchronized(this) {
                shared ?: CookieJar(onLog).also { shared = it }
            }
    }
}
