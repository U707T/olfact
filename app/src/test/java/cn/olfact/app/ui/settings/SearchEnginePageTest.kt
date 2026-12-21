package cn.olfact.app.ui.settings

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.app.link.SearchEngines
import cn.olfact.app.ui.settings.pages.SearchEngineFragment
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * 搜索引擎管理页（[SearchEngineFragment]）Robolectric 回归（审计 P2-15）。
 *
 * - 页头「搜索引擎」+「添加」；列表显示名称/模板，默认引擎带「默认」标记；
 * - 点按条目打开编辑弹窗，改名称/模板保存后立即写回 `ui.search_engines` 并重画列表；
 * - 缺 %s 的模板被拦下（弹窗不关、输入框标错）；
 * - 长按条目出现「编辑/上移/下移/设为默认/删除」，设为默认与排序立即生效；
 * - 删除默认引擎后默认自动回退第一条；只剩一个引擎时拒绝删除并提示；
 * - 打开页面时旧 `ui.search_custom` 一次性迁移成「自定义」引擎。
 *
 * 注意：这里初始化真实 [AppSettings]（Robolectric 临时目录 DataStore），结束后 reset。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class SearchEnginePageTest {

    @Before
    fun setUp() {
        AppSettings.init(ApplicationProvider.getApplicationContext())
        AppSettings.reset()
        idle()
    }

    @After
    fun tearDown() {
        runCatching { ShadowDialog.getShownDialogs().forEach { if (it.isShowing) it.dismiss() } }
        AppSettings.reset()
        idle()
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

    private fun texts(root: View): List<String> =
        allViews(root).filterIsInstance<TextView>().map { it.text.toString() }

    private fun launch(): Pair<FragmentActivity, View> {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val fragment = SearchEngineFragment()
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .commitNow()
        idle()
        return activity to fragment.requireView()
    }

    private fun engineRow(root: View, id: String): View =
        allViews(root).firstOrNull { it.tag == "search-engine-$id" }
            ?: error("找不到引擎行：$id")

    private fun badge(root: View, id: String): View? =
        allViews(root).firstOrNull { it.tag == "search-default-badge-$id" }

    /** 当前弹窗里点指定文案的按钮/条目。 */
    private fun clickText(dialogText: String) {
        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull("应已弹出对话框", dialog)
        val target = allViews(dialog.window!!.decorView)
            .filterIsInstance<TextView>()
            .firstOrNull { it.text.toString() == dialogText }
            ?: error("对话框里找不到：$dialogText")
        target.performClick()
        idle()
    }

    private fun dialogEditTexts(): List<EditText> {
        val dialog = ShadowDialog.getLatestDialog()
        assertNotNull("应已弹出对话框", dialog)
        return allViews(dialog.window!!.decorView).filterIsInstance<EditText>()
    }

    // ---------------------------------------------------------------- 列表渲染

    @Test
    fun `列表显示内置三家与默认标记`() {
        val (_, root) = launch()

        assertTrue("页头应为搜索引擎", texts(root).contains("搜索引擎"))
        assertTrue("页头应有添加按钮", texts(root).contains("添加"))
        listOf("百度", "必应", "Google").forEach { name ->
            assertTrue("列表缺少内置引擎：$name", texts(root).contains(name))
        }
        assertNotNull("默认引擎应有「默认」标记", badge(root, "baidu"))
        assertTrue("列表应显示模板", texts(root).any { it.contains("https://www.baidu.com/s?wd=%s") })
        assertEquals(3, SearchEngines.all.size)
    }

    @Test
    fun `分组条筛选只显示该组引擎`() {
        SearchEngines.save(
            listOf(
                SearchEngines.Engine("a", "Alpha", "https://a.example/?q=%s", group = "常用"),
                SearchEngines.Engine("b", "Beta", "https://b.example/?q=%s", group = "工作"),
                SearchEngines.Engine("c", "Gamma", "https://c.example/?q=%s")
            ),
            "a"
        )
        val (_, root) = launch()
        assertNotNull("有分组时应显示分组条", root.findViewWithTag<View>("search-group-bar"))
        assertNotNull("应有全部 chip", root.findViewWithTag<View>("search-group-all"))

        root.findViewWithTag<View>("search-group-常用")!!.performClick()
        idle()

        assertNotNull("常用组应保留 Alpha", root.findViewWithTag<View>("search-engine-a"))
        assertNull("工作组的 Beta 应被筛掉", root.findViewWithTag<View>("search-engine-b"))
        assertNull("未分组的 Gamma 应被筛掉", root.findViewWithTag<View>("search-engine-c"))
    }

    // ---------------------------------------------------------------- 增 / 改

    @Test
    fun `添加自定义引擎后立即写回并显示`() {
        val (_, root) = launch()

        allViews(root).filterIsInstance<TextView>().first { it.text.toString() == "添加" }.performClick()
        idle()
        val fields = dialogEditTexts()
        assertEquals("编辑弹窗应有名称/URL/分组/颜色四个输入框", 4, fields.size)
        fields[0].setText("知乎")
        fields[1].setText("https://www.zhihu.com/search?q=%s")
        clickText("保存")

        val all = SearchEngines.all
        assertEquals(4, all.size)
        assertEquals("知乎", all.last().name)
        assertEquals("https://www.zhihu.com/search?q=%s", all.last().template)
        assertTrue("列表应刷新出新引擎", texts(root).contains("知乎"))
        assertTrue(AppSettings.get(K.SEARCH_ENGINES).contains("知乎"))
        // 默认引擎不变（新增不加塞）
        assertEquals("baidu", SearchEngines.defaultId())
    }

    @Test
    fun `点按编辑引擎并保存修改`() {
        val (_, root) = launch()

        engineRow(root, "bing").performClick()
        idle()
        val fields = dialogEditTexts()
        assertEquals("必应", fields[0].text.toString())
        assertEquals("https://www.bing.com/search?q=%s", fields[1].text.toString())
        fields[0].setText("必应搜索")
        fields[1].setText("https://cn.bing.com/search?q=%s")
        clickText("保存")

        val bing = SearchEngines.all.first { it.id == "bing" }
        assertEquals("必应搜索", bing.name)
        assertEquals("https://cn.bing.com/search?q=%s", bing.template)
        assertTrue("列表应显示新名称", texts(root).contains("必应搜索"))
        assertEquals("https://cn.bing.com/search?q=hi", SearchEngines.searchUrlFor("hi", "bing"))
    }

    @Test
    fun `缺乏占位符的模板被拦下`() {
        val (_, root) = launch()

        allViews(root).filterIsInstance<TextView>().first { it.text.toString() == "添加" }.performClick()
        idle()
        val fields = dialogEditTexts()
        fields[0].setText("坏引擎")
        fields[1].setText("https://example.com/search")
        clickText("保存")

        assertTrue("校验失败时弹窗不能关闭", ShadowDialog.getLatestDialog().isShowing)
        assertNotNull("输入框应标出错误", fields[1].error)
        assertEquals(3, SearchEngines.all.size)
        assertTrue(AppSettings.get(K.SEARCH_ENGINES).isEmpty())
    }

    // ---------------------------------------------------------------- 默认 / 排序 / 删除

    @Test
    fun `长按可设为默认与上移`() {
        val (_, root) = launch()

        engineRow(root, "bing").performLongClick()
        idle()
        assertTrue(texts(ShadowDialog.getLatestDialog().window!!.decorView).containsAll(
            listOf("编辑", "上移", "下移", "设为默认", "删除")
        ))
        clickText("设为默认")
        assertEquals("bing", SearchEngines.defaultId())
        assertEquals("bing", AppSettings.get(K.SEARCH_ENGINE))
        assertNotNull("默认标记应移动到必应", badge(root, "bing"))

        engineRow(root, "bing").performLongClick()
        idle()
        clickText("上移")
        idle()
        assertEquals(listOf("bing", "baidu", "google"), SearchEngines.all.map { it.id })
        assertEquals(
            "https://www.bing.com/search?q=hi",
            SearchEngines.searchUrlFor("hi")
        )
    }

    @Test
    fun `删除默认引擎后第一条自动成为默认`() {
        SearchEngines.save(
            listOf(
                SearchEngines.Engine("a", "Alpha", "https://a.example/?q=%s"),
                SearchEngines.Engine("b", "Beta", "https://b.example/?q=%s")
            ),
            "a"
        )
        val (_, root) = launch()
        assertNotNull(badge(root, "a"))

        engineRow(root, "a").performLongClick()
        idle()
        clickText("删除")
        clickText("删除")

        assertEquals(listOf("b"), SearchEngines.all.map { it.id })
        assertEquals("b", SearchEngines.defaultId())
        assertNotNull("剩下的引擎应自动带默认标记", badge(root, "b"))
    }

    @Test
    fun `只剩一个引擎时拒绝删除并提示`() {
        SearchEngines.save(
            listOf(SearchEngines.Engine("only", "Only", "https://only.example/?q=%s")),
            "only"
        )
        val (_, root) = launch()

        engineRow(root, "only").performLongClick()
        idle()
        clickText("删除")

        // 删除被拒绝：列表不变，也不会再弹二次确认框（提示文案走 Nav.toast，无宿主时不渲染）。
        assertEquals(1, SearchEngines.all.size)
        assertEquals("only", SearchEngines.all.single().id)
        assertTrue(
            "拒绝删除时不应出现二次确认框",
            ShadowDialog.getShownDialogs().none { it.isShowing }
        )
    }

    // ---------------------------------------------------------------- 旧设置迁移

    @Test
    fun `打开页面时把旧自定义模板迁移成一条引擎`() {
        AppSettings.set(K.SEARCH_CUSTOM, "https://s.example.com/?q=%s")
        AppSettings.set(K.SEARCH_ENGINE, "custom")

        val (_, root) = launch()

        assertEquals(4, SearchEngines.all.size)
        assertEquals(SearchEngines.LEGACY_CUSTOM_ID, SearchEngines.all.last().id)
        assertTrue("列表应出现迁移来的自定义引擎", texts(root).contains("自定义"))
        assertTrue("迁移应落盘", AppSettings.get(K.SEARCH_ENGINES).isNotBlank())
        assertEquals("custom", SearchEngines.defaultId())
        assertEquals("https://s.example.com/?q=hi", SearchEngines.searchUrlFor("hi"))
    }
}
