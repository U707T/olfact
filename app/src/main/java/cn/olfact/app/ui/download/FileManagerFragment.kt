package cn.olfact.app.ui.download

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.system.Os
import android.system.OsConstants
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.databinding.FragmentPageBinding
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.app.ui.common.cardBottomMargin
import cn.olfact.app.ui.common.note
import cn.olfact.app.ui.common.sectionTitle
import cn.olfact.app.ui.common.setting
import cn.olfact.app.ui.common.settingGroup
import cn.olfact.app.ui.common.toggle
import cn.olfact.download.DownloadKeys
import cn.olfact.download.DownloadPaths
import cn.olfact.download.util.Files
import cn.olfact.download.util.ZipExtract
import cn.olfact.core.uikit.SettingItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 内置文件管理（对照原版 P1-9 / `FileBrowserActivity`）。
 *
 * 为什么必须自己做：下载目录在 `Android/data/<pkg>/files/Download/olfact`，
 * Android 11+ 的系统文件管理器根本进不去；旧实现的「复制路径 / 尝试打开系统管理器」
 * 等于把用户踢出应用。这里给一个应用内浏览器：浏览子目录、打开、分享、删除、改名、复制路径。
 *
 * UI 复用 `fragment_page`（页头 + 滚动内容），行用 [SettingItem]，
 * 与设置子页同一套视觉，不额外引入布局/适配器。
 */
class FileManagerFragment : Fragment(R.layout.fragment_page) {

    private var binding: FragmentPageBinding? = null
    private lateinit var root: File
    private lateinit var current: File

