package cn.olfact.core.adblock

import android.content.Context
import cn.olfact.core.api.AdBlockHook
import cn.olfact.core.b4.B4Log
import cn.olfact.core.backup.CosmeticRuleBackupSection
import cn.olfact.core.backup.ManualFilterBackupSection
import cn.olfact.core.backup.SubscriptionBackupSection
import cn.olfact.core.backup.WhitelistBackupSection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class AdBlockState(
    val enabled: Boolean = true,
    val engineKind: EngineKind = EngineKind.KOTLIN,
    val nativeAvailable: Boolean = false,
    val nativeError: String? = null,
    val ruleCount: Int = 0,
    val subscriptions: List<Subscription> = emptyList(),
    val whitelist: Set<String> = emptySet(),
    val stats: BlockStatsSnapshot = BlockStatsSnapshot(),
    val lastRefreshAt: Long = 0L,
    val lastError: String? = null,
    /** 因规则上限被截断、没有完整加载的订阅 id（Kotlin 降级引擎才有）。 */
    val truncatedSources: List<String> = emptyList(),
    /** 手动「网址过滤」规则条数（原版 16 截图的第一行入口）。 */
    val manualRuleCount: Int = 0,
    /** 手动「网页元素拦截」规则条数（按站点分组的 selector 总数）。 */
    val cosmeticRuleCount: Int = 0
) {
    val engineLabel: String get() = engineKind.displayName
}

class AdBlockConfig(
    val dataDir: File,
    val assetReader: ((String) -> String?)? = null,
    val httpClient: OkHttpClient = SubscriptionUpdater.defaultClient(),
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    val preferNative: Boolean = true,
    val maxKotlinRules: Int = FilterListParser.DEFAULT_RULE_LIMIT
)

/**
 * 拦截总装配：订阅 → 规则文本 → 引擎 → [AdBlockHook]。
 *
 * 线程模型：
 * - [engine] 用 `@Volatile` 整体替换，刷新时先建新引擎再换指针，浏览器线程不会看到半成品；
 * - 计数走 [BlockStats]，每 20 次落一次盘；
 * - 状态用 [StateFlow] 暴露给设置页（B5）。
 */
class AdBlockManager(private val config: AdBlockConfig) : AdBlockHook, Closeable {

    private val store = SubscriptionStore(config.dataDir)
    private val whitelist = WhitelistStore(File(config.dataDir, "whitelist.json"))
    private val stats = BlockStats(File(config.dataDir, "stats.json"))
    /**
     * 手动网址过滤（用户资产，独立于订阅文本，永远全部生效）。
     *
     * 走 [ManualFilterStore.forFile] 而不是直接 new：B 组/设置页是拿 Context 的
     * companion 入口写规则，两边必须是同一个实例，否则刚加的规则在匹配链里看不到。
     */
    private val manualFilters = ManualFilterStore.forFile(File(config.dataDir, "manual_filters.json"))
    /** 手动元素隐藏规则（B 组元素点选写入这里）。 */
    private val cosmeticRules = CosmeticRuleStore.forFile(File(config.dataDir, "cosmetic_rules.json"))
    private val updater = SubscriptionUpdater(store, config.httpClient, config.assetReader)

    private val _state = MutableStateFlow(AdBlockState())
    val state: StateFlow<AdBlockState> = _state.asStateFlow()

    @Volatile
    private var engine: AdBlockEngine? = null

    @Volatile
    private var enabled: Boolean = true

    private val started = AtomicBoolean(false)
    private val lastStatsPublish = AtomicLong(0L)

    /** 上次成功构建/更新规则的时间。开关、白名单变化不能刷新它（设置页会显示「刚刚更新」）。 */
    @Volatile
    private var lastRefreshAt: Long = 0L

    /** 最近一次建引擎的错误（「没有可用规则」等）。开关/白名单变化不该把它抹掉。 */
    @Volatile
    private var lastError: String? = null

    /** 最近一次建引擎被上限截断的订阅 id（Kotlin 降级引擎）。 */
    @Volatile
    private var lastTruncatedSources: List<String> = emptyList()

