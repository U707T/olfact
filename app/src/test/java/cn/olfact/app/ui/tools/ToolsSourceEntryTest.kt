package cn.olfact.app.ui.tools

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import cn.olfact.app.MainActivity
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.browser.SourceViewActivity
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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * P1-8「查看源码」可达性回归。
 *
 * 旧实现只有「长按页面里某个链接」才能进 [SourceViewActivity]；页面没有链接时，
 * 用户找不到入口（审计 P1-8）。现在工具箱里有「查看当前页源码」：
 * - 有当前页：带上当前地址打开源码页；
 * - 没有页面：明确提示，而不是打开一个空源码页。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class ToolsSourceEntryTest {

    @Before
    fun setUp() {
        AppSettings.init(org.robolectric.RuntimeEnvironment.getApplication())
        AppSettings.reset()
        BrowserSession.resetForTest()
        ShadowToast.reset()
        idle()
    }

    @After
    fun tearDown() {
        BrowserSession.resetForTest()
        AppSettings.reset()
        ShadowToast.reset()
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

    @Test
    fun `工具箱 AI 工具组有整页双语对照入口`() {
        val (_, root) = openTools()
        val texts = allViews(root).filterIsInstance<TextView>().map { it.text.toString() }
        // 与「AI 翻译本页」并列，是独立入口而不是替换（审计 M-A1：BilingualInjector 此前零调用）。
        assertTrue("工具箱应同时有「AI 翻译本页」和「整页双语对照」：$texts", texts.contains("AI 翻译本页"))
        assertTrue("工具箱应有整页双语对照入口：$texts", texts.contains("整页双语对照"))
    }

    @Test
    fun `没有打开的网页时 查看源码明确提示`() {
        val (_, root) = openTools()
        clickRow(root, "查看当前页源码")
        assertEquals(
            "没有页面时不能打开空源码页，必须明确提示",
            "当前没有打开的网页",
            ShadowToast.getTextOfLatestToast()
        )
    }

    @Test
    fun `有当前页时打开源码页并带上当前地址`() {
        val (activity, root) = openTools()
        BrowserSession.open("https://example.com/article", "示例文章")
        idle()

        clickRow(root, "查看当前页源码")

        val started = shadowOf(activity).nextStartedActivity
        assertNotNull("应启动源码页", started)
        assertEquals(
            SourceViewActivity::class.java.name,
            started!!.component?.className
        )
        // 与 SourceViewActivity.newIntent 的契约一致：当前页地址 + 标题。
        assertEquals("https://example.com/article", started.getStringExtra("source_url"))
        assertEquals("示例文章", started.getStringExtra("source_title"))
    }
}
