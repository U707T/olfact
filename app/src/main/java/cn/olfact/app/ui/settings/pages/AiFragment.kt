package cn.olfact.app.ui.settings.pages

import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.app.databinding.FragmentPageBinding
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.app.ui.common.ImeInput
import cn.olfact.app.ui.common.cardBottomMargin
import cn.olfact.app.ui.common.note
import cn.olfact.app.ui.common.sectionTitle
import cn.olfact.app.ui.common.setting
import cn.olfact.app.ui.common.settingGroup
import cn.olfact.app.ui.common.toggle
import cn.olfact.core.api.AiProvider
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.uikit.ListRow
import cn.olfact.core.uikit.SettingGroup
import cn.olfact.core.uikit.UiSwitch
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.roundedBg
import java.util.UUID

/**
 * AI 设置页（原「AI 供应商」）。
 *
 * 结构参考本地 Via 7.6.1「AI 设置」页：一个总入口页里先给「AI 服务提供商」摘要行
 * （当前 provider/model），下面才是可管理的供应商列表与功能开关。
 * 视觉沿用项目设置页：PageHeader + 白色圆角卡片分组 + ListRow/SettingItem。
 *
 * Key 只存 Keystore，列表里只显示末 4 位掩码；编辑时留空保持原 Key。
 */
class AiFragment : Fragment(R.layout.fragment_page) {

