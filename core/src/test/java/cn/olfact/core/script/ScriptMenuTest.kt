package cn.olfact.core.script

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * rc28 F 组：GM_registerMenuCommand 注册表 + 执行入口（纯 JVM）。
 */
class ScriptMenuTest {

    @Test
    fun `注册返回 id 并能按脚本列出`() {
        val store = ScriptMenuStore()
        val first = store.register("s1", "脚本一", "打开设置", "https://a.example/1")
        val second = store.register("s1", "脚本一", "刷新", "https://a.example/1")
        assertNotNull(first)
        assertNotNull(second)
        assertEquals(2, store.count())
        assertEquals(listOf("打开设置", "刷新"), store.listFor("s1").map { it.caption })
        assertTrue(store.register("s2", "脚本二", "别的", "https://b.example/") != null)
        assertEquals(2, store.listFor("s1").size)
    }

    @Test
    fun `同名命令后注册覆盖先注册`() {
        val store = ScriptMenuStore()
        val first = store.register("s1", "脚本", "提交", "https://a.example/")!!
        val second = store.register("s1", "脚本", "提交", "https://a.example/2")!!
        assertFalse("旧 id 要失效", store.unregister(first))
        assertEquals(1, store.count())
        assertEquals(second, store.list().single().id)
        assertEquals("https://a.example/2", store.list().single().pageUrl)
    }

    @Test
    fun `空标题与空脚本 id 拒绝注册`() {
        val store = ScriptMenuStore()
        assertNull(store.register("", "脚本", "x", "https://a.example/"))
        assertNull(store.register("s1", "脚本", "   ", "https://a.example/"))
        assertEquals(0, store.count())
    }

    @Test
    fun `单个脚本注册数量有上限`() {
        val store = ScriptMenuStore()
        repeat(ScriptMenuStore.MAX_PER_SCRIPT + 5) { index ->
            store.register("s1", "脚本", "命令$index", "https://a.example/")
        }
        assertEquals(ScriptMenuStore.MAX_PER_SCRIPT, store.listFor("s1").size)
    }

    @Test
    fun `删除脚本时清空它的命令且不影响别人`() {
        val store = ScriptMenuStore()
        store.register("s1", "一", "a", "https://a.example/")
        store.register("s1", "一", "b", "https://a.example/")
        store.register("s2", "二", "c", "https://b.example/")
        assertEquals(2, store.clear("s1"))
        assertEquals(0, store.listFor("s1").size)
        assertEquals(1, store.listFor("s2").size)
        store.clearAll()
        assertEquals(0, store.count())
    }

    @Test
    fun `执行命令注入调用并在页面回调存在时报告 STARTED`() {
        val store = ScriptMenuStore()
        val command = store.list().firstOrNull() ?: run {
            store.register("s1", "脚本", "执行我", "https://a.example/page")
            store.list().single()
        }
        var injected = ""
        val results = ArrayList<ScriptMenuRunner.Result>()
        ScriptMenuRunner.run(
            command = command,
            currentUrl = { "https://a.example/other" },
            evaluate = { js, callback ->
                injected = js
                callback("true")
            },
            onResult = { results.add(it) }
        )
        assertTrue("注入的脚本要调用 __olfactGmMenuInvoke", injected.contains("__olfactGmMenuInvoke"))
        assertTrue(injected.contains(command.id))
        assertEquals(listOf(ScriptMenuRunner.Result.STARTED), results)
    }

    @Test
    fun `换到别的站点时拒绝执行`() {
        val store = ScriptMenuStore()
        store.register("s1", "脚本", "命令", "https://a.example/page")
        val command = store.list().single()
        val results = ArrayList<ScriptMenuRunner.Result>()
        var evaluated = false
        ScriptMenuRunner.run(
            command = command,
            currentUrl = { "https://b.example/page" },
            evaluate = { _, _ -> evaluated = true },
            onResult = { results.add(it) }
        )
        assertFalse("站点不符不能注入", evaluated)
        assertEquals(listOf(ScriptMenuRunner.Result.WRONG_SITE), results)
    }

    @Test
    fun `没有网页或回调不存在时给出明确结果`() {
        val store = ScriptMenuStore()
        store.register("s1", "脚本", "命令", "https://a.example/page")
        val command = store.list().single()
        val results = ArrayList<ScriptMenuRunner.Result>()
        ScriptMenuRunner.run(command, { null }, { _, callback -> callback("") }, { results.add(it) })
        assertEquals(ScriptMenuRunner.Result.NO_PAGE, results.single())

        results.clear()
        ScriptMenuRunner.run(
            command,
            { "https://a.example/page" },
            { _, callback -> callback("false") },
            { results.add(it) }
        )
        assertEquals(ScriptMenuRunner.Result.CALLBACK_MISSING, results.single())
    }

    @Test
    fun `站点比较只看 host`() {
        assertTrue(ScriptMenuRunner.sameSite("https://a.example/x", "http://a.example/y"))
        assertFalse(ScriptMenuRunner.sameSite("https://a.example/x", "https://sub.a.example/y"))
        assertFalse(ScriptMenuRunner.sameSite("about:blank", "https://a.example/"))
        assertEquals("a.example", ScriptMenuRunner.hostOf("https://a.example:8443/path"))
        assertNull(ScriptMenuRunner.hostOf("about:blank"))
    }
}
