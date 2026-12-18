package cn.olfact.app.ui.settings.pages

import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import cn.olfact.app.R
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.databinding.FragmentPageBinding
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.app.ui.common.cardBottomMargin
import cn.olfact.app.ui.common.note
import cn.olfact.app.ui.common.sectionTitle
import cn.olfact.app.ui.common.setting
import cn.olfact.app.ui.common.settingGroup
import cn.olfact.web.browser.SiteConfig
import cn.olfact.web.browser.SiteConfigStore
import kotlinx.coroutines.launch

/**
 * 网站配置：按域名覆盖 JS / 图片 / 夜间 / 桌面 UA / 自定义 UA / 加密 DNS。
 *
 * 数据在 [SiteConfigStore]（B 组实现，DataStore + 内存缓存），`null` = 跟随全局。
 * 本页只做「列表 + 编辑」；真正把配置合进 WebView 的是 B 组的 BrowserView 加载路径。
 *
 * 站点配置页和主菜单第 15 格指向同一个页面，避免出现「设置里一个、菜单里另一个」。
 */
class SiteConfigsFragment : Fragment(R.layout.fragment_page) {

    private var binding: FragmentPageBinding? = null
    private var store: SiteConfigStore? = null

    /** 已配置站点（来自 store.all 流，随编辑实时刷新）。 */
    private var sites: List<SiteConfig> = emptyList()

