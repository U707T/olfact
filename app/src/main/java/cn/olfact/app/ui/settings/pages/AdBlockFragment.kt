package cn.olfact.app.ui.settings.pages

import android.os.Bundle
import android.view.View
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.app.data.ModuleBackends
import cn.olfact.app.databinding.FragmentPageBinding
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.app.ui.common.cardBottomMargin
import cn.olfact.app.ui.common.note
import cn.olfact.app.ui.common.sectionTitle
import cn.olfact.app.ui.common.setting
import cn.olfact.app.ui.common.settingGroup
import cn.olfact.app.ui.common.toggle
import cn.olfact.core.api.AdBlockStats
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.uikit.SettingGroup
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * 广告拦截面板：开关 + 计数 + 订阅 + 白名单。
 *
 * 计数优先读 B4 的 AdBlockController；未接入时读本地计数（0），并明确标注引擎状态。
 */
class AdBlockFragment : Fragment(R.layout.fragment_page) {

    private var binding: FragmentPageBinding? = null
    private var stateObserver: Job? = null
    private var updating = false

    /** 面板内的三个视图：总览 / 网址过滤 / 元素隐藏规则（原版 16 的两个入口页）。 */
    private enum class SubPage { MAIN, URL_FILTER, COSMETIC }

    private var page: SubPage = SubPage.MAIN

