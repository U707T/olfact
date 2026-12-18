package cn.olfact.app.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 阅读模式纯逻辑单测（对应 rc28 Wave-2 W1）。
 *
 * 锁的是：字号三档 / 亮暗两档 / 进度百分比换算 / 正文拆段 / 抽取失败的降级文案。
 * 这些都不依赖 Android，所以能在无 SDK 的机器上直接跑。
 */
class ReaderRenderTest {

    @Test
    fun `字号三档按小标准大排列且逐档变大`() {
        val sizes = ReaderFontSize.entries
        assertEquals(3, sizes.size)
        assertEquals(listOf("小", "标准", "大"), sizes.map { it.label })
        assertTrue(sizes[0].sp < sizes[1].sp)
        assertTrue(sizes[1].sp < sizes[2].sp)
        assertTrue(sizes[0].titleSp < sizes[1].titleSp)
        assertTrue(sizes[0].lineSpacing < sizes[2].lineSpacing)
    }

    @Test
    fun `字号点一下循环到下一档`() {
        assertEquals(ReaderFontSize.NORMAL, ReaderFontSize.SMALL.next())
        assertEquals(ReaderFontSize.LARGE, ReaderFontSize.NORMAL.next())
        assertEquals(ReaderFontSize.SMALL, ReaderFontSize.LARGE.next())
    }

    @Test
    fun `字号下标越界钳制到合法档位`() {
        assertEquals(ReaderFontSize.SMALL, ReaderFontSize.fromIndex(-5))
        assertEquals(ReaderFontSize.NORMAL, ReaderFontSize.fromIndex(1))
        assertEquals(ReaderFontSize.LARGE, ReaderFontSize.fromIndex(99))
    }

    @Test
    fun `背景只有亮暗两档且可来回切换`() {
        assertEquals(2, ReaderTheme.entries.size)
        assertEquals(ReaderTheme.DARK, ReaderTheme.LIGHT.toggled())
        assertEquals(ReaderTheme.LIGHT, ReaderTheme.DARK.toggled())
        assertTrue(ReaderTheme.DARK.isDark)
        assertFalse(ReaderTheme.LIGHT.isDark)
        // 亮暗必须是不同颜色，否则「切换背景」等于没做
        assertNotEquals(ReaderTheme.LIGHT.background, ReaderTheme.DARK.background)
        assertNotEquals(ReaderTheme.LIGHT.text, ReaderTheme.DARK.text)
        assertNotEquals(ReaderTheme.LIGHT.highlight, ReaderTheme.DARK.highlight)
    }

    @Test
    fun `背景名字与设置值互相转换`() {
        assertEquals(ReaderTheme.DARK, ReaderTheme.fromName("DARK"))
        assertEquals(ReaderTheme.DARK, ReaderTheme.fromName("dark"))
        assertEquals(ReaderTheme.LIGHT, ReaderTheme.fromName(null))
        assertEquals(ReaderTheme.LIGHT, ReaderTheme.fromName("乱写"))
        assertEquals("dark", ReaderTheme.DARK.storeName())
        assertEquals("light", ReaderTheme.LIGHT.storeName())
        assertEquals(ReaderTheme.DARK, ReaderTheme.fromName(ReaderTheme.DARK.storeName()))
    }

    @Test
    fun `阅读进度按可滚距离换算`() {
        assertEquals(0, ReaderProgress.percent(0, 2000, 1000))
        assertEquals(50, ReaderProgress.percent(500, 2000, 1000))
        assertEquals(100, ReaderProgress.percent(1000, 2000, 1000))
        // 越界滚动钳到 100；过滚回弹的负值钳到 0
        assertEquals(100, ReaderProgress.percent(5000, 2000, 1000))
        assertEquals(0, ReaderProgress.percent(-80, 2000, 1000))
        // 内容不足一屏：视为已读完，不能永远停在 0%
        assertEquals(100, ReaderProgress.percent(0, 600, 900))
        assertEquals("45%", ReaderProgress.label(45))
        assertEquals("100%", ReaderProgress.label(180))
        assertEquals("0%", ReaderProgress.label(-3))
    }

    @Test
    fun `正文按空行拆段并折叠多余空白`() {
        val text = "第一段第一句。\n第二句。\n\n第二段。\n\n\n  第三段有空格   "
        val paragraphs = ReaderParagraphs.split(text)
        assertEquals(3, paragraphs.size)
        // 段内单换行折成空格，段首段尾空白去掉
        assertEquals("第一段第一句。 第二句。", paragraphs[0])
        assertEquals("第二段。", paragraphs[1])
        assertEquals("第三段有空格", paragraphs[2])
        assertEquals(emptyList<String>(), ReaderParagraphs.split("   \n\n  "))
    }

    @Test
    fun `正文太短或没有段落判定为不可读`() {
        assertFalse(ReaderParagraphs.isReadable("太短"))
        val long = "这是一段足够长的正文，用来验证阅读模式的可读性判定。".repeat(4)
        assertTrue(ReaderParagraphs.isReadable(long))
        assertTrue(ReaderParagraphs.isReadable(long, ReaderParagraphs.split(long)))
        // 抽到了字但拆不出段落（例如整页只有一行脚本输出）也算失败
        assertFalse(ReaderParagraphs.isReadable(long, emptyList()))
    }

    @Test
    fun `抽取失败提示是计划里的契约文案`() {
        assertEquals("本页无法进入阅读模式", ReaderTexts.EXTRACT_FAILED)
        assertTrue(ReaderTexts.hintFor(ReaderTexts.EXTRACT_FAILED).isNotBlank())
        assertTrue(ReaderTexts.hintFor(ReaderTexts.EXTRACT_FAILED).contains("返回浏览器"))
        // 不同失败原因给不同的下一步建议
        assertTrue(ReaderTexts.hintFor(ReaderTexts.FETCH_FAILED).contains("网络"))
        assertTrue(ReaderTexts.hintFor(ReaderTexts.NO_CONTENT).contains("没有"))
        assertNotEquals(
            ReaderTexts.hintFor(ReaderTexts.EXTRACT_FAILED),
            ReaderTexts.hintFor(ReaderTexts.FETCH_FAILED)
        )
    }

    @Test
    fun `标题兜底与正文统计文案`() {
        assertEquals("文章标题", ReaderTexts.titleOrFallback("  文章标题 "))
        assertEquals("阅读模式", ReaderTexts.titleOrFallback(null))
        assertEquals("阅读模式", ReaderTexts.titleOrFallback("   "))
        assertEquals("示例站点 · 3 段 · 1200 字", ReaderTexts.statsLabel(3, 1200, "示例站点"))
        assertEquals("3 段 · 1200 字", ReaderTexts.statsLabel(3, 1200, null))
        assertEquals("3 段", ReaderTexts.statsLabel(3, 0, ""))
    }
}
