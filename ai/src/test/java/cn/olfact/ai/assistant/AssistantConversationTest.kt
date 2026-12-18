package cn.olfact.ai.assistant

import cn.olfact.ai.ChatMessage
import cn.olfact.ai.ChatRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多轮会话上下文拼装的纯 JVM 单测：截断、历史顺序、角色映射。
 * 不依赖 Android / 网络。
 */
class AssistantConversationTest {

    @Test
    fun `context is truncated and marked with an ellipsis`() {
        val raw = "0123456789abcdef"
        val context = AssistantConversation.normalizeContext(raw, maxChars = 10)
        assertEquals("0123456789" + AssistantConversation.TRUNCATED_MARK, context)
        // 正常长度的正文保持原样，只有首尾空白被去掉。
        assertEquals("短文", AssistantConversation.normalizeContext("  短文 \n"))
    }

    @Test
    fun `blank context and non-positive limit produce no context`() {
        assertNull(AssistantConversation.normalizeContext(null))
        assertNull(AssistantConversation.normalizeContext("   \n\t "))
        assertNull(AssistantConversation.normalizeContext("正文", maxChars = 0))
        assertNull(AssistantConversation.normalizeContext("正文", maxChars = -1))
    }

    @Test
    fun `context truncation never splits a surrogate pair`() {
        val raw = "ab\uD83D\uDE00cd"
        // maxChars = 3 正好切在代理对中间：只保留到 high surrogate 之前。
        val context = AssistantConversation.normalizeContext(raw, maxChars = 3)
        assertEquals("ab" + AssistantConversation.TRUNCATED_MARK, context)
    }

    @Test
    fun `history keeps the newest messages and drops the oldest`() {
        val history = (1..6).map {
            if (it % 2 == 1) ChatMessage.user("u$it") else ChatMessage.assistant("a$it")
        }
        val kept = AssistantConversation.truncateHistory(history, maxMessages = 3)
        assertEquals(listOf("u5", "a6"), kept.map { it.content })
        assertEquals(listOf(ChatRole.USER, ChatRole.ASSISTANT), kept.map { it.role })
    }

    @Test
    fun `history starts with a user message after truncation`() {
        val history = listOf(
            ChatMessage.user("u1"),
            ChatMessage.assistant("a1"),
            ChatMessage.user("u2"),
            ChatMessage.assistant("a2"),
        )
        // takeLast(3) 会得到 [a1, u2, a2]：丢掉开头孤立的 assistant，历史从 u2 开始。
        val kept = AssistantConversation.truncateHistory(history, maxMessages = 3)
        assertEquals(listOf("u2", "a2"), kept.map { it.content })
        assertEquals(ChatRole.USER, kept.first().role)
    }

    @Test
    fun `history without any user message is ignored`() {
        val kept = AssistantConversation.truncateHistory(listOf(ChatMessage.assistant("a1")))
        assertTrue(kept.isEmpty())
    }

    @Test
    fun `zero history limit keeps no history`() {
        val history = listOf(ChatMessage.user("u1"), ChatMessage.assistant("a1"))
        assertTrue(AssistantConversation.truncateHistory(history, maxMessages = 0).isEmpty())
    }

    @Test
    fun `history drops blank and system messages`() {
        val history = listOf(
            ChatMessage.system("系统注入"),
            ChatMessage.user("  "),
            ChatMessage.user("问题"),
            ChatMessage.assistant(""),
            ChatMessage.assistant("回答"),
        )
        val kept = AssistantConversation.truncateHistory(history)
        assertEquals(listOf("问题", "回答"), kept.map { it.content })
        assertEquals(listOf(ChatRole.USER, ChatRole.ASSISTANT), kept.map { it.role })
    }

    @Test
    fun `roles map to the openai wire names`() {
        val messages = AssistantConversation.build(
            system = listOf("你是助手"),
            pageContext = "网页正文",
            history = listOf(ChatMessage.user("上一问"), ChatMessage.assistant("上一答")),
            input = "这一问",
        )
        assertEquals(
            listOf("system", "system", "user", "assistant", "user"),
            messages.map { it.role.wireName },
        )
        assertEquals(
            listOf(ChatRole.SYSTEM, ChatRole.SYSTEM, ChatRole.USER, ChatRole.ASSISTANT, ChatRole.USER),
            messages.map { it.role },
        )
    }

    @Test
    fun `order is system then context then history then input`() {
        val messages = AssistantConversation.build(
            system = listOf("提示词一", "提示词二"),
            pageContext = "当前页面正文",
            history = listOf(ChatMessage.user("旧问题"), ChatMessage.assistant("旧回答")),
            input = "新问题",
        )
        assertEquals(6, messages.size)
        assertEquals("提示词一", messages[0].content)
        assertEquals("提示词二", messages[1].content)
        assertTrue(messages[2].content.startsWith(AssistantConversation.CONTEXT_HEADER))
        assertTrue(messages[2].content.endsWith("当前页面正文"))
        assertEquals("旧问题", messages[3].content)
        assertEquals("旧回答", messages[4].content)
        assertEquals("新问题", messages[5].content)
    }

    @Test
    fun `blank system prompts and blank input are ignored`() {
        val messages = AssistantConversation.build(
            system = listOf("  ", "", "保留"),
            pageContext = null,
            history = emptyList(),
            input = "   ",
        )
        assertEquals(listOf("保留"), messages.map { it.content })
        assertEquals(ChatRole.SYSTEM, messages.single().role)
    }

    @Test
    fun `context injection respects custom character limit`() {
        val messages = AssistantConversation.build(
            pageContext = "x".repeat(100),
            input = "问",
            maxContextChars = 20,
        )
        assertEquals(2, messages.size)
        assertEquals(ChatRole.SYSTEM, messages[0].role)
        assertTrue(messages[0].content.endsWith("x".repeat(20) + AssistantConversation.TRUNCATED_MARK))
        assertEquals(ChatRole.USER, messages[1].role)
    }

    @Test
    fun `request can contain only context and input`() {
        val messages = AssistantConversation.build(pageContext = "正文", input = "总结一下")
        assertEquals(2, messages.size)
        assertTrue(messages[0].content.contains("正文"))
        assertEquals("总结一下", messages[1].content)
    }
}