    /**
     * 建引擎的串行化闸门。
     *
     * 刷新有 7 个入口（启动、改订阅开关、增删订阅、导入重载、全量更新、单条更新、备份恢复），
     * 不加锁时两条协程会各自建出一个引擎，后完成的那个把先完成的 `close()` 掉，
     * 而浏览器线程可能正在用它 `check()`——use-after-close，轻则漏拦，重则崩在 native 里。
     */
    private val refreshLock = Mutex()
    // 下载和元数据提交也要串行；不要持有 refreshLock 等网络，停用/删除仍可立即重建。
    private val updateLock = Mutex()

    // ------------------------------------------------------------ lifecycle

    fun start() {
        if (!started.compareAndSet(false, true)) return
        publish()
        config.scope.launch { runStartupTasks() }
    }

    /**
     * 启动时的准备流程（`start()` 在后台 scope 里调用；internal 让单测可以直接 await）。
     *
     * 顺序：本地内置清单/引擎（断网也有节选规则）→ 总开关关闭则完全不联网 →
     * 已启用在线订阅都在 12 小时内成功检查过则跳过自动更新（节流）→ 否则后台增量更新。
     * 手动「立即更新」走 [updateAll] + `force=true`，不经过这里的节流。
     */
    internal suspend fun runStartupTasks() {
        // 先让内置规则可用，再联网更新：慢网/断网时拦截不会一直空着。
        runCatching { updateLock.withLock { updater.ensureBuiltinsInstalled() } }
            .onFailure { B4Log.w(TAG, "内置清单安装失败", it) }
        runCatching { refresh() }
            .onFailure { B4Log.e(TAG, "首次建引擎失败", it) }

        // 总开关关闭时不联网：用户明确不要拦截，启动不应产生订阅流量。
        // （本地 ensure/refresh 仍执行，这样重新打开开关时规则已就绪，不用等下一次拉取。）
        if (!enabled) {
            B4Log.d(TAG, "广告拦截已关闭，跳过启动更新")
            return
        }
        // 自动更新节流：所有启用的在线订阅都在 12 小时内成功检查过就跳过；内置清单不计。
        if (!isAutoUpdateDue()) {
            B4Log.d(TAG, "启用的在线订阅均在 ${AUTO_UPDATE_INTERVAL_HOURS} 小时内更新过，跳过启动更新")
            return
        }
        // 内置节选只有几十条，不下载完整清单时用户会以为拦截“完全没用”。
        // updateAll 结束后（有更新时）会再 refresh 一次，用完整规则替换节选引擎。
        // 只检查过期的在线订阅（混合场景不会连带重拉刚更新过的那几条）；内置清单仍做本地对比。
        runCatching { updateDueAtStartup() }
            .onFailure { B4Log.w(TAG, "启动更新订阅失败", it) }
    }

    /** 启动时的非强制更新：仅在线订阅按 [AUTO_UPDATE_INTERVAL_MS] 节流，内置清单始终本地校对。 */
    private suspend fun updateDueAtStartup() = updateAll(false, AUTO_UPDATE_INTERVAL_MS)

    /**
     * 是否需要做（非强制的）启动自动更新。
     *
     * 只要有一条启用的在线订阅从未成功更新（lastUpdated=0）或上次成功更新距今超过
     * [AUTO_UPDATE_INTERVAL_HOURS] 小时就需要检查；内置清单的 lastUpdated 不参与判断。
     * 没有启用的在线订阅时返回 false（启动不必走一次空的全量更新）。
     */
    internal fun isAutoUpdateDue(now: Long = System.currentTimeMillis()): Boolean {
        val online = store.items.value.filter { it.enabled && !it.isBuiltin && it.url.isNotBlank() }
        if (online.isEmpty()) return false
        val cutoff = now - AUTO_UPDATE_INTERVAL_MS
        return online.any { it.lastUpdated <= cutoff }
    }

