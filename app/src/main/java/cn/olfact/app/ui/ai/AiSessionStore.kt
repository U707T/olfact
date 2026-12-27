package cn.olfact.app.ui.ai

import android.content.Context
import cn.olfact.ai.assistant.AssistantSession
import cn.olfact.ai.assistant.AssistantSessionSnapshot

/**
 * AI 会话的简单本地持久化（只存最近 N 轮对话 + 长文摘要页上下文，单槽 JSON）。
 *
 * 为什么用独立的 SharedPreferences 而不是 DataStore / 备份：
 * - 只服务于「AI 助手被返回、切页或进程重建后还能接着问」这一件事，不需要进设置页；
 * - 真正的内容裁剪与 JSON 编解码都在纯 JVM 的 [AssistantSession] 里（单测覆盖），
 *   这里只负责读写一个字符串键，读写失败（存储不可用/坏数据）时安静退化为空会话。
 *
 * 数据不进入主设置导出与备份包；Key 与供应商配置不在这里（供应商与 Key 在 AiFacade/Keystore）。
 */
internal object AiSessionStore {

    private const val PREFS = "olfact_ai_session"
    private const val KEY_SESSION = "session_json"

    /** 读取上次保存的会话；没有或损坏时返回空快照。 */
    fun load(context: Context): AssistantSessionSnapshot =
        runCatching { AssistantSession.decode(prefs(context).getString(KEY_SESSION, null)) }
            .getOrDefault(AssistantSessionSnapshot())

    /** 覆盖写入当前会话（已按 [AssistantSession] 的规则裁剪）。 */
    fun save(context: Context, snapshot: AssistantSessionSnapshot) {
        runCatching {
            prefs(context).edit().putString(KEY_SESSION, AssistantSession.encode(snapshot)).apply()
        }
    }

    /** 清空会话时一起清掉持久化内容，否则下次重建又会把旧对话带回来。 */
    fun clear(context: Context) {
        runCatching { prefs(context).edit().remove(KEY_SESSION).apply() }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
