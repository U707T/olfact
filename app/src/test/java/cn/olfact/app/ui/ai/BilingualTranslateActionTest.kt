package cn.olfact.app.ui.ai

import cn.olfact.app.ui.ai.BilingualTranslateAction.TruncationReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 整页双语对照的解析/截断/对齐纯函数测试（不发网络请求、不建 Activity）。
 *
 * 覆盖：正常 JSON、Markdown 围栏、长度不足、完全非 JSON（模型道歉）、超 60 段截断、
 * 空译文过滤、按行拆分兜底、空响应与字符上限。
 * 用 Robolectric 只是为了拿到真实的 `org.json` 实现（Android 单测里的 org.json 是 stub）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BilingualTranslateActionTest {

    // ---------------------------------------------------------------- 正常 JSON

    @Test
    fun normalJsonArrayParsesInOrder() {
        val parsed = BilingualTranslateAction.parseTranslations(
            """["第一段译文","第二段译文"]""",
            expected = 2,
        )
        assertNotNull("正常 JSON 数组应能解析", parsed)
        val result = parsed!!
        assertEquals(listOf("第一段译文", "第二段译文"), result.translations)
        assertFalse("走的是 JSON 解析而不是按行兜底", result.viaFallback)
        assertEquals(2, result.slots)

        val aligned = BilingualTranslateAction.alignTranslations(result, paragraphCount = 2)
        assertEquals(2, aligned.alignedCount)
        assertFalse("长度一致时不应提示部分缺失", aligned.partial)
    }

    @Test
    fun jsonArrayWithSurroundingMarkdownFenceIsTolerated() {
        val raw = """
            ```json
            ["甲段译文", "乙段译文"]
            ```
        """.trimIndent()
        val parsed = BilingualTranslateAction.parseTranslations(raw, expected = 2)
        assertNotNull("模型带 Markdown 围栏时仍应取到数组", parsed)
        val result = parsed!!
        assertEquals(listOf("甲段译文", "乙段译文"), result.translations)
        assertFalse(result.viaFallback)
    }

    @Test
    fun jsonArrayWithProseAroundItStillAligns() {
        val raw = "好的，下面是译文：\n[\"一\",\"二\"]\n以上。"
        val parsed = BilingualTranslateAction.parseTranslations(raw, expected = 2)
        assertNotNull(parsed)
        assertEquals(listOf("一", "二"), parsed!!.translations)
    }

    // ---------------------------------------------------------------- 长度不足

    @Test
    fun shortArrayOnlyInjectsAlignablePrefix() {
        val parsed = BilingualTranslateAction.parseTranslations(
            """["只回了一段","两段"]""",
            expected = 4,
        )
        assertNotNull(parsed)
        val result = parsed!!
        assertEquals(2, result.translations.size)
        assertEquals(2, result.slots)

        val aligned = BilingualTranslateAction.alignTranslations(result, paragraphCount = 4)
        assertEquals("只注入能对齐的前 2 段", 2, aligned.alignedCount)
        assertEquals("实际译文应截到段落数以内", listOf("只回了一段", "两段"), aligned.translations)
        assertTrue("应提示部分段落缺译文", aligned.partial)
        assertEquals("部分段落未返回译文（2/4）", BilingualTranslateAction.partialNotice(aligned))
    }

    @Test
    fun arrayLongerThanParagraphsIsTruncated() {
        val parsed = BilingualTranslateAction.parseTranslations(
            """["一","二","三"]""",
            expected = 2,
        )
        assertNotNull(parsed)
        val aligned = BilingualTranslateAction.alignTranslations(parsed!!, paragraphCount = 2)
        assertEquals(listOf("一", "二"), aligned.translations)
        assertFalse(aligned.partial)
    }

    // ---------------------------------------------------------------- 空译文过滤

    @Test
    fun emptyTranslationsAreFilteredWithoutShiftingAlignment() {
        val parsed = BilingualTranslateAction.parseTranslations(
            """["译文一","","译文三"]""",
            expected = 3,
        )
        assertNotNull(parsed)
        val result = parsed!!
        // 空串之后的译文不能往前挪：宁可少注入，也不能把「译文三」插到第二段下面。
        assertEquals(listOf("译文一"), result.translations)
        assertFalse(result.viaFallback)
        assertEquals(3, result.slots)

        val aligned = BilingualTranslateAction.alignTranslations(result, paragraphCount = 3)
        assertEquals(1, aligned.alignedCount)
        assertTrue(aligned.partial)
        assertEquals("部分段落未返回译文（1/3）", BilingualTranslateAction.partialNotice(aligned))
    }

    @Test
    fun whitespaceOnlyTranslationCountsAsMissing() {
        val parsed = BilingualTranslateAction.parseTranslations("""["一","   ","三"]""", expected = 3)
        assertNotNull(parsed)
        assertEquals(listOf("一"), parsed!!.translations)
    }

    // ---------------------------------------------------------------- 完全非 JSON

    @Test
    fun apologyTextIsNotAlignedAsTranslations() {
        val parsed = BilingualTranslateAction.parseTranslations(
            "抱歉，我无法按要求完成这个翻译请求。",
            expected = 3,
        )
        assertNull("行数不足的道歉/解释不能被当作译文插入页面", parsed)
    }

    @Test
    fun emptyTranslationsJsonIsUnusable() {
        assertNull("空响应应不可用", BilingualTranslateAction.parseTranslations("", expected = 3))
        assertNull("只有空白应不可用", BilingualTranslateAction.parseTranslations("   \n ", expected = 3))
        assertNull("空数组没有译文", BilingualTranslateAction.parseTranslations("[]", expected = 3))
        assertNull(
            "全空字符串数组没有译文",
            BilingualTranslateAction.parseTranslations("""["",""]""", expected = 2),
        )
    }

    @Test
    fun nullAndNonStringItemsAreNotUsed() {
        assertNull(
            "非字符串项不能当译文",
            BilingualTranslateAction.parseTranslations("""[null, {"a": 1}]""", expected = 2),
        )
    }

    // ---------------------------------------------------------------- 按行拆分兜底

    @Test
    fun numberedLinesFallBackToLineSplit() {
        val raw = "1. 第一段译文\n2. 第二段译文"
        val parsed = BilingualTranslateAction.parseTranslations(raw, expected = 2)
        assertNotNull("编号逐行输出应能兜底对齐", parsed)
        val result = parsed!!
        assertTrue(result.viaFallback)
        assertEquals(listOf("第一段译文", "第二段译文"), result.translations)
    }

    @Test
    fun fencedLinesWithBlankLinesFallBackToLineSplit() {
        val raw = "```\n第一段译文\n\n第二段译文\n```"
        val parsed = BilingualTranslateAction.parseTranslations(raw, expected = 2)
        assertNotNull(parsed)
        val result = parsed!!
        assertTrue(result.viaFallback)
        assertEquals(listOf("第一段译文", "第二段译文"), result.translations)
    }

    @Test
    fun quotedLinesWithTrailingCommasFallBackToLineSplit() {
        val raw = "\"译文一\",\n\"译文二\","
        val parsed = BilingualTranslateAction.parseTranslations(raw, expected = 2)
        assertNotNull("一行一项、带引号与行尾逗号的非严格输出也应能兜底", parsed)
        val result = parsed!!
        assertTrue(result.viaFallback)
        assertEquals(listOf("译文一", "译文二"), result.translations)
    }

    @Test
    fun lineFallbackRequiresEnoughLines() {
        val parsed = BilingualTranslateAction.parseTranslations("只有一行译文", expected = 3)
        assertNull("兜底行数不足时不能对齐，必须放弃", parsed)
    }

    // ---------------------------------------------------------------- 段落上限

    @Test
    fun paragraphsAreCappedAtSixty() {
        val paragraphs = (1..65).map { "第 $it 段正文内容" }
        val selection = BilingualTranslateAction.selectParagraphs(paragraphs)
        assertEquals(60, selection.paragraphs.size)
        assertEquals(65, selection.total)
        assertEquals(TruncationReason.PARAGRAPH_LIMIT, selection.reason)
        assertTrue(selection.truncated)
        assertEquals("页面较长，仅翻译前 60 段", BilingualTranslateAction.limitNotice(selection))
        assertEquals("第 1 段正文内容", selection.paragraphs.first())
        assertEquals("第 60 段正文内容", selection.paragraphs.last())
    }

    @Test
    fun totalCharsAreCappedAtTwelveThousand() {
        val paragraphs = listOf("a".repeat(6000), "b".repeat(6000), "c".repeat(6000))
        val selection = BilingualTranslateAction.selectParagraphs(paragraphs)
        assertEquals("12k 字符预算内最多前两段", 2, selection.paragraphs.size)
        assertEquals(3, selection.total)
        assertEquals(TruncationReason.CHAR_LIMIT, selection.reason)
        assertEquals("正文过长，仅翻译前 2 段", BilingualTranslateAction.limitNotice(selection))
    }

    @Test
    fun singleOverlongParagraphIsTrimmedInsteadOfSkipped() {
        val selection = BilingualTranslateAction.selectParagraphs(listOf("x".repeat(20_000)))
        assertEquals(1, selection.paragraphs.size)
        assertEquals(12_000, selection.paragraphs.first().length)
        assertEquals(TruncationReason.CHAR_LIMIT, selection.reason)
    }

    @Test
    fun shortPageIsNotTruncated() {
        val selection = BilingualTranslateAction.selectParagraphs(listOf("一段正文", "两段正文"))
        assertEquals(2, selection.paragraphs.size)
        assertEquals(TruncationReason.NONE, selection.reason)
        assertNull("未截断时不应有 toast", BilingualTranslateAction.limitNotice(selection))
    }

    @Test
    fun blankParagraphsAreDroppedBeforeCounting() {
        val selection = BilingualTranslateAction.selectParagraphs(listOf("正文一", "", "  ", "正文二"))
        assertEquals(listOf("正文一", "正文二"), selection.paragraphs)
        assertEquals(2, selection.total)
    }

    @Test
    fun emptyParagraphListIsNotTranslatable() {
        val selection = BilingualTranslateAction.selectParagraphs(listOf("", "   "))
        assertTrue(selection.paragraphs.isEmpty())
        assertEquals(TruncationReason.NONE, selection.reason)
    }

    // ---------------------------------------------------------------- 收集脚本结果解析

    @Test
    fun collectedParagraphJsonIsParsedAndCleaned() {
        val paragraphs = BilingualTranslateAction.parseParagraphs("""["  第一段  ","", "第二段"]""")
        assertEquals(listOf("第一段", "第二段"), paragraphs)
    }

    @Test
    fun brokenCollectedParagraphJsonYieldsNoParagraphs() {
        assertTrue(BilingualTranslateAction.parseParagraphs("").isEmpty())
        assertTrue(BilingualTranslateAction.parseParagraphs("not a json array").isEmpty())
        assertTrue(BilingualTranslateAction.parseParagraphs("""{"a":1}""").isEmpty())
    }

    // ---------------------------------------------------------------- 提示文案

    @Test
    fun noticesReadAsUserFacingText() {
        assertEquals("已插入 12 段双语译文", BilingualTranslateAction.insertedNotice(12))
        assertTrue(BilingualTranslateAction.SYSTEM_PROMPT.contains("JSON 字符串数组"))
        assertTrue("必须要求同长度输出", BilingualTranslateAction.SYSTEM_PROMPT.contains("长度与输入数组完全相同"))
    }
}