    /** 重建引擎。订阅变更、规则更新、白名单变更后调用；并发调用会被串行化（见 [refreshLock]）。 */
    suspend fun refresh(): Boolean = withContext(Dispatchers.IO) {
        refreshLock.withLock { rebuild() }
    }

    private fun rebuild(): Boolean {
        val items = store.items.value
        val sb = StringBuilder(1 shl 19)
        val lists = ArrayList<FilterListParser.Source>()
        var usedLists = 0
        for (sub in items) {
            if (!sub.enabled) continue
            val body = updater.rulesText(sub)
            if (body.isNullOrBlank()) continue
            sb.append(body).append('\n')
            lists.add(FilterListParser.Source(sub.id, body))
            usedLists++
        }
        val text = sb.toString()
        var truncated = emptyList<String>()
        val created: AdBlockEngine? = if (text.isBlank()) {
            null
        } else {
            try {
                // Rust 引擎能吃完整拼接文本；Kotlin 降级引擎必须按订阅公平分配上限，
                // 否则靠后的订阅整份为 0（旧实现的"谁先谁通吃"）。
                var built: AdBlockEngine? = null
                if (config.preferNative && AdBlockNative.available) {
                    built = AdBlockEngineFactory.create(
                        rulesText = text,
                        sourceId = "combined($usedLists)",
                        engineCache = File(config.dataDir, "engine.dat"),
                        preferNative = true,
                        maxKotlinRules = config.maxKotlinRules
                    )
                    // 厂里 native 创建失败会落回 Kotlin（按拼接顺序截断），这里丢弃重做公平分配。
                    if (built.kind != EngineKind.RUST) {
                        built.close()
                        built = null
                    }
                }
                if (built == null) {
                    val parsed = FilterListParser.parseFair(lists, config.maxKotlinRules)
                    truncated = parsed.truncatedSources
                    built = KotlinAdBlockEngine(parsed, config.maxKotlinRules)
                }
                built
            } catch (t: Throwable) {
                B4Log.e(TAG, "引擎构建失败", t)
                null
            }
        }
        val old = engine
        engine = created
        old?.close()
        if (created != null) lastRefreshAt = System.currentTimeMillis()
        B4Log.d(TAG, "引擎就绪：${created?.kind} / ${created?.ruleCount ?: 0} 条 / $usedLists 个订阅")
        if (truncated.isNotEmpty()) {
            B4Log.w(TAG, "规则超过上限 ${config.maxKotlinRules} 条，已按订阅均分截断：${truncated.joinToString()}")
        }
        // 错误只在建引擎时更新：之前 publish() 默认把 lastError 清成 null，
        // 用户看到「没有可用规则」后随便拨一下开关，提示就消失了，问题还在。
        lastError = if (created == null) "没有可用规则" else null
        lastTruncatedSources = truncated
        publish()
        return created != null
    }

    override fun close() {
        engine?.close()
        engine = null
        stats.flush()
    }

    // ------------------------------------------------------------- AdBlockHook

    override fun shouldBlock(url: String, pageHost: String): Boolean =
        shouldBlock(url, pageHost, ResourceType.guess(url))

    override fun shouldBlock(url: String, pageHost: String, type: String): Boolean =
        shouldBlock(url, pageHost, ResourceType.fromOption(type) ?: ResourceType.guess(url))

    fun shouldBlock(url: String, pageHost: String, type: ResourceType): Boolean {
        if (!enabled) return false
        if (url.isEmpty()) return false
        val scheme = url.substringBefore(':', "").lowercase()
        if (scheme != "http" && scheme != "https") return false
        if (pageHost.isNotEmpty() && whitelist.contains(pageHost)) return false
        // 手动网址过滤优先于订阅引擎：它必须「加了就生效」，
        // 不能因为订阅为空（engine == null）而被跳过。
        if (manualFilters.matches(url)) return true
        val current = engine ?: return false
        return try {
            current.check(url, pageHost.ifBlank { null }, type)
        } catch (t: Throwable) {
            B4Log.w(TAG, "check 异常：$url", t)
            false
        }
    }

