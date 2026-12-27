package cn.olfact.ai.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「长文摘要回灌页面上下文」与「AI 会话本地持久化」的纯 JVM 单测。
 * 不依赖 Android / SharedPreferences / 网络：只测摘要上下文拼装、页面匹配与 JSON 编解码。
 */
class AssistantSessionTest {

    private val summary = AssistantPageSummary(
        summary = "- 要点一\n- 要点二",
        title = "长文标题",
        url = "https://example.com/a",
    )

    // ------------------------------------------------------------------ 摘要上下文

    @Test
    fun `摘要上下文带上固定前缀、标题地址与成稿正文`() {
        val context = AssistantSession.summaryContext(summary)!!
        assertTrue(context.startsWith(AssistantSession.SUMMARY_CONTEXT_HEADER))
        assertTrue(context.contains("页面标题：长文标题"))
        assertTrue(context.contains("页面地址：https://example.com/a"))
        assertTrue(context.endsWith("- 要点一\n- 要点二"))
        assertTrue("摘要整体不能超过 6000 字上下文上限", context.length <= 6000)
    }

    @Test
    fun `标题与地址为空时不追加元信息行`() {
        val context = AssistantSession.summaryContext(
            AssistantPageSummary(summary = "  只有摘要  ", title = " ", url = "")
        )!!
        assertEquals(AssistantSession.SUMMARY_CONTEXT_HEADER + "\n只有摘要", context)
        assertFalse(context.contains("页面标题："))
        assertFalse(context.contains("页面地址："))
    }

    @Test
    fun `空摘要或非正上限不生成上下文`() {
        assertNull(AssistantSession.summaryContext(AssistantPageSummary("   ")))
        assertNull(AssistantSession.summaryContext(summary, maxChars = 0))
        assertNull(AssistantSession.summaryContext(summary, maxChars = -1))
    }

    @Test
    fun `摘要上下文本身超限时截断并加省略号`() {
        val context = AssistantSession.summaryContext(
            AssistantPageSummary(summary = "字".repeat(1000), title = "标题", url = "https://example.com"),
            maxChars = 200,
        )!!
        assertTrue("不得超过请求的字数上限", context.length <= 200)
        assertTrue(context.endsWith(AssistantConversation.TRUNCATED_MARK))
        assertTrue(context.startsWith(AssistantSession.SUMMARY_CONTEXT_HEADER))
        assertTrue(context.contains("页面标题：标题"))
    }

    @Test
    fun `页面匹配只接受相同的地址`() {
        assertTrue(AssistantSession.matchesPage(summary, "https://example.com/a"))
        assertTrue(AssistantSession.matchesPage(summary, "  https://example.com/a  "))
        assertFalse("换了页面不能用旧摘要当上下文", AssistantSession.matchesPage(summary, "https://example.com/b"))
        assertFalse("当前页地址缺失时不能确认摘要属于本页", AssistantSession.matchesPage(summary, null))
        // 两侧都没有地址（标签快照不可用的会话）仍算同一页。
        val noUrl = AssistantPageSummary("摘要")
        assertTrue(AssistantSession.matchesPage(noUrl, null))
        assertTrue(AssistantSession.matchesPage(noUrl, "  "))
        assertFalse(AssistantSession.matchesPage(noUrl, "https://example.com/a"))
    }

    // ------------------------------------------------------------------ 持久化：编解码

    @Test
    fun `会话快照可以往返编解码并保留摘要上下文`() {
        val snapshot = AssistantSessionSnapshot(
            turns = listOf(
                AssistantSessionTurn("总结当前网页", "- 要点一\n- 要点二"),
                AssistantSessionTurn("第一点是什么意思？", "换行、引号 \" 与 emoji \uD83D\uDE00 都保留"),
            ),
            summary = summary,
        )
        val restored = AssistantSession.decode(AssistantSession.encode(snapshot))
        assertEquals(snapshot.turns.map { it.prompt }, restored.turns.map { it.prompt })
        assertEquals(snapshot.turns.map { it.answer }, restored.turns.map { it.answer })
        assertEquals(summary, restored.summary)
    }

    @Test
    fun `没有摘要的旧会话也能正常往返`() {
        val snapshot = AssistantSessionSnapshot(
            turns = listOf(AssistantSessionTurn("你好", "你好，有什么可以帮你？"))
        )
        val restored = AssistantSession.decode(AssistantSession.encode(snapshot))
        assertEquals(snapshot, restored)
        assertNull(restored.summary)
    }

    @Test
    fun `只有摘要没有对话时摘要仍能持久化`() {
        val restored = AssistantSession.decode(
            AssistantSession.encode(AssistantSessionSnapshot(summary = summary))
        )
        assertTrue(restored.turns.isEmpty())
        assertEquals(summary, restored.summary)
    }

    @Test
    fun `坏 JSON、空白与字段类型不符退化为空快照而不崩溃`() {
        assertEquals(AssistantSessionSnapshot(), AssistantSession.decode(null))
        assertEquals(AssistantSessionSnapshot(), AssistantSession.decode("   "))
        assertEquals(AssistantSessionSnapshot(), AssistantSession.decode("{not json"))
        assertEquals(AssistantSessionSnapshot(), AssistantSession.decode("[1,2,3]"))
        assertEquals(AssistantSessionSnapshot(), AssistantSession.decode("\"字符串\""))
        // turns 不是数组、summary 不是对象：丢弃对应部分，不抛异常。
        val wrongTypes = AssistantSession.decode("""{"version":1,"turns":"x","summary":42}""")
        assertEquals(AssistantSessionSnapshot(), wrongTypes)
    }

