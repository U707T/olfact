package cn.olfact.app.ui.settings.pages

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import cn.olfact.app.R
import cn.olfact.app.databinding.FragmentPageBinding
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.cardBottomMargin
import cn.olfact.app.ui.common.sectionTitle
import cn.olfact.app.ui.common.setting
import cn.olfact.app.ui.common.settingGroup
import cn.olfact.app.ui.tools.HelpContent
import cn.olfact.core.uikit.dpF

/**
 * 帮助中心：使用说明 / 常见问题 / 新手引导 + 帮助搜索。
 *
 * 文案统一放在 E 组的 `cn.olfact.app.ui.tools.HelpContent`（USAGE / FAQ / GUIDE），
 * 这里只负责渲染与检索，避免设置页与首页/关于页各写一份说明、改一处漏一处。
 *
 * 搜索框常驻：每次输入只重建下面的结果区，不重建输入框本身，
 * 否则焦点和光标会在每个按键后丢失（原版 activit_help_search 也是边输边筛）。
 */
class HelpFragment : Fragment(R.layout.fragment_page) {

    private var binding: FragmentPageBinding? = null

    /** 结果容器：搜索时只清这里，搜索框本身不动。 */
    private var results: LinearLayout? = null
    private var query: String = ""

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = FragmentPageBinding.bind(view)
        binding = b
        b.header.title = "帮助中心"
        b.header.onBack = { Nav.pop() }

        val ctx = requireContext()
        val search = EditText(ctx).apply {
            hint = "搜索帮助（如：嗅探 / 下载 / 备份）"
            setSingleLine(true)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_primary))
            setHintTextColor(ContextCompat.getColor(ctx, R.color.settings_text_hint))
            setBackgroundResource(R.drawable.settings_bg_search)
            setPadding(ctx.dpF(14f), 0, ctx.dpF(14f), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                resources.getDimensionPixelSize(R.dimen.settings_search_height)
            )
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString().orEmpty()
                renderResults()
            }
        })
        b.content.addView(search)

        val container = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        b.content.addView(container, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        results = container
        renderResults()
    }

    private fun renderResults() {
        val ctx = context ?: return
        val container = results ?: return
        container.removeAllViews()

        val needle = query.trim()
        if (needle.isEmpty()) {
            container.addView(noteAtTop(
                "先看「新手引导」三步上手；遇到具体问题看「常见问题」。还有疑问可在「问题反馈」里提 issue。"
            ))
            section(container, "新手引导", HelpContent.GUIDE, needle)
            section(container, "使用说明", HelpContent.USAGE, needle)
            section(container, "常见问题", HelpContent.FAQ, needle)
        } else {
            val groups = listOf(
                "新手引导" to HelpContent.GUIDE,
                "使用说明" to HelpContent.USAGE,
                "常见问题" to HelpContent.FAQ
            )
            var total = 0
            groups.forEach { (title, entries) ->
                val matched = entries.filter { matches(it, needle) }
                total += matched.size
                if (matched.isNotEmpty()) section(container, title, matched, needle)
            }
            if (total == 0) {
                container.addView(noteAtTop("没有匹配「$needle」的帮助内容，换个关键词试试。"))
            }
        }

        container.addView(sectionTitle("其它"))
        container.addView(settingGroup(
            setting("用户协议") { Nav.push(ProtocolFragment.newInstance("terms")) },
            setting("隐私政策") { Nav.push(ProtocolFragment.newInstance("privacy")) },
            setting("开源许可") { Nav.push(ProtocolFragment.newInstance("licenses")) },
            setting("问题反馈（GitHub Issues）", "https://github.com/U707T/olfact/issues") {
                val opened = runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/U707T/olfact/issues")))
                    true
                }.getOrDefault(false)
                if (!opened) Nav.toast("没有可用的浏览器")
            }
        ).also { cardBottomMargin(it) })
    }

    private fun matches(entry: HelpContent.Entry, needle: String): Boolean =
        entry.title.contains(needle, ignoreCase = true) || entry.body.contains(needle, ignoreCase = true)

    /** 一组帮助内容：段落标题 + 每条一张白卡片（标题行 + 正文）。 */
    private fun section(
        container: LinearLayout,
        title: String,
        entries: List<HelpContent.Entry>,
        needle: String
    ) {
        if (entries.isEmpty()) return
        container.addView(sectionTitle(title))
        entries.forEach { entry ->
            container.addView(settingGroup(
                // 纯展示行：没有点击动作，所以不带右箭头（SettingItem 的默认规则）。
                setting(entry.title)
            ).also { cardBottomMargin(it) })
            container.addView(body(entry.body, needle))
        }
    }

    /**
     * 正文段落；有关键词时只显示命中的那一行（正文是多行说明，整段显示会把结果冲散）。
     */
    private fun body(text: String, needle: String): TextView {
        val ctx = requireContext()
        val shown = if (needle.isBlank()) {
            text
        } else {
            text.split('\n').filter { it.contains(needle, ignoreCase = true) }
                .joinToString("\n")
                .ifBlank { text }
        }
        return TextView(ctx).apply {
            this.text = shown
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_secondary))
            setLineSpacing(0f, 1.45f)
            setPadding(ctx.dpF(20f), 0, ctx.dpF(16f), ctx.dpF(6f))
        }
    }

    private fun noteAtTop(text: String): TextView {
        val ctx = requireContext()
        return TextView(ctx).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_hint))
            setLineSpacing(0f, 1.4f)
            setPadding(ctx.dpF(4f), ctx.dpF(12f), ctx.dpF(4f), ctx.dpF(4f))
        }
    }

    override fun onDestroyView() {
        binding = null
        results = null
        super.onDestroyView()
    }

    companion object {
        fun newInstance() = HelpFragment()
    }
}