    /**
     * 检查 + 计数一步到位。B2 推荐用这个（`shouldBlock` 只做判断，不计数）。
     */
    fun block(url: String, pageHost: String, type: ResourceType = ResourceType.guess(url)): Boolean {
        val hit = shouldBlock(url, pageHost, type)
        if (hit) {
            stats.record(type)
            publishStatsThrottled()
        }
        return hit
    }

    override fun cosmeticCss(pageHost: String): String {
        if (!enabled || pageHost.isBlank()) return ""
        if (whitelist.contains(pageHost)) return ""
        val fromEngine = try {
            engine?.cosmeticSelectors(pageHost) ?: emptyList()
        } catch (t: Throwable) {
            B4Log.w(TAG, "cosmetic 异常：$pageHost", t)
            emptyList()
        }
        // 手动规则（元素点选/手填 selector）与订阅里的 ##selector 合并注入。
        val selectors = if (fromEngine.isEmpty()) {
            cosmeticRules.selectorsFor(pageHost)
        } else {
            val merged = ArrayList<String>(fromEngine.size + 8)
            merged.addAll(fromEngine)
            merged.addAll(cosmeticRules.selectorsFor(pageHost))
            merged
        }
        if (selectors.isEmpty()) return ""
        val clean = ArrayList<String>(selectors.size)
        for (s in selectors) {
            val t = s.trim()
            if (t.isEmpty() || t.length > 400) continue
            if (t.contains('{') || t.contains('}') || t.contains('\n')) continue
            if (!clean.contains(t)) clean.add(t)
            if (clean.size >= MAX_COSMETIC_SELECTORS) break
        }
        if (clean.isEmpty()) return ""
        return buildString(clean.size * 16 + 32) {
            append(clean.joinToString(","))
            append("{display:none!important}")
        }
    }

    override fun recordBlocked() {
        stats.record(ResourceType.OTHER)
        publishStatsThrottled()
    }

    // ---------------------------------------------------------------- 设置项

    fun setEnabled(value: Boolean) {
        if (enabled == value) return
        enabled = value
        updater.setNetworkEnabled(value)
        publish()
        if (value) config.scope.launch { fillMissingRules() }
    }

    fun isEnabled(): Boolean = enabled

    fun isWhitelisted(host: String): Boolean = whitelist.contains(host)

    fun addWhitelist(domain: String): Boolean {
        val ok = whitelist.add(domain)
        if (ok) publish()
        return ok
    }

    fun removeWhitelist(domain: String): Boolean {
        val ok = whitelist.remove(domain)
        if (ok) publish()
        return ok
    }

    fun whitelist(): List<String> = whitelist.all()

    // -------------------------------------------------------- 手动网址过滤

    /** 一行一条规则；[ManualFilterStore.normalize] 会拒绝注释与空行。 */
    fun manualRules(): List<String> = manualFilters.rules()

    fun addManualRule(raw: String): Boolean {
        val ok = manualFilters.add(raw)
        // 手动规则走独立的 matcher，不参与订阅引擎构建；发布状态让面板的条数立即刷新即可。
        if (ok) publish()
        return ok
    }

    fun removeManualRule(raw: String): Boolean {
        val ok = manualFilters.remove(raw)
        if (ok) publish()
        return ok
    }

    /** 设置页「清空」与备份恢复用。@return false = 写盘失败，规则保持原样。 */
    fun setManualRules(lines: Collection<String>): Boolean {
        // 一次写盘替换整份规则：失败时内存和磁盘都保持原样，不会先清空再写失败留下半截。
        val ok = manualFilters.replaceAll(lines)
        if (ok) publish()
        return ok
    }

    /** @return false = 写盘失败，原有规则保留。 */
    fun clearManualRules(): Boolean {
        val ok = manualFilters.clear()
        if (ok) publish()
        return ok
    }

    fun isManuallyBlocked(url: String): Boolean = manualFilters.matches(url)

    // -------------------------------------------------------- 元素隐藏规则

    fun cosmeticHosts(): List<String> = cosmeticRules.hosts()

    fun cosmeticRules(host: String): List<String> = cosmeticRules.list(host)