    @Test
    fun `坏轮次被跳过，其余有效轮次保留`() {
        val raw = """
            {"version":1,"turns":[
                {"prompt":"有效问题","answer":"有效回答"},
                {"prompt":"","answer":"没有提问"},
                {"prompt":123,"answer":"提问类型不对"},
                {"prompt":"只有提问"},
                "不是对象",
                {"prompt":"第二个有效问题","answer":"第二个有效回答"}
            ]}
        """.trimIndent()
        val restored = AssistantSession.decode(raw)
        assertEquals(
            listOf("有效问题", "第二个有效问题"),
            restored.turns.map { it.prompt },
        )
        assertEquals(listOf("有效回答", "第二个有效回答"), restored.turns.map { it.answer })
    }

    @Test
    fun `旧版本没有 version 或 summary 字段也能读取`() {
        val restored = AssistantSession.decode("""{"turns":[{"prompt":"旧问题","answer":"旧回答"}]}""")
        assertEquals(listOf(AssistantSessionTurn("旧问题", "旧回答")), restored.turns)
        assertNull(restored.summary)
    }

    // ------------------------------------------------------------------ 持久化：裁剪与上限

    @Test
    fun `落盘只保留最近 N 轮且过滤没有回答的轮次`() {
        val turns = buildList {
            for (i in 1..AssistantSession.MAX_PERSISTED_TURNS + 3) {
                add(AssistantSessionTurn("问题$i", "回答$i"))
            }
            add(AssistantSessionTurn("未回答的问题", null))
            add(AssistantSessionTurn("空白回答", "   "))
            add(AssistantSessionTurn("   ", "回答"))
        }
        val clean = AssistantSession.persistable(AssistantSessionSnapshot(turns = turns))
        assertEquals(AssistantSession.MAX_PERSISTED_TURNS, clean.turns.size)
        assertEquals(
            (4..AssistantSession.MAX_PERSISTED_TURNS + 3).map { "问题$it" },
            clean.turns.map { it.prompt },
        )
        assertTrue(clean.turns.all { !it.answer.isNullOrBlank() })
    }

    @Test
    fun `单条超长回答被截断且不拆分代理对`() {
        val longAnswer = "a\uD83D\uDE00".repeat(AssistantSession.MAX_PERSISTED_ANSWER_CHARS)
        val clean = AssistantSession.persistable(
            AssistantSessionSnapshot(turns = listOf(AssistantSessionTurn("问", longAnswer)))
        )
        val answer = clean.turns.single().answer!!
        assertTrue(answer.length <= AssistantSession.MAX_PERSISTED_ANSWER_CHARS + 1)
        assertTrue(answer.endsWith(AssistantConversation.TRUNCATED_MARK))
        // 结尾不是落单的 high surrogate。
        assertFalse(answer.removeSuffix(AssistantConversation.TRUNCATED_MARK).last().isHighSurrogate())
    }

    @Test
    fun `总字符超限时丢弃最旧轮次但保留最新一轮`() {
        val answer = "答".repeat(5000)
        val turns = (1..10).map { AssistantSessionTurn("问题$it", answer) }
        val clean = AssistantSession.persistable(AssistantSessionSnapshot(turns = turns))
        assertTrue("总长度不超过上限", clean.turns.sumOf { it.prompt.length + it.answer!!.length } <= AssistantSession.MAX_PERSISTED_TOTAL_CHARS)
        assertEquals("最新一轮必须保留", "问题10", clean.turns.last().prompt)
        assertTrue("最旧的轮次应被丢弃", clean.turns.none { it.prompt == "问题1" })
        assertTrue(clean.turns.size < turns.size)
    }

    @Test
    fun `单轮自身超过总上限时仍保留最新一轮`() {
        val huge = "x".repeat(AssistantSession.MAX_PERSISTED_TOTAL_CHARS + 100)
        // 单条回答先被截到 MAX_PERSISTED_ANSWER_CHARS，这里构造 prompt 本身超大的场景。
        val clean = AssistantSession.persistable(
            AssistantSessionSnapshot(turns = listOf(
                AssistantSessionTurn("旧", "旧答"),
                AssistantSessionTurn("新" + "问".repeat(AssistantSession.MAX_PERSISTED_TOTAL_CHARS), "答"),
            ))
        )
        assertEquals(1, clean.turns.size)
        assertTrue(clean.turns.single().prompt.startsWith("新"))
        assertTrue(huge.isNotEmpty())
    }

    @Test
    fun `摘要落盘超长时截断，空摘要与空元信息被清理`() {
        val huge = AssistantSession.persistable(
            AssistantSessionSnapshot(
                summary = AssistantPageSummary("字".repeat(AssistantSession.MAX_PERSISTED_SUMMARY_CHARS + 10), title = " ", url = null)
            )
        )
        val kept = huge.summary!!
        assertTrue(kept.summary.length <= AssistantSession.MAX_PERSISTED_SUMMARY_CHARS + 1)
        assertTrue(kept.summary.endsWith(AssistantConversation.TRUNCATED_MARK))
        assertNull(kept.title)
        assertNull(kept.url)

        assertNull(
            AssistantSession.persistable(
                AssistantSessionSnapshot(summary = AssistantPageSummary("   "))
            ).summary
        )
    }

    @Test
    fun `编码后落盘内容同样遵守上限`() {
        val turns = (1..30).map { AssistantSessionTurn("问题$it", "回答".repeat(3000)) }
        val encoded = AssistantSession.encode(AssistantSessionSnapshot(turns = turns))
        val restored = AssistantSession.decode(encoded)
        assertNotNull(restored)
        assertTrue(restored.turns.size <= AssistantSession.MAX_PERSISTED_TURNS)
        assertEquals("问题30", restored.turns.last().prompt)
    }
}
