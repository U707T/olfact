package cn.olfact.app.ui.offline

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.TextView
import cn.olfact.app.MainActivity
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.OfflinePageStore
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.settings.pages.DevFragment
import cn.olfact.app.ui.tools.ToolsFragment
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.File

/**
 * 审计 P1-5：原版二级菜单「保存网页 / 离线页面 / 标记广告 / 开发调试」的可达性与行为回归。
 *
 * 覆盖：
 * - 工具箱里的入口存在且顺序对齐原版（保存当前网页 → 离线页面 → 标记广告 → 查看源码 → 开发调试）；
 * - 没有当前页时「保存/标记广告」明确提示，而不是静默失败；
 * - 「标记广告」把当前页 URL 写进 `ManualFilterStore`，重复点击提示「已标记」；
 * - 「离线页面」打开一级面板页，列表里能看到已保存页面，点按用 [OfflinePageActivity] 打开；
 * - 快照详情把 HTML 作为 `loadDataWithBaseURL` 内容加载，baseUrl 是原网址。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class OfflinePagesEntryTest {

    private lateinit var app: Application

    private val offlineDir: File
        get() = OfflinePageStore.dirIn(app.filesDir)

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        AppSettings.init(app)
        AppSettings.reset()
        BrowserSession.resetForTest()
        ShadowToast.reset()
        offlineDir.deleteRecursively()
        OfflinePageStore.clearCacheForTests()
        runCatching {
            cn.olfact.core.adblock.ManualFilterStore.forContext(app).clear()
        }
        idle()
    }

    @After
    fun tearDown() {
        BrowserSession.resetForTest()
        AppSettings.reset()
        ShadowToast.reset()
        offlineDir.deleteRecursively()
        OfflinePageStore.clearCacheForTests()
        runCatching { cn.olfact.core.adblock.ManualFilterStore.forContext(app).clear() }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun allViews(root: View): List<View> {
        val out = ArrayList<View>()
        fun walk(v: View) {
            out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    private fun labels(root: View): List<String> =
        allViews(root).filterIsInstance<TextView>().map { it.text.toString() }.filter { it.isNotEmpty() }

    private fun openTools(): Pair<MainActivity, View> {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        activity.supportFragmentManager.executePendingTransactions()
        idle()
        // 清掉启动时可能恢复的标签页，保证「无页面」用例是真的空会话。
        BrowserSession.resetForTest()
        Nav.push(ToolsFragment())
        idle()
        activity.supportFragmentManager.executePendingTransactions()
        idle()
        val tools = Nav.current() as? ToolsFragment
        assertNotNull("应进入工具箱页", tools)
        return activity to tools!!.requireView()
    }

    private fun clickRow(root: View, label: String) {
        val text = allViews(root).filterIsInstance<TextView>()
            .firstOrNull { it.text.toString() == label }
            ?: error("工具箱里找不到「$label」入口")
        var target: View? = text
        while (target != null && !target.isClickable) target = target.parent as? View
        assertNotNull("「$label」行应可点击", target)
        target!!.performClick()
        idle()
    }

    private fun settle(activity: MainActivity) {
        idle()
        activity.supportFragmentManager.executePendingTransactions()
        idle()
    }

    private fun findWebView(root: View): WebView? {
        if (root is WebView) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) findWebView(root.getChildAt(i))?.let { return it }
        }
        return null
    }

    // ---------------------------------------------------------------- 入口

    @Test
    fun `工具箱按原版二级菜单顺序提供四项入口`() {
        val (_, root) = openTools()
        val texts = labels(root)
        val expected = listOf("保存当前网页", "离线页面", "标记广告", "查看当前页源码", "开发调试")
        var lastIndex = -1
        expected.forEach { label ->
            val index = texts.indexOf(label)
            assertTrue("工具箱缺少「$label」入口", index >= 0)
            assertTrue("「$label」顺序应在上一项之后（实际位置 $index，上一项 $lastIndex）", index > lastIndex)
            lastIndex = index
        }
    }

    @Test
    fun `没有打开的网页时保存当前网页明确提示`() {
        val (_, root) = openTools()
        clickRow(root, "保存当前网页")
        assertEquals("当前没有打开的网页", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `没有打开的网页时标记广告明确提示`() {
        val (_, root) = openTools()
        clickRow(root, "标记广告")
        assertEquals("当前没有打开的网页", ShadowToast.getTextOfLatestToast())
    }

    // ---------------------------------------------------------------- 标记广告

    @Test
    fun `标记广告写入手动拦截规则且重复点击提示已标记`() {
        val (_, root) = openTools()
        BrowserSession.open("https://example.com/ad-page", "广告页")
        idle()

        clickRow(root, "标记广告")
        val store = cn.olfact.core.adblock.ManualFilterStore.forContext(app)
        assertTrue(
            "当前页 URL 应写进手动拦截规则，实际规则=${store.rules()}",
            store.rules().contains("https://example.com/ad-page")
        )
        assertTrue(
            "成功提示应说明已标记为广告",
            ShadowToast.getTextOfLatestToast().contains("已标记为广告")
        )

        clickRow(root, "标记广告")
        assertEquals("已标记", ShadowToast.getTextOfLatestToast())
        assertEquals(
            "重复标记不应重复写规则",
            1,
            store.rules().count { it == "https://example.com/ad-page" }
        )
    }

    // ---------------------------------------------------------------- 离线页面列表

    @Test
    fun `离线页面入口打开一级面板页并显示空态`() {
        val (activity, root) = openTools()
        clickRow(root, "离线页面")
        settle(activity)

        val current = Nav.current()
        assertTrue("离线页面应是 SheetPageView 面板页，实际=${current?.javaClass?.name}", current is OfflinePagesFragment)
        val texts = labels(current!!.requireView())
        assertTrue("页头标题应为「离线页面」", texts.contains("离线页面"))
        assertTrue("空态应说明还没有保存的页面", texts.any { it.contains("还没有保存的页面") })
        assertTrue("空态应提供保存按钮", texts.contains("保存当前网页"))
        assertTrue("页脚应说明只存 HTML 快照", texts.any { it.contains("不打包图片") })
    }

    @Test
    fun `离线页面列表显示已保存页面并点按打开快照`() {
        val saved = OfflinePageStore.save(
            app,
            "示例文章",
            "https://example.com/article",
            "<!doctype html><html><body>snapshot</body></html>"
        )
        assertNotNull(saved)

        val (activity, root) = openTools()
        clickRow(root, "离线页面")
        settle(activity)

        val panel = Nav.current()
        assertTrue(panel is OfflinePagesFragment)
        val texts = labels(panel!!.requireView())
        assertTrue("列表应显示保存的标题", texts.contains("示例文章"))
        assertTrue("列表应显示 host 与大小信息", texts.any { it.contains("example.com") })

        clickRow(panel.requireView(), "示例文章")
        val started = shadowOf(activity).nextStartedActivity
        assertNotNull("点按条目应打开离线页面详情", started)
        assertEquals(OfflinePageActivity::class.java.name, started!!.component?.className)
    }

    // ---------------------------------------------------------------- 开发调试

    @Test
    fun `开发调试入口打开开发者选项页`() {
        val (activity, root) = openTools()
        clickRow(root, "开发调试")
        settle(activity)
        assertTrue("应打开现有 DevFragment", Nav.current() is DevFragment)
    }

    // ---------------------------------------------------------------- 详情页

    @Test
    fun `离线页面详情把HTML交给WebView并显示标题`() {
        val html = "<!doctype html><html><body><p>snapshot</p></body></html>"
        val saved = OfflinePageStore.save(
            app,
            "快照标题",
            "https://example.com/snapshot",
            html
        )!!
        val intent = OfflinePageActivity.newIntent(app, saved.id)
        val activity = Robolectric.buildActivity(OfflinePageActivity::class.java, intent).setup().get()
        idle()

        val web = findWebView(activity.window.decorView)
        assertNotNull("详情页应有 WebView", web)
        val loaded = shadowOf(web!!).lastLoadDataWithBaseURL
        assertNotNull("WebView 应以 loadDataWithBaseURL 打开快照", loaded)
        assertEquals("baseUrl 应是保存时的原网址", saved.url, loaded!!.baseUrl)
        assertEquals("内容应是保存的 HTML", html, loaded.data)
        assertEquals("text/html", loaded.mimeType)
        assertEquals("utf-8", loaded.encoding)

        assertTrue(
            "标题栏应显示保存的标题",
            labels(activity.window.decorView).contains("快照标题")
        )
        assertTrue("标题栏应有删除入口", labels(activity.window.decorView).contains("删除"))
    }

    @Test
    fun `离线页面详情在记录不存在时提示并关闭`() {
        val intent = OfflinePageActivity.newIntent(app, "op-not-exist")
        val activity = Robolectric.buildActivity(OfflinePageActivity::class.java, intent).create().get()
        idle()
        assertTrue("记录不存在时应直接关闭", activity.isFinishing)
        assertEquals(
            "离线页面不存在或文件已损坏",
            ShadowToast.getTextOfLatestToast()
        )
    }
}
