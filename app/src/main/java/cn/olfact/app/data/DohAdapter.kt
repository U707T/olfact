package cn.olfact.app.data

import cn.olfact.core.api.DohConfig
import cn.olfact.core.api.DohController
import cn.olfact.core.api.DohManager
import cn.olfact.core.api.DohMode
import cn.olfact.core.api.DohStatus
import cn.olfact.web.doh.DohManagerImpl
import cn.olfact.web.doh.DnsRules
import cn.olfact.web.doh.DohUpstream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/** `core/api` DoH 契约 → B2 的 `web.doh` 实现。 */
class DohAdapter(
    private val impl: DohManagerImpl,
    private val settings: cn.olfact.core.api.SettingsRepository
) : DohManager, DohController {

    init {
        // 闭包读取进程级站点配置入口；即使 adapter 晚于首个 Surface 初始化也能接上。
        impl.setSiteDohOverride { host -> siteDohOverrideProvider(host) }
    }

    private val settingsLock = Any()
    private val settingsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var appliedUpstream: String? = null
    private var appliedRules: Pair<DohMode, String>? = null
    private var appliedLinuxAcceleration: Boolean? = null

    /** 读取并应用最新设置。较早排队的操作不能拿旧开关或旧上游覆盖较新的选择。 */
    fun applySettings() = synchronized(settingsLock) {
        val mode = DohMode.of(settings.get(K.DOH_MODE))
        val text = settings.get(K.DOH_RULES)
        val url = selectedUpstreamUrl()
        val enabled = settings.get(K.DOH_ENABLED)
        val running = impl.status().running
        val linuxAcceleration = linuxAccelerationRequested()
        if (!enabled && running) impl.stop()
        if (enabled && (!running || url != appliedUpstream || linuxAcceleration != appliedLinuxAcceleration)) {
            start(DohConfig(true, mode, listOf(url), text.lines()))
            appliedUpstream = url
            appliedLinuxAcceleration = linuxAcceleration
        } else if (appliedRules != (mode to text)) {
            impl.updateRules(DnsRules.parse(text, mode.toWeb()))
        }
        appliedRules = mode to text
    }

    /** 配置已经保存；即使用户返回上一页，也要完成应用。 */
    fun applySettingsAsync() = settingsScope.async { applySettings() }

    /** 代理自检、挂载或熔断的状态由 Web 层维护。 */
    fun proxyError(): String? = impl.status().lastError

    /** 当前选中的上游地址（预设或自定义）。 */
    fun selectedUpstreamUrl(): String = settings.get(K.DOH_UPSTREAM).trim()

    /** 命中某个内置上游则返回它；否则视为自定义（auto / 空串返回 null）。 */
    fun presetFor(url: String): cn.olfact.web.doh.DohUpstream? =
        cn.olfact.web.doh.DohUpstream.byUrl(url)

    companion object {
        @Volatile
        private var siteDohOverrideProvider: (String) -> Boolean? = { null }

        /** 浏览器Surface每次安装同一个共享 SiteConfigStore 的最新查询入口。 */
        fun installSiteDohOverride(provider: (String) -> Boolean?) {
            siteDohOverrideProvider = provider
        }

        /** 「自动」：内置上游并发竞速。 */
        const val AUTO = "auto"

        /** 给界面用：判断某个地址是不是内置上游（不需要实例）。 */
        fun isPresetUrl(url: String): Boolean =
            cn.olfact.web.doh.DohUpstream.byUrl(url) != null

        /**
         * 把用户填的地址翻译成池子里的两条上游。
         *
         * 复用设置页的解析：HTTPS 公网上游、本机/内网 HTTP，缺省路径补 `/dns-query`。
         * 不合法返回空表；显式自定义地址由调用方校验后保存。
         */
        fun buildCustomUpstreams(url: String): List<cn.olfact.web.doh.DohUpstream> {
            if (url.trim().equals(AUTO, ignoreCase = true)) return emptyList()
            val parsed = DohUpstreams.parse(url) as? DohUpstreams.Result.Ok ?: return emptyList()
            val clean = parsed.url
            val label = "自定义 · ${parsed.host}"
            return listOf(
                cn.olfact.web.doh.DohUpstream(
                    id = "custom-cn", label = label, url = clean,
                    region = cn.olfact.web.doh.DohUpstream.Region.DOMESTIC,
                    supportsEcs = false, bootstrap = emptyList()
                ),
                cn.olfact.web.doh.DohUpstream(
                    id = "custom-intl", label = label, url = clean,
                    region = cn.olfact.web.doh.DohUpstream.Region.FOREIGN,
                    supportsEcs = false, bootstrap = emptyList()
                )
            )
        }
    }

    /** 自定义上游：同一地址注册成「国内 / 国外」两条身份，让它在任何分池里都能参选。 */
    fun customUpstreams(url: String): List<cn.olfact.web.doh.DohUpstream> = buildCustomUpstreams(url)

    fun shouldUseDoh(host: String): Boolean =
        impl.linuxAccelerationActive(host) || runCatching { impl.rules().useDoh(host) }.getOrDefault(false)

    /** 旧 CN 调用方仅作编译兼容；任何仅有 CN 的证书都必须拒绝。 */
    @Deprecated("CN is not a certificate identity; pass the observed DER instead")
    fun trustLinuxDoCertificate(host: String, issuerCn: String?, subjectCn: String?): Boolean =
        false

    /** WebView 实际握手 DER 与本进程原生叶子的精确比对。 */
    fun trustLinuxDoCertificate(host: String, observedDer: ByteArray): Boolean =
        runCatching { impl.trustLinuxDoCertificate(host, observedDer) }.getOrDefault(false)

    // ---------------------------------------------------------------- 地址栏（A2/B5）

    private fun ruleUsesDoh(host: String): Boolean =
        impl.linuxAccelerationActive(host) || runCatching { impl.rules().useDoh(host) }.getOrDefault(false)

    /** 地址栏图标：当前页是否真的走 DoH（L2 已接管页面流量 + 分流规则判定）。 */
    fun pageUsesDoh(host: String): Boolean = host.isNotBlank() && impl.isProxying() && ruleUsesDoh(host)

    /** 地址栏图标的一句话说明：DoH / 系统 DNS，以及为什么。 */
    fun addressBarSummary(host: String): String = when {
        host.isBlank() -> "系统 DNS"
        !impl.status().running -> "加密 DNS 未启用"
        !impl.isProxying() -> "系统 DNS（加密 DNS 未接管页面流量）"
        impl.linuxAccelerationActive(host) -> "CFluxDo 原生 ECH 加速（Linux.do）"
        else -> runCatching { impl.rules().explain(host) }.getOrDefault("系统 DNS")
    }

    /** 设置页一行状态：原生边缘赢家、ECH 与浏览器指纹是否真的就绪。 */
    fun linuxAccelerationSummary(): String {
        val status = impl.linuxAccelerationStatus() ?: return "未启用"
        return when {
            !status.enabled -> "未启用"
            status.ready -> buildString {
                append("已就绪 · ${status.winnerIp}")
                status.latencyMs?.let { append(" · ${it} ms") }
                status.echSource?.let { append(" · ECH 钥匙 ${echSourceLabel(it)}") }
                append(" · 指纹 ")
                append(status.fingerprintPreset ?: status.fingerprintSource ?: "未上报")
                if (status.h2Fingerprint) append(" / HTTP/2")
                if (status.busy) append(" · 后台复测")
            }
            status.lastError != null -> "原生加速失败：${status.lastError}"
            status.phase == "racing" || status.phase == "verifying" || status.busy ->
                "正在本机并发测速与 ECH 校验…"
            else -> "正在启动原生 DoH/ECH 代理…"
        }
    }

    private fun echSourceLabel(raw: String): String = when (raw.lowercase()) {
        "httpsrecord" -> "HTTPS 记录"
        "persisted" -> "已缓存"
        "atlas" -> "atlas 池"
        "table" -> "路由表"
        "retryconfigs" -> "ECH retry_configs"
        else -> raw
    }

    /** 长按菜单里的单站开关文案；DoH 未启用、取不到 host 或当前模式下改不动时返回 null（不显示点了没反应的菜单项）。 */
    fun hostToggleLabel(host: String): String? {
        if (host.isBlank() || !impl.status().running || planToggle(host) == null) return null
        return if (ruleUsesDoh(host)) "本站直连（不走加密 DNS）" else "本站启用加密 DNS"
    }

    /** 一键切换的结果：写回设置的文本 + 已解析的新规则表。 */
    private class TogglePlan(val host: String, val text: String, val rules: DnsRules)

    /**
     * 一键切换「本站走 / 不走加密 DNS」并持久化规则，返回切换后的说明。
     *
     * 两种模式的「加一条 / 减一条」方向相反：SMART/仅指定模式下命中规则=走 DoH，
     * 仅排除模式下命中规则=走系统 DNS。切换后如果本站实际走向没变（例如 SMART 模式下
     * 国外域名本来就默认走 DoH，加减规则都改不了），返回 null 让界面提示原因，不写脏数据。
     */
    fun toggleHostDoh(host: String): String? {
        val plan = planToggle(host) ?: return null
        impl.updateRules(plan.rules)
        settings.set(K.DOH_RULES, plan.text)
        return plan.rules.explain(plan.host)
    }

    /**
     * 计算一键切换后的规则。删除只按「本站专属规则」精确匹配
     * （[DnsRules.minusSite]），不会因为 `*.example.com` 之类宽规则也命中本站就把它删掉。
     */
    private fun planToggle(host: String): TogglePlan? {
        val h = host.trim().lowercase().removeSuffix(".")
        if (h.isEmpty() || !impl.status().running) return null
        val mode = DohMode.of(settings.get(K.DOH_MODE))
        // Linux.do 加速是默认例外；仅「仅排除」模式能通过加规则让本站回系统 DNS。
        // 其它模式下若仍显示一键开关，会出现文案说「直连」、点击却只是加一条 DoH 规则。
        if (impl.linuxAccelerationActive(h) && mode != DohMode.EXCLUDE) return null
        val text = settings.get(K.DOH_RULES)
        val rules = DnsRules.parse(text, mode.toWeb())
        val before = runCatching { rules.useDoh(h) }.getOrDefault(false)
        val removeRule = if (mode == DohMode.EXCLUDE) !before else before
        val updated = if (removeRule) rules.minusSite(h) else rules.plus(h)
        val after = runCatching { updated.useDoh(h) }.getOrDefault(before)
        if (after == before) return null
        // 只增删与本站相关的行，保留用户注释和其它规则的书写格式。
        val newText = if (removeRule) {
            DnsRules.removeSiteRuleLines(text, h)
        } else {
            (text.lines().filter { it.isNotBlank() } + "+.$h").joinToString("\n")
        }
        return TogglePlan(h, newText, updated)
    }

    override fun start(cfg: DohConfig) {
        val requested = cfg.upstreams.firstOrNull().orEmpty()
        val preset = presetFor(requested)
        val custom = if (preset == null) customUpstreams(requested) else emptyList()
        impl.start(
            cn.olfact.web.doh.DohConfig(
                enabled = cfg.enabled,
                mode = cfg.mode.toWeb(),
                rules = DnsRules.parse(cfg.rules.joinToString("\n"), cfg.mode.toWeb()),
                useProxy = true,
                preferredUpstreamId = preset?.id,
                customUpstreams = custom,
                customOnly = custom.isNotEmpty(),
                // 默认开启；只接管 linux.do 主域/子域，证书按「主机 + 精确叶子」逐次放行。
                // 缺键的旧配置/旧备份按开启处理，用户关闭后写回设置即生效。
                linuxAcceleration = linuxAccelerationRequested()
            )
        )
    }

    private fun linuxAccelerationRequested(): Boolean =
        runCatching { settings.get(K.DOH_LINUX_ACCEL) }.getOrDefault(true)

    /**
     * 只切分流模式，规则文本不变：立即重建规则表，不用重启应用。
     * 设置页的三个模式选项之前只写了 DataStore，引擎仍在用旧模式。
     */
    fun applyMode(mode: DohMode) {
        val current = impl.rules()
        impl.updateRules(DnsRules.parse(current.toText(), mode.toWeb()))
        settings.set(K.DOH_MODE, mode.id)
    }

    /** 保存规则文本并立即生效（「保存规则」按钮之前只写 DataStore）。 */
    fun applyRules(text: String, mode: DohMode) {
        impl.updateRules(DnsRules.parse(text, mode.toWeb()))
        settings.set(K.DOH_RULES, text)
        settings.set(K.DOH_MODE, mode.id)
    }

    override fun stop() = impl.stop()

    override fun status(): DohStatus {
        val s = impl.status()
        return DohStatus(
            enabled = s.running,
            mode = s.mode.toCore(),
            upstream = listOfNotNull(s.domesticUpstream, s.foreignUpstream)
                .distinct().joinToString(" / ").ifBlank { "—" },
            avgCostMs = s.avgLatencyMs.toInt(),
            cacheHitRate = (s.cacheHitRate * 100).toInt().coerceIn(0, 100),
            failures = s.failures,
            queriesToday = s.todayQueries,
            proxying = s.proxying,
            lastRaceAt = 0L,
            engineReady = true,
            lastError = s.lastError,
            lastFailure = s.lastFailure,
            lastFailureAt = s.lastFailureAt
        )
    }

    override fun clearCache() = impl.clearCache()

    override fun rerace() = impl.rerace()

    override fun isProxying(): Boolean = impl.isProxying()

    override fun config(): DohConfig {
        val rules = impl.rules()
        return DohConfig(
            // 之前恒 true：界面拿这份配置渲染开关，DoH 已经停了也显示「已开启」。
            enabled = impl.status().running,
            mode = rules.mode.toCore(),
            upstreams = listOf(selectedUpstreamUrl()),
            rules = rules.toText().lines().filter { it.isNotBlank() }
        )
    }

    override fun save(cfg: DohConfig) {
        // 统一走 applyRules：规则与模式一起落到引擎和 DataStore，避免只写一半。
        applyRules(cfg.rules.joinToString("\n"), cfg.mode)
        if (!cfg.enabled) impl.stop()
    }

    override fun importRules(lines: List<String>) {
        val text = lines.joinToString("\n")
        applyRules(text, impl.rules().mode.toCore())
    }

    override fun exportRules(): String = impl.rules().toText().lines()
        .filter { it.isNotBlank() }.joinToString("\n")
}

private fun DohMode.toWeb(): cn.olfact.web.doh.DohMode = when (this) {
    DohMode.SMART -> cn.olfact.web.doh.DohMode.SMART
    DohMode.INCLUDE -> cn.olfact.web.doh.DohMode.ONLY_LISTED
    DohMode.EXCLUDE -> cn.olfact.web.doh.DohMode.EXCLUDE_LISTED
}

private fun cn.olfact.web.doh.DohMode.toCore(): DohMode = when (this) {
    cn.olfact.web.doh.DohMode.SMART -> DohMode.SMART
    cn.olfact.web.doh.DohMode.ONLY_LISTED -> DohMode.INCLUDE
    cn.olfact.web.doh.DohMode.EXCLUDE_LISTED -> DohMode.EXCLUDE
}
