package cn.olfact.app.ui.browser

import org.junit.Assert.assertEquals
import org.junit.Test

/** GM_xhr 回包必须回到原 WebView；旧渲染器或已销毁页面即使已排队也要丢弃。 */
class GmEmitRouterTest {

    private class Page(val name: String)

    @Test
    fun `async result is evaluated only on its originating live view`() {
        val first = Page("first")
        val second = Page("second")
        var current: Page? = first
        val delivered = mutableListOf<String>()
        val router = GmEmitRouter<Page>(
            current = { current },
            evaluate = { page, js -> delivered += "${page.name}:$js" }
        )

        router.emitterFor(first)("first-result")
        router.emitterFor(second)("second-result")
        assertEquals(listOf("first:first-result"), delivered)
    }

    @Test
    fun `late result queued before renderer replacement is dropped`() {
        val oldView = Page("old")
        val newView = Page("new")
        var current: Page? = oldView
        val delivered = mutableListOf<String>()
        val pending = ArrayDeque<() -> Unit>()
        val router = GmEmitRouter<Page>(
            current = { current },
            evaluate = { page, js -> delivered += "${page.name}:$js" },
            post = { task -> pending.addLast(task) }
        )

        router.emitterFor(oldView)("stale-result")
        // 模拟 renderer gone -> web=null -> recoverView 创建 newView；旧回调随后才在主线程执行。
        current = newView
        while (pending.isNotEmpty()) pending.removeFirst().invoke()

        assertEquals(emptyList<String>(), delivered)
        router.emitterFor(newView)("fresh-result")
        while (pending.isNotEmpty()) pending.removeFirst().invoke()
        assertEquals(listOf("new:fresh-result"), delivered)
    }

    @Test
    fun `destroyed surface with no current view drops queued results`() {
        val view = Page("dying")
        var current: Page? = view
        val delivered = mutableListOf<String>()
        val pending = ArrayDeque<() -> Unit>()
        val router = GmEmitRouter<Page>(
            current = { current },
            evaluate = { page, js -> delivered += "${page.name}:$js" },
            post = { task -> pending.addLast(task) }
        )

        router.emitterFor(view)("late-result")
        current = null
        while (pending.isNotEmpty()) pending.removeFirst().invoke()
        assertEquals(emptyList<String>(), delivered)
    }
}
