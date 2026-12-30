package cn.olfact.app.ui.download

import android.os.Bundle
import android.view.View
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import cn.olfact.app.R
import cn.olfact.app.databinding.FragmentDownloadDetailBinding
import cn.olfact.app.nav.Nav
import cn.olfact.core.api.DownloadState
import cn.olfact.core.api.DownloadTask
import cn.olfact.core.api.OlfactServices
import kotlinx.coroutines.launch

/**
 * 下载详情：文件信息 + 两个动作（暂停/继续/打开、删除）。
 *
 * 详情页停在最前面时也要能看到进度变化，所以订阅下载中心的 changes，
 * 不再只在 onViewCreated 读一次快照。
 */
class DownloadDetailFragment : Fragment(R.layout.fragment_download_detail) {

    private var binding: FragmentDownloadDetailBinding? = null
    private var taskId: String = ""
    private var latest: DownloadTask? = null

    /** 从「下载完成」通知的「打开」动作进来：文件就绪后自动打开一次。 */
    private var autoOpen = false

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = FragmentDownloadDetailBinding.bind(view)
        binding = b
        b.title.text = "下载详情"
        b.back.setOnClickListener { Nav.pop() }
        taskId = requireArguments().getString(ARG_ID).orEmpty()
        autoOpen = requireArguments().getBoolean(ARG_OPEN, false)

        b.actionPrimary.setOnClickListener { onPrimary() }
        b.actionDelete.setOnClickListener { confirmDelete() }
        b.url.setOnClickListener { latest?.let { copyText("下载地址", it.url) } }
        b.path.setOnClickListener { latest?.let { copyText("文件路径", it.savePath) } }
        // 详情页也要能直达文件：长按路径进文件管理（分享/删除/改名），长按文件名分享。
        b.path.setOnLongClickListener {
            val path = latest?.savePath.orEmpty()
            if (path.isBlank()) {
                Nav.toast("文件还没有保存")
            } else {
                val dir = runCatching {
                    cn.olfact.download.DownloadPaths.resolveExisting(requireContext(), path)?.parentFile
                }.getOrNull()
                Nav.push(FileManagerFragment.newInstance(dir?.absolutePath))
            }
            true
        }
        b.name.setOnLongClickListener {
            latest?.takeIf { it.state == DownloadState.DONE }?.let { shareFile(it) }
            true
        }
        b.errorDetail.setOnClickListener {
            latest?.error?.takeIf { it.isNotBlank() }?.let { copyText("错误", it) }
        }

