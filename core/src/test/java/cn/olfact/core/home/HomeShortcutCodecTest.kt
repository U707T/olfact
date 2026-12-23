package cn.olfact.core.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeShortcutCodecTest {

    @Test
    fun roundTripKeepsAllFields() {
        val list = listOf(
            HomeShortcut("custom-1", "知乎", "https://www.zhihu.com", "star"),
            HomeShortcut("custom-2", "长风破浪会有时", "李白", "color://FF62A6FB", HomeShortcutType.POETRY)
        )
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
        val json = (1..(HomeShortcutCodec.MAX_CUSTOM + 5)).joinToString(",", "[", "]") {
            """{"id":"c$it","name":"n$it","url":"https://e$it.com"}"""
        }
        assertEquals(HomeShortcutCodec.MAX_CUSTOM, HomeShortcutCodec.decode(json).size)
    }

    @Test
    fun decodeKeepsSeveralCustomShortcutsAndDefaultsLegacyType() {
        val json = (1..5).joinToString(",", "[", "]") {
            """{"id":"c$it","name":"n$it","url":"https://e$it.com"}"""
        }
        val decoded = HomeShortcutCodec.decode(json)
        assertEquals(5, decoded.size)
        assertTrue(decoded.all { it.type == HomeShortcutType.DEFAULT })
    }

    @Test
    fun addUpdateRemove() {
        var list = HomeShortcutCodec.add(emptyList(), " 维基 ", "zh.wikipedia.org")
        assertEquals(1, list.size)
        assertEquals("https://zh.wikipedia.org", list[0].url)
        assertEquals("维基", list[0].name)

        // 圆网格可以一直往下加；旧实现的 MAX_CUSTOM=1 限制已经去掉。
        list = HomeShortcutCodec.add(list, "第二个", "https://example.com")
        assertEquals(2, list.size)
        assertEquals("https://example.com", list[1].url)

        list = HomeShortcutCodec.update(list, list[0].id, "维基百科", "https://zh.wikipedia.org/wiki", "globe")
        assertEquals("维基百科", list[0].name)
        assertEquals("https://zh.wikipedia.org/wiki", list[0].url)
        assertEquals("globe", list[0].icon)

        list = HomeShortcutCodec.update(list, list[1].id, "长风破浪会有时", "李白", "", HomeShortcutType.POETRY)
        assertEquals(HomeShortcutType.POETRY, list[1].type)
        assertEquals("李白", list[1].url)

        list = HomeShortcutCodec.remove(list, list[0].id)
        assertEquals(1, list.size)
    }

    @Test
    fun updateWithInvalidUrlKeepsOldValue() {
        val list = listOf(HomeShortcut("a", "A", "https://a.com"))
        val updated = HomeShortcutCodec.update(list, "a", "B", "javascript:alert(1)", "")
        assertEquals("https://a.com", updated[0].url)
        assertEquals("A", updated[0].name)
    }

    @Test
    fun updateWithUnchangedContentReturnsSameList() {
        // 编辑弹窗“什么都没改直接点确认”走的就是这条：update 原样返回旧列表（内容完全相同）。
        // 落盘层据此把“没有变化”按保存成功处理（见 HomeShortcutStore.mutate 的 noChangeIsSuccess），
        // 不能再像旧实现那样一律当失败、提示「保存失败」并且不关弹窗。
        val list = listOf(HomeShortcut("a", "A", "https://a.com", "star"))
        assertEquals(list, HomeShortcutCodec.update(list, "a", "A", "https://a.com", "star"))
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
        assertEquals("color://FF62A6FB", HomeShortcutCodec.sanitizeIcon("color://FF62A6FB"))
        assertEquals("color://FF62A6FB", HomeShortcutCodec.sanitizeIcon("#62A6FB"))
        assertEquals("", HomeShortcutCodec.sanitizeIcon("#GGGGGG"))
    }

    @Test
    fun colorIconsRoundTripAndDisplayAsHex() {
        assertEquals(0xFF62A6FB.toInt(), HomeShortcutCodec.colorArgb("color://FF62A6FB"))
        assertEquals(0xFF62A6FB.toInt(), HomeShortcutCodec.colorArgb("#62A6FB"))
        assertEquals(0xFF62A6FB.toInt(), HomeShortcutCodec.colorArgb("color://${0xFF62A6FB.toInt()}"))
        assertEquals("#62A6FB", HomeShortcutCodec.iconDisplay("color://FF62A6FB"))
        assertEquals("star", HomeShortcutCodec.iconDisplay("star"))
        assertEquals("纯色", HomeShortcutCodec.iconLabel("color://FF62A6FB"))
    }

    @Test
    fun nonDefaultTypesAllowFreeTextAndDefaultStillRequiresHttpUrl() {
        val poetry = HomeShortcutCodec.add(
            emptyList(),
            "长风破浪会有时，直挂云帆济沧海",
            "李白",
            "",
            HomeShortcutType.POETRY
        )
        assertEquals(1, poetry.size)
        assertEquals("李白", poetry[0].url)
        val invalid = HomeShortcutCodec.add(emptyList(), "bad", "not a url", "", HomeShortcutType.DEFAULT)
        assertTrue(invalid.isEmpty())
    }

    @Test
    fun folderShortcutSurvivesEncodeDecode() {
        val url = HomeShortcutCodec.folderUrl("技术/Android")
        val list = listOf(HomeShortcut("custom-1", "技术", url, "color://FF62A6FB"))
        val decoded = HomeShortcutCodec.decode(HomeShortcutCodec.encode(list))
        assertEquals(list, decoded)
        assertEquals("技术/Android", HomeShortcutCodec.folderPath(decoded.single().url))
    }

    @Test
    fun sanitizeName() {
        assertEquals("快捷方式", HomeShortcutCodec.sanitizeName("   "))
        assertEquals("A B", HomeShortcutCodec.sanitizeName("A\nB"))
        val long = "一二三四五六七八九十".repeat(4)
        assertEquals(HomeShortcutCodec.NAME_MAX, HomeShortcutCodec.sanitizeName(long).length)
    }
}