    fun addCosmeticRule(host: String, selector: String): Boolean {
        val ok = cosmeticRules.add(host, selector)
        if (ok) publish()
        return ok
    }

    fun removeCosmeticRule(host: String, selector: String): Boolean {
        val ok = cosmeticRules.remove(host, selector)
        if (ok) publish()
        return ok
    }

    fun clearCosmeticHost(host: String): Boolean {
        val ok = cosmeticRules.clearHost(host)
        if (ok) publish()
        return ok
    }

    fun cosmeticRuleCount(): Int = cosmeticRules.hosts().sumOf { cosmeticRules.list(it).size }

    /** Backup must see the same live stores as the settings UI. */
    fun subscriptionBackupSection() = SubscriptionBackupSection(store)
    fun whitelistBackupSection() = WhitelistBackupSection(whitelist)
    /** 手动网址过滤规则：与设置页共享同一个 [ManualFilterStore] 实例。 */
    fun manualFilterBackupSection() = ManualFilterBackupSection(manualFilters)
    /** 网页元素隐藏规则：与设置页/元素点选共享同一个 [CosmeticRuleStore] 实例。 */
    fun cosmeticRuleBackupSection() = CosmeticRuleBackupSection(cosmeticRules)

    fun setSubscriptionEnabled(id: String, value: Boolean) {
        store.update(id) { it.copy(enabled = value) } ?: return
        publish()
        config.scope.launch {
            runCatching { refresh() }
                .onFailure { B4Log.w(TAG, "切换订阅开关后重建引擎失败：$id", it) }
            if (value && enabled) fillMissingRules(id)
        }
    }

    private suspend fun fillMissingRules(id: String? = null) {
        runCatching {
            updateLock.withLock {
                // 等待期间可能已经下载、删除或停用；只补当前仍缺失的在线规则。
                for (item in store.items.value) {
                    if (!enabled) break
                    if (id != null && item.id != id) continue
                    val sub = store.items.value.firstOrNull { it.id == item.id } ?: continue
                    if (!sub.enabled || sub.isBuiltin || sub.url.isBlank()) continue
                    if (sub.lastUpdated > 0 && store.hasRules(sub.id)) continue
                    if (updater.update(sub).updated) refresh() else publish()
                }
            }
        }.onFailure { B4Log.w(TAG, "补下载订阅失败", it) }
    }

    /**
     * 新增一条自定义订阅。
     *
     * 默认会在后台只更新这一条（不连带其它订阅）。UI 需要等待结果时传 [autoUpdate] = false，
     * 再自己 `updateOne(id)`，避免「添加」和「等待」各拉一次同一条订阅。
     */
    fun addSubscription(title: String, url: String, autoUpdate: Boolean = true): Subscription {
        val id = "custom-" + Integer.toHexString((title + url).hashCode())
        val sub = Subscription(id = id, title = title.ifBlank { url }, url = url.trim(), enabled = true, order = 100)
        store.upsert(sub)
        publish()
        // 只拉新增的这一条：旧实现会顺带把所有已启用订阅（含首次启动刚启用的 EasyList）全部拉一遍。
        if (autoUpdate && enabled) {
            config.scope.launch {
                runCatching { updateOne(id, force = false) }
                    .onFailure { B4Log.w(TAG, "新增订阅更新失败：$id", it) }
            }
        }
        return sub
    }

    fun removeSubscription(id: String) {
        if (store.remove(id)) {
            publish()
            config.scope.launch { runCatching { refresh() } }
        }
    }

    /**
     * 从磁盘重读订阅与白名单并重建引擎。
     * 备份导入是另一个 [SubscriptionStore] 实例写的文件，导入完必须调这个，否则内存里还是旧清单。
     */
    suspend fun reload() {
        store.load()
        whitelist.load()
        manualFilters.load()
        cosmeticRules.load()
        refresh()
    }

    suspend fun updateAll(force: Boolean = false) = updateAll(force, null)

