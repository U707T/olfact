package cn.olfact.core.script

/**
 * `@grant` 的「人话」翻译。
 *
 * 边界（与计划 §6.F.4 一致）：**只记录 + 提示，不做严格沙箱**。GM_* 桥是整页可用的，
 * 不会按 @grant 逐项拒绝；@connect 也不限制请求目标。所以这里的作用是让用户在脚本页
 * 看到「这个脚本申请了哪些能力」以及高风险项提醒，而不是权限控制。
 */
object ScriptPermissions {

    private val LABELS = linkedMapOf(
        "GM_GETVALUE" to "读取脚本存储",
        "GM_SETVALUE" to "写入脚本存储",
        "GM_DELETEVALUE" to "删除脚本存储",
        "GM_LISTVALUES" to "枚举脚本存储",
        "GM_XMLHTTPREQUEST" to "跨域网络请求",
        "GM_ADDSTYLE" to "注入样式",
        "GM_ADDELEMENT" to "插入页面元素",
        "GM_SETCLIPBOARD" to "写剪贴板",
        "GM_NOTIFICATION" to "发通知",
        "GM_OPENINTAB" to "打开新标签页",
        "GM_DOWNLOAD" to "下载文件",
        "GM_REGISTERMENUCOMMAND" to "注册菜单命令",
        "GM_GETRESOURCETEXT" to "读取 @resource 文本",
        "GM_GETRESOURCEURL" to "读取 @resource 地址",
        "GM_INFO" to "读取脚本信息",
        "UNSAFEWINDOW" to "访问页面原始 window"
    )

    /** 已知授权项的中文说明；未知项按原文保留（不静默吞掉，用户至少能看到声明）。 */
    fun summary(grants: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        for (raw in grants) {
            val key = raw.trim().uppercase()
            if (key.isEmpty()) continue
            out.add(LABELS[key] ?: raw.trim())
        }
        return out.toList()
    }

    /** 需要提醒用户的风险点；没有风险返回空列表。 */
    fun warnings(grants: List<String>): List<String> {
        val keys = grants.map { it.trim().uppercase() }.toSet()
        val out = ArrayList<String>()
        if ("GM_XMLHTTPREQUEST" in keys || "GM.XMLHTTPREQUEST" in keys) {
            out.add("申请了跨域请求（GM_xmlhttpRequest），@connect 不做目标限制")
        }
        if ("UNSAFEWINDOW" in keys) out.add("申请了 unsafeWindow（可读写页面 window）")
        if ("GM_DOWNLOAD" in keys) out.add("申请了 GM_download（会把文件写入下载队列）")
        return out
    }
}