    /** 非空 = 编辑态；空 = 列表态。 */
    private var editingHost: String? = null
    private var draft: SiteConfig? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = FragmentPageBinding.bind(view)
        binding = b
        b.header.title = "网站配置"
        b.header.onBack = {
            if (editingHost != null) {
                editingHost = null
                draft = null
                render()
            } else {
                Nav.pop()
            }
        }
        // 用 B 组提供的单例：缓存与 loaded 标志在 companion 级，设置页写入后渲染器的
        // configFor(host) 立刻可见，不会再出现「设置改了但网页不生效」。
        val instance = SiteConfigStore.get(requireContext().applicationContext)
        store = instance
        // 后台读一次整表（不阻塞首帧），openEditor 里的 configFor 才是已保存的配置。
        instance.ensureLoaded()
        viewLifecycleOwner.lifecycleScope.launch {
            instance.all.collect { list ->
                sites = list
                // 流首次发射时整表已经读完，编辑器里的草稿同步成最新持久化值
                editingHost?.let { host -> draft = instance.configFor(host) }
                if (isAdded && binding != null) render()
            }
        }
        render()
    }

    private fun render() {
        val b = binding ?: return
        b.content.removeAllViews()
        val host = editingHost
        if (host != null) renderEditor(b, host) else renderList(b)
    }

    // ---------------- 列表态 ----------------

    private fun renderList(b: FragmentPageBinding) {
        b.content.addView(sectionTitle("已配置站点"))
        if (sites.isEmpty()) {
            b.content.addView(note(
                "还没有站点配置。添加域名后可以只对这一个站点关图、开夜间、指定 UA 或强制加密 DNS；" +
                    "未配置的站点继续跟随全局设置。"
            ))
        } else {
            val group = cn.olfact.core.uikit.SettingGroup(requireContext())
            sites.forEach { config ->
                group.addRow(setting(config.host, summary = describe(config)) { openEditor(config.host) })
            }
            b.content.addView(group)
            cardBottomMargin(group)
        }

        val hostOfCurrent = currentHost()
        b.content.addView(settingGroup(
            setting("添加网站配置", summary = "输入域名（如 example.com）后逐项配置") { addSite() },
            setting(
                "使用当前网站",
                hostOfCurrent ?: "当前标签页没有网址",
                onClick = if (hostOfCurrent == null) null else ({ openEditor(hostOfCurrent) })
            )
        ).also { cardBottomMargin(it) })

        b.content.addView(note(
            "配置保存后对新打开的页面与刷新后的页面生效；已打开的其它站点不受影响。" +
                "「强制加密 DNS」与全局加密 DNS 的关系：关闭全局时单站也能开。"
        ))
    }

    /** 列表里的一行摘要：只列出被覆盖的项。 */
    private fun describe(config: SiteConfig): String {
        val parts = ArrayList<String>(6)
        if (config.javaScriptEnabled == false) parts.add("禁用 JS")
        if (config.javaScriptEnabled == true) parts.add("启用 JS")
        if (config.imagesEnabled == false) parts.add("无图")
        if (config.imagesEnabled == true) parts.add("显示图片")
        if (config.nightMode == true) parts.add("夜间")
        if (config.nightMode == false) parts.add("日间")
        if (config.desktopMode == true) parts.add("桌面 UA")
        if (config.desktopMode == false) parts.add("移动 UA")
        if (!config.customUa.isNullOrBlank()) parts.add("自定义 UA")
        if (config.dohEnabled == true) parts.add("加密 DNS")
        if (config.dohEnabled == false) parts.add("不走 DNS")
        return if (parts.isEmpty()) "全部跟随全局" else parts.joinToString(" · ")
    }

    // ---------------- 编辑态 ----------------

    private fun renderEditor(b: FragmentPageBinding, host: String) {
        val config = draft ?: SiteConfig(host = host)
        b.content.addView(sectionTitle("站点：$host"))
        b.content.addView(settingGroup(
            triRow("启用 JavaScript", config.javaScriptEnabled, "关闭后该站点的脚本不执行") { value ->
                draft = config.copy(javaScriptEnabled = value)
                render()
            },
            triRow("显示图片", config.imagesEnabled, "关闭后该站点走无图模式") { value ->
                draft = config.copy(imagesEnabled = value)
                render()
            },
            triRow("夜间模式", config.nightMode, "该站点强制夜间/日间") { value ->
                draft = config.copy(nightMode = value)
                render()
            },
            triRow("桌面版 UA", config.desktopMode, "该站点伪装桌面浏览器") { value ->
                draft = config.copy(desktopMode = value)
                render()
            },
            setting(
                "自定义 UA",
                config.customUa?.takeIf { it.isNotBlank() } ?: "跟随全局",
                summary = "优先于「桌面版 UA」"
            ) {
                Dialogs.input(
                    requireContext(),
                    "自定义 UA",
                    config.customUa.orEmpty(),
                    "留空表示跟随全局"
                ) { raw ->
                    draft = config.copy(customUa = raw.trim().ifBlank { null })
                    render()
                }
            },
            triRow("强制加密 DNS", config.dohEnabled, "该站点走 DoH，即使全局关闭") { value ->
                draft = config.copy(dohEnabled = value)
                render()
            }
        ).also { cardBottomMargin(it) })

        b.content.addView(settingGroup(
            setting("保存该站点配置", summary = "保存后对已打开的标签刷新即生效") { save(host) },
            setting("删除该站点配置", summary = "恢复为跟随全局设置") { confirmDelete(host) }
        ).also { cardBottomMargin(it) })

        b.content.addView(note(
            "「跟随全局」表示不覆盖该项。JS / 图片 / 夜间 / UA 会合进 BrowserConfig，" +
                "加密 DNS 由 B 组在加载该域名时读取。"
        ))
    }

    /**
     * 三态行：跟随全局 / 开启 / 关闭。
     * [SiteConfig] 的字段是 `Boolean?`，`null` 才有「跟随全局」的语义。
     */
    private fun triRow(
        title: String,
        current: Boolean?,
        summary: String?,
        onChange: (Boolean?) -> Unit
    ) = setting(
        title,
        when (current) {
            true -> "开启"
            false -> "关闭"
            else -> "跟随全局"
        },
        summary,
        onClick = {
            val labels = listOf("跟随全局", "开启", "关闭")
            val index = when (current) {
                true -> 1
                false -> 2
                else -> 0
            }
            Dialogs.choose(requireContext(), title, labels, index) { picked ->
                onChange(
                    when (picked) {
                        1 -> true
                        2 -> false
                        else -> null
                    }
                )
            }
        }
    )

    private fun save(host: String) {
        val instance = store ?: return
        val config = (draft ?: SiteConfig(host = host)).copy(host = host)
        viewLifecycleOwner.lifecycleScope.launch {
            instance.update(config)
            editingHost = null
            draft = null
            if (isAdded) {
                render()
                Nav.toast("已保存 $host 的配置")
            }
        }
    }

    private fun confirmDelete(host: String) {
        Dialogs.confirm(
            requireContext(),
            "删除站点配置",
            "删除后 $host 恢复为跟随全局设置。继续？",
            danger = true,
            positiveLabel = "删除"
        ) {
            val instance = store ?: return@confirm
            viewLifecycleOwner.lifecycleScope.launch {
                instance.remove(host)
                editingHost = null
                draft = null
                if (isAdded) {
                    render()
                    Nav.toast("已删除 $host 的配置")
                }
            }
        }
    }

    private fun addSite() {
        Dialogs.input(requireContext(), "添加网站配置", hint = "example.com") { raw ->
            val host = SiteConfig.normalizeHost(raw)
            if (host.isBlank() || !host.contains('.')) {
                Nav.toast("请输入有效域名，例如 example.com")
            } else {
                openEditor(host)
            }
        }
    }

    private fun openEditor(host: String) {
        val instance = store ?: return
        editingHost = host
        draft = instance.configFor(host)
        render()
        // 首次进入时整表可能还没读进内存：读完再按持久化值刷一遍编辑器，
        // 否则会把「已保存的配置」当成空配置，一保存就把用户的站点设置清掉。
        if (!instance.isLoaded()) {
            viewLifecycleOwner.lifecycleScope.launch {
                instance.load()
                if (isAdded && editingHost == host) {
                    draft = instance.configFor(host)
                    render()
                }
            }
        }
    }

    /** 当前标签页的域名（「使用当前网站」入口）。 */
    private fun currentHost(): String? {
        val url = BrowserSession.current()?.url.orEmpty()
        if (url.isBlank()) return null
        return runCatching { android.net.Uri.parse(url).host }.getOrNull()
            ?.let { SiteConfig.normalizeHost(it) }
            ?.takeIf { it.isNotBlank() }
    }

    override fun onDestroyView() {
        binding = null
        editingHost = null
        draft = null
        super.onDestroyView()
    }

    companion object {
        fun newInstance() = SiteConfigsFragment()
    }
}
