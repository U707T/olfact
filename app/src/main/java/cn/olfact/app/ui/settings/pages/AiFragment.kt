package cn.olfact.app.ui.settings.pages

import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import cn.olfact.ai.AiFacade
import cn.olfact.ai.error.AiErrorMapper
import cn.olfact.ai.net.ModelProbe
import cn.olfact.ai.AiProvider as AiModuleProvider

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

        // ---- AI 服务提供商（对齐 Via：标题 + 当前供应商名，点开切换） ----
        b.content.addView(sectionTitle("AI 服务提供商"))
        b.content.addView(settingGroup(
            setting(
                title = active?.name ?: "未配置",
                value = active?.model,
                summary = active?.baseUrl ?: "先添加一个兼容 OpenAI 的供应商；本机 Ollama / localhost 可不填 Key",
                onClick = { chooseActive(providers) },
            ),
        ).also { cardBottomMargin(it) })

        // ---- 功能开关 ----
        b.content.addView(sectionTitle("功能开关"))
        b.content.addView(settingGroup(
            toggle("网页总结", AppSettings.get(K.AI_SUMMARY), "Readability 抽正文后注入 AI 会话（约 6000 字上限）；进入会话后需点击「开始总结」才会请求模型。入口：浏览器右下角 AI 按钮、工具箱、长按菜单") {
                AppSettings.set(K.AI_SUMMARY, it)
            },
            toggle("整页翻译", AppSettings.get(K.AI_TRANSLATE), "把当前页正文翻译后显示在 AI 助手会话里；进入会话后需点击「开始翻译」。入口同「网页总结」") {
                AppSettings.set(K.AI_TRANSLATE, it)
            },
            toggle("划词翻译", AppSettings.get(K.AI_SELECTION), "长按底栏标题或浏览器 AI 按钮，选择「翻译选中文字」") {
                AppSettings.set(K.AI_SELECTION, it)
            },
            toggle(
                "浏览器 AI 悬浮按钮",
                AppSettings.get(K.AI_FAB_VISIBLE),
                "关闭后网页右下角不再显示 AI 按钮；AI 仍可从主菜单、工具箱和长按菜单进入"
            ) {
                AppSettings.set(K.AI_FAB_VISIBLE, it)
                Nav.toast(if (it) "已显示 AI 悬浮按钮" else "已隐藏 AI 悬浮按钮")
            },
        ).also { cardBottomMargin(it) })

        // ---- AI 提示词（编辑供应商时「测试连通性」使用的提示词；对齐 Via 的提示词入口） ----
        b.content.addView(sectionTitle("AI 提示词"))
        b.content.addView(settingGroup(
            setting(
                title = "测试提示词",
                value = AppSettings.get(K.AI_TEST_PROMPT).ifBlank { DEFAULT_TEST_PROMPT },
                summary = "供应商编辑框里「测试连通性」发送的提示词；点击修改，留空恢复默认「$DEFAULT_TEST_PROMPT」",
                onClick = {
                    Dialogs.input(
                        context = ctx,
                        title = "测试提示词",
                        initial = AppSettings.get(K.AI_TEST_PROMPT),
                        hint = "例如：你好",
                    ) { text ->
                        AppSettings.set(K.AI_TEST_PROMPT, text.trim().ifBlank { DEFAULT_TEST_PROMPT })
                        render()
                        Nav.toast("已更新测试提示词")
                    }
                },
            ),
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
        // 「拉取模型」与「测试连通性」都用当前输入框里的 BaseURL/Key/模型直接发请求，
        // 不需要先保存；拉到的模型点选后回填到模型输入框。
        container.addView(actionRow(
            ctx = ctx,
            onFetchModels = { fetchModels(ctx, existing, name, base, model, key) },
            onProbe = { testConnection(ctx, existing, name, base, model, key) },
        ))

        val dialog = AlertDialog.Builder(ctx)
            .setTitle(if (existing == null) "添加供应商" else "编辑供应商")
            .setView(ImeInput.scrollWrap(ctx, container))
            .setPositiveButton("保存", null)
            // 按钮顺序统一成「取消 | 删除 | 保存」：以前编辑态是「删除 | 设为当前 | 保存」，
            // 删除落在最容易误触的最左位、而且没有取消（UI 复核）。
            // 「设为当前」已由列表顶部「选择当前供应商」覆盖，这里不再重复。
            .setNegativeButton("取消", null)
            .setNeutralButton(if (existing == null) null else "删除", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                saveProvider(dialog, existing, name, base, model, maxTokens, key)
            }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { dialog.dismiss() }
            if (existing != null) {
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).apply {
                    setTextColor(ContextCompat.getColor(ctx, R.color.danger))
                    setOnClickListener { onNeutralClicked(dialog, existing) }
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

    /** 编辑对话框底部的两个测试入口：外观沿用预置供应商的圆角 chip。 */
    private fun actionRow(
        ctx: android.content.Context,
        onFetchModels: () -> Unit,
        onProbe: () -> Unit,
    ): LinearLayout {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, ctx.dpF(4f), 0, ctx.dpF(4f))
        }
        listOf("拉取模型" to onFetchModels, "测试连通性" to onProbe).forEach { (label, action) ->
            val chip = TextView(ctx).apply {
                text = label
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                setPadding(ctx.dpF(10f), ctx.dpF(6f), ctx.dpF(10f), ctx.dpF(6f))
                background = roundedBg(ContextCompat.getColor(ctx, R.color.soft), 12f)
                setOnClickListener { action() }
            }
            row.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = ctx.dpF(8f) })
        }
        return row
    }

    /** 把当前编辑框内容拼成一次测试/拉取用的临时供应商：不落盘，id 只用于错误文案。 */
    private fun draftProvider(
        existing: AiProvider?,
        name: EditText,
        base: EditText,
        model: EditText,
    ): AiModuleProvider = AiModuleProvider(
        id = existing?.id ?: "draft",
        name = name.text.toString().trim().ifBlank { "AI 供应商" },
        baseUrl = base.text.toString().trim().trimEnd('/'),
        model = model.text.toString().trim(),
    )

    /** 编辑态 Key 留空时沿用已保存的 Key；新增态只认输入框。 */
    private fun draftKey(existing: AiProvider?, key: EditText): String? {
        val typed = key.text.toString().trim()
        if (typed.isNotEmpty()) return typed
        return existing?.let { OlfactServices.aiProviders?.apiKey(it.id) }?.takeIf { it.isNotBlank() }
    }

    private fun fetchModels(
        ctx: android.content.Context,
        existing: AiProvider?,
        name: EditText,
        base: EditText,
        model: EditText,
        key: EditText,
    ) {
        if (base.text.toString().isBlank()) {
            Nav.toast("请先填写 Base URL")
            return
        }
        val provider = draftProvider(existing, name, base, model)
        val apiKey = draftKey(existing, key)
        Nav.toast("正在拉取模型列表…")
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { AiFacade.get(ctx.applicationContext).chat.listModels(provider, apiKey) }
            }
            if (!isAdded) return@launch
            result.onSuccess { models ->
                when {
                    models.isEmpty() -> Nav.toast("服务端未返回可用模型")
                    else -> showModelPicker(ctx, models, model)
                }
            }.onFailure { error ->
                Nav.toast("拉取模型失败：${friendlyError(error)}")
            }
        }
    }

    /** 弹出可选模型列表（AlertDialog 自带滚动，模型很多时也不会撑出屏幕）。 */
    private fun showModelPicker(
        ctx: android.content.Context,
        models: List<String>,
        model: EditText,
    ) {
        val current = model.text.toString().trim()
        AlertDialog.Builder(ctx)
            .setTitle("选择模型（${models.size}）")
            .setSingleChoiceItems(models.toTypedArray(), models.indexOf(current)) { picker, which ->
                model.setText(models[which])
                model.setSelection(model.text.length)
                picker.dismiss()
                Nav.toast("已填入 ${models[which]}")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun testConnection(
        ctx: android.content.Context,
        existing: AiProvider?,
        name: EditText,
        base: EditText,
        model: EditText,
        key: EditText,
    ) {
        if (base.text.toString().isBlank()) {
            Nav.toast("请先填写 Base URL")
            return
        }
        if (model.text.toString().isBlank()) {
            Nav.toast("请先填写模型")
            return
        }
        val provider = draftProvider(existing, name, base, model)
        val apiKey = draftKey(existing, key)
        val prompt = AppSettings.get(K.AI_TEST_PROMPT).trim().ifBlank { DEFAULT_TEST_PROMPT }
        Nav.toast("正在测试连通性…")
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { AiFacade.get(ctx.applicationContext).probe.probe(provider, apiKey, prompt) }
            }
            if (!isAdded) return@launch
            val message = result.fold(
                onSuccess = { r ->
                    buildString {
                        appendLine("连接成功")
                        appendLine("首字用时：${formatDuration(r.firstTokenMs)}")
                        appendLine("完整用时：${formatDuration(r.totalMs)}")
                        val reply = r.reply.trim()
                        if (reply.isNotEmpty()) {
                            appendLine()
                            append("回复：${reply.take(200)}")
                        }
                    }.trim()
                },
                onFailure = { error ->
                    "连接失败\n${friendlyError(error)}"
                },
            )
            AlertDialog.Builder(ctx)
                .setTitle("连通性测试")
                .setMessage(message)
                .setPositiveButton("知道了", null)
                .show()
        }
    }

    /** 毫秒与秒同时给出：快的模型看 ms，慢的看 s 更直观。 */
    private fun formatDuration(ms: Long?): String {
        if (ms == null) return "未收到正文"
        val seconds = String.format(Locale.US, "%.2f", ms / 1000.0)
        return "$ms ms（$seconds s）"
    }

    /** 请求层已按 AiErrorMapper 映射过；这里再兜底一次非 AiError 异常。 */
    private fun friendlyError(error: Throwable): String =
        AiErrorMapper.fromThrowable(error).message ?: error.javaClass.simpleName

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
        val DEFAULT_TEST_PROMPT = ModelProbe.DEFAULT_PROMPT

        /** 常见 OpenAI 兼容供应商，只用于新增时快速填充，不预置 Key。 */
        val PRESETS = listOf(
            Preset("OpenAI", "OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"),
            Preset("DeepSeek", "DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"),
            Preset("Moonshot", "Moonshot", "https://api.moonshot.cn/v1", "moonshot-v1-8k"),
            Preset("本地 Ollama", "本地 Ollama", "http://127.0.0.1:11434/v1", "qwen2.5:7b"),
        )
    }
}
