package cn.olfact.app.ui.auditui

import cn.olfact.app.link.BookmarkHtml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 书签导入解析（审计 2026-12-22）：Chrome 与 Firefox 的导出格式都要能认，
 * HREF 的双引号 / 单引号 / 无引号三种写法、`<DT>` 后空白、文件夹嵌套与实体反转义。
 */
class BookmarkHtmlTest {

    @Test
    fun `parses chrome export with folders and titles`() {
        val html = """
            <!DOCTYPE NETSCAPE-Bookmark-file-1>
            <DL><p>
                <DT><H3>书签栏</H3>
                <DL><p>
                    <DT><A HREF="https://example.com/" ADD_DATE="1700000000">示例站点</A>
                    <DT><H3>子目录</H3>
                    <DL><p>
                        <DT><A HREF="https://inner.example/" ADD_DATE="1700000001">内层</A>
                    </DL><p>
                </DL><p>
                <DT><A HREF="https://root.example/">根目录条目</A>
            </DL><p>
        """.trimIndent()

        val entries = BookmarkHtml.parse(html)

        assertEquals(3, entries.size)
        assertEquals("示例站点", entries[0].title)
        assertEquals("https://example.com/", entries[0].url)
        assertEquals("书签栏", entries[0].folder)
        assertEquals("书签栏/子目录", entries[1].folder)
        assertEquals("根目录条目", entries[2].title)
        assertEquals("默认", entries[2].folder)
    }

    @Test
    fun `accepts unquoted and single quoted href`() {
        val html = """
            <DL><p>
                <DT><A HREF=https://plain.example/a>无引号</A>
                <DT><A HREF='https://single.example/b'>单引号</A>
                <DT> <A HREF="https://space.example/c">标签间有空白</A>
            </DL><p>
        """.trimIndent()

        val entries = BookmarkHtml.parse(html)

        assertEquals(
            listOf("https://plain.example/a", "https://single.example/b", "https://space.example/c"),
            entries.map { it.url }
        )
        assertEquals(listOf("无引号", "单引号", "标签间有空白"), entries.map { it.title })
    }

    @Test
    fun `decodes entities once and falls back to url when title is blank`() {
        val html = """
            <DL><p>
                <DT><A HREF="https://a.example/?x=1&amp;y=2">A &amp;amp; B</A>
                <DT><A HREF="https://b.example/"></A>
            </DL><p>
        """.trimIndent()

        val entries = BookmarkHtml.parse(html)

        assertEquals("https://a.example/?x=1&y=2", entries[0].url)
        // 只解一次：&amp;amp; → &amp;（不会被解成 &）
        assertEquals("A &amp; B", entries[0].title)
        assertEquals("https://b.example/", entries[1].title)
    }

    @Test
    fun `honours the item limit`() {
        val html = buildString {
            append("<DL><p>")
            repeat(20) { i -> append("<DT><A HREF=\"https://x.example/$i\">T$i</A>") }
            append("</DL><p>")
        }

        val entries = BookmarkHtml.parse(html, limit = 5)

        assertEquals(5, entries.size)
        assertEquals("https://x.example/0", entries.first().url)
    }

    @Test
    fun `returns empty for blank or non-bookmark html`() {
        assertTrue(BookmarkHtml.parse("").isEmpty())
        assertTrue(BookmarkHtml.parse("<html><body>hello</body></html>").isEmpty())
    }
}
