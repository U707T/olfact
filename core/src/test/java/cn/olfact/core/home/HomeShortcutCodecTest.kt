package cn.olfact.core.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeShortcutCodecTest {

    @Test
    fun roundTripKeepsAllFields() {
        val list = listOf(HomeShortcut("custom-1", "知乎", "https://www.zhihu.com", "star"))
        val encoded = HomeShortcutCodec.encode(list)
        assertEquals(list, HomeShortcutCodec.decode(encoded))
    }

    @Test
    fun decodeEmptyOrBrokenJsonReturnsEmpty() {
        assertTrue(HomeShortcutCodec.decode(null).isEmpty())
        assertTrue(HomeShortcutCodec.decode("").isEmpty())
        assertTrue(HomeShortcutCodec.decode("not json").isEmpty())
        assertTrue(HomeShortcutCodec.decode("[{").isEmpty())
        // 缺 url 的项要被丢掉，而不是变成点不动的空格子。
        assertTrue(HomeShortcutCodec.decode("""[{"name":"x","url":""}]""").isEmpty())
    }

    @Test
    fun decodeToleratesEscapesAndExtraFields() {
        val json = """
            [{"id":"a","name":"A\"B\\C\nD","url":"https://example.com/?q=1&r=2","icon":"globe","extra":123}]
        """.trimIndent()
        val decoded = HomeShortcutCodec.decode(json)
        assertEquals(1, decoded.size)
        // 名称会把换行归一成空格（sanitizeName），避免首页文字被撑成两行。
        assertEquals("A\"B\\C D", decoded[0].name)
        assertEquals("https://example.com/?q=1&r=2", decoded[0].url)
        assertEquals("globe", decoded[0].icon)
    }

    @Test
    fun decodeCapsAtMaxCustom() {
        val json = (1..5).joinToString(",", "[", "]") {
            """{"id":"c$it","name":"n$it","url":"https://e$it.com"}"""
        }
        assertEquals(HomeShortcutCodec.MAX_CUSTOM, HomeShortcutCodec.decode(json).size)
    }

    @Test
    fun addUpdateRemove() {
        var list = HomeShortcutCodec.add(emptyList(), " 维基 ", "zh.wikipedia.org")
        assertEquals(1, list.size)
        assertEquals("https://zh.wikipedia.org", list[0].url)
        assertEquals("维基", list[0].name)

        // 已达上限后不再添加（首页那一行放不下第 6 格）。
        list = HomeShortcutCodec.add(list, "第二个", "https://example.com")
        assertEquals(1, list.size)

        list = HomeShortcutCodec.update(list, list[0].id, "维基百科", "https://zh.wikipedia.org/wiki", "globe")
        assertEquals("维基百科", list[0].name)
        assertEquals("https://zh.wikipedia.org/wiki", list[0].url)
        assertEquals("globe", list[0].icon)

        list = HomeShortcutCodec.remove(list, list[0].id)
        assertTrue(list.isEmpty())
    }

    @Test
    fun updateWithInvalidUrlKeepsOldValue() {
        val list = listOf(HomeShortcut("a", "A", "https://a.com"))
        val updated = HomeShortcutCodec.update(list, "a", "B", "javascript:alert(1)", "")
        assertEquals("https://a.com", updated[0].url)
        assertEquals("A", updated[0].name)
    }

    @Test
    fun normalizeUrl() {
        assertEquals("https://example.com", HomeShortcutCodec.normalizeUrl("example.com"))
        assertEquals("https://example.com/a?b=1", HomeShortcutCodec.normalizeUrl("  https://example.com/a?b=1  "))
        assertEquals("http://example.com", HomeShortcutCodec.normalizeUrl("http://example.com"))
        assertNull(HomeShortcutCodec.normalizeUrl(""))
        assertNull(HomeShortcutCodec.normalizeUrl("   "))
        assertNull(HomeShortcutCodec.normalizeUrl("javascript:alert(1)"))
        assertNull(HomeShortcutCodec.normalizeUrl("file:///sdcard/a.html"))
        assertNull(HomeShortcutCodec.normalizeUrl("no-dot-host"))
        assertNull(HomeShortcutCodec.normalizeUrl("https://"))
        assertNull(HomeShortcutCodec.normalizeUrl("https://exa mple.com"))
    }

    @Test
    fun sanitizeIcon() {
        assertEquals("", HomeShortcutCodec.sanitizeIcon(""))
        assertEquals("star", HomeShortcutCodec.sanitizeIcon(" star "))
        assertEquals("https://cdn.example.com/i.png", HomeShortcutCodec.sanitizeIcon("https://cdn.example.com/i.png"))
        assertEquals("", HomeShortcutCodec.sanitizeIcon("javascript:alert(1)"))
        assertEquals("", HomeShortcutCodec.sanitizeIcon("file:///a.png"))
        assertEquals("", HomeShortcutCodec.sanitizeIcon("unknown-key"))
    }

    @Test
    fun sanitizeName() {
        assertEquals("快捷方式", HomeShortcutCodec.sanitizeName("   "))
        assertEquals("A B", HomeShortcutCodec.sanitizeName("A\nB"))
        val long = "一二三四五六七八九十"
        assertEquals(HomeShortcutCodec.NAME_MAX, HomeShortcutCodec.sanitizeName(long).length)
    }
}
