package cn.olfact.app.ui.settings

import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.core.widget.doOnTextChanged
import androidx.fragment.app.Fragment
import cn.olfact.app.R
import cn.olfact.app.databinding.FragmentSettingsBinding
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.settings.pages.AboutFragment
import cn.olfact.app.ui.settings.pages.AdBlockFragment
import cn.olfact.app.ui.settings.pages.AiFragment
import cn.olfact.app.ui.settings.pages.BackupFragment
import cn.olfact.app.ui.settings.pages.DohFragment
import cn.olfact.app.ui.settings.pages.HelpFragment
import cn.olfact.app.ui.settings.pages.ScriptFragment
import cn.olfact.core.uikit.SettingGroup
import cn.olfact.core.uikit.SettingItem

/**
 * 设置首页：白卡片分组 + 图标行，结构与 docs/refs/08-设置页分区.jpg 一致。
 *
 * 原版入口是叠在页面上的圆角面板；本项目保留整页 + 搜索（搜索是既有功能），
 * 视觉按原版复刻：白卡片 10dp 圆角、卡片间距 16dp、行高 56dp、图标 24dp、细箭头。
 * 搜索会同时匹配入口标题和子页里的具体设置项（命中时在行下显示「包含：xxx」）。
 */
class SettingsFragment : Fragment(R.layout.fragment_settings) {

