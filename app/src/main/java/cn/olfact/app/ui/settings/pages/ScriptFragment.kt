package cn.olfact.app.ui.settings.pages

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import cn.olfact.app.R
import cn.olfact.app.data.ActiveSurface
import cn.olfact.app.data.AppLog
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.K
import cn.olfact.app.databinding.FragmentPageBinding
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.browser.SurfaceCache
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.app.ui.common.ImeInput
import cn.olfact.app.ui.common.cardBottomMargin
import cn.olfact.app.ui.common.note
import cn.olfact.app.ui.common.sectionTitle
import cn.olfact.app.ui.common.setting
import cn.olfact.app.ui.common.settingGroup
import cn.olfact.app.ui.common.toggle
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.api.BrowserSurface
import cn.olfact.core.api.UserScript
import cn.olfact.core.script.ScriptBundle
import cn.olfact.core.script.ScriptLibraryFilter
import cn.olfact.core.script.ScriptMenuRunner
import cn.olfact.core.script.ScriptMenuStore
import cn.olfact.core.script.ScriptPermissions
import cn.olfact.core.script.ScriptSourceImpl
import cn.olfact.core.uikit.ListRow
import cn.olfact.core.uikit.SettingGroup
import cn.olfact.core.uikit.UiSwitch
import java.util.UUID

/**
 * 脚本管理（复刻 6.82 的「网页插件」页 + rc28 脚本能力）。
 *
 * 列表只读元数据（`ScriptStore.all()` 不带正文），正文按 id 取；搜索、依赖、菜单命令
 * 这些纯逻辑放在 `core/script`（[ScriptLibraryFilter] / [ScriptMenuStore]）里，方便 JVM 单测。
 */
class ScriptFragment : Fragment(R.layout.fragment_page) {