    /**
     * 「自动转存公开目录」的 SAF 目录选择器（原版 17）。
     *
     * 必须在这里注册：设置页的 Row.Action 拿不到 ActivityResultLauncher，
     * 而文件管理页本来就是用户找文件的入口，把目录选择放这里最顺。
     */
    private val pickTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@registerForActivityResult
        // 选择器返回前 Fragment 可能已 detach（用户切页/返回）：用 context ?: return 兜底，
        // 不要在回调里直接 requireContext() 抛 IllegalStateException。
        val ctx = context ?: return@registerForActivityResult
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { ctx.contentResolver.takePersistableUriPermission(uri, flags) }
        AppSettings.set(DownloadKeys.TRANSFER_TREE_URI, uri.toString())
        AppSettings.set(DownloadKeys.TRANSFER_PUBLIC, true)
        Nav.toast("已选择转存目录：文件下载完成后会自动复制过去")
        render()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = FragmentPageBinding.bind(view)
        binding = b
        root = DownloadPaths.downloadsRoot(requireContext()).also { runCatching { it.mkdirs() } }
        current = savedDir(savedInstanceState) ?: initialDir() ?: root
        b.header.onBack = { goBack() }
        // 系统返回要和页头箭头一致：先回上一级目录，只有在下载根目录才退出页面。
        // 不能交给 Nav 兜底——兜底会直接 pop 整个文件管理页，用户在子目录里按返回就退出了。
        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    val top = Nav.current()
                    // 本页之上还有别的页面时只 pop 上层（本页回调可能比上层页面注册得早）。
                    if (top != null && top !== this@FileManagerFragment) {
                        Nav.pop()
                        return
                    }
                    if (current != root) {
                        goBack()
                    } else {
                        isEnabled = false
                        Nav.pop()
                    }
                }
            }
        )
        render()
    }

    /** 从下载详情/列表「打开所在目录」进来时直接定位到指定子目录。 */
    private fun initialDir(): File? {
        val path = arguments?.getString(ARG_DIR) ?: return null
        val file = File(path)
        return file.takeIf { it.isDirectory && isInsideRoot(it) }
    }

    private fun savedDir(state: Bundle?): File? {
        val path = state?.getString(ARG_DIR) ?: return null
        val file = File(path)
        return file.takeIf { it.isDirectory && isInsideRoot(it) }
    }

    private fun goBack() {
        val parent = current.parentFile
        if (current != root && parent != null && isInsideRoot(parent)) {
            current = parent
            render()
        } else {
            Nav.pop()
        }
    }

    private fun isInsideRoot(file: File): Boolean {
        return isDownloadDirectory(root, file)
    }

    private fun render() {
        val b = binding ?: return
        val ctx = requireContext()
        b.header.title = if (current == root) "文件管理" else "文件管理 / ${relativePath(current)}"
        b.content.removeAllViews()

        b.content.addView(sectionTitle("当前目录"))
        b.content.addView(settingGroup(
            // 「目录」只做展示：以前它和下一行做同一件事（复制路径），点一下还以为会进目录（UI 复核）。
            setting("目录", value = relativePath(current).ifBlank { "下载根目录" }, summary = current.absolutePath),
            setting("复制完整路径", value = "复制", summary = current.absolutePath) {
                copyText("目录路径", current.absolutePath)
            }
        ).also { cardBottomMargin(it) })

        if (current != root) {
            b.content.addView(settingGroup(
                setting("返回上一级", relativePath(current.parentFile ?: root)) {
                    goBack()
                }
            ).also { cardBottomMargin(it) })
        }

        val entries = runCatching { current.listFiles()?.toList() }.getOrNull().orEmpty()
            .filterNot { it.name.startsWith(".") }
            .mapNotNull { file -> runCatching { file to Os.lstat(file.path).st_mode }.getOrNull() }
            .filter { (_, mode) -> OsConstants.S_ISDIR(mode) || OsConstants.S_ISREG(mode) }
        val dirs = entries.filter { OsConstants.S_ISDIR(it.second) }.map { it.first }
            .sortedBy { it.name.lowercase(Locale.getDefault()) }
        val files = entries.filter { OsConstants.S_ISREG(it.second) }.map { it.first }
            .sortedByDescending { it.lastModified() }

        b.content.addView(sectionTitle(if (entries.isEmpty()) "文件（空）" else "文件（${entries.size}）"))
        if (entries.isEmpty()) {
            b.content.addView(note("这个目录还没有文件。下载完成的文件会出现在这里，也可以用「新增下载」添加新任务。"))
        } else {
            val group = cn.olfact.core.uikit.SettingGroup(ctx)
            dirs.forEach { dir ->
                val row = setting(
                    title = "📁 ${dir.name}",
                    value = runCatching { dir.listFiles()?.size ?: 0 }.getOrDefault(0).toString() + " 项",
                    // 与文件行一致：点按=进入目录，长按=操作菜单。
                    // ZIP 解压出来的目录只能在这里删（Android 11+ 系统文件管理器进不了私有下载目录）。
                    summary = "长按：复制路径 / 删除目录",
                    mode = cn.olfact.core.uikit.SettingItem.Mode.CHEVRON
                ) {
                    if (!isInsideRoot(dir)) {
                        Nav.toast("目录不可访问")
                        return@setting
                    }
                    current = dir
                    render()
                }
                row.setOnLongClickListener {
                    showDirActions(dir)
                    true
                }
                group.addRow(row)
            }
            files.forEach { file ->
                val row = setting(
                    title = file.name,
                    value = Files.humanSize(file.length()),
                    // 文件行不该长得像「进入子页」：点按=打开文件（文件管理器语义），
                    // 长按=操作菜单，复制路径/重命名/删除都在里面（UI 复核）。
                    summary = "${timeText(file.lastModified())} · 长按：分享 / 重命名 / 删除",
                    mode = cn.olfact.core.uikit.SettingItem.Mode.NONE
                ) { openFile(file) }
                row.setOnLongClickListener {
                    showFileActions(file)
                    true
                }
                group.addRow(row)
            }
            b.content.addView(group)
            cardBottomMargin(group)
        }

        b.content.addView(note(
            "下载目录位于应用专属外部存储，卸载应用会一起删除。需要长期保留请用「分享 / 复制到公开目录」。"
        ))

        // 下载设置里需要 SAF/系统交互的两项放在这里（其余项在「设置 - 下载相关」）。
        b.content.addView(sectionTitle("下载后处理"))
        val transferOn = runCatching { AppSettings.get(DownloadKeys.TRANSFER_PUBLIC) }.getOrDefault(false)
        val treeUri = runCatching { AppSettings.get(DownloadKeys.TRANSFER_TREE_URI) }.getOrDefault("")
        b.content.addView(settingGroup(
            toggle("自动转存公开目录", transferOn, "下载完成后把文件复制到系统「下载」或指定目录") { on ->
                AppSettings.set(DownloadKeys.TRANSFER_PUBLIC, on)
                if (on && treeUri.isBlank()) {
                    Nav.toast("还需要选择一个目标目录")
                }
                render()
            },
            setting(
                "转存目标目录",
                value = if (treeUri.isBlank()) "未选择" else "已选择",
                summary = if (treeUri.isBlank()) "默认系统「下载/olfact」；点击选择 SAF 目录" else treeUri
            ) {
                runCatching { pickTree.launch(null) }
                    .onFailure { Nav.toast("无法打开目录选择器：${it.message}") }
            },
            toggle(
                "安装包自动清理",
                runCatching { AppSettings.get(DownloadKeys.APK_CLEANUP) }.getOrDefault(false),
                "系统安装完成后自动删除下载的 apk"
            ) { on ->
                AppSettings.set(DownloadKeys.APK_CLEANUP, on)
                render()
            }
        ).also { cardBottomMargin(it) })
    }

    /** 文件操作菜单：打开 / 分享 / 重命名 / 删除 / 复制路径。 */
    private fun showFileActions(file: File) {
        val ctx = requireContext()
        val items = mutableListOf("打开", "分享", "重命名", "删除", "复制路径")
        // 「解压 ZIP」只对压缩包出现：其它文件显示这个动作只会误导。
        if (file.name.endsWith(".zip", ignoreCase = true)) items.add("解压 ZIP")
        Dialogs.choose(ctx, file.name, items, 0) { index ->
            when (items.getOrNull(index)) {
                "打开" -> openFile(file)
                "分享" -> shareFile(file)
                "重命名" -> renameFile(file)
                "解压 ZIP" -> unzipFile(file)
                "删除" -> Dialogs.confirm(
                    ctx,
                    "删除文件",
                    "将永久删除「${file.name}」，不可恢复。",
                    danger = true
                ) {
                    if (file.delete()) {
                        Nav.toast("已删除 ${file.name}")
                    } else {
                        Nav.toast("删除失败：文件可能正被占用")
                    }
                    render()
                }
                "复制路径" -> copyText("文件路径", file.absolutePath)
                else -> Unit
            }
        }
    }

    /**
     * 目录长按菜单：复制路径 / 删除目录。
     *
     * 目录行以前没有任何长按动作，ZIP 解压出来的目录就没法在应用内清理
     * （Android 11+ 系统文件管理器进不去 Android/data 下的私有下载目录）。
     * 删除是递归的，必须二次确认；失败时说明原因，不能静默。
     */
    private fun showDirActions(dir: File) {
        val ctx = requireContext()
        val items = listOf("复制路径", "删除目录")
        Dialogs.choose(ctx, dir.name, items, 0) { index ->
            when (items.getOrNull(index)) {
                "复制路径" -> copyText("目录路径", dir.absolutePath)
                "删除目录" -> Dialogs.confirm(
                    ctx,
                    "删除目录",
                    "将永久删除目录「${dir.name}」及其中所有文件，不可恢复。",
                    danger = true
                ) {
                    val base = root
                    val owner = viewLifecycleOwnerLiveData.value ?: return@confirm
                    Nav.toast("正在删除目录 ${dir.name}…")
                    owner.lifecycleScope.launch {
                        val deleted = withContext(Dispatchers.IO) {
                            runCatching { deleteDownloadDirectory(base, dir) }.getOrDefault(false)
                        }
                        if (!isInsideRoot(current)) current = base
                        Nav.toast(if (deleted) "已删除目录 ${dir.name}" else "目录未完全删除，请检查路径或文件权限")
                        render()
                    }
                }
            }
        }
    }

    /**
     * 解压 ZIP 到同目录下的 `<文件名>_unzip/`（重名自动加序号）。
     *
     * 解压在后台线程跑（大包要几秒，不能卡主线程），防护全部在 [ZipExtract] 里：
     * Zip Slip、单文件/总量/条目数上限，失败会清半成品并给出中文原因。
     */
    private fun unzipFile(file: File) {
        val ctx = requireContext()
        val target = uniqueUnzipDir(file)
        Dialogs.confirm(
            ctx,
            "解压 ZIP",
            "将「${file.name}」解压到 ${target.name}/ ？\n单个文件上限 512MB、解压总量 2GB、最多 5000 个条目。",
            positiveLabel = "解压"
        ) {
            Nav.toast("正在解压 ${file.name}…")
            Thread {
                val outcome = runCatching { ZipExtract.extract(file, target) }
                Handler(Looper.getMainLooper()).post {
                    if (binding == null) return@post
                    outcome.fold(
                        onSuccess = { result ->
                            Nav.toast(
                                "已解压 ${result.files} 个文件（${Files.humanSize(result.totalBytes)}）"
                            )
                            current = result.destination
                            render()
                        },
                        onFailure = { error ->
                            Nav.toast("解压失败：${error.message ?: "未知错误"}")
                        }
                    )
                }
            }.apply {
                name = "olfact-unzip"
                isDaemon = true
            }.start()
        }
    }

    /** 解压目标目录：`<压缩包名>_unzip`，已存在就追加 (1)、(2)… */
    private fun uniqueUnzipDir(file: File): File {
        val parent = file.parentFile ?: root
        val base = file.nameWithoutExtension + "_unzip"
        var candidate = File(parent, base)
        var index = 1
        while (candidate.exists()) {
            candidate = File(parent, "$base($index)")
            index++
        }
        return candidate
    }

    private fun openFile(file: File) {
        val uri = shareUri(file) ?: return
        val mime = mimeOf(file.name)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(intent) }
            .onFailure { Nav.toast("没有能打开该文件的应用") }
    }

    private fun shareFile(file: File) {
        val uri = shareUri(file) ?: return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeOf(file.name)
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(Intent.createChooser(intent, "分享文件")) }
            .onFailure { Nav.toast("没有可分享的应用") }
    }

    /** FileProvider 只暴露 `Download/` 与 cache；拿不到 uri 时给出可操作提示。 */
    private fun shareUri(file: File): Uri? {
        val ctx = requireContext()
        return runCatching {
            FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        }.getOrElse {
            Nav.toast("无法分享该文件：${it.message ?: "路径不在可共享范围内"}")
            null
        }
    }

    private fun renameFile(file: File) {
        val ctx = requireContext()
        Dialogs.input(ctx, "重命名", file.name, hint = "新的文件名") { raw ->
            val name = Files.sanitizeFileName(raw, file.name)
            if (name.isBlank()) {
                Nav.toast("文件名不能为空")
                return@input
            }
            if (name == file.name) return@input
            val target = File(file.parentFile, name)
            if (target.exists()) {
                Nav.toast("同名文件已存在")
                return@input
            }
            if (file.renameTo(target)) {
                Nav.toast("已重命名为 $name")
                render()
            } else {
                Nav.toast("重命名失败：文件可能正被占用")
            }
        }
    }

    private fun copyText(label: String, text: String) {
        val ctx = requireContext()
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Nav.toast("已复制$label")
    }

    private fun relativePath(file: File): String {
        val base = runCatching { root.canonicalPath }.getOrDefault(root.absolutePath)
        val path = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        return path.removePrefix(base).removePrefix(File.separator)
    }

    private fun timeText(time: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(time))

    private fun mimeOf(name: String): String =
        android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase(Locale.getDefault()))
            ?: "*/*"

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::current.isInitialized) outState.putString(ARG_DIR, current.absolutePath)
    }

    override fun onDestroyView() {
        binding = null
        super.onDestroyView()
    }

    companion object {
        private const val ARG_DIR = "dir"

        // Android 7 也支持 lstat；逐级检查，不能只比较解析链接后的最终路径。
        private fun isDownloadDirectory(base: File, dir: File): Boolean = runCatching {
            if (!dir.startsWith(base) || !OsConstants.S_ISDIR(Os.lstat(base.path).st_mode)) return false
            var node = base
            for (name in dir.toRelativeString(base).split(File.separatorChar)) {
                if (name.isEmpty()) continue
                if (name == "." || name == "..") return false
                node = File(node, name)
                if (!OsConstants.S_ISDIR(Os.lstat(node.path).st_mode)) return false
            }
            node == dir
        }.getOrDefault(false)

        private fun deleteDownloadDirectory(base: File, dir: File): Boolean {
            if (dir == base || !isDownloadDirectory(base, dir)) return false
            // 显式栈后序删除；链接只删除链接本身，不列出其目标的内容。
            val stack = ArrayDeque<Pair<File, Boolean>>()
            stack.addLast(dir to false)
            while (stack.isNotEmpty()) {
                val (file, visited) = stack.removeLast()
                if (!visited && OsConstants.S_ISDIR(Os.lstat(file.path).st_mode)) {
                    val children = file.listFiles() ?: return false
                    stack.addLast(file to true)
                    children.forEach { stack.addLast(it to false) }
                } else if (!file.delete()) return false
            }
            return true
        }

        /** @param dirPath 可选：直接打开的绝对路径（必须在下载根目录内，否则退回根目录） */
        fun newInstance(dirPath: String? = null) = FileManagerFragment().apply {
            if (!dirPath.isNullOrBlank()) {
                arguments = Bundle().apply { putString(ARG_DIR, dirPath) }
            }
        }
    }
}
