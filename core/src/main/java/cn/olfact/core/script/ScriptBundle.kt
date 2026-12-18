package cn.olfact.core.script

import cn.olfact.core.api.UserScript

/**
 * 脚本导出：把多个脚本合并成一个 `.user.js` 文本。
 *
 * 为什么合并成一个文件：原版「导出全部脚本」给的也是单文件；Android 分享一个文件
 * 比分享 N 个文件稳（部分接收方只处理第一个附件）。每段之间用一行注释分隔，接收方
 * 按 `// ==UserScript==` 手工拆分即可。
 */
object ScriptBundle {

    data class Entry(val meta: UserScript, val code: String)

    fun export(entries: List<Entry>): String = buildString {
        append("// olfact 脚本导出：共 ").append(entries.size).append(" 个脚本\n")
        append("// 每个脚本以「// ===== 脚本：名称 =====」分隔\n\n")
        entries.forEachIndexed { index, entry ->
            if (index > 0) append("\n\n")
            append("// ===== 脚本：")
            append(entry.meta.name.replace('\n', ' '))
            if (entry.meta.version.isNotBlank()) {
                append(" (v")
                append(entry.meta.version)
                append(")")
            }
            append(" =====\n")
            append(entry.code.trimEnd())
            append('\n')
        }
    }

    /** 建议文件名（不含扩展名）：`olfact-scripts`。 */
    fun fileName(): String = "olfact-scripts.user.js"
}