    /** 元素规则页当前查看的站点；null = 站点列表。 */
    private var cosmeticHost: String? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding = FragmentPageBinding.bind(view)
        binding!!.header.onBack = { onBack() }
        // 系统返回键与页头箭头语义一致：先回总览/站点列表，再退整页（UI 复核）。
        // 之前只有箭头接了 onBack，系统返回会直接退出整个广告拦截页。
        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (page == SubPage.MAIN && cosmeticHost == null) {
                        isEnabled = false
                        Nav.pop()
                    } else {
                        onBack()
                    }
                }
            }
        )
        render()
    }

    private fun onBack() {
        when {
            page == SubPage.COSMETIC && cosmeticHost != null -> cosmeticHost = null
            page != SubPage.MAIN -> {
                page = SubPage.MAIN
                cosmeticHost = null
            }
            else -> {
                Nav.pop()
                return
            }
        }
        render()
    }

    private fun title(): String = when (page) {
        SubPage.MAIN -> "广告拦截与订阅"
        SubPage.URL_FILTER -> "网址过滤拦截"
        SubPage.COSMETIC -> cosmeticHost?.let { "网页元素拦截 · $it" } ?: "网页元素拦截"
    }

    private fun render() {
        val b = binding ?: return
        b.header.title = title()
        when (page) {
            SubPage.MAIN -> renderMain()
            SubPage.URL_FILTER -> renderUrlFilters()
            SubPage.COSMETIC -> renderCosmeticRules()
        }
    }

    private fun renderMain() {
        val b = binding ?: return
        val ctx = requireContext()
        val controller = OlfactServices.adBlockController
        val stats = controller?.stats() ?: AdBlockStats(
            enabled = AppSettings.get(K.AD_ENABLED),
            totalBlocked = AppSettings.get(K.AD_COUNT_TOTAL),
            todayBlocked = AppSettings.get(K.AD_COUNT_TODAY),
            ruleCount = 0,
            subscriptionCount = 0,
            engineReady = false
        )
        b.content.removeAllViews()

        // 原版 16：总开关与「网址过滤拦截 / 网页元素拦截」两个手动规则入口在同一张卡。
        // 手动规则独立于订阅，加了立刻生效（不依赖订阅是否更新成功）。
        b.content.addView(sectionTitle("总开关"))
        b.content.addView(settingGroup(
            toggle("广告拦截开关", stats.enabled, "基于 uBO/ABP 规则语法；无原生库时使用 Kotlin 匹配器") { on ->
                AppSettings.set(K.AD_ENABLED, on)
                controller?.setEnabled(on)
                // 已打开的网页需要重新加载才会重新走拦截/放行链路。
                cn.olfact.app.data.RuntimeFlags.reloadPagesOnResume = true
                render()
            },
            toggle("元素隐藏规则", AppSettings.get(K.AD_COSMETIC), "隐藏页面里的广告占位；关闭只拦请求") { on ->
                AppSettings.set(K.AD_COSMETIC, on)
                // 已打开的页面需要刷新才会重新注入/移除隐藏样式。
                cn.olfact.app.data.RuntimeFlags.reloadPagesOnResume = true
                render()
            },
            setting(
                "网址过滤拦截",
                if (stats.manualRuleCount > 0) "${stats.manualRuleCount} 条" else "未添加"
            ) {
                page = SubPage.URL_FILTER
                cosmeticHost = null
                render()
            },
            setting(
                "网页元素拦截",
                if (stats.cosmeticRuleCount > 0) "${stats.cosmeticRuleCount} 条规则" else "未添加"
            ) {
                page = SubPage.COSMETIC
                cosmeticHost = null
                render()
            }
        ).also { cardBottomMargin(it) })

        b.content.addView(sectionTitle("拦截计数"))
        b.content.addView(settingGroup(
            setting("今日拦截", stats.todayBlocked.toString()),
            setting("累计拦截", stats.totalBlocked.toString()),
            setting("生效规则", if (stats.ruleCount > 0) "${stats.ruleCount} 条" else "—"),
            setting("引擎", if (stats.engineReady) stats.engineName.ifBlank { "就绪" } else "未就绪（暂无可用规则，检查订阅）")
        ).also { cardBottomMargin(it) })

        b.content.addView(sectionTitle("订阅"))
        if (controller == null) {
            b.content.addView(settingGroup(
                setting("拦截模块未就绪", value = "正在初始化", summary = "稍后重试；初始化完成前不会显示或修改订阅") { render() }
            ).also { cardBottomMargin(it) })
            b.content.addView(note("拦截模块未初始化时不会显示任何订阅，也不接受添加或删除操作。"))
            return
        }
        // 等实际下载/重建结果，慢网失败也能展示；忽略只变更拦截计数的通知。
        if (stateObserver == null) {
            ModuleBackends.adBlockManager?.let { manager ->
                stateObserver = viewLifecycleOwner.lifecycleScope.launch {
                    manager.state.map { Triple(it.subscriptions, it.ruleCount, it.lastRefreshAt) }
                        .distinctUntilChanged().collect {
                            if (page == SubPage.MAIN) renderMain()
                        }
                }
            }
        }
        val subs = controller.subscriptions()
        if (subs.isEmpty()) {
            b.content.addView(note("还没有订阅。开启广告拦截后会下载已启用的订阅。"))
        }
        val group = SettingGroup(ctx)
        subs.forEach { sub ->
            val row = cn.olfact.core.uikit.SettingItem(ctx).apply {
                title = sub.name
                summary = when {
                    sub.lastError != null -> "拉取失败：${sub.lastError}" +
                        if (sub.ruleCount > 0) "（保留 ${sub.ruleCount} 条旧规则）" else ""
                    sub.ruleCount > 0 -> "${sub.ruleCount} 条规则"
                    sub.enabled && !stats.enabled -> "开启广告拦截后下载"
                    else -> sub.url
                }
                mode = cn.olfact.core.uikit.SettingItem.Mode.CHECKBOX
                isCheckedItem = sub.enabled
                onCheckedChange = { on ->
                    controller.setSubscriptionEnabled(sub.id, on)
                    Nav.toast(if (on) "已启用 ${sub.name}" else "已停用 ${sub.name}")
                }
                setOnLongClickListener {
                    Dialogs.confirm(ctx, "删除订阅", sub.name, danger = true) {
                        controller.removeSubscription(sub.id)
                        render()
                    }
                    true
                }
            }
            group.addRow(row)
        }
        b.content.addView(group)
        cardBottomMargin(group)
        // 规则被上限截断时要能看见：否则用户只看到"当前上限条数"，排查"某个广告没拦住"会被误导。
        stats.degradedReason?.let { b.content.addView(note(it)) }

        b.content.addView(settingGroup(
            setting("添加订阅") {
                Dialogs.input(Nav.context()!!, "订阅地址", hint = "https://…/easylist.txt") { url ->
                    if (url.isBlank()) return@input
                    val parsed = runCatching { java.net.URI(url.trim()) }.getOrNull()
                    if (parsed?.host.isNullOrBlank() || parsed.scheme?.lowercase() !in setOf("http", "https")) {
                        Nav.toast("请输入有效的 HTTP(S) 规则地址")
                        return@input
                    }
                    if (!controller.stats().enabled) {
                        controller.addSubscription(url.trim().substringAfterLast('/'), url.trim())
                        Nav.toast("已添加，开启广告拦截后下载")
                        render()
                        return@input
                    }
                    Nav.toast("正在添加并更新规则…")
                    // 只等待新增这一条（不再立即 refreshAsync 全量拉全部订阅）。
                    controller.addSubscriptionAsync(url.trim().substringAfterLast('/'), url.trim()) { ok, message ->
                        Nav.toast(if (ok) message else "更新失败：$message")
                        render()
                    }
                }
            },
            setting("立即更新规则", summary = "拉取已启用的订阅并重建引擎") {
                if (!controller.stats().enabled) {
                    Nav.toast("请先开启广告拦截")
                    return@setting
                }
                if (updating) {
                    Nav.toast("规则正在更新中")
                    return@setting
                }
                updating = true
                Nav.toast("开始更新规则…")
                controller.refreshAsync { ok, message ->
                    updating = false
                    if (controller.stats().enabled) Nav.toast(if (ok) message else "更新失败：$message")
                    render()
                }
            }
        ).also { cardBottomMargin(it) })

        b.content.addView(sectionTitle("白名单"))
        val whitelist = controller.whitelist()
        b.content.addView(settingGroup(
            setting("白名单站点", if (whitelist.isEmpty()) "无" else "${whitelist.size} 个"),
            setting("编辑白名单") {
                Dialogs.input(Nav.context()!!, "白名单", whitelist.joinToString("\n"), "一行一个域名") { text ->
                    controller.setWhitelist(text.lines().filter { it.isNotBlank() })
                    // 白名单只改内存状态；已打开的页面要重新加载才会重新走拦截/放行判定。
                    cn.olfact.app.data.RuntimeFlags.reloadPagesOnResume = true
                    Nav.toast("白名单已保存，返回后刷新页面生效")
                    render()
                }
            }
        ).also { cardBottomMargin(it) })

        b.content.addView(note(
            "默认启用两条内置节选与 EasyList China（首次启动后台拉取完整清单）；" +
                "规则在后台线程构建，Rust 原生库缺失时降级到 Kotlin 匹配器（规则上限 3 万条）。" +
                "白名单站点不拦截、也不隐藏元素。"
        ))
    }

    override fun onDestroyView() {
        stateObserver = null
        binding = null
        super.onDestroyView()
    }

    // ---------------------------------------------------------------- 网址过滤

    /**
     * 「网址过滤拦截」：一行一条规则，实时进 [cn.olfact.core.adblock.AdBlockManager] 匹配链。
     * 规则写法见页脚说明；管理动作（添加 / 批量编辑 / 删除 / 清空）全部落到 ManualFilterStore。
     */
    private fun renderUrlFilters() {
        val b = binding ?: return
        val ctx = requireContext()
        val controller = OlfactServices.adBlockController
        b.content.removeAllViews()
        if (controller == null) {
            b.content.addView(note("拦截模块未就绪，稍后重试。"))
            b.content.addView(settingGroup(setting("刷新") { render() }).also { cardBottomMargin(it) })
            return
        }
        val rules = controller.manualRules()
        b.content.addView(sectionTitle(if (rules.isEmpty()) "规则（空）" else "规则（${rules.size}）"))
        if (rules.isEmpty()) {
            b.content.addView(note("还没有手动规则。添加一条后，命中的请求会被直接拦掉，不依赖订阅规则。"))
        } else {
            val group = SettingGroup(ctx)
            rules.forEach { rule ->
                group.addRow(cn.olfact.core.uikit.SettingItem(ctx).apply {
                    title = rule
                    mode = cn.olfact.core.uikit.SettingItem.Mode.CHEVRON
                    setOnLongClickListener {
                        Dialogs.confirm(ctx, "删除规则", rule, danger = true) {
                            controller.removeManualRule(rule)
                            render()
                        }
                        true
                    }
                    onClickAction = {
                        Dialogs.choose(ctx, "规则操作", listOf("复制规则", "删除规则"), 0) { picked ->
                            if (picked == 0) {
                                val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                                cm?.setPrimaryClip(android.content.ClipData.newPlainText("规则", rule))
                                Nav.toast("已复制规则")
                            } else {
                                controller.removeManualRule(rule)
                                Nav.toast("已删除规则")
                                render()
                            }
                        }
                    }
                })
            }
            b.content.addView(group)
            cardBottomMargin(group)
        }

        b.content.addView(settingGroup(
            setting("添加规则", summary = "支持完整 URL / 域名 / 通配 / 路径片段") {
                Dialogs.input(ctx, "拦截网址", hint = "例如 ads.example.com 或 https://x.com/ad/") { raw ->
                    if (!controller.addManualRule(raw)) {
                        Nav.toast("规则为空、重复或写法不支持")
                    } else {
                        Nav.toast("已添加规则")
                        render()
                    }
                }
            },
            setting("批量编辑（一行一条）", "${rules.size} 条") {
                Dialogs.input(
                    ctx,
                    "网址过滤规则",
                    initial = rules.joinToString("\n"),
                    hint = "一行一条，空行与 # 开头的行会被忽略",
                    multiline = true
                ) { text ->
                    // 先整体解析再一次性写盘：写失败时旧规则保持不变，不会出现清空后只存进一半。
                    val lines = text.lines()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && !it.startsWith("#") }
                    val accepted = ArrayList<String>()
                    val dropped = ArrayList<String>()
                    val seen = HashSet<String>()
                    for (line in lines) {
                        val normalized = cn.olfact.core.adblock.ManualFilterStore.normalize(line)
                        if (normalized == null || !seen.add(normalized)) dropped += line else accepted += line
                    }
                    if (!controller.setManualRules(accepted)) {
                        Nav.toast("保存失败，规则未改动（请检查存储空间后重试）")
                        return@input
                    }
                    render()
                    if (dropped.isEmpty()) {
                        Nav.toast("已保存 ${accepted.size} 条规则")
                    } else {
                        // 把没存进去的行原样回显，用户能直接照着改。
                        androidx.appcompat.app.AlertDialog.Builder(ctx)
                            .setTitle("有 ${dropped.size} 条规则没有保存")
                            .setMessage(
                                "已保存 ${accepted.size} 条；以下写法无法解析，或与已有规则重复：\n\n" +
                                    dropped.joinToString("\n")
                            )
                            .setPositiveButton("知道了", null)
                            .show()
                    }
                }
            },
            setting("清空全部规则") {
                if (rules.isEmpty()) {
                    Nav.toast("还没有规则")
                } else {
                    Dialogs.confirm(ctx, "清空规则", "将删除全部 ${rules.size} 条手动网址规则。", danger = true) {
                        if (controller.clearManualRules()) {
                            Nav.toast("已清空")
                            render()
                        } else {
                            Nav.toast("清空失败，规则未改动（请检查存储空间后重试）")
                        }
                    }
                }
            }
        ).also { cardBottomMargin(it) })

        b.content.addView(note(
            "规则写法：" +
                "\n· 纯域名 ads.example.com —— 拦该域名与其子域；" +
                "\n· 完整地址 https://x.com/ad/ —— 按前缀匹配；" +
                "\n· 通配 *://*.example.com/ads/ —— * 匹配任意内容；" +
                "\n· 路径片段 /adserver/ —— 地址包含即拦；" +
                "\n· uBO 写法 ||ads.example.com^ 也支持。"
        ))
    }

    // ------------------------------------------------------------ 元素隐藏规则

    /**
     * 「网页元素拦截」：站点列表 → 该站点的 selector 列表。
     * 浏览器长按选元素（B 组）写入同一份 [cn.olfact.core.adblock.CosmeticRuleStore]。
     */
    private fun renderCosmeticRules() {
        val b = binding ?: return
        val ctx = requireContext()
        val controller = OlfactServices.adBlockController
        b.content.removeAllViews()
        if (controller == null) {
            b.content.addView(note("拦截模块未就绪，稍后重试。"))
            return
        }
        val host = cosmeticHost
        if (host == null) {
            renderCosmeticHosts(b, controller)
            return
        }
        val selectors = controller.cosmeticRules(host)
        b.content.addView(sectionTitle("$host（${selectors.size} 条）"))
        if (selectors.isEmpty()) {
            b.content.addView(note("这个站点还没有隐藏规则。可以在网页里长按元素选择「拦截网页元素」，或在这里手动添加 selector。"))
        } else {
            val group = SettingGroup(ctx)
            selectors.forEach { selector ->
                group.addRow(cn.olfact.core.uikit.SettingItem(ctx).apply {
                    title = selector
                    mode = cn.olfact.core.uikit.SettingItem.Mode.CHEVRON
                    onClickAction = {
                        Dialogs.confirm(ctx, "删除规则", "删除 $selector ？", danger = true) {
                            controller.removeCosmeticRule(host, selector)
                            Nav.toast("已删除")
                            render()
                        }
                    }
                })
            }
            b.content.addView(group)
            cardBottomMargin(group)
        }
        b.content.addView(settingGroup(
            setting("添加 selector") {
                Dialogs.input(ctx, "隐藏元素", hint = "CSS 选择器，例如 .ad-banner 或 #top-ad") { raw ->
                    if (!controller.addCosmeticRule(host, raw)) {
                        Nav.toast("选择器为空、重复或包含非法字符")
                    } else {
                        Nav.toast("已添加，刷新页面生效")
                        cn.olfact.app.data.RuntimeFlags.reloadPagesOnResume = true
                        render()
                    }
                }
            },
            setting("返回站点列表") {
                cosmeticHost = null
                render()
            },
            setting("清空该站点规则") {
                if (selectors.isEmpty()) {
                    Nav.toast("没有规则")
                } else {
                    Dialogs.confirm(ctx, "清空规则", "将删除 $host 的 ${selectors.size} 条规则。", danger = true) {
                        controller.clearCosmeticHost(host)
                        Nav.toast("已清空")
                        render()
                    }
                }
            }
        ).also { cardBottomMargin(it) })
        b.content.addView(note("元素隐藏通过注入 CSS（display:none）实现；关掉总开关里的「元素隐藏规则」只拦请求、不隐藏元素。"))
    }

    private fun renderCosmeticHosts(b: FragmentPageBinding, controller: cn.olfact.core.api.AdBlockController) {
        val ctx = requireContext()
        val hosts = controller.cosmeticHosts()
        b.content.addView(sectionTitle(if (hosts.isEmpty()) "站点（空）" else "站点（${hosts.size}）"))
        if (hosts.isEmpty()) {
            b.content.addView(note("还没有元素隐藏规则。在网页里长按元素选择「拦截网页元素」，或在下面手动添加站点 + 选择器。"))
        } else {
            val group = SettingGroup(ctx)
            hosts.forEach { host ->
                val count = controller.cosmeticRules(host).size
                group.addRow(cn.olfact.core.uikit.SettingItem(ctx).apply {
                    title = host
                    value = "$count 条"
                    mode = cn.olfact.core.uikit.SettingItem.Mode.CHEVRON
                    onClickAction = {
                        cosmeticHost = host
                        render()
                    }
                })
            }
            b.content.addView(group)
            cardBottomMargin(group)
        }
        b.content.addView(settingGroup(
            setting("添加站点规则") {
                Dialogs.input(ctx, "站点域名", hint = "例如 example.com") { host ->
                    val normalized = cn.olfact.core.adblock.CosmeticRuleStore.normalizeHost(host)
                    if (normalized == null) {
                        Nav.toast("域名格式不正确")
                        return@input
                    }
                    cosmeticHost = normalized
                    render()
                }
            }
        ).also { cardBottomMargin(it) })
    }
}
