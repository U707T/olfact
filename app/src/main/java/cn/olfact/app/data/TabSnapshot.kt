package cn.olfact.app.data

/**
 * 「启动时恢复标签」落盘快照的决策。
 *
 * 返回 `null` 表示**不要覆盖**磁盘上已有的会话文件。
 *
 * 旧规则只挡住「只剩启动占位页」这一种情况：`manual`/`always` 下用户随手多开一个空白标签
 * 再退到后台，`save()` 就会写一份空数组，把上次会话（手动恢复的唯一来源）直接抹掉。
 * 现在只有「确实有普通标签的网址」或「用户自己关过标签」才允许写空。
 *
 * - `never`：始终写空，切到「不恢复」后旧会话不该留在文件里；
 * - 普通标签里有真实网址：只存这些标签（无痕 URL 不落盘；只浏览过无痕页不算「有内容」）；
 * - 关过普通标签：空白就是用户操作的结果，照实写入；
 * - 其余（只有启动占位页 / 新开的空白标签 / 只浏览过无痕页）：保留上次会话。
 */
internal fun tabSnapshotForSave(
    mode: String,
    tabs: List<Tab>,
    closedSinceLaunch: Boolean
): List<Tab>? {
    if (mode == "never") return emptyList()
    val persistable = tabs.filterNot { it.incognito }
    return when {
        persistable.any { it.url.isNotBlank() } -> persistable
        closedSinceLaunch -> emptyList()
        else -> null
    }
}