    private var binding: FragmentSettingsBinding? = null
    private val searchHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var pendingQuery = ""
    private val searchRunnable = Runnable { render(pendingQuery) }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = FragmentSettingsBinding.bind(view)
        binding = b
        b.header.title = "设置"
        b.header.bottomPaddingDp = 12
        b.header.onBack = { Nav.pop() }
        b.search.doOnTextChanged { text, _, _, _ ->
            // 输入时 150ms 防抖，避免每按一个键就整页 removeAllViews
            pendingQuery = text?.toString().orEmpty()
            searchHandler.removeCallbacks(searchRunnable)
            searchHandler.postDelayed(searchRunnable, 150)
        }
        b.search.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                val imm = requireContext().getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                imm?.hideSoftInputFromWindow(v.windowToken, 0)
                v.clearFocus()
                searchHandler.removeCallbacks(searchRunnable)
                searchRunnable.run()
                true
            } else {
                false
            }
        }
        pendingQuery = b.search.text.toString()
        render(pendingQuery)
    }

    private fun render(query: String) {
        val b = binding ?: return
        val needle = query.trim()
        b.sections.removeAllViews()
        var first = true
        var added = 0
        groups().forEach { rows ->
            val filtered = rows.mapNotNull { row ->
                val hit = if (needle.isEmpty()) null else
                    row.keywords.firstOrNull { it.contains(needle, ignoreCase = true) } ?: hitInPage(row.pageId, needle)
                (row to hit).takeIf { hit != null || row.title.contains(needle, ignoreCase = true) }
            }
            if (filtered.isEmpty()) return@forEach
            val group = SettingGroup(requireContext())
            filtered.forEach { (row, hit) ->
                val item = SettingItem(requireContext()).apply {
                    title = row.title
                    setIcon(row.icon)
                    if (hit != null) summary = "包含：$hit"
                    mode = SettingItem.Mode.CHEVRON
                    onClickAction = row.action
                }
                group.addRow(item)
            }
            b.sections.addView(group, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = if (first) 0 else resources.getDimensionPixelSize(R.dimen.settings_card_gap)
            })
            first = false
            added += filtered.size
        }
        if (added == 0) {
            b.sections.addView(android.widget.TextView(requireContext()).apply {
                text = "没有匹配的设置"
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(ContextCompat.getColor(requireContext(), R.color.settings_text_hint))
                gravity = android.view.Gravity.CENTER
                setPadding(0, dp(48), 0, 0)
            })
        }
    }

    /** 子页里第一条命中的设置项标题。 */
    private fun hitInPage(pageId: String?, query: String): String? {
        if (pageId == null || query.isBlank()) return null
        val spec = SettingsSpecs.build(pageId)
        for (section in spec.sections) {
            for (row in section.rows) {
                val title = rowTitle(row)
                if (title.contains(query, ignoreCase = true)) return title
            }
        }
        return null
    }

    private fun rowTitle(row: cn.olfact.app.ui.settings.Row): String = when (row) {
        is cn.olfact.app.ui.settings.Row.Toggle -> row.title
        is cn.olfact.app.ui.settings.Row.Choice -> row.title
        is cn.olfact.app.ui.settings.Row.IntChoice -> row.title
        is cn.olfact.app.ui.settings.Row.LongChoice -> row.title
        is cn.olfact.app.ui.settings.Row.Value -> row.title
        is cn.olfact.app.ui.settings.Row.TextInput -> row.title
        is cn.olfact.app.ui.settings.Row.Action -> row.title
        is cn.olfact.app.ui.settings.Row.Nav -> row.title
    }

    private fun groups() = listOf(
        listOf(
            Row("基本设置", R.drawable.orig_s_basic, pageId = "basic") { Nav.push(SettingsPageFragment.newInstance("basic")) },
            Row("外观/手势", R.drawable.orig_s_appearance, pageId = "appearance") { Nav.push(SettingsPageFragment.newInstance("appearance")) },
            Row("下载相关", R.drawable.orig_s_download, pageId = "download") { Nav.push(SettingsPageFragment.newInstance("download")) },
            Row("广告拦截", R.drawable.orig_s_shield, keywords = listOf("广告", "拦截", "订阅", "白名单", "规则")) { Nav.push(AdBlockFragment()) },
            Row("嗅探和播放器", R.drawable.orig_s_sniffer, pageId = "sniffer") { Nav.push(SettingsPageFragment.newInstance("sniffer")) }
        ),
        listOf(
            Row("加密 DNS", R.drawable.orig_s_doh, keywords = listOf("DNS", "DoH", "加密", "上游")) { Nav.push(DohFragment()) },
            Row("脚本管理", R.drawable.orig_m_plugin, keywords = listOf("脚本", "油猴", "userscript", "GM")) { Nav.push(ScriptFragment()) },
            // AI 图标已由 AI 组统一成 24dp 单色可 tint 图标，这里走普通 setIcon，不再保留原版彩色字标。
            Row("AI 供应商", R.drawable.ic_ai, keywords = listOf("AI", "供应商", "总结", "翻译", "模型")) { Nav.push(AiFragment()) },
            Row("UA 管理", R.drawable.orig_s_ua, pageId = "ua") { Nav.push(SettingsPageFragment.newInstance("ua")) }
        ),
        listOf(
            Row("数据备份", R.drawable.orig_s_backup, keywords = listOf("备份", "恢复", "WebDAV")) { Nav.push(BackupFragment()) },
            Row("隐私与安全", R.drawable.orig_m_incognito, pageId = "privacy") { Nav.push(SettingsPageFragment.newInstance("privacy")) },
            Row(
                "更多设置",
                R.drawable.orig_s_more,
                pageId = "more",
                keywords = listOf("语言", "开发者", "日志", "网站配置", "清除数据", "翻译接口", "文件管理")
            ) { Nav.push(SettingsPageFragment.newInstance("more")) }
        ),
        listOf(
            Row(
                "帮助中心",
                R.drawable.orig_s_toolbox,
                keywords = listOf("帮助", "使用说明", "常见问题", "新手引导", "教程")
            ) { Nav.push(HelpFragment()) },
            Row("关于与帮助", R.drawable.orig_s_about, keywords = listOf("版本", "协议", "反馈", "许可")) { Nav.push(AboutFragment()) }
        )
    )

    private data class Row(
        val title: String,
        val icon: Int,
        val pageId: String? = null,
        val keywords: List<String> = emptyList(),
        val action: () -> Unit
    )

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onDestroyView() {
        searchHandler.removeCallbacks(searchRunnable)
        binding = null
        super.onDestroyView()
    }
}
