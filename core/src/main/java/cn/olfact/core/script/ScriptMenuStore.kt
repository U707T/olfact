package cn.olfact.core.script

/**
 * `GM_registerMenuCommand` 注册的命令表。
 *
 * 为什么放内存不落盘：菜单命令的语义是「页面里注册、页面里执行」，回调函数只存在于
 * 注册它的那个文档里。进程重启后页面早就变了，把旧命令恢复出来也点不动，反而让用户
 * 以为脚本还在运行。所以这里只保留本次进程内注册的命令；页面重新加载时脚本会重新注册，
 * 同名命令按「后注册覆盖先注册」处理（与 Tampermonkey 一致）。
 *
 * 单例 [shared] 供 GmBridge（注册）与脚本页/浏览器菜单（执行）共用。
 */
class ScriptMenuStore {

    data class Command(
        val id: String,
        val scriptId: String,
        val scriptName: String,
        val caption: String,
        /** 注册时所在页面地址；执行时要求当前页同站点，避免命令跑到别的标签上。 */
        val pageUrl: String,
        val registeredAt: Long
    )

    private val lock = Any()
    private val commands = LinkedHashMap<String, Command>()
    private var sequence = 0

    /**
     * 注册一条菜单命令，返回命令 id（脚本侧 `GM_registerMenuCommand` 的返回值，
     * 供 `GM_unregisterMenuCommand` 使用）。非法输入返回 null。
     */
    fun register(
        scriptId: String,
        scriptName: String,
        caption: String,
        pageUrl: String,
        now: Long = System.currentTimeMillis()
    ): String? {
        val safeScriptId = scriptId.trim()
        val safeCaption = caption.trim().replace('\n', ' ').replace('\r', ' ').take(MAX_CAPTION_LENGTH)
        if (safeScriptId.isEmpty() || safeCaption.isEmpty()) return null
        synchronized(lock) {
            // 同名命令视为覆盖：旧 id 从表里摘掉，脚本再 register 会拿到新 id。
            val replaced = commands.values.filter { it.scriptId == safeScriptId && it.caption == safeCaption }
            replaced.forEach { commands.remove(it.id) }
            val perScript = commands.values.count { it.scriptId == safeScriptId }
            if (perScript >= MAX_PER_SCRIPT) return null
            val id = "m${++sequence}"
            commands[id] = Command(
                id = id,
                scriptId = safeScriptId,
                scriptName = scriptName.trim().take(MAX_NAME_LENGTH),
                caption = safeCaption,
                pageUrl = pageUrl.trim().take(MAX_URL_LENGTH),
                registeredAt = now
            )
            return id
        }
    }

    fun unregister(commandId: String): Boolean = synchronized(lock) {
        commands.remove(commandId.trim()) != null
    }

    /** 删除一个脚本注册的全部命令（脚本被删除/停用时调用）。返回删除条数。 */
    fun clear(scriptId: String): Int = synchronized(lock) {
        val ids = commands.values.filter { it.scriptId == scriptId }.map { it.id }
        ids.forEach { commands.remove(it) }
        ids.size
    }

    fun clearAll() {
        synchronized(lock) { commands.clear() }
    }

    fun list(): List<Command> = synchronized(lock) { commands.values.toList() }

    fun listFor(scriptId: String): List<Command> = synchronized(lock) {
        commands.values.filter { it.scriptId == scriptId }
    }

    fun count(): Int = synchronized(lock) { commands.size }

    companion object {
        /** 单个脚本最多注册多少条：够覆盖正常脚本，防止恶意脚本把菜单刷爆。 */
        const val MAX_PER_SCRIPT = 32
        private const val MAX_CAPTION_LENGTH = 120
        private const val MAX_NAME_LENGTH = 120
        private const val MAX_URL_LENGTH = 2048

        val shared = ScriptMenuStore()
    }
}
