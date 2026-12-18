package cn.olfact.core.backup

/**
 * 「清除数据」可多选项的映射表（原版 6.82 更多设置页的清除数据对话框，见 docs/refs/11）。
 *
 * 纯逻辑放在 core/backup，原因：
 * - 清理动作本身就在 [PrivacyCleaner] 与 app 的 `AppPrivacy` 里，选项 ID/文案/默认勾选跟它们同域；
 * - 这段映射必须被纯 JVM 单测覆盖（勾选项 → 清理动作不能漏项、也不能出现「界面有、后端没有」的假项）。
 *
 * 注意：**这里只有数据映射**，不含任何 Android API 调用——真正执行在 app 侧 `AppPrivacy.clearData`。
 */
enum class PrivacyCleanOption(val id: String, val label: String) {
    /** 网页缓存（含 WebView 内核缓存；不碰下载中的临时分片）。 */
    CACHE("cache", "缓存"),

    /** 浏览历史。 */
    HISTORY("history", "历史记录"),

    /** Cookie（所有网站退出登录）。 */
    COOKIES("cookies", "Cookie"),

    /** 本地存储：WebStorage（localStorage/IndexedDB）与表单/HTTP 认证记录。 */
    WEB_STORAGE("storage", "本地存储"),

    /** 已落盘的标签会话（下次启动不再恢复刚清掉的页面）。 */
    TABS("tabs", "标签会话"),

    /** 播放器续播断点。 */
    PLAYBACK("playback", "播放断点"),

    /** 最近嗅探记录（含地址/标题）。 */
    SNIFF("sniff", "最近嗅探")
}

object PrivacyCleanPlan {

    /** 全部选项（对话框按这个顺序展示）。 */
    val all: List<PrivacyCleanOption> = PrivacyCleanOption.entries

    /**
     * 默认勾选：缓存 + 历史 + Cookie。
     *
     * 原版清除数据默认值是「缓存等」（docs/refs/11 的右值），但没有默认勾掉账号登录态；
     * 这里默认勾 Cookie 是因为它是浏览器最常见的清理诉求，且对话框里随时可取消。
     */
    fun defaultSelection(): Set<PrivacyCleanOption> = linkedSetOf(
        PrivacyCleanOption.CACHE,
        PrivacyCleanOption.HISTORY,
        PrivacyCleanOption.COOKIES
    )

    /** 序列化成稳定顺序的逗号分隔 id（用于记忆上次勾选）。 */
    fun encode(selection: Set<PrivacyCleanOption>): String =
        all.filter { it in selection }.joinToString(",") { it.id }

    /** 反序列化；未知 id 忽略，空/坏值回退默认勾选。 */
    fun decode(raw: String?): Set<PrivacyCleanOption> {
        if (raw.isNullOrBlank()) return defaultSelection()
        val ids = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val picked = all.filter { it.id in ids }.toCollection(linkedSetOf())
        return picked.ifEmpty { defaultSelection() }
    }

    /** 对话框行右侧/清理前确认文案：「缓存等」/「缓存、历史记录等 3 项」。 */
    fun summary(selection: Set<PrivacyCleanOption>): String {
        val picked = all.filter { it in selection }
        return when (picked.size) {
            0 -> "未选择"
            1 -> picked[0].label
            else -> "${picked.take(2).joinToString("、") { it.label }}等 ${picked.size} 项"
        }
    }
}