        bind()
        OlfactServices.downloads?.changes?.let { flow ->
            viewLifecycleOwner.lifecycleScope.launch {
                // 队列侧已节流；不使用 sample()，否则最后一条「已完成」可能被丢掉。
                flow.collect { bind() }
            }
        }
    }

    private fun bind() {
        val b = binding ?: return
        val task = OlfactServices.downloads?.tasks()?.firstOrNull { it.id == taskId }
        latest = task
        if (task == null) {
            b.name.text = "任务已删除"
            b.state.text = ""
            b.actionPrimary.text = "返回"
            b.progress.progress = 0
            b.size.text = ""
            b.url.text = ""
            b.path.text = ""
            b.errorDetail.visibility = View.GONE
            b.errorDetail.text = null
            return
        }
        b.name.text = task.name
        // 文件被文件管理删掉/改名后，记录仍是「已完成」：本地路径不存在时直接说出来，
        // 否则用户点「打开文件」只看到一句失败提示，不知道文件其实已经没了（审计 2026-12-22 P3）。
        val fileMissing = localFileMissing(task)
        b.state.text = if (fileMissing) "文件已被移动或删除" else stateText(task)
        b.state.setTextColor(
            ContextCompat.getColor(
                requireContext(),
                if (task.state == DownloadState.FAILED) R.color.media_text_secondary else R.color.media_accent
            )
        )
        b.actionPrimary.text = when (task.state) {
            DownloadState.RUNNING -> "暂停"
            DownloadState.PAUSED, DownloadState.FAILED -> "继续"
            DownloadState.DONE -> if (fileMissing) "文件不存在" else "打开文件"
            else -> "等待调度"
        }
        b.progress.progress = task.progress
        // HLS 拿不到总字节数：显示「已下载 · 12/28 片」；完全未知时明确写「总大小未知」，
        // 不再拼出「12.34MB / 0B」这种像算错的组合（UI 复核）。
        // 进度条只有 3dp 粗，右侧补一个百分比：扫一眼就知道到哪了（UI 复核）。
        val percent = if (task.state == DownloadState.DONE) 100 else task.progress
        b.size.text = when {
            task.totalBytes > 0 ->
                "$percent% · ${DownloadFormat.size(task.doneBytes)} / ${DownloadFormat.size(task.totalBytes)}"
            task.segmentsTotal > 0 ->
                "$percent% · ${DownloadFormat.size(task.doneBytes)} · ${task.segmentsDone}/${task.segmentsTotal} 片"
            else -> "${DownloadFormat.size(task.doneBytes)}（总大小未知）"
        }
        b.url.text = task.url
        b.path.text = task.savePath.ifBlank { "默认下载目录" }
        val error = task.error?.takeIf { it.isNotBlank() }
        if (task.state == DownloadState.FAILED && error != null) {
            b.errorDetail.visibility = View.VISIBLE
            b.errorDetail.text = "失败原因：$error\n（点击复制完整错误）"
        } else if (task.state == DownloadState.DONE && error != null) {
            // 完成但带有降级信息：remux 失败回退 TS、分片未合并、广告过滤条数等。
            // 这些不是失败，但用户需要知道文件与预期不同，不能只在 FAILED 时展示。
            b.errorDetail.visibility = View.VISIBLE
            b.errorDetail.text = "完成提示：$error\n（点击复制完整信息）"
        } else {
            b.errorDetail.visibility = View.GONE
            b.errorDetail.text = null
        }
        // 通知「打开」：只在文件确实就绪时自动打开一次，避免把用户弹到空路径上。
        if (autoOpen && task.state == DownloadState.DONE && task.savePath.isNotBlank()) {
            autoOpen = false
            openFile(task.savePath)
        }
    }

    private fun onPrimary() {
        val center = OlfactServices.downloads
        val task = latest
        if (center == null || task == null) {
            Nav.pop()
            return
        }
        when (task.state) {
            DownloadState.RUNNING -> {
                center.pause(task.id)
                Nav.toast("已暂停")
                Nav.pop()
            }
            DownloadState.PAUSED, DownloadState.FAILED -> {
                center.resume(task.id)
                Nav.toast("继续下载")
                Nav.pop()
            }
            DownloadState.DONE -> openFile(task.savePath)
            else -> {
                Nav.toast("等待调度")
                Nav.pop()
            }
        }
    }

    /** 本地文件是否已经不在（`content://` 交给系统解析，不做猜测）。 */
    private fun localFileMissing(task: DownloadTask): Boolean {
        if (task.state != DownloadState.DONE) return false
        val path = task.savePath
        if (path.isBlank() || path.startsWith("content://", ignoreCase = true)) return false
        // 系统下载器记录的是相对路径（如 olfact/x.mp4），直接 File(path).exists() 必然为 false，
        // 曾把好文件误判成「已被移动或删除」。统一走 DownloadPaths 的同一套解析口径。
        val file = runCatching {
            cn.olfact.download.DownloadPaths.resolveExisting(requireContext(), path)
        }.getOrNull()
        return file == null || !file.isFile
    }

    private fun confirmDelete() {
        val center = OlfactServices.downloads ?: return
        val task = latest ?: return
        cn.olfact.app.ui.common.Dialogs.confirm(
            requireContext(),
            "删除下载",
            "将删除任务记录和已下载的文件，不可恢复。继续？",
            danger = true
        ) {
            center.remove(task.id, true)
            Nav.toast("已删除")
            Nav.pop()
        }
    }

    private fun copyText(label: String, text: String) {
        if (text.isBlank()) {
            Nav.toast("没有可复制的$label")
            return
        }
        val cm = requireContext().getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
        Nav.toast("已复制$label")
    }

    /** 分享已下载的文件（长按文件名）：FileProvider 只暴露 Download/。 */
    private fun shareFile(task: DownloadTask) {
        val ctx = requireContext()
        val file = runCatching {
            cn.olfact.download.DownloadPaths.resolveExisting(ctx, task.savePath)
        }.getOrNull()
        if (file == null || !file.isFile) {
            Nav.toast("文件不在应用下载目录里，无法分享")
            return
        }
        val uri = runCatching {
            androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        }.getOrElse {
            Nav.toast("无法分享：${it.message ?: "路径不在可共享范围"}")
            return
        }
        val mime = android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(file.name.substringAfterLast('.', "").lowercase())
            ?: task.mimeType
            ?: "*/*"
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = mime
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(android.content.Intent.createChooser(intent, "分享文件")) }
            .onFailure { Nav.toast("没有可分享的应用") }
    }

    /** 已下载文件：content:// 直接打开；绝对路径/公共 Downloads 走 FileProvider 分享。 */
    private fun openFile(path: String) {
        if (path.isBlank()) {
            Nav.toast("文件路径未知")
            return
        }
        val ctx = requireContext()
        val uri = if (path.startsWith("content://") || path.startsWith("file://")) {
            android.net.Uri.parse(path)
        } else {
            // 与详情页判定/长按分享同一套解析：相对路径由 DownloadPaths 在应用下载目录里定位。
            val file = runCatching {
                cn.olfact.download.DownloadPaths.resolveExisting(ctx, path)
            }.getOrNull()
            if (file == null || !file.isFile) {
                Nav.toast("文件不存在：$path")
                return
            }
            runCatching {
                androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
            }.getOrElse {
                Nav.toast("无法分享文件：${it.message}")
                return
            }
        }
        val ext = android.net.Uri.parse(path).lastPathSegment?.substringAfterLast('.')?.lowercase().orEmpty()
        val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
        runCatching {
            startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        }.onFailure { Nav.toast("没有能打开该文件的应用") }
    }

    private fun stateText(task: DownloadTask): String = when (task.state) {
        DownloadState.DONE -> "已完成"
        DownloadState.RUNNING -> "下载中 ${DownloadFormat.size(task.speedBytesPerSec)}/s"
        DownloadState.PAUSED -> "已暂停"
        DownloadState.QUEUED -> "排队中"
        DownloadState.MERGING -> "合并分片中"
        // 完整错误在下方 errorDetail 卡里展示一次就够了；状态行放完整错误会让同一段原因读两遍。
        DownloadState.FAILED -> "下载失败（下方是原因）"
    }

    companion object {
        private const val ARG_ID = "id"
        private const val ARG_OPEN = "open"

        fun newInstance(id: String, open: Boolean = false) = DownloadDetailFragment().apply {
            arguments = Bundle().apply {
                putString(ARG_ID, id)
                putBoolean(ARG_OPEN, open)
            }
        }
    }

    /** 通知重复点击且已经停在本页时：补一次自动打开。 */
    fun requestOpen() {
        autoOpen = true
        latest?.let { task ->
            if (task.state == DownloadState.DONE && task.savePath.isNotBlank()) {
                autoOpen = false
                openFile(task.savePath)
            }
        }
    }

    /** 通知重复点击时用于判重：当前页已经显示这个任务就不再 push。 */
    fun shownTaskId(): String? = arguments?.getString(ARG_ID)

    override fun onDestroyView() {
        binding = null
        latest = null
        super.onDestroyView()
    }
}
