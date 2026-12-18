package cn.olfact.app.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 朗读纯逻辑单测（对应 rc28 Wave-2 W2）。
 *
 * 锁的是三件最容易在「按段落朗读」里悄悄坏掉的事：
 * 1. 切段后每段都不超过引擎上限、拼回去还是原文（不能丢字）；
 * 2. 段落 → 朗读段的下标映射（读到哪里高亮哪里、暂停从当前段继续）；
 * 3. 语速字符串与设置键 `more.tts_speed` 的互转、脏值兜底。
 */
class ReadAloudTextTest {

    @Test
    fun `短段落各自成段并记录原段落下标`() {
        val segments = ReadAloudText.segments(listOf("第一段内容。", "第二段内容。", "第三段内容。"))
        assertEquals(3, segments.size)
        assertEquals(listOf(0, 1, 2), segments.map { it.paragraphIndex })
        assertEquals("第一段内容。", segments[0].text)
    }

    @Test
    fun `空段落被跳过但下标保持原文位置`() {
        val segments = ReadAloudText.segments(listOf("", "   ", "有内容的一段正文。"))
        assertEquals(1, segments.size)
        // 跳过了前两段，但这一段的段落下标仍是 2（高亮不能错位）
        assertEquals(2, segments[0].paragraphIndex)
    }

    @Test
    fun `超长段落按句末标点切分且每段不超上限`() {
        val sentence = "这是一句用于测试切分的中文句子，长度刚好。"
        val long = sentence.repeat(40)
        assertTrue(long.length > ReadAloudText.MAX_SEGMENT_CHARS)
        val segments = ReadAloudText.segments(listOf(long))
        assertTrue("应切成多段", segments.size > 1)
        assertTrue(segments.all { it.paragraphIndex == 0 })
        assertTrue(segments.all { it.text.length <= ReadAloudText.MAX_SEGMENT_CHARS })
        // 拼回去必须等于原文：切段不能丢字、不能重复
        assertEquals(long, segments.joinToString("") { it.text })
    }

    @Test
    fun `硬切超长句时每段不超上限且不丢字`() {
        val text = "字".repeat(700)
        val chunks = ReadAloudText.chunks(text, 100)
        assertTrue(chunks.size >= 7)
        assertTrue(chunks.all { it.length <= 100 })
        assertEquals(text, chunks.joinToString(""))
    }

    @Test
    fun `英文长句优先在空格处断开`() {
        val text = "word ".repeat(100).trim()
        val chunks = ReadAloudText.chunks(text, 60)
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 60 })
        assertEquals(text, chunks.joinToString(""))
    }

    @Test
    fun `空白文本切不出任何朗读段`() {
        assertEquals(emptyList<String>(), ReadAloudText.chunks("   "))
        assertEquals(emptyList<ReadSegment>(), ReadAloudText.segments(listOf("", "\n")))
    }

    @Test
    fun `段落起始下标推进到下一段`() {
        val segments = listOf(
            ReadSegment(0, "a"),
            ReadSegment(0, "b"),
            ReadSegment(1, "c"),
            ReadSegment(2, "d"),
        )
        assertEquals(0, ReadAloudText.segmentIndexForParagraph(segments, 0))
        assertEquals(2, ReadAloudText.segmentIndexForParagraph(segments, 1))
        assertEquals(3, ReadAloudText.segmentIndexForParagraph(segments, 9))
        assertEquals(-1, ReadAloudText.segmentIndexForParagraph(emptyList(), 0))
    }

    @Test
    fun `读到最后一段之后返回负一`() {
        assertEquals(1, ReadAloudText.advance(0, 2))
        assertEquals(-1, ReadAloudText.advance(1, 2))
        assertEquals(-1, ReadAloudText.advance(5, 2))
        assertEquals(-1, ReadAloudText.advance(0, 0))
    }

    @Test
    fun `语速字符串解析与钳制`() {
        assertEquals("1.0", ReadAloudText.storeSpeed(ReadAloudText.parseSpeed("1.0")))
        assertEquals("1.5", ReadAloudText.storeSpeed(ReadAloudText.parseSpeed(" 1.5 ")))
        // 设置没写过 / 写了脏值 / 超范围：都必须退回默认 1.0，不能抛异常
        assertEquals("1.0", ReadAloudText.storeSpeed(ReadAloudText.parseSpeed(null)))
        assertEquals("1.0", ReadAloudText.storeSpeed(ReadAloudText.parseSpeed("很快")))
        assertEquals("0.5", ReadAloudText.storeSpeed(ReadAloudText.parseSpeed("0.1")))
        assertEquals("2.5", ReadAloudText.storeSpeed(ReadAloudText.parseSpeed("9")))
        assertEquals("1.0", ReadAloudText.storeSpeed(ReadAloudText.clampSpeed(Float.NaN)))
        assertEquals("1.0", ReadAloudText.storeSpeed(ReadAloudText.clampSpeed(0f)))
    }

    @Test
    fun `语速档位循环`() {
        assertEquals("1.0", ReadAloudText.storeSpeed(ReadAloudText.nextSpeed(0.8f)))
        assertEquals("1.2", ReadAloudText.storeSpeed(ReadAloudText.nextSpeed(1.0f)))
        assertEquals("2.0", ReadAloudText.storeSpeed(ReadAloudText.nextSpeed(1.5f)))
        assertEquals("0.8", ReadAloudText.storeSpeed(ReadAloudText.nextSpeed(2.0f)))
        assertEquals("0.8", ReadAloudText.storeSpeed(ReadAloudText.nextSpeed(ReadAloudText.MAX_SPEED)))
    }

    @Test
    fun `语速按钮文案与存储字符串都固定一位小数`() {
        assertEquals("1.0x", ReadAloudText.formatSpeed(1.0f))
        assertEquals("1.5x", ReadAloudText.formatSpeed(1.5f))
        assertEquals("1.0", ReadAloudText.storeSpeed(1.0f))
        assertEquals("2.0", ReadAloudText.storeSpeed(2.0f))
        assertEquals("1.0", ReadAloudText.storeSpeed(1.04f))
    }

    @Test
    fun `无引擎与空正文提示可读`() {
        assertTrue(ReadAloudText.NO_ENGINE_MESSAGE.contains("朗读引擎"))
        assertTrue(ReadAloudText.NO_ENGINE_MESSAGE.contains("安装"))
        assertTrue(ReadAloudText.EMPTY_MESSAGE.contains("正文"))
        assertTrue(ReadAloudText.NO_CHINESE_MESSAGE.contains("中文"))
    }
}