    private var binding: FragmentPageBinding? = null
    private var query = ""

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding = FragmentPageBinding.bind(view)
        binding!!.header.title = "脚本管理"
        binding!!.header.onBack = { Nav.pop() }
        binding!!.header.addAction(R.drawable.ic_search, "搜索脚本") { promptSearch() }
        binding!!.header.addAction(R.drawable.ic_plus, "新建脚本") { edit(null) }
        render()
    }

    // ------------------------------------------------------------------ 渲染

    private fun render() {
        val b = binding ?: return
        val ctx = requireContext()
        val store = OlfactServices.scriptStore
        val source = OlfactServices.scripts as? ScriptSourceImpl
        val all = store?.all().orEmpty()
        val scripts = ScriptLibraryFilter.filter(all, query)
        b.content.removeAllViews()

        if (store == null) {
            b.content.addView(note("脚本模块未就绪：暂时无法保存或管理脚本，请稍后重试。"))
        }

        renderInjectionSwitches(b.content)

        val dependencyStatus = source?.dependencyStatus(all)
        if (dependencyStatus != null && dependencyStatus.total > 0) {
            b.content.addView(sectionTitle("脚本依赖（@require / @resource）"))
            val group = SettingGroup(ctx)
            group.addRow(setting(
                "刷新依赖缓存",
                "${dependencyStatus.cached}/${dependencyStatus.total}",
                "按脚本声明的顺序下载并缓存；缺失的依赖注入时自动跳过，不阻塞页面"
            ) { refreshDependencies() })
            b.content.addView(group)
            cardBottomMargin(group)
        }

        renderMenuCommands(b.content)

        val installedTitle = if (query.isBlank()) {
            "已安装 ${all.size}"
        } else {
            "已安装 ${all.size} · 匹配 ${scripts.size}"
        }
        b.content.addView(sectionTitle(installedTitle))

        if (query.isNotBlank()) {
            val group = SettingGroup(ctx)
            group.addRow(ListRow(ctx).apply {
                title = "搜索：$query"
                subtitle = "按名称、域名、@match 规则或描述过滤"
                trailing = "清除"
                onTrailingClick = {
                    query = ""
                    render()
                }
                onRowClick = { promptSearch() }
            })
            b.content.addView(group)
            cardBottomMargin(group)
        }

        val listGroup = SettingGroup(ctx)
        if (scripts.isEmpty()) {
            listGroup.addRow(ListRow(ctx).apply {
                title = if (query.isBlank()) "还没有脚本" else "没有匹配「$query」的脚本"
                subtitle = if (query.isBlank()) "点右上角 + 新建，或在下方导入 .user.js" else "换个关键词，或清除搜索看全部"
                onRowClick = if (query.isBlank()) null else {
                    { query = ""; render() }
                }
            })
        }
        scripts.forEach { script -> listGroup.addRow(scriptRow(script, source), dividerInsetDp = 0) }
        b.content.addView(listGroup)
        cardBottomMargin(listGroup)

        renderImportAndExport(b.content, all)

        b.content.addView(
            note(
                "实现说明：脚本通过 addDocumentStartJavaScript 注入页面，注入时机由 @run-at 决定" +
                    "（document-body 按 document-end 处理）；@noframes 只允许顶层文档执行。" +
                    "@require 依赖按声明顺序下载缓存后拼在脚本体之前，@resource 供 GM_getResourceText / " +
                    "GM_getResourceURL 读取，缺失时跳过并记日志、不阻塞页面。" +
                    "@grant 只做记录与提示，不逐项限权（GM_* 是整页可用的原生桥，不做严格沙箱）；" +
                    "@connect 也不限制请求目标，只应安装可信脚本。"
            )
        )
    }

    private fun renderInjectionSwitches(content: android.widget.LinearLayout) {
        content.addView(sectionTitle("注入"))
        content.addView(settingGroup(
            toggle("启用 UserScript", AppSettings.get(K.SCRIPT_ENABLED), "在匹配页面按 @run-at 注入脚本（默认 document-end）") { on ->
                AppSettings.set(K.SCRIPT_ENABLED, on)
            },
            toggle(
                "GM_* 原生桥",
                AppSettings.get(K.SCRIPT_GM_BRIDGE),
                "允许匹配的脚本使用 GM_* 存储、跨域请求、下载、菜单命令、通知和剪贴板；关闭后脚本仍执行，但不注入 GM_*"
            ) { on -> AppSettings.set(K.SCRIPT_GM_BRIDGE, on) }
        ).also { cardBottomMargin(it) })
    }

    private fun scriptRow(script: UserScript, source: ScriptSourceImpl?): ListRow {
        val ctx = requireContext()
        return ListRow(ctx).apply {
            title = script.name
            val domain = ScriptLibraryFilter.domainsOf(script.matches.firstOrNull().orEmpty()).firstOrNull()
                ?: script.matches.firstOrNull()
                ?: "*://*/*"
            val parts = ArrayList<String>(4)
            parts.add("v${script.version}")
            parts.add(domain)
            if (script.grants.isNotEmpty()) parts.add("授权 ${script.grants.size}")
            if (script.requires.isNotEmpty() || script.resources.isNotEmpty()) {
                val status = source?.dependencyStatus(listOf(script))
                if (status != null && status.total > 0) {
                    parts.add("依赖 ${status.cached}/${status.total}")
                } else {
                    parts.add("依赖 ${script.requires.size + script.resources.size}")
                }
            }
            subtitle = parts.joinToString(" · ")
            showChevron(true)
            onRowClick = { edit(script) }
            setOnLongClickListener {
                Dialogs.confirm(ctx, "删除脚本", script.name, danger = true) {
                    deleteScript(script)
                }
                true
            }
            val sw = UiSwitch(ctx).apply { setChecked(script.enabled, false) }
            sw.onCheckedChange = { on -> toggleScript(script, on, sw) }
            addTrailing(sw)
        }
    }

    private fun renderMenuCommands(content: android.widget.LinearLayout) {
        val store = ScriptMenuStore.shared
        val commands = store.list()
        content.addView(sectionTitle("脚本菜单（${commands.size}）"))
        val group = SettingGroup(requireContext())
        if (commands.isEmpty()) {
            group.addRow(ListRow(requireContext()).apply {
                title = "还没有脚本菜单命令"
                subtitle = "脚本调用 GM_registerMenuCommand 后，命令会出现在这里（当前页面注册后有效）"
            })
        } else {
            commands.forEach { command ->
                group.addRow(ListRow(requireContext()).apply {
                    title = command.caption
                    val host = ScriptMenuRunner.hostOf(command.pageUrl).orEmpty()
                    subtitle = "${command.scriptName}${if (host.isNotEmpty()) " · $host" else ""}"
                    trailing = "执行"
                    onTrailingClick = { runMenuCommand(command) }
                    onRowClick = { runMenuCommand(command) }
                    setOnLongClickListener {
                        ScriptMenuStore.shared.unregister(command.id)
                        Nav.toast("已移除「${command.caption}」")
                        render()
                        true
                    }
                }, dividerInsetDp = 0)
            }
        }
        content.addView(group)
        cardBottomMargin(group)
    }

    private fun renderImportAndExport(content: android.widget.LinearLayout, all: List<UserScript>) {
        val ctx = requireContext()
        content.addView(sectionTitle("导入 / 导出"))
        content.addView(settingGroup(
            setting("导入脚本", "粘贴代码或从 .user.js 网址安装") { importScript() },
            setting("新建脚本", "直接写一段 JS 也可以") { edit(null) },
            setting(
                "导出全部脚本",
                "合并为一个 .user.js 文件分享（${all.size} 个）"
            ) {
                if (all.isEmpty()) {
                    Nav.toast("还没有可导出的脚本")
                } else {
                    shareAll(all)
                }
            }
        ).also { cardBottomMargin(it) })
    }

    // ------------------------------------------------------------------ 动作

    private fun promptSearch() {
        Dialogs.input(
            requireContext(),
            "搜索脚本",
            query,
            "名称 / 域名 / 规则关键词；留空显示全部"
        ) { text ->
            query = text.trim()
            render()
        }
    }

    private fun importScript() {
        Dialogs.choose(requireContext(), "导入脚本", listOf("粘贴代码", "从网址导入"), -1) { index ->
            if (index == 0) {
                edit(null)
            } else {
                Dialogs.input(
                    requireContext(),
                    "脚本地址",
                    hint = "https://greasyfork.org/scripts/xxx.user.js"
                ) { url ->
                    if (url.isBlank()) return@input
                    installFromUrl(url.trim())
                }
            }
        }
    }

    private fun installFromUrl(url: String) {
        val source = OlfactServices.scriptStore
        if (source == null) {
            Nav.toast("脚本模块未接入")
            return
        }
        Nav.toast("正在下载…")
        source.installFromUrl(url) { ok, message ->
            Nav.toast(if (ok) "已安装 $message" else "安装失败：$message")
            // 新脚本可能带 @require / @resource：装完立刻排队下载依赖，下一次开页面就能用上。
            (OlfactServices.scripts as? ScriptSourceImpl)?.refreshDependencies()
            render()
        }
    }

    private fun toggleScript(script: UserScript, enabled: Boolean, sw: UiSwitch) {
        val store = OlfactServices.scriptStore
        if (store == null) {
            sw.setChecked(!enabled)
            Nav.toast("脚本模块未就绪，状态未更改")
            return
        }
        try {
            if (store.all().none { it.id == script.id }) {
                sw.setChecked(!enabled)
                Nav.toast("脚本已不存在，状态未更改")
                return
            }
            store.setEnabled(script.id, enabled)
            val saved = store.all().firstOrNull { it.id == script.id }
            if (saved?.enabled != enabled) {
                sw.setChecked(!enabled)
                Nav.toast("状态未保存，请重试")
            } else {
                Nav.toast(if (enabled) "已启用" else "已停用")
            }
        } catch (failure: Exception) {
            sw.setChecked(!enabled)
            Nav.toast("更改状态失败：${failure.localizedMessage ?: "存储错误"}")
        }
    }

    private fun deleteScript(script: UserScript) {
        val store = OlfactServices.scriptStore
        if (store == null) {
            Nav.toast("脚本模块未就绪，未删除")
            return
        }
        val body = try {
            store.code(script.id)
        } catch (failure: Exception) {
            Nav.toast("读取脚本失败，未删除：${failure.localizedMessage ?: "存储错误"}")
            return
        }
        if (body == null) {
            Nav.toast("脚本正文不可读取，未删除")
            return
        }
        // 开关切换不会整页重绘；删除前重新取一次快照，撤销时才能还原删除时的启用状态。
        var latest = script
        try {
            val current = store.all().firstOrNull { it.id == script.id }
            if (current == null) {
                Nav.toast("脚本已不存在，未删除")
                return
            }
            latest = current
            store.remove(script.id)
            if (store.all().any { it.id == script.id }) {
                Nav.toast("删除未完成，请重试")
                return
            }
        } catch (failure: Exception) {
            Nav.toast("删除失败：${failure.localizedMessage ?: "存储错误"}")
            return
        }
        render()
        showDeletedScriptUndo(latest, body)
    }

    private fun refreshDependencies() {
        val source = OlfactServices.scripts as? ScriptSourceImpl
        if (source == null) {
            Nav.toast("脚本模块未接入，无法刷新依赖")
            return
        }
        val status = try {
            source.refreshDependencies()
        } catch (failure: Exception) {
            Nav.toast("刷新依赖失败：${failure.localizedMessage ?: "存储错误"}")
            return
        }
        if (status.total == 0) {
            Nav.toast("已安装脚本没有声明依赖")
            return
        }
        Nav.toast("正在下载依赖：已缓存 ${status.cached}/${status.total}")
        // 下载在后台线程完成：过几秒重绘一次，让「依赖」计数跟上下载结果。
        binding?.root?.postDelayed({ if (isAdded) render() }, 2500)
    }

    private fun runMenuCommand(command: ScriptMenuStore.Command) {
        val surface = menuSurface()
        ScriptMenuRunner.run(
            command = command,
            currentUrl = { surface?.url() },
            evaluate = { js, callback ->
                val target = surface
                if (target == null) callback("") else target.evaluateJavascript(js, callback)
            },
            onResult = { result ->
                Nav.toast(
                    when (result) {
                        ScriptMenuRunner.Result.STARTED -> "已执行「${command.caption}」"
                        ScriptMenuRunner.Result.NO_PAGE -> "当前没有打开的网页；请先打开脚本注册的页面"
                        ScriptMenuRunner.Result.WRONG_SITE -> {
                            val host = ScriptMenuRunner.hostOf(command.pageUrl).orEmpty()
                            "该命令只在 $host 生效，当前页不是同一站点"
                        }
                        ScriptMenuRunner.Result.CALLBACK_MISSING -> "页面里没有这条命令的回调（可能已换页），刷新页面后重试"
                        ScriptMenuRunner.Result.FAILED -> "命令执行失败"
                    }
                )
            }
        )
    }

    /**
     * 执行脚本菜单用哪个渲染器。
     *
     * 用户是从浏览器主菜单/设置页点进来的：停留在设置页时 `BrowserFragment` 已被替换，
     * `ActiveSurface` 会被清空，但 WebView 还在 `SurfaceCache` 里。这里取缓存的当前标签
     * 页面执行命令，并立刻放回缓存（同一个实例，不重建 WebView）。
     */
    private fun menuSurface(): BrowserSurface? {
        ActiveSurface.current?.let { return it }
        val tabId = BrowserSession.current()?.id ?: return null
        val cached = SurfaceCache.take(tabId) ?: return null
        SurfaceCache.offer(tabId, cached)
        return cached.takeIf { it.view() != null }
    }

    // ------------------------------------------------------------------ 编辑/导出

    private fun edit(script: UserScript?) {
        val ctx = Nav.context() ?: return
        val store = OlfactServices.scriptStore
        if (store == null) {
            Nav.toast("脚本模块未就绪，暂不能保存")
            return
        }
        val initialCode = if (script == null) DEFAULT_CODE else try {
            store.code(script.id) ?: run {
                Nav.toast("脚本正文不存在，无法编辑")
                return
            }
        } catch (failure: Exception) {
            Nav.toast("读取脚本失败：${failure.localizedMessage ?: "存储错误"}")
            return
        }
        val editor = EditText(ctx).apply {
            setText(initialCode)
            hint = "// ==UserScript=="
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 6
            maxLines = 14
            gravity = Gravity.TOP or Gravity.START
            setHorizontallyScrolling(false)
            isVerticalScrollBarEnabled = true
            setSelection(text.length)
        }
        val dialog = AlertDialog.Builder(ctx)
            .setTitle(if (script == null) "新建脚本" else "编辑：${script.name}")
            .setView(editor)
            .setPositiveButton("保存", null)
            .setNeutralButton("导出", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            val neutral = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
            neutral.isEnabled = script != null
            neutral.setOnClickListener {
                val current = script ?: return@setOnClickListener
                shareOne(current, editor.text.toString())
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val code = editor.text.toString()
                if (code.isBlank()) {
                    Nav.toast("脚本内容不能为空")
                    return@setOnClickListener
                }
                val activeStore = OlfactServices.scriptStore
                if (activeStore == null) {
                    Nav.toast("脚本模块未就绪，输入仍保留，请稍后重试")
                    return@setOnClickListener
                }
                val target = script ?: UserScript(
                    id = UUID.randomUUID().toString(),
                    name = "未命名脚本",
                    matches = listOf("*://*/*")
                )
                try {
                    activeStore.save(target.copy(code = code))
                } catch (failure: Exception) {
                    Nav.toast("保存失败：${failure.localizedMessage ?: "存储错误"}；输入仍保留")
                    editor.requestFocus()
                    return@setOnClickListener
                }
                AppLog.i("script", "保存脚本 ${target.name}")
                dialog.dismiss()
                Nav.toast("已保存")
                // @grant 只记录不限制：保存后把高风险声明提示给用户，并在日志里留痕（ScriptStore 已记）。
                val saved = activeStore.all().firstOrNull { it.id == target.id }
                val grantWarnings = saved?.grants?.let { ScriptPermissions.warnings(it) }.orEmpty()
                if (grantWarnings.isNotEmpty()) Nav.toast(grantWarnings.first())
                (OlfactServices.scripts as? ScriptSourceImpl)?.refreshDependencies()
                render()
            }
        }
        dialog.show()
        ImeInput.open(dialog, editor)
    }

    private fun showDeletedScriptUndo(script: UserScript, body: String) {
        val root = binding?.root ?: return
        com.google.android.material.snackbar.Snackbar
            .make(root, "已删除「${script.name}」", com.google.android.material.snackbar.Snackbar.LENGTH_LONG)
            .setAction("撤销") { restoreDeletedScript(script, body) }
            .show()
    }

    private fun restoreDeletedScript(script: UserScript, body: String) {
        val activeStore = OlfactServices.scriptStore
        if (activeStore == null) {
            showUndoRetry(script, body, "脚本模块未就绪，撤销未完成")
            return
        }
        try {
            activeStore.restore(script.copy(code = body))
            if (activeStore.all().none { it.id == script.id }) {
                showUndoRetry(script, body, "撤销未完成")
                return
            }
        } catch (failure: Exception) {
            showUndoRetry(script, body, "撤销失败：${failure.localizedMessage ?: "存储错误"}")
            return
        }
        render()
        Nav.toast("已恢复「${script.name}」")
    }

    private fun showUndoRetry(script: UserScript, body: String, message: String) {
        Nav.toast("$message；正文仍保留，可重试")
        val root = binding?.root ?: return
        com.google.android.material.snackbar.Snackbar
            .make(root, message, com.google.android.material.snackbar.Snackbar.LENGTH_LONG)
            .setAction("重试") { restoreDeletedScript(script, body) }
            .show()
    }

    private fun shareAll(scripts: List<UserScript>) {
        val store = OlfactServices.scriptStore ?: return
        val entries = ArrayList<ScriptBundle.Entry>(scripts.size)
        scripts.forEach { script ->
            val code = runCatching { store.code(script.id) }.getOrNull() ?: return@forEach
            entries.add(ScriptBundle.Entry(script, code))
        }
        shareText(ScriptBundle.export(entries), ScriptBundle.fileName())
    }

    private fun shareOne(script: UserScript, code: String) {
        if (code.isBlank()) {
            Nav.toast("脚本内容为空，无法导出")
            return
        }
        val fileName = script.name.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").ifBlank { "script" } + ".user.js"
        shareText(ScriptBundle.export(listOf(ScriptBundle.Entry(script, code))), fileName)
    }

    /** 写缓存目录再走 FileProvider 分享：不需要 SAF 权限，也不改动 manifest。 */
    private fun shareText(text: String, fileName: String) {
        val ctx = Nav.context() ?: return
        try {
            val dir = java.io.File(ctx.cacheDir, "exports").apply { mkdirs() }
            val file = java.io.File(dir, fileName)
            file.writeText(text, Charsets.UTF_8)
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/javascript"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            ctx.startActivity(Intent.createChooser(send, "导出脚本"))
        } catch (failure: Exception) {
            Nav.toast("导出失败：${failure.localizedMessage ?: "无法写文件"}")
        }
    }

    companion object {
        private const val DEFAULT_CODE = "// 匹配：*://*/*\n(function () {\n  console.log('hello from olfact userscript');\n})();"
    }

    override fun onDestroyView() {
        binding = null
        super.onDestroyView()
    }
}
