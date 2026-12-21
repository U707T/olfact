package cn.olfact.app.ui.settings.pages

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import cn.olfact.app.R
import cn.olfact.app.databinding.FragmentPageBinding
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.cardBottomMargin
import cn.olfact.app.ui.common.note
import cn.olfact.app.ui.common.sectionTitle
import cn.olfact.app.ui.common.setting
import cn.olfact.app.ui.common.settingGroup
import cn.olfact.app.ui.tools.HelpContent
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.accentTextColor

/**
 * 帮助中心：使用说明 / 常见问题 / 新手引导 + 帮助搜索。
 *
 * 文案统一放在 E 组的 `cn.olfact.app.ui.tools.HelpContent`（USAGE / FAQ / GUIDE），
 * 这里只负责渲染与检索，避免设置页与首页/关于页各写一份说明、改一处漏一处。
 *
 * 搜索框常驻：每次输入只重建下面的结果区，不重建输入框本身，
 * 否则焦点和光标会在每个按键后丢失（原版 activit_help_search 也是边输边筛）。
 * 搜索框支持键盘「搜索」键收起输入法，并在右侧给出清空按钮。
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
        val searchRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val search = EditText(ctx).apply {
            hint = "搜索帮助（如：嗅探 / 下载 / 备份）"
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_primary))
            setHintTextColor(ContextCompat.getColor(ctx, R.color.settings_text_hint))
            setBackgroundResource(R.drawable.settings_bg_search)
            setPadding(ctx.dpF(14f), 0, ctx.dpF(14f), 0)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                    val imm = ctx.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.hideSoftInputFromWindow(windowToken, 0)
                    clearFocus()
                    true
                } else {
                    false
                }
            }
        }
        searchRow.addView(search, LinearLayout.LayoutParams(0, resources.getDimensionPixelSize(R.dimen.settings_search_height), 1f))
        val clear = TextView(ctx).apply {
            text = "清空"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ctx.accentTextColor())
            gravity = android.view.Gravity.CENTER
            setPadding(ctx.dpF(12f), 0, ctx.dpF(6f), 0)
            visibility = View.GONE
            setOnClickListener {
                search.setText("")
                search.requestFocus()
            }
        }
        searchRow.addView(clear, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, resources.getDimensionPixelSize(R.dimen.settings_search_height)))
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString().orEmpty()
                clear.visibility = if (query.isBlank()) View.GONE else View.VISIBLE
                renderResults()
            }
        })
        b.content.addView(searchRow)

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
            container.addView(note(
                "先看「新手引导」上手；遇到具体问题看「常见问题」。还有疑问可在「问题反馈」里提 issue。"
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
                container.addView(note("没有匹配「$needle」的帮助内容，换个关键词试试（可搜：UA、WebRTC、脚本、备份、下载）。"))
            }
        }

        container.addView(sectionTitle("其它"))
        container.addView(settingGroup(
            setting("用户协议") { Nav.push(ProtocolFragment.newInstance("terms")) },
            setting("隐私政策") { Nav.push(ProtocolFragment.newInstance("privacy")) },
            setting("开源许可") { Nav.push(ProtocolFragment.newInstance("licenses")) },
            // 长 URL 放 summary：value 是单行，长地址会把左侧标题挤成单字换行。
            setting("问题反馈", value = "GitHub Issues", summary = "https://github.com/U707T/olfact/issues") {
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
            // 标题与正文放进同一张白卡片：正文不再是卡片外悬浮的灰字，和原版卡片语言一致。
            val group = settingGroup(
                // 纯展示行：没有点击动作，所以不带右箭头（SettingItem 的默认规则）。
                setting(entry.title)
            )
            group.addPlain(body(entry.body, needle))
            container.addView(group.also { cardBottomMargin(it) })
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
            setPadding(ctx.dpF(20f), 0, ctx.dpF(20f), ctx.dpF(14f))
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
