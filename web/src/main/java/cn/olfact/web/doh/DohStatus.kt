package cn.olfact.web.doh

/**
 * 供设置页渲染的快照（TECH-PLAN §4.5-8）。字段名与面板一一对应。
 */
data class DohStatus(
    val running: Boolean = false,
    val proxying: Boolean = false,
    val mode: DohMode = DohMode.SMART,
    val domesticUpstream: String? = null,
    val foreignUpstream: String? = null,
    val avgLatencyMs: Long = 0L,
    val cacheHitRate: Double = 0.0,
    val failures: Long = 0L,
    val todayQueries: Long = 0L,
    val ruleCount: Int = 0,
    val consecutiveFailures: Int = 0,
    /** 当前错误：成功后清空，用于「现在怎么了」。 */
    val lastError: String? = null,
    /** 最近一次失败：成功后仍保留，直到下一次失败覆盖，用于「刚才为什么不行」。 */
    val lastFailure: String? = null,
    val lastFailureAt: Long = 0L
) {
    val encryptedRatioText: String get() = if (proxying) "页面流量已接管" else "仅应用内生效"

    companion object {
        fun idle(): DohStatus = DohStatus()
    }
}
