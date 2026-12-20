package cn.olfact.app.link

import androidx.test.core.app.ApplicationProvider
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * `ui.search_engines` 的落盘/回读回归（Robolectric：需要真实 org.json 与 DataStore）。
 *
 * 覆盖审计 P2-15 的数据面：
 * - JSON 往返（含可选 color/group）；
 * - 空串 / 坏 JSON / 空数组 / 字段缺失 → 回退内置三家；
 * - [SearchEngines.save] 立即改变 [SearchEngines.all] 与默认引擎；
 * - 删除默认引擎后默认回退列表第一个；
 * - 旧 `ui.search_custom` 一次性迁移成「自定义」引擎并落盘，不重复迁移。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SearchEnginesStoreTest {

    @Before
    fun setUp() {
        AppSettings.init(ApplicationProvider.getApplicationContext())
        AppSettings.reset()
    }

    @After
    fun tearDown() {
        AppSettings.reset()
    }

    @Test
    fun `JSON 往返保留名称模板与可选字段`() {
        val list = listOf(
            SearchEngines.Engine("a", "Alpha", "https://a.example/?q=%s", "#3B82F6", "常用"),
            SearchEngines.Engine("b", "Beta", "https://b.example/search?q=%s")
        )
        val raw = SearchEngines.encode(list)
        assertEquals(list, SearchEngines.decode(raw))
    }

    @Test
    fun `空串坏档空数组与缺字段都返回 null`() {
        assertNull(SearchEngines.decode(""))
        assertNull(SearchEngines.decode("   "))
        assertNull(SearchEngines.decode("not json"))
        assertNull(SearchEngines.decode("{}"))
        assertNull(SearchEngines.decode("[]"))
        assertNull(SearchEngines.decode("""[{"id":"a"}]"""))
        assertNull(SearchEngines.decode("""[{"id":"","name":"A","template":"https://a/?q=%s"}]"""))
    }

    @Test
    fun `坏档与空设置都回退内置三家`() {
        assertEquals(SearchEngines.builtIn, SearchEngines.all)
        assertEquals("baidu", SearchEngines.defaultId())

        AppSettings.set(K.SEARCH_ENGINES, "{broken json")
        assertEquals(SearchEngines.builtIn, SearchEngines.all)
        assertEquals("https://www.baidu.com/s?wd=hi", SearchEngines.searchUrlFor("hi"))

        AppSettings.set(K.SEARCH_ENGINES, "[]")
        assertEquals(SearchEngines.builtIn, SearchEngines.all)
    }

    @Test
    fun `保存后列表与默认引擎立即生效`() {
        val list = listOf(
            SearchEngines.Engine("x", "X 搜索", "https://x.example/?q=%s"),
            SearchEngines.Engine("y", "Y 搜索", "https://y.example/?q=%s")
        )
        SearchEngines.save(list, "y")

        assertEquals(list, SearchEngines.all)
        assertEquals("y", SearchEngines.defaultId())
        assertEquals("y", SearchEngines.defaultEngine().id)
        assertEquals("https://y.example/?q=hi", SearchEngines.searchUrlFor("hi"))
        // 带空格的关键词不是网址，整串进入搜索；空格编码成 +。
        assertEquals("https://y.example/?q=hello+hi", SearchEngines.urlFor("hello hi", "y"))
        assertTrue(AppSettings.get(K.SEARCH_ENGINES).contains("\"y\""))
    }

    @Test
    fun `保存空列表回退内置并把默认修正为合法 id`() {
        SearchEngines.save(emptyList(), "nope")
        assertEquals(SearchEngines.builtIn, SearchEngines.all)
        assertEquals("baidu", AppSettings.get(K.SEARCH_ENGINE))
        assertEquals("baidu", SearchEngines.defaultId())
    }

    @Test
    fun `默认引擎 id 失效时回退列表第一个`() {
        SearchEngines.save(
            listOf(
                SearchEngines.Engine("a", "A", "https://a.example/?q=%s"),
                SearchEngines.Engine("b", "B", "https://b.example/?q=%s")
            ),
            "a"
        )
        // 模拟旧默认值指向已删除的引擎
        AppSettings.set(K.SEARCH_ENGINE, "deleted")
        assertEquals("a", SearchEngines.defaultId())
        assertEquals("https://a.example/?q=hi", SearchEngines.searchUrlFor("hi"))
    }

    @Test
    fun `删除默认引擎后自动把第一个设为默认`() {
        SearchEngines.save(
            listOf(
                SearchEngines.Engine("a", "A", "https://a.example/?q=%s"),
                SearchEngines.Engine("b", "B", "https://b.example/?q=%s")
            ),
            "a"
        )
        val next = SearchEngines.delete(SearchEngines.all, "a")!!
        SearchEngines.save(next, AppSettings.get(K.SEARCH_ENGINE))

        assertEquals(listOf("b"), SearchEngines.all.map { it.id })
        assertEquals("b", SearchEngines.defaultId())
        assertEquals("b", AppSettings.get(K.SEARCH_ENGINE))
    }

    @Test
    fun `旧自定义模板迁移成自定义引擎并落盘一次`() {
        AppSettings.set(K.SEARCH_CUSTOM, "https://s.example.com/?q=%s")
        AppSettings.set(K.SEARCH_ENGINE, "custom")

        // 未迁移前：虚拟列表已能用旧模板搜索（兼容老安装直接点搜索）。
        assertEquals(SearchEngines.builtIn.size + 1, SearchEngines.all.size)
        assertEquals(SearchEngines.LEGACY_CUSTOM_ID, SearchEngines.all.last().id)
        assertEquals("custom", SearchEngines.defaultId())
        assertEquals("https://s.example.com/?q=hi", SearchEngines.searchUrlFor("hi"))
        assertTrue("首读不应写盘", AppSettings.get(K.SEARCH_ENGINES).isEmpty())

        // 打开管理页 → 落成一条自定义引擎。
        SearchEngines.ensureMigrated()
        assertTrue(AppSettings.get(K.SEARCH_ENGINES).isNotBlank())
        assertEquals(SearchEngines.builtIn.size + 1, SearchEngines.all.size)
        assertEquals(SearchEngines.LEGACY_CUSTOM_ID, SearchEngines.all.last().id)
        assertEquals("custom", SearchEngines.defaultId())

        // 再调一次不重复追加。
        SearchEngines.ensureMigrated()
        assertEquals(SearchEngines.builtIn.size + 1, SearchEngines.all.size)
    }

    @Test
    fun `旧模板非法时不做迁移`() {
        AppSettings.set(K.SEARCH_CUSTOM, "https://s.example.com/")
        SearchEngines.ensureMigrated()
        assertTrue(AppSettings.get(K.SEARCH_ENGINES).isEmpty())
        assertEquals(SearchEngines.builtIn, SearchEngines.all)
    }
}
