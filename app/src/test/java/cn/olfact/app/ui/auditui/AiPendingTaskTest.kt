package cn.olfact.app.ui.auditui

import cn.olfact.app.ui.ai.AiMode
import cn.olfact.app.ui.ai.modeForInput
import cn.olfact.app.ui.ai.pendingTaskForEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 入口只准备请求；显式首次发送保留任务模式，之后的输入恢复普通 CHAT。 */
class AiPendingTaskTest {
    @Test
    fun nonChatEntriesOnlyPrepareTask() {
        val summary = pendingTaskForEntry(AiMode.SUMMARY, hasRestoredTurns = false)!!
        assertEquals(AiMode.SUMMARY, summary.mode)
        assertEquals("总结当前网页", summary.prompt)
        assertEquals("开始总结", summary.actionLabel)

        assertEquals("翻译当前网页正文", pendingTaskForEntry(AiMode.TRANSLATE_PAGE, false)!!.prompt)
        assertEquals("翻译选中的文字", pendingTaskForEntry(AiMode.TRANSLATE_SELECTION, false)!!.prompt)
        assertEquals("开始翻译", pendingTaskForEntry(AiMode.TRANSLATE_SELECTION, false)!!.actionLabel)
        assertNull(pendingTaskForEntry(AiMode.CHAT, hasRestoredTurns = false))
    }

    @Test
    fun restoredConversationDoesNotPrepareDuplicateEntryTask() {
        AiMode.entries.forEach { mode ->
            assertNull(pendingTaskForEntry(mode, hasRestoredTurns = true))
        }
    }

    @Test
    fun firstInputRetainsTaskThenUsesChat() {
        for (mode in listOf(AiMode.SUMMARY, AiMode.TRANSLATE_PAGE, AiMode.TRANSLATE_SELECTION)) {
            val pending = pendingTaskForEntry(mode, hasRestoredTurns = false)
            assertEquals(mode, modeForInput(pending))
            assertEquals(AiMode.CHAT, modeForInput(pending = null))
        }
    }

}