    private suspend fun updateAll(force: Boolean, maxAgeMs: Long?): SubscriptionUpdater.UpdateSummary = updateLock.withLock {
        if (!enabled) return@withLock SubscriptionUpdater.UpdateSummary()
        val summary = updater.updateAll(force, maxAgeMs)
        // 全部 304/未变更时规则文本没变，重建引擎只会白费 CPU（Kotlin 引擎要重解析上万条）；
        // 但引擎尚未建成（首次建引擎失败 / 只有手动规则）时仍要重建。手动「立即更新」仍会强制拉取。
        if (summary.updated > 0 || engine == null) refresh() else publish()
        summary
    }

    suspend fun updateOne(id: String, force: Boolean = true): SubscriptionUpdater.UpdateResult = updateLock.withLock {
        if (!enabled) return@withLock SubscriptionUpdater.UpdateResult(error = "广告拦截已关闭")
        val sub = store.items.value.firstOrNull { it.id == id }
            ?: return@withLock SubscriptionUpdater.UpdateResult(error = "订阅不存在")
        if (!sub.enabled) return@withLock SubscriptionUpdater.UpdateResult(error = "订阅已停用")
        val result = updater.update(sub, force)
        // 同 updateAll：没有新规则就不重建；引擎不存在时必须重建（例如这是第一条规则）。
        if (result.updated || engine == null) refresh() else publish()
        result
    }

    fun flush() {
        stats.flush()
    }

    fun resetStats() {
        stats.reset()
        publish()
    }

    fun refreshStats() {
        publish()
    }

    // ----------------------------------------------------------------- state

    @Synchronized
    private fun publish() {
        _state.value = AdBlockState(
            enabled = enabled,
            engineKind = engine?.kind ?: EngineKind.KOTLIN,
            nativeAvailable = AdBlockNative.available,
            nativeError = AdBlockNative.loadError,
            ruleCount = engine?.ruleCount ?: 0,
            subscriptions = store.items.value,
            whitelist = whitelist.all().toSet(),
            stats = stats.snapshot(),
            lastRefreshAt = lastRefreshAt,
            lastError = lastError,
            truncatedSources = lastTruncatedSources,
            manualRuleCount = manualFilters.rules().size,
            cosmeticRuleCount = cosmeticRules.hosts().sumOf { cosmeticRules.list(it).size }
        )
    }

    @Synchronized
    private fun publishStatsThrottled() {
        val now = System.currentTimeMillis()
        val last = lastStatsPublish.get()
        if (now - last < STATS_PUBLISH_INTERVAL_MS) return
        if (!lastStatsPublish.compareAndSet(last, now)) return
        val current = _state.value
        _state.value = current.copy(stats = stats.snapshot())
    }

    companion object {
        private const val TAG = "AdBlock"
        private const val MAX_COSMETIC_SELECTORS = 800
        private const val STATS_PUBLISH_INTERVAL_MS = 500L

        /** 启动自动更新节流窗口：启用的在线订阅都在此时间内成功检查过就跳过联网。 */
        internal const val AUTO_UPDATE_INTERVAL_HOURS = 12
        internal const val AUTO_UPDATE_INTERVAL_MS = AUTO_UPDATE_INTERVAL_HOURS * 60L * 60L * 1000L

        @Volatile
        private var instance: AdBlockManager? = null

        /** 进程内单例；B2/B5 都从这里拿。 */
        fun get(context: Context, initiallyEnabled: Boolean = true): AdBlockManager = instance ?: synchronized(this) {
            instance ?: create(context, initiallyEnabled).also { instance = it }
        }

        fun create(context: Context, initiallyEnabled: Boolean = true): AdBlockManager {
            val app = context.applicationContext
            val assets = app.assets
            val manager = AdBlockManager(
                AdBlockConfig(
                    dataDir = File(app.filesDir, "adblock"),
                    assetReader = { name ->
                        runCatching {
                            assets.open("${SubscriptionCatalog.ASSET_DIR}/$name")
                                .bufferedReader()
                                .use { it.readText() }
                        }.getOrNull()
                    }
                )
            )
            manager.setEnabled(initiallyEnabled)
            manager.start()
            return manager
        }
    }
}
