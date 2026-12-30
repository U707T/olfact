package cn.olfact.app.ui.settings.pages

import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.CoroutineStart
import androidx.lifecycle.lifecycleScope
import cn.olfact.app.R
import cn.olfact.app.data.AppBackup
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.app.data.WebDavSecret
import cn.olfact.app.databinding.FragmentPageBinding
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.app.ui.common.cardBottomMargin
import cn.olfact.app.ui.common.note
import cn.olfact.app.ui.common.sectionTitle
import cn.olfact.app.ui.common.setting
import cn.olfact.app.ui.common.settingGroup
import cn.olfact.app.ui.tools.WebDavHelpFragment
import cn.olfact.core.backup.MergeReport
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 数据备份：B4 的 zip + JSON 流水线（本地 / WebDAV / 定时）。
 *
 * 恢复走「整包校验 → 逐段合并」，校验失败不会动现有数据；WebDAV 密码用 Keystore 加密后落盘。
 */
class BackupFragment : Fragment(R.layout.fragment_page) {

    private var binding: FragmentPageBinding? = null
    private var busy = false
    private var pickingDocument = false
    private var operationGeneration = 0L

    // SAF 仅用系统授予的本次文档 URI 权限；导出任务本身在应用级 scope 执行，不随视图取消。
    private val exportDocument = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        pickingDocument = false
        if (uri != null) {
            startExport(requireContext().applicationContext, uri)
        } else {
            render()
        }
    }
    private val importDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        pickingDocument = false
        render()
        if (uri != null && isAdded) {
            val app = requireContext().applicationContext
            Dialogs.confirm(requireContext(), "从 ZIP 恢复", "将先校验备份，再合并进当前数据（设置会被覆盖），继续？") {
                restore {
                    app.contentResolver.openInputStream(uri)
                        ?: throw java.io.IOException("无法读取所选 ZIP，请重新选择文件")
                }
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding = FragmentPageBinding.bind(view)
        binding!!.header.title = "数据备份"
        binding!!.header.onBack = { Nav.pop() }
        // BackendInstall 里的首次安装失败会被吞成日志；页面自己再兜底重试一次并显示降级原因。
        AppBackup.ensureInstalled(requireContext().applicationContext)
        render()
    }

    private fun render() {
        val b = binding ?: return
        val ctx = requireContext()
        b.content.removeAllViews()

        val local = AppBackup.localFiles()
        val normalLocal = local.filterNot { AppBackup.isPreRestoreSnapshot(it) }
        val state = AppBackup.state()
        val restoring = AppBackup.isRestoring()
        val gateBusy = AppBackup.isBusy()
        AppBackup.degradedReason()?.let { reason ->
            b.content.addView(note("备份降级：$reason"))
        }
        if (restoring) {
            b.content.addView(note("正在恢复：任务在后台进行，离开本页也不会中断；结果会以提示告知。"))
        } else if (gateBusy) {
            b.content.addView(note("正在备份/恢复：任务在后台进行，离开本页也不会中断；稍候再试。"))
        }

        b.content.addView(sectionTitle("本地"))
        b.content.addView(settingGroup(
            setting(
                "立即备份",
                value = if (busy || gateBusy) "进行中…" else null,
                summary = "按当前本地 / WebDAV 目标备份"
            ) {
                runBackup()
            },
            setting("导出本地 ZIP", summary = "另存到系统文件；不受 WebDAV 配置影响") {
                launchDocumentPicker(export = true)
            },
            setting("选择 ZIP 恢复", summary = "从系统文件中选择备份") {
                launchDocumentPicker(export = false)
            },
            setting(
                "选择本地备份恢复",
                normalLocal.firstOrNull()?.let { "最近：${localLabel(it)} · 共 ${normalLocal.size} 份" } ?: "没有可用备份"
            ) {
                if (busy || pickingDocument) {
                    Nav.toast("正在备份/恢复中，请稍候")
                    return@setting
                }
                if (busyGate()) return@setting
                if (local.isEmpty()) return@setting Nav.toast("还没有本地备份")
                Dialogs.choose(ctx, "选择本地备份", local.map { localLabel(it) }, 0) { index ->
                    previewAndRestore(local[index])
                }
            },
            setting(
                "上次结果",
                state?.let {
                    // 自动备份被暂停时，原因比上一次「成功」更重要：先显示暂停原因。
                    if (AppSettings.get(K.BACKUP_AUTO) == "off" && !it.lastError.isNullOrBlank()) {
                        "自动备份已暂停：${it.lastError}"
                    } else if (it.lastSuccess) {
                        "成功 · ${it.lastBytes / 1024} KB"
                    } else {
                        it.lastError ?: "失败"
                    }
                } ?: "还没有备份过"
            ),
            setting(
                "上次备份时间",
                state?.lastRunAt?.takeIf { it > 0 }
                    ?.let { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(it)) }
                    ?: "还没有备份过"
            )
        ).also { cardBottomMargin(it) })

        if (cn.olfact.app.data.PendingReload.isPending(ctx)) {
            b.content.addView(settingGroup(
                setting("重新载入应用", summary = "让恢复的设置与数据生效") { restartApp() }
            ).also { cardBottomMargin(it) })
        }

        b.content.addView(sectionTitle("WebDAV"))
        b.content.addView(settingGroup(
            setting("服务器", AppSettings.get(K.BACKUP_WEBDAV_URL).ifBlank { "未配置" }) {
                // 输错时就地标红、不关弹窗，避免输入内容整段丢失。
                Dialogs.inputValidated(
                    context = ctx,
                    title = "WebDAV 地址",
                    initial = AppSettings.get(K.BACKUP_WEBDAV_URL),
                    hint = "https://dav.example.com/remote.php/dav/files/me",
                    validate = { input ->
                        val url = input.trim()
                        val parsed = runCatching { java.net.URI(url) }.getOrNull()
                        if (url.isNotEmpty() && (parsed?.scheme?.lowercase() !in setOf("http", "https") ||
                                parsed?.host == null || parsed.userInfo != null || parsed.fragment != null)) {
                            "请输入有效的 HTTP(S) WebDAV 地址，不要在地址中填写账号密码"
                        } else null
                    }
                ) { value ->
                    runOperation {
                        val before = AppSettings.get(K.BACKUP_AUTO)
                        AppBackup.setRemoteTarget(K.BACKUP_WEBDAV_URL, value.trim())
                        // 改地址可能让自动备份因缺密码被暂停：明确提示，别让用户以为还在跑。
                        if (before != "off" && AppSettings.get(K.BACKUP_AUTO) == "off") {
                            Nav.toast(AppBackup.pauseReason())
                        }
                    }
                }
            },
            setting("账号", AppSettings.get(K.BACKUP_WEBDAV_USER).ifBlank { "留空使用匿名访问" }) {
                Dialogs.input(ctx, "账号", AppSettings.get(K.BACKUP_WEBDAV_USER)) {
                    runOperation {
                        val before = AppSettings.get(K.BACKUP_AUTO)
                        AppBackup.setRemoteTarget(K.BACKUP_WEBDAV_USER, it.trim())
                        if (before != "off" && AppSettings.get(K.BACKUP_AUTO) == "off") {
                            Nav.toast(AppBackup.pauseReason())
                        }
                    }
                }
            },
            setting("密码", WebDavSecret.masked()) {
                Dialogs.input(ctx, "密码（Keystore 加密保存）", hint = "留空可清除密码", password = true) { plain ->
                    val appContext = requireContext().applicationContext
                    runOperation {
                        val before = AppSettings.get(K.BACKUP_AUTO)
                        WebDavSecret.write(plain)
                        // 清空密码后立即停排：否则定时任务会持续静默失败（APP-P1-03）。
                        AppBackup.syncSchedule(appContext)
                        if (before != "off" && AppSettings.get(K.BACKUP_AUTO) == "off") {
                            Nav.toast(AppBackup.pauseReason())
                        }
                    }
                }
            },
            // 备份文件标识：多台设备/多个用途共用同一 WebDAV 目录时靠它区分（见 docs/refs/12「备份文件标识」）。
            setting("备份文件标识", identLabel()) {
                Dialogs.inputValidated(
                    ctx,
                    "备份文件标识",
                    initial = AppSettings.get(K.BACKUP_IDENT),
                    hint = "如 phone / pad，留空则不带标识",
                    validate = { input ->
                        val text = input.trim()
                        when {
                            text.isEmpty() -> null
                            text.length > 24 -> "标识最多 24 个字符"
                            !text.all { it.isLetterOrDigit() || it == '-' || it == '_' } ->
                                "只能使用字母、数字、横线与下划线"
                            else -> null
                        }
                    }
                ) { value ->
                    AppSettings.set(K.BACKUP_IDENT, value.trim())
                    Nav.toast(if (value.isBlank()) "已清除备份文件标识" else "下一次备份将使用标识：${value.trim()}")
                    render()
                }
            },
            setting("测试连接") {
                startRemoteTest()
            },
            setting("从 WebDAV 恢复最近备份") {
                startRemoteRestore()
            },
            setting("使用说明", summary = "账号 / 间隔 / 标识 / 恢复 / 失败排查") {
                Nav.push(WebDavHelpFragment.newInstance())
            }
        ).also { cardBottomMargin(it) })

        b.content.addView(sectionTitle("定时"))
        b.content.addView(settingGroup(
            setting("自动备份", when (AppSettings.get(K.BACKUP_AUTO)) {
                "twelve" -> "每 12 小时"
                "daily" -> "每天"
                "weekly" -> "每周"
                else -> "关闭"
            }) {
                // 原版 WebDAV 的间隔档位是「12 小时」（docs/refs/12）；本应用额外保留每天/每周与关闭。
                // 12 小时档直接复用已有的 BackupInterval.H12，不新增 Worker。
                val options = listOf("关闭", "每 12 小时", "每天", "每周")
                val values = listOf("off", "twelve", "daily", "weekly")
                val current = options.indexOf(
                    when (AppSettings.get(K.BACKUP_AUTO)) {
                        "twelve" -> "每 12 小时"
                        "daily" -> "每天"
                        "weekly" -> "每周"
                        else -> "关闭"
                    }
                ).coerceAtLeast(0)
                Dialogs.choose(ctx, "自动备份", options, current) { idx ->
                    AppBackup.setAutoInterval(requireContext(), values[idx])
                    if (values[idx] != "off" && AppSettings.get(K.BACKUP_AUTO) == "off") {
                        Nav.toast(AppBackup.pauseReason())
                    }
                    render()
                }
            }
        ).also { cardBottomMargin(it) })

        b.content.addView(note(
            "备份包是 zip + JSON：manifest（版本 + SHA256）+ 设置 / 书签 / 历史 / 收藏 / 脚本 / 订阅 / 白名单 /\n" +
                "首页快捷方式 / 手动网址过滤 / 元素隐藏规则 / 网站配置。\n" +
                "不包含 Cookie、页面缓存、AI API 密钥与 WebDAV 密码；换设备需重新配置凭据。恢复用「只增不减」合并，冲突按时间取新。"
        ))
    }

    private fun launchDocumentPicker(export: Boolean) {
        if (pickingDocument) return
        if (busy) {
            Nav.toast("正在备份/恢复中，请稍候")
            return
        }
        if (busyGate()) return
        pickingDocument = true
        try {
            if (export) exportDocument.launch(cn.olfact.core.backup.BackupPipeline.fileName(System.currentTimeMillis()))
            else importDocument.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
        } catch (e: Exception) {
            pickingDocument = false
            Nav.toast("无法打开系统文件选择器：${e.message ?: "请稍后重试"}")
        }
    }

    /**
     * 备份/导出/测试连接都是应用级后台任务（见 AppBackup.*InBackground）：用户点完就离开
     * 设置页不会再被静默取消；页面不在时用 Application Toast 交付结果（审计 🟡-6）。
     */
    private fun startExport(app: android.content.Context, uri: android.net.Uri) {
        if (busy || pickingDocument) {
            Nav.toast("正在备份/恢复中，请稍候")
            return
        }
        if (busyGate()) return
        busy = true
        render()
        val job = AppBackup.exportLocalInBackground(app, uri) { error ->
            finishDetached(
                app,
                if (error == null) "ZIP 已导出，请妥善保存"
                else "导出失败：${error.message ?: "请稍后重试"}"
            )
        }
        if (job == null) {
            busy = false
            Nav.toast("正在备份/恢复中，请稍候")
            render()
        }
    }

    private fun startRemoteTest() {
        if (busy) {
            Nav.toast("正在备份/恢复中，请稍候")
            return
        }
        if (busyGate()) return
        val app = requireContext().applicationContext
        busy = true
        render()
        Nav.toast("正在测试 WebDAV 连接…")
        val job = AppBackup.testRemoteInBackground { ok, error ->
            finishDetached(
                app,
                when {
                    error != null -> "连接失败：${error.message ?: "请稍后重试"}"
                    ok == true -> "WebDAV 连接成功"
                    else -> "连接失败，请检查地址、账号或密码"
                }
            )
        }
        if (job == null) {
            busy = false
            Nav.toast("正在备份/恢复中，请稍候")
            render()
        }
    }

    private fun startRemoteRestore() {
        if (busy) {
            Nav.toast("正在备份/恢复中，请稍候")
            return
        }
        if (busyGate()) return
        val app = requireContext().applicationContext
        busy = true
        render()
        val job = AppBackup.latestRemoteInBackground { entry, error ->
            busy = false
            if (!isAdded || binding == null) {
                val message = when {
                    error != null -> "读取 WebDAV 备份失败：${error.message ?: "请稍后重试"}"
                    entry == null -> remoteEmptyHint()
                    else -> "WebDAV 有可用备份：${entry.name}，回到备份页可继续恢复"
                }
                android.widget.Toast.makeText(app, message, android.widget.Toast.LENGTH_LONG).show()
                return@latestRemoteInBackground
            }
            render()
            when {
                error != null -> Nav.toast("读取 WebDAV 备份失败：${error.message ?: "请稍后重试"}")
                entry == null -> Nav.toast(remoteEmptyHint())
                else -> Dialogs.confirm(
                    requireContext(),
                    "恢复 WebDAV 备份",
                    "${entry.name}\n将合并进当前数据（设置会被覆盖），继续？"
                ) {
                    restore { AppBackup.openRemote(entry) }
                }
            }
        }
        if (job == null) {
            busy = false
            Nav.toast("正在备份/恢复中，请稍候")
            render()
        }
    }

    /**
     * 「没有可用备份」时给出可操作的原因：远端只认当前「备份文件标识」，
     * 换设备/改过标识会找不到旧设备的备份，用户不知道要先把标识填成一致。
     */
    private fun remoteEmptyHint(): String {
        val ident = AppSettings.get(K.BACKUP_IDENT).trim()
        return if (ident.isBlank()) {
            "WebDAV 没有可用备份（当前未设置「备份文件标识」；若另一台设备设过标识，请先填相同标识）"
        } else {
            "WebDAV 没有可用备份（当前只查找标识「$ident」的备份；请确认与上传设备一致）"
        }
    }

    private fun previewAndRestore(file: java.io.File) {
        if (busy) {
            Nav.toast("正在备份/恢复中，请稍候")
            return
        }
        if (busyGate()) return
        val app = requireContext().applicationContext
        busy = true
        render()
        val job = AppBackup.previewInBackground(file) { data, error ->
            busy = false
            val summary = data?.let {
                "书签 ${it.bookmarks.size} / 历史 ${it.history.size} / 收藏 ${it.favorites.size} / 脚本 ${it.scripts.size}\n" +
                    "快捷方式 ${it.homeShortcuts.size} / 手动过滤 ${it.manualFilters.size} / " +
                    "元素隐藏 ${it.cosmeticRules.sumOf { rule -> rule.selectors.size }} / 网站配置 ${it.siteConfigs.size} 项 / " +
                    "GM 值 ${it.gmValues.size} 组"
            }
            if (error != null || summary == null) {
                finishDetached(app, "无法读取备份内容，请选择其他 ZIP")
                return@previewInBackground
            }
            if (!isAdded || binding == null) {
                finishDetached(app, "备份可读：$summary；回到备份页可继续恢复")
                return@previewInBackground
            }
            render()
            Dialogs.confirm(requireContext(), "恢复备份", "$summary\n将合并进当前数据（设置会被覆盖），继续？") {
                restore(file)
            }
        }
        if (job == null) {
            busy = false
            Nav.toast("正在备份/恢复中，请稍候")
            render()
        }
    }

    private fun runBackup() {
        if (busy) {
            Nav.toast("正在备份/恢复中，请稍候")
            return
        }
        if (busyGate()) {
            return
        }
        val app = requireContext().applicationContext
        val hasWebDav = AppSettings.get(K.BACKUP_WEBDAV_URL).isNotBlank()
        Nav.toast(if (hasWebDav) "正在备份到 WebDAV…" else "正在备份…")
        busy = true
        render()
        val job = AppBackup.backupInBackground("manual") { result, error ->
            val message = when {
                error != null -> "备份失败：${error.message ?: "请稍后重试"}"
                result == null -> "备份失败：未知错误"
                result.success -> "备份完成 · ${result.bytes / 1024} KB"
                else -> "备份失败：${result.error ?: "未知错误"}"
            }
            finishDetached(app, message)
        }
        if (job == null) {
            busy = false
            Nav.toast("正在备份/恢复中，请稍候")
            render()
        }
    }

    /** 共享互斥门被占用时统一提示；返回 true 表示已提示，调用方直接返回即可。 */
    private fun busyGate(): Boolean {
        if (!AppBackup.isBusy()) return false
        Nav.toast("正在备份/恢复中，请稍候")
        return true
    }

    /** 应用级操作完成：页面在就刷新并 Toast，页面已离开用 Application Toast 交付答案。 */
    private fun finishDetached(app: android.content.Context, message: String) {
        busy = false
        if (isAdded && binding != null) {
            Nav.toast(message)
            render()
        } else {
            android.widget.Toast.makeText(app, message, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private fun localLabel(file: java.io.File): String {
        val time = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(file.lastModified()))
        return if (AppBackup.isPreRestoreSnapshot(file)) "恢复前快照 · $time" else "备份 · $time"
    }

    /**
     * v5 新增四段的恢复明细（只在真的有变化时追加）：用户能直接看到
     * 「快捷方式 +2，手动过滤 +3」这类结果，而不是一个笼统的总数。
     */
    private fun restoreDetail(merged: List<MergeReport>): String? {
        val labels = listOf(
            "homeShortcuts" to "快捷方式",
            "manualFilters" to "手动过滤",
            "cosmeticRules" to "元素隐藏",
            "siteConfigs" to "网站配置",
            "gmValues" to "GM 值"
        )
        val parts = labels.mapNotNull { (section, label) ->
            val report = merged.firstOrNull { it.section == section } ?: return@mapNotNull null
            if (report.changed == 0) return@mapNotNull null
            buildString {
                append(label).append(' ')
                if (report.added > 0) append('+').append(report.added)
                if (report.updated > 0) {
                    if (report.added > 0) append('/')
                    append('~').append(report.updated)
                }
            }
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString("，")
    }

    /** 「备份文件标识」行右值：未设置时明确写「未设置」，不要显示空串让用户以为坏了。 */
    private fun identLabel(): String =
        AppSettings.get(K.BACKUP_IDENT).trim().ifEmpty { "未设置" }

    private fun restore(file: java.io.File) = restore(sourceFile = file) { file.inputStream() }

    /**
     * 恢复改成应用级后台任务：不再挂在 `viewLifecycleOwner.lifecycleScope` 上，
     * 页面销毁不取消、也不会静默丢结果；结果回主线程后按"页面在不在"用 Toast 呈现。
     */
    private fun restore(sourceFile: java.io.File? = null, open: suspend () -> java.io.InputStream) {
        val app = requireContext().applicationContext
        if (busy || pickingDocument) {
            Nav.toast("正在备份/恢复中，请稍候")
            return
        }
        if (busyGate()) {
            return
        }
        busy = true
        render()
        val job = AppBackup.restoreInBackground(open, sourceFile = sourceFile) { result, error ->
            busy = false
            val message = when {
                error != null -> "恢复失败：${error.message ?: "请稍后重试"}"
                result == null -> "恢复失败：未知错误"
                result.error != null -> "恢复失败：${result.error}"
                else -> buildString {
                    append("已恢复 ${result.changed} 项")
                    restoreDetail(result.merged)?.let { append(" · $it") }
                    // APP-P1-03：密码不随备份迁移，自动备份已被暂停，必须明确告诉用户。
                    if (result.merged.any { it.section == "backup" }) {
                        append(" · ${AppBackup.pauseReason()}")
                    }
                    result.preRestoreBackup?.let { append(" · 恢复前快照：$it") }
                }
            }
            val success = error == null && result?.error == null
            // 不依赖本页/本 Fragment 还活着：离开备份页、重建 Fragment 或返回后仍能看到入口。
            if (success) cn.olfact.app.data.PendingReload.mark(app)
            if (isAdded && binding != null) {
                Nav.toast(message)
                render()
            } else {
                // 页面已离开：用 Application context 的 Toast 保证用户仍能拿到结论。
                val detachedMessage =
                    if (success) "$message；回到「数据备份」页可重新载入应用" else message
                android.widget.Toast.makeText(app, detachedMessage, android.widget.Toast.LENGTH_LONG).show()
            }
        }
        if (job == null) {
            busy = false
            Nav.toast("正在备份/恢复中，请稍候")
            render()
        }
    }

    private fun runOperation(action: suspend () -> Unit) {
        val owner = viewLifecycleOwnerLiveData.value ?: return
        if (busy || pickingDocument) return
        val generation = ++operationGeneration
        busy = true
        render()
        owner.lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                action()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Nav.toast("操作失败：${e.message ?: "请稍后重试"}")
            } finally {
                if (generation == operationGeneration) {
                    busy = false
                    if (isAdded && binding != null) render()
                }
            }
        }
    }

    private fun restartApp() {
        cn.olfact.app.data.PendingReload.clear(requireContext())
        // 恢复只写入了设置，AppCompat 的夜间模式仍在内存里；同步后再重建，界面才会真正用上恢复值。
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
            when (AppSettings.get(K.NIGHT_MODE)) {
                1 -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
                2 -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
                else -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
        requireActivity().recreate()
    }

    override fun onDestroyView() {
        ++operationGeneration
        busy = false
        binding = null
        super.onDestroyView()
    }
}
