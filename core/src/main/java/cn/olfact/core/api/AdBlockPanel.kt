package cn.olfact.core.api

/**
 * 拦截面板的只读统计。字段对应 B5 设置页要显示的那几项，
 * 由 B4 的 `AdBlockManager.state` 适配而来（见 app 侧 `ModuleBackends`）。
 */
data class AdBlockStats(
    val enabled: Boolean = false,
    val totalBlocked: Long = 0,
    val todayBlocked: Long = 0,
    val ruleCount: Int = 0,
    val subscriptionCount: Int = 0,
    val lastUpdatedAt: Long = 0,
    val engineReady: Boolean = false,
    val engineName: String = "",
    /** 降级/截断原因（如规则超过上限、部分订阅未完整加载）；null 表示无。 */
    val degradedReason: String? = null,
    /** 手动「网址过滤」规则条数。 */
    val manualRuleCount: Int = 0,
    /** 手动「网页元素拦截」规则条数。 */
    val cosmeticRuleCount: Int = 0
)

/** 订阅条目（面板展示用）。[lastError] 是最近一次拉取/解析失败的原因，成功后清空。 */
data class AdBlockSubscription(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true,
    val ruleCount: Int = 0,
    val lastError: String? = null
)

/**
 * 设置页可写的控制面。实现方：app 侧的适配器，转发给 B4 的 `AdBlockManager`。
 *
 * 与 [AdBlockHook] 的分工：`AdBlockHook` 是请求链路的热路径（同步、快），
 * 这里只服务设置页（允许慢、允许 IO）。
 */
interface AdBlockController {
    fun stats(): AdBlockStats
    fun setEnabled(enabled: Boolean)
    fun subscriptions(): List<AdBlockSubscription>
    fun setSubscriptionEnabled(id: String, enabled: Boolean)
    fun addSubscription(name: String, url: String)
    fun removeSubscription(id: String)
    fun refresh()

    /**
     * 带结果的规则更新（设置面板用）。默认实现退回 [refresh]，
     * 成功与否由实现决定；不支持细粒度结果的实现可以只回调成功。
     */
    fun refreshAsync(onDone: (Boolean, String) -> Unit) {
        runCatching { refresh() }
            .onSuccess { onDone(true, "已开始更新规则") }
            .onFailure { onDone(false, it.message ?: "更新失败") }
    }

    /**
     * 新增订阅并等待这一条的首次下载结果（设置页「添加订阅」用）。
     *
     * 默认实现退回 [addSubscription] + [refreshAsync]（会连带更新全部订阅）。支持单条更新的
     * 实现应只拉新增的那一条，避免和后台自动更新并发、重复拉取整份订阅列表。
     */
    fun addSubscriptionAsync(name: String, url: String, onDone: (Boolean, String) -> Unit) {
        addSubscription(name, url)
        refreshAsync(onDone)
    }

    fun whitelist(): List<String>
    fun setWhitelist(hosts: List<String>)

    // ---- 手动网址过滤（原版 16「网址过滤拦截」入口）----

    /** 一条一行，原样返回用户规则（不再规范化，便于编辑时保持原样）。 */
    fun manualRules(): List<String> = emptyList()

    /** @return true = 新增成功；false = 空规则 / 重复 / 不支持的写法。 */
    fun addManualRule(rule: String): Boolean = false

    fun removeManualRule(rule: String): Boolean = false

    fun clearManualRules(): Boolean = false

    /** 整份替换手动规则（批量编辑用）：一次写盘，失败时原规则保留。 */
    fun setManualRules(rules: List<String>): Boolean = false

    // ---- 网页元素拦截（原版 16「网页元素拦截」入口）----

    /** 已配置规则的站点（按写入顺序）。 */
    fun cosmeticHosts(): List<String> = emptyList()

    /** 某站点精确匹配的 selector 列表（父域共享的规则不在其中）。 */
    fun cosmeticRules(host: String): List<String> = emptyList()

    fun addCosmeticRule(host: String, selector: String): Boolean = false

    fun removeCosmeticRule(host: String, selector: String): Boolean = false

    fun clearCosmeticHost(host: String) = Unit
}
