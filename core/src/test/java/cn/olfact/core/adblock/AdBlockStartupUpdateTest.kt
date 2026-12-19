package cn.olfact.core.adblock

import cn.olfact.core.testutil.MiniHttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 启动自动更新的节流 / 总开关禁用 / 手动强制更新 / 无变更不重建引擎，
 * 以及「添加订阅只等新增这一条」所依赖的 `addSubscription(autoUpdate = false)` + `updateOne` 契约。
 */
class AdBlockStartupUpdateTest {

    private lateinit var dir: File
    private lateinit var server: MiniHttpServer
    private val hits = CopyOnWriteArrayList<String>()

    private val v1Rules = "! remote v1\n||remote-ads.test^\n"
    private val v2Rules = "! remote v2\n||remote-ads.test^\n||remote-v2.test^\n"

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("olfact-startup-update").toFile()
        server = MiniHttpServer { req ->
            hits.add(req.path)
            when (req.path) {
                "/fresh.txt" -> MiniHttpServer.Response(200, v1Rules.toByteArray(), mapOf("Content-Type" to "text/plain"))
                // 第一次给 v1，第二次起给 v2：模拟订阅内容真的变了。
                "/stale.txt" -> MiniHttpServer.Response(
                    200,
                    (if (hits.count { it == "/stale.txt" } >= 2) v2Rules else v1Rules).toByteArray(),
                    mapOf("Content-Type" to "text/plain")
                )
                "/etag.txt" -> {
                    if (req.headers["if-none-match"] == "\"v1\"") {
                        MiniHttpServer.Response(304)
                    } else {
                        MiniHttpServer.Response(
                            200,
                            v1Rules.toByteArray(),
                            mapOf("ETag" to "\"v1\"", "Content-Type" to "text/plain")
                        )
                    }
                }
                else -> MiniHttpServer.Response(404)
            }
        }.start()
    }

    @After
    fun tearDown() {
        server.close()
        dir.deleteRecursively()
    }

    private val hour = 60L * 60L * 1000L

    private fun sub(id: String, path: String, lastUpdated: Long, enabled: Boolean = true) = Subscription(
        id = id,
        title = id,
        url = "${server.baseUrl}$path",
        enabled = enabled,
        lastUpdated = lastUpdated,
        order = 10
    )

    private fun save(vararg subs: Subscription) {
        SubscriptionStore(dir).save(subs.toList())
    }

    private fun newManager(): AdBlockManager = AdBlockManager(
        AdBlockConfig(dataDir = dir, httpClient = OkHttpClient(), preferNative = false, assetReader = null)
    )

    @Test
    fun `总开关关闭时启动不联网但仍建立本地引擎`() {
        val now = System.currentTimeMillis()
        save(sub("offline", "/stale.txt", now - 13 * hour))
        SubscriptionStore(dir).writeRules("offline", "||local-only.test^")
        val manager = newManager()
        manager.setEnabled(false)

        runBlocking { manager.runStartupTasks() }

        assertTrue("总开关关闭时启动不应发起任何订阅请求，实际 ${hits.toList()}", hits.isEmpty())
        assertTrue("本地规则仍应建好引擎（重新打开开关即可用）", manager.state.value.ruleCount > 0)
        assertFalse("关闭状态下仍应放行", manager.shouldBlock("https://local-only.test/a.js", "https://site.test/"))
        manager.setEnabled(true)
        assertTrue("重新打开后本地规则立即生效", manager.shouldBlock("https://local-only.test/a.js", "https://site.test/"))
        manager.close()
    }

    @Test
    fun `12 小时内更新过的在线订阅跳过启动自动更新`() {
        val now = System.currentTimeMillis()
        save(sub("fresh", "/fresh.txt", now - 5 * 60_000L))
        val manager = newManager()
        assertFalse("5 分钟前更新过不应触发自动更新", manager.isAutoUpdateDue(now))

        runBlocking { manager.runStartupTasks() }

        assertTrue("全部在线订阅都在 12h 内检查过时应跳过 updateAll，实际 ${hits.toList()}", hits.isEmpty())
        manager.close()
    }

    @Test
    fun `超过 12 小时或从未更新的订阅会在启动时更新并重建引擎`() {
        val now = System.currentTimeMillis()
        save(sub("stale", "/stale.txt", now - 13 * hour))
        val manager = newManager()
        assertTrue("超过 12h 应视为过期", manager.isAutoUpdateDue(now))

        runBlocking { manager.runStartupTasks() }

        assertEquals(listOf("/stale.txt"), hits.toList())
        assertTrue("更新后应重建引擎", manager.state.value.ruleCount > 0)
        assertTrue(manager.shouldBlock("https://remote-ads.test/a.js", "https://site.test/"))
        val updated = manager.state.value.subscriptions.first { it.id == "stale" }
        assertTrue("更新成功应刷新 lastUpdated", updated.lastUpdated >= now - 5_000L)
        assertFalse("刚更新过，下一次启动不应再次自动更新", manager.isAutoUpdateDue(now + 1_000L))
        manager.close()
    }

    @Test
    fun `从未成功更新过的订阅也视为需要更新`() {
        save(sub("never", "/fresh.txt", 0L))
        val manager = newManager()
        assertTrue("lastUpdated=0 表示从未成功更新，应触发自动更新", manager.isAutoUpdateDue(System.currentTimeMillis()))
        manager.close()
    }

    @Test
    fun `混合场景只更新过期的订阅，不重拉刚更新过的`() {
        val now = System.currentTimeMillis()
        save(
            sub("fresh", "/fresh.txt", now - hour),
            sub("stale", "/stale.txt", now - 13 * hour)
        )
        val manager = newManager()

        runBlocking { manager.runStartupTasks() }

        assertEquals("只应请求过期的那一条", listOf("/stale.txt"), hits.toList())
        assertTrue(manager.shouldBlock("https://remote-ads.test/a.js", "https://site.test/"))
        manager.close()
    }

    @Test
    fun `停用的在线订阅与内置清单不触发启动联网`() {
        val now = System.currentTimeMillis()
        save(
            sub("disabled", "/stale.txt", now - 13 * hour, enabled = false),
            Subscription(
                id = "builtin-ublite",
                title = "内置清单",
                enabled = true,
                builtinAsset = "builtin-ublite.txt",
                lastUpdated = 0L,
                order = 0
            )
        )
        val manager = newManager()
        assertFalse("内置清单 lastUpdated=0 不计入节流，停用的在线订阅也不计", manager.isAutoUpdateDue(now))

        runBlocking { manager.runStartupTasks() }

        assertTrue("没有启用的在线订阅时启动不应联网，实际 ${hits.toList()}", hits.isEmpty())
        manager.close()
    }

    @Test
    fun `手动立即更新不受 12 小时节流限制`() {
        val now = System.currentTimeMillis()
        save(
            sub("fresh", "/fresh.txt", now - hour),
            sub("other", "/etag.txt", now - hour)
        )
        val manager = newManager()

        runBlocking { manager.runStartupTasks() }
        assertTrue("启动时应被节流，不发请求", hits.isEmpty())

        val summary = runBlocking { manager.updateAll(force = true) }

        assertEquals("手动强制更新应忽略 12h 节流并尝试全部启用订阅", 2, summary.total)
        assertEquals(2, summary.updated)
        assertEquals(listOf("/fresh.txt", "/etag.txt"), hits.toList())
        assertTrue("手动更新后引擎应就绪", manager.state.value.ruleCount > 0)
        manager.close()
    }

    @Test
    fun `updateAll 全部 notModified 时不重建引擎`() {
        val now = System.currentTimeMillis()
        save(sub("remote", "/etag.txt", now - 13 * hour))
        val manager = newManager()
        // 首次启动：200 + ETag → updated → 建引擎
        runBlocking { manager.runStartupTasks() }
        val firstRefresh = manager.state.value.lastRefreshAt
        assertTrue("第一次拉取后应已建好引擎", firstRefresh > 0L)
        assertEquals("首次应下载成功", 1, hits.size)

        Thread.sleep(20)
        // 第二次（非强制）：带 If-None-Match → 304 → 全部 notModified → 不应刷新 lastRefreshAt
        val summary = runBlocking { manager.updateAll(force = false) }

        assertEquals(1, summary.notModified)
        assertEquals(0, summary.updated)
        assertEquals(0, summary.failed)
        assertEquals("应只发了两次请求（第二次 304）", 2, hits.size)
        assertEquals("全部是 304 时不应无谓重建引擎", firstRefresh, manager.state.value.lastRefreshAt)
        assertTrue(manager.shouldBlock("https://remote-ads.test/a.js", "https://site.test/"))
        manager.close()
    }

    @Test
    fun `updateAll 有新规则时重建引擎并生效`() {
        val now = System.currentTimeMillis()
        save(sub("stale", "/stale.txt", now - 13 * hour))
        val manager = newManager()

        runBlocking { manager.runStartupTasks() }
        val firstRefresh = manager.state.value.lastRefreshAt
        assertTrue(manager.shouldBlock("https://remote-ads.test/a.js", "https://site.test/"))
        assertFalse("v1 里没有 remote-v2", manager.shouldBlock("https://remote-v2.test/a.js", "https://site.test/"))

        Thread.sleep(20)
        val summary = runBlocking { manager.updateAll(force = true) }

        assertEquals(1, summary.updated)
        assertTrue("有更新时 lastRefreshAt 必须刷新", manager.state.value.lastRefreshAt > firstRefresh)
        assertTrue("新规则应进入重建后的引擎", manager.shouldBlock("https://remote-v2.test/a.js", "https://site.test/"))
        manager.close()
    }

    @Test
    fun `引擎尚未建立时即使全部 notModified 也要重建`() {
        val now = System.currentTimeMillis()
        val store = SubscriptionStore(dir)
        store.save(listOf(sub("remote", "/etag.txt", now - hour).copy(etag = "\"v1\"")))
        store.writeRules("remote", v1Rules)
        val manager = newManager()
        assertEquals("构造后尚未 refresh，引擎为空", 0, manager.state.value.ruleCount)

        val summary = runBlocking { manager.updateAll(force = false) }

        assertEquals("带 ETag 且已有缓存规则 → 304", 1, summary.notModified)
        assertTrue("即便全是 304，引擎未建时也必须重建", manager.state.value.ruleCount > 0)
        assertTrue(manager.shouldBlock("https://remote-ads.test/a.js", "https://site.test/"))
        assertEquals(listOf("/etag.txt"), hits.toList())
        manager.close()
    }

    @Test
    fun `添加订阅关闭后台自动更新后由 updateOne 只拉新增这一条`() {
        val manager = newManager()

        // 设置页「添加订阅」路径：autoUpdate=false，由调用方显式 updateOne 并等待。
        val sub = manager.addSubscription("新订阅", "${server.baseUrl}/stale.txt", autoUpdate = false)
        assertTrue("autoUpdate=false 时不应自行发起请求", hits.isEmpty())

        val result = runBlocking { manager.updateOne(sub.id, force = false) }

        assertTrue("新增订阅应更新成功：${result.error}", result.updated)
        assertEquals("只应拉新增的这一条，不触发全量更新", listOf("/stale.txt"), hits.toList())
        assertTrue(manager.shouldBlock("https://remote-ads.test/a.js", "https://site.test/"))
        assertEquals(1, manager.state.value.subscriptions.count { it.id == sub.id })
        manager.close()
    }
}
