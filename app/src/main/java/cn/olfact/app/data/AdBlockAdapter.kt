package cn.olfact.app.data

import cn.olfact.core.adblock.AdBlockManager
import cn.olfact.core.adblock.ResourceType
import cn.olfact.core.adblock.SubscriptionUpdater
import cn.olfact.core.adblock.UrlTools
import cn.olfact.core.api.AdBlockController
import cn.olfact.core.api.AdBlockStats
import cn.olfact.core.api.AdBlockSubscription
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** `core/api` 拦截面板 → B4 的 `AdBlockManager`。 */
class AdBlockAdapter(private val manager: AdBlockManager) : AdBlockController {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun stats(): AdBlockStats {
        val s = manager.state.value
        return AdBlockStats(
            enabled = s.enabled,
            totalBlocked = s.stats.total,
            todayBlocked = s.stats.today,
            ruleCount = s.ruleCount,
            subscriptionCount = s.subscriptions.count { it.enabled },
            lastUpdatedAt = s.lastRefreshAt,
            engineReady = s.ruleCount > 0,
            engineName = s.engineLabel,
            degradedReason = s.truncatedSources.takeIf { it.isNotEmpty() }?.let { ids ->
                val names = ids.map { id -> s.subscriptions.firstOrNull { it.id == id }?.title ?: id }
                "规则数超过上限，已按订阅均分截断；以下订阅未完整加载：${names.joinToString("、")}"
            },
            manualRuleCount = s.manualRuleCount,
            cosmeticRuleCount = s.cosmeticRuleCount
        )
    }

    override fun setEnabled(enabled: Boolean) = manager.setEnabled(enabled)

    /** 面板测试入口：当前页对某请求的判定（含手动规则 / 白名单 / 订阅引擎）。 */
    fun wouldBlock(
        url: String,
        pageUrl: String,
        accept: String? = null,
        secFetchDest: String? = null,
        isForMainFrame: Boolean = false
    ): Boolean {
        val type = ResourceType.fromRequest(url, accept, secFetchDest, isForMainFrame)
        return manager.shouldBlock(url, UrlTools.hostOf(pageUrl), type)
    }

    override fun subscriptions(): List<AdBlockSubscription> =
        manager.state.value.subscriptions.map {
            AdBlockSubscription(it.id, it.title, it.url, it.enabled, it.ruleCount, it.lastError)
        }

    override fun setSubscriptionEnabled(id: String, enabled: Boolean) =
        manager.setSubscriptionEnabled(id, enabled)

    override fun addSubscription(name: String, url: String) {
        manager.addSubscription(name, url)
    }

    /**
     * 设置页「添加订阅」：只新增并等待这一条下载，不触发 updateAll。
     * 旧流程是 addSubscription（后台 updateOne）后立刻 refreshAsync(force=true) 全量拉一遍，
     * 新订阅会被拉两次、其它订阅也被无谓重拉。
     */
    override fun addSubscriptionAsync(name: String, url: String, onDone: (Boolean, String) -> Unit) {
        scope.launch {
            val result = runCatching {
                // autoUpdate=false：由下面显式 updateOne 等待结果，避免同一条拉两次。
                val sub = manager.addSubscription(name, url, autoUpdate = false)
                manager.updateOne(sub.id, force = false)
            }
            val ruleCount = manager.state.value.ruleCount
            withContext(Dispatchers.Main) {
                result.fold(
                    onSuccess = { r ->
                        val (ok, message) = when {
                            r.error != null -> false to (r.error ?: "更新失败")
                            r.updated -> true to "订阅已更新（${r.ruleCount} 条）· 当前 $ruleCount 条规则"
                            r.notModified -> true to "订阅已是最新 · 当前 $ruleCount 条规则"
                            else -> true to "已添加订阅 · 当前 $ruleCount 条规则"
                        }
                        onDone(ok, message)
                    },
                    onFailure = { onDone(false, it.message ?: "更新失败") }
                )
            }
        }
    }

    override fun removeSubscription(id: String) = manager.removeSubscription(id)

    override fun refresh() {
        scope.launch { runCatching { manager.updateAll(force = true) } }
    }

    override fun refreshAsync(onDone: (Boolean, String) -> Unit) {
        scope.launch {
            val result = runCatching { manager.updateAll(force = true) }
            val ruleCount = manager.state.value.ruleCount
            withContext(Dispatchers.Main) {
                result.fold(
                    onSuccess = { summary ->
                        val (ok, message) = when (summary.outcome()) {
                            SubscriptionUpdater.UpdateOutcome.NOTHING_TO_UPDATE ->
                                true to "没有启用的订阅 · 当前 $ruleCount 条规则"
                            SubscriptionUpdater.UpdateOutcome.SUCCESS -> {
                                val status = if (summary.updated == 0) "订阅已是最新" else "规则已更新"
                                true to "$status · 更新 ${summary.updated}，未变更 ${summary.notModified} · 当前 $ruleCount 条规则"
                            }
                            SubscriptionUpdater.UpdateOutcome.PARTIAL_FAILURE ->
                                false to "部分更新：${summary.updated} 个成功、${summary.notModified} 个未变更、${summary.failed} 个失败；已有规则保留（当前 $ruleCount 条）"
                            SubscriptionUpdater.UpdateOutcome.ALL_FAILED ->
                                false to "全部 ${summary.total} 个订阅更新失败；已有规则保留（当前 $ruleCount 条）"
                        }
                        onDone(ok, message)
                    },
                    onFailure = { onDone(false, it.message ?: "更新失败") }
                )
            }
        }
    }

    override fun whitelist(): List<String> = manager.whitelist()

    override fun setWhitelist(hosts: List<String>) {
        val target = hosts.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        manager.whitelist().filterNot { it in target }.forEach { manager.removeWhitelist(it) }
        target.filterNot { manager.isWhitelisted(it) }.forEach { manager.addWhitelist(it) }
    }

    // ---- 手动网址过滤 ----

    override fun manualRules(): List<String> = manager.manualRules()

    override fun addManualRule(rule: String): Boolean = manager.addManualRule(rule)

    override fun setManualRules(rules: List<String>): Boolean = manager.setManualRules(rules)

    override fun removeManualRule(rule: String): Boolean = manager.removeManualRule(rule)

    override fun clearManualRules(): Boolean = manager.clearManualRules()

    // ---- 网页元素拦截 ----

    override fun cosmeticHosts(): List<String> = manager.cosmeticHosts()

    override fun cosmeticRules(host: String): List<String> = manager.cosmeticRules(host)

    override fun addCosmeticRule(host: String, selector: String): Boolean =
        manager.addCosmeticRule(host, selector)

    override fun removeCosmeticRule(host: String, selector: String): Boolean =
        manager.removeCosmeticRule(host, selector)

    override fun clearCosmeticHost(host: String) {
        manager.clearCosmeticHost(host)
    }
}
