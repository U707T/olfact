package cn.olfact.app.ui.ai

/**
 * AI 助手会话的入口模式。
 *
 * [CHAT] 是纯对话（空会话，可总结/翻译快捷动作）；
 * 其余三种入口只把指令准备到会话里，必须由用户显式点击开始/发送才请求模型。
 */
enum class AiMode {
    /** 纯对话：空态引导 + 输入框。 */
    CHAT,

    /** 准备总结当前网页正文，点击开始后执行。 */
    SUMMARY,

    /** 准备翻译当前网页正文，点击开始后执行。 */
    TRANSLATE_PAGE,

    /** 翻译页面中选中的文字（没有选中时提示先在页面里选中）。 */
    TRANSLATE_SELECTION,
}

/** 尚未发送的入口任务。预填指令不等于已经获得发起模型请求的确认。 */
internal data class AiPendingTask(
    val mode: AiMode,
    val prompt: String,
    val actionLabel: String,
)

/** 新会话只准备任务；已有恢复会话由用户通过输入框或快捷动作决定下一条请求。 */
internal fun pendingTaskForEntry(mode: AiMode, hasRestoredTurns: Boolean): AiPendingTask? {
    if (hasRestoredTurns) return null
    return when (mode) {
        AiMode.CHAT -> null
        AiMode.SUMMARY -> AiPendingTask(mode, "总结当前网页", "开始总结")
        AiMode.TRANSLATE_PAGE -> AiPendingTask(mode, "翻译当前网页正文", "开始翻译")
        AiMode.TRANSLATE_SELECTION -> AiPendingTask(mode, "翻译选中的文字", "开始翻译")
    }
}

/** 待定入口的首次发送保留任务模式；消费后普通输入始终回到 CHAT。 */
internal fun modeForInput(pending: AiPendingTask?): AiMode = pending?.mode ?: AiMode.CHAT
