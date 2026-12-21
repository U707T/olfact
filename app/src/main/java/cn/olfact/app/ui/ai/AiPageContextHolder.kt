package cn.olfact.app.ui.ai

/**
 * 会话入口抓到的网页正文快照（进程内单槽，不进 `Fragment.arguments`）。
 *
 * 为什么不用 arguments：SUMMARY 走 Readability 抽出的整篇正文可能十几万字，而 Fragment
 * arguments 会进 Activity 的 saved state 并通过 Binder 传给系统。长文 + 会话历史很容易触发
 * `TransactionTooLargeException`，或整份状态被静默丢弃（审计 2026-12-22 P2）。
 *
 * 代价是进程被杀后快照丢失：此时 `AiAssistantFragment.loadContext` 会重新抓正文，
 * 会话不会卡死，只是自动总结需要用户再点一次「重试」。
 */
object AiPageContextHolder {

    @Volatile
    private var text: String? = null

    /** 覆盖写入；[value] 为空等于清空。 */
    fun set(value: String?) {
        text = value?.takeIf { it.isNotBlank() }
    }

    /** 取走快照（一次性，读完清空，避免串到下一次会话）。 */
    fun take(): String? {
        val value = text
        text = null
        return value
    }
}
