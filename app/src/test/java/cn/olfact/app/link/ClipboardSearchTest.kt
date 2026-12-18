package cn.olfact.app.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardSearchTest {

    @Test
    fun `空白剪贴板不产生候选`() {
        assertNull(ClipboardSearch.normalize(null))
        assertNull(ClipboardSearch.normalize(" \n\t "))
        assertNull(ClipboardSearch.target(""))
        assertNull(ClipboardSearch.target(" \n "))
    }

    @Test
    fun `清理首尾空白并限制最大输入长度`() {
        assertEquals("example.com/a", ClipboardSearch.normalize("  example.com/a \n"))
        val long = "a".repeat(5_000)
        assertEquals(ClipboardSearch.MAX_INPUT_CHARS, ClipboardSearch.normalize(long)?.length)
    }

    @Test
    fun `分享文本里的链接只提取一条并可打开`() {
        val target = ClipboardSearch.target("看这个 https://example.com/a?x=1。还有 https://example.org/b")
        assertEquals(ClipboardSearch.Target.Open("https://example.com/a?x=1"), target)
    }

    @Test
    fun `纯文本点击后搜索原文`() {
        val target = ClipboardSearch.target("  嗅觉 浏览器  \n 怎么设置  ")
        assertEquals(ClipboardSearch.Target.Search("嗅觉 浏览器  \n 怎么设置"), target)
    }

    @Test
    fun `候选标题取首行八十字符且详情截到三百字符`() {
        val multiLine = "第一行标题\n第二行内容"
        assertEquals("第一行标题", ClipboardSearch.title(multiLine))
        assertEquals(multiLine, ClipboardSearch.detail(multiLine))

        val long = "标".repeat(420)
        assertEquals(ClipboardSearch.MAX_TITLE_CHARS, ClipboardSearch.title(long).length)
        assertEquals(ClipboardSearch.MAX_DETAIL_CHARS, ClipboardSearch.detail(long).length)
    }

    @Test
    fun `被截断的末尾不会留下半截链接`() {
        val clip = "a".repeat(ClipboardSearch.MAX_INPUT_CHARS - 5) + "https://example.com"
        val normalized = ClipboardSearch.normalize(clip)!!
        assertEquals(ClipboardSearch.MAX_INPUT_CHARS, normalized.length)
        assertTrue(ClipboardSearch.target(normalized) is ClipboardSearch.Target.Search)
    }

    @Test
    fun `直接传入超长剪贴板时搜索结果也会截断`() {
        val target = ClipboardSearch.target("查".repeat(5_000)) as ClipboardSearch.Target.Search
        assertEquals(ClipboardSearch.MAX_INPUT_CHARS, target.query.length)
    }
}