    private var binding: FragmentPageBinding? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding = FragmentPageBinding.bind(view)
        binding!!.header.title = "AI 设置"
        binding!!.header.onBack = { Nav.pop() }
        binding!!.header.addAction(R.drawable.ic_plus, "添加供应商") { edit(null) }
        render()
    }

    private fun render() {
        val b = binding ?: return
        val ctx = requireContext()
        val store = OlfactServices.aiProviders
        val providers = store?.all().orEmpty()
        val activeId = store?.activeId()
        val active = providers.firstOrNull { it.id == activeId }
        b.content.removeAllViews()

        if (store == null) b.content.addView(note("AI 模块未就绪：供应商配置保存在本地，请求由 AI 模块发起。"))

        // ---- AI 服务提供商（当前选择 + 入口） ----
        b.content.addView(sectionTitle("AI 服务提供商"))
        b.content.addView(settingGroup(
            setting(
                title = "当前 AI 服务提供商",
                value = if (active == null) "未配置" else "${active.name} · ${active.model}",
                summary = active?.baseUrl ?: "先添加一个兼容 OpenAI 的供应商；本机 Ollama / localhost 可不填 Key",
                onClick = { chooseActive(providers) },
            ),
        ).also { cardBottomMargin(it) })

        // ---- 功能开关 ----
        b.content.addView(sectionTitle("功能开关"))
        b.content.addView(settingGroup(
            toggle("网页总结", AppSettings.get(K.AI_SUMMARY), "Readability 抽正文后注入 AI 会话（约 6000 字上限）；入口：浏览器右下角 AI 按钮、工具箱、长按菜单") {
                AppSettings.set(K.AI_SUMMARY, it)
            },
            toggle("整页翻译", AppSettings.get(K.AI_TRANSLATE), "把当前页正文翻译后显示在 AI 助手会话里；入口同「网页总结」") {
                AppSettings.set(K.AI_TRANSLATE, it)
            },
            toggle("划词翻译", AppSettings.get(K.AI_SELECTION), "长按底栏标题或浏览器 AI 按钮，选择「翻译选中文字」") {
                AppSettings.set(K.AI_SELECTION, it)
            },
        ).also { cardBottomMargin(it) })

        // ---- 供应商列表（增删改 / 启用 / 当前 / Key 掩码） ----
        b.content.addView(sectionTitle("供应商 ${providers.size}"))
        val group = SettingGroup(ctx)
        if (providers.isEmpty()) {
            group.addRow(ListRow(ctx).apply {
                title = "未配置 AI 服务提供商"
                subtitle = "点击添加 OpenAI / DeepSeek / 月之暗面 等兼容接口"
                showChevron(true)
                onRowClick = { edit(null) }
            }, dividerInsetDp = 0)
        }
        providers.forEach { p ->
            val row = ListRow(ctx).apply {
                title = if (p.enabled) p.name else "${p.name}（已禁用）"
                subtitle = "${p.model} · ${p.baseUrl}"
                trailing = when {
                    !p.enabled -> "已禁用"
                    p.id == activeId -> "当前"
                    else -> mask(store?.apiKey(p.id).orEmpty())
                }
                showChevron(true)
                onRowClick = { edit(p) }
            }
            row.addTrailing(UiSwitch(ctx).apply {
                setChecked(p.enabled, false)
                onCheckedChange = { on ->
                    runCatching { store?.setEnabled(p.id, on) }
                        .onSuccess {
                            Nav.toast(if (on) "已启用 ${p.name}" else "已禁用 ${p.name}")
                            render()
                        }
                        .onFailure { Nav.toast("保存失败：${it.message ?: "存储错误"}") }
                }
            })
            group.addRow(row, dividerInsetDp = 0)
        }
        b.content.addView(group)
        cardBottomMargin(group)

        b.content.addView(
            note(
                "AI 助手会话里的「总结 / 翻译 / 追问」都用这里选中的供应商。\n" +
                    "密钥用 Keystore + AES-GCM 加密后落盘；不进入备份，换设备需重新填写。\n" +
                    "本机 Ollama / localhost 可不填 API Key；编辑时留空会保留已有 Key。"
            )
        )
    }

    /** Via 的「AI 服务提供商」摘要行点开是选择列表：这里只列启用的供应商。 */
    private fun chooseActive(providers: List<AiProvider>) {
        val activity = Nav.context() ?: return
        val store = OlfactServices.aiProviders
        if (store == null) {
            Nav.toast("AI 供应商模块未就绪，请稍后重试")
            return
        }
        val enabled = providers.filter { it.enabled }
        if (enabled.isEmpty()) {
            edit(null)
            return
        }
        val activeId = store.activeId()
        Dialogs.choose(
            context = activity,
            title = "选择当前供应商",
            labels = enabled.map { "${it.name} · ${it.model}" },
            checkedIndex = enabled.indexOfFirst { it.id == activeId },
        ) { index ->
            runCatching { store.setActive(enabled[index].id) }
                .onSuccess {
                    Nav.toast("已切换到 ${enabled[index].name}")
                    render()
                }
                .onFailure { Nav.toast("设置当前供应商失败：${it.message ?: "存储错误"}") }
        }
    }

    private fun mask(key: String): String = when {
        key.isEmpty() -> "未填 key"
        key.length <= 8 -> "••••"
        // 不回显 key 的前缀：列表里只露末 4 位足够辨认，也避免截图泄漏。
        else -> "••••" + key.takeLast(4)
    }

    private fun edit(existing: AiProvider?) {
        val ctx = Nav.context() ?: return
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dpF(20f), ctx.dpF(8f), ctx.dpF(20f), 0)
        }
        fun field(
            hint: String,
            value: String = "",
            type: Int = android.text.InputType.TYPE_CLASS_TEXT,
        ): EditText = EditText(ctx).apply {
            this.hint = hint
            setText(value)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, ctx.dpF(10f), 0, ctx.dpF(10f))
            inputType = type
            isSingleLine = true
        }
        val name = field("名称，如 DeepSeek", existing?.name ?: "")
        val base = field(
            "Base URL，如 https://api.deepseek.com/v1",
            existing?.baseUrl ?: "https://api.openai.com/v1",
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI,
        )
        val model = field("模型，如 deepseek-chat", existing?.model ?: "gpt-4o-mini")
        // 输出上限真正生效（OpenAiWire 写 max_tokens）：长文本翻译/长回答在 2048 下会被截断。
        val maxTokens = field(
            "最大输出 Tokens（400–8192，留空用默认）",
            existing?.maxTokens?.takeIf { it > 0 }?.toString() ?: "",
        ).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        // 编辑时不再把明文 key 填进输入框：留空即保持原 key（适配层 apiKey 为 null 时不覆盖）。
        val key = field(if (existing == null) "API Key" else "API Key（留空保持不变）", "").apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        if (existing == null) {
            container.addView(presetRow(ctx, name, base, model))
        }
        listOf(name, base, model, maxTokens, key).forEach { container.addView(it) }

        val dialog = AlertDialog.Builder(ctx)
            .setTitle(if (existing == null) "添加供应商" else "编辑供应商")
            .setView(ImeInput.scrollWrap(ctx, container))
            .setPositiveButton("保存", null)
            .setNeutralButton(if (existing == null) "取消" else "删除", null)
            .setNegativeButton(if (existing == null) null else "设为当前", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                saveProvider(dialog, existing, name, base, model, maxTokens, key)
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                onNeutralClicked(dialog, existing)
            }
            if (existing != null) {
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                    makeActive(dialog, existing)
                }
            }
        }
        dialog.show()
        ImeInput.open(dialog, name)
    }

    /**
     * 新增时的预置供应商：点一下填好名称/接口/模型，用户只需要补 Key。
     * 对应 Via「AI 服务提供商 → 添加模型」那一步的快速入口。
     */
    private fun presetRow(
        ctx: android.content.Context,
        name: EditText,
        base: EditText,
        model: EditText,
    ): LinearLayout {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, ctx.dpF(4f), 0, ctx.dpF(4f))
        }
        PRESETS.forEach { preset ->
            val chip = TextView(ctx).apply {
                text = preset.label
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(
                    androidx.core.content.ContextCompat.getColor(ctx, R.color.text_secondary)
                )
                setPadding(ctx.dpF(10f), ctx.dpF(6f), ctx.dpF(10f), ctx.dpF(6f))
                background = roundedBg(
                    androidx.core.content.ContextCompat.getColor(ctx, R.color.soft),
                    12f,
                )
                setOnClickListener {
                    name.setText(preset.name)
                    base.setText(preset.baseUrl)
                    model.setText(preset.model)
                }
            }
            row.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = ctx.dpF(8f) })
        }
        return row
    }

    private fun saveProvider(
        dialog: AlertDialog,
        existing: AiProvider?,
        name: EditText,
        base: EditText,
        model: EditText,
        maxTokensField: EditText,
        key: EditText,
    ) {
        val providerName = name.text.toString().trim()
        val baseUrl = base.text.toString().trim().trimEnd('/')
        val modelName = model.text.toString().trim()
        if (providerName.isBlank() || baseUrl.isBlank() || modelName.isBlank()) {
            Nav.toast("名称、Base URL 与模型必填")
            return
        }
        val rawMaxTokens = maxTokensField.text.toString().trim()
        val parsedMaxTokens = if (rawMaxTokens.isEmpty()) {
            existing?.maxTokens ?: DEFAULT_MAX_TOKENS
        } else {
            rawMaxTokens.toIntOrNull()
        }
        if (parsedMaxTokens == null || parsedMaxTokens !in 400..8192) {
            Nav.toast("最大输出 Tokens 需在 400–8192 之间（留空用默认 4096）")
            return
        }
        val store = OlfactServices.aiProviders
        if (store == null) {
            Nav.toast("AI 供应商模块未就绪，请稍后重试")
            return
        }
        val provider = AiProvider(
            id = existing?.id ?: UUID.randomUUID().toString(),
            name = providerName,
            baseUrl = baseUrl,
            apiKey = key.text.toString(),
            model = modelName,
            enabled = existing?.enabled ?: true,
            maxTokens = parsedMaxTokens,
        )
        runCatching {
            store.save(provider)
            if (store.activeId() == null) store.setActive(provider.id)
        }.onSuccess {
            dialog.dismiss()
            render()
        }.onFailure {
            Nav.toast("保存失败：${it.message ?: "存储错误"}")
        }
    }

    private fun makeActive(dialog: AlertDialog, existing: AiProvider) {
        val store = OlfactServices.aiProviders
        if (store == null) {
            Nav.toast("AI 供应商模块未就绪，请稍后重试")
            return
        }
        runCatching {
            // 「设为当前」对禁用项也要真的生效：选中前先重新启用，否则 selected() 仍会用别的供应商。
            if (!existing.enabled) store.setEnabled(existing.id, true)
            store.setActive(existing.id)
        }
            .onSuccess {
                dialog.dismiss()
                render()
            }
            .onFailure {
                Nav.toast("设置当前供应商失败：${it.message ?: "存储错误"}")
            }
    }

    /** 编辑态是「删除」，新增态是「取消」：两步确认单独成方法，避免深层嵌套 lambda。 */
    private fun onNeutralClicked(dialog: AlertDialog, existing: AiProvider?) {
        if (existing == null) {
            dialog.dismiss()
            return
        }
        val ctx = dialog.context
        val confirm = AlertDialog.Builder(ctx)
            .setTitle("删除供应商")
            .setMessage("将删除「${existing.name}」及其 API Key，不可恢复。")
            .setPositiveButton("删除", null)
            .setNegativeButton("取消", null)
            .create()
        confirm.setOnShowListener {
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                deleteProvider(dialog, confirm, existing)
            }
        }
        confirm.show()
    }

    private fun deleteProvider(editor: AlertDialog, confirm: AlertDialog, existing: AiProvider) {
        val store = OlfactServices.aiProviders
        if (store == null) {
            Nav.toast("AI 供应商模块未就绪，请稍后重试")
            return
        }
        runCatching { store.remove(existing.id) }
            .onSuccess {
                confirm.dismiss()
                editor.dismiss()
                render()
            }
            .onFailure {
                Nav.toast("删除失败：${it.message ?: "存储错误"}")
            }
    }

    override fun onDestroyView() {
        binding = null
        super.onDestroyView()
    }

    private class Preset(val label: String, val name: String, val baseUrl: String, val model: String)

    private companion object {
        const val DEFAULT_MAX_TOKENS = 4096

        /** 常见 OpenAI 兼容供应商，只用于新增时快速填充，不预置 Key。 */
        val PRESETS = listOf(
            Preset("OpenAI", "OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"),
            Preset("DeepSeek", "DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"),
            Preset("Moonshot", "Moonshot", "https://api.moonshot.cn/v1", "moonshot-v1-8k"),
            Preset("本地 Ollama", "本地 Ollama", "http://127.0.0.1:11434/v1", "qwen2.5:7b"),
        )
    }
}
