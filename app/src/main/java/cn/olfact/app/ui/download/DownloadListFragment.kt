package cn.olfact.app.ui.download

import android.os.Bundle
import android.view.View
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import cn.olfact.app.R
import cn.olfact.app.databinding.FragmentDownloadListBinding
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.core.api.DownloadState
import cn.olfact.core.api.DownloadTask
import cn.olfact.core.api.OlfactServices
import kotlinx.coroutines.launch

/**
 * 我的下载（对照原版 05/06 截图）：
 * 已下载 / 下载中 两档，右上角 ⋮ 是原版那个六项菜单
 * （排序方式 / 批量删除 / 文件管理 / 显示时间 / 分类显示 / 更多设置）。
 */
class DownloadListFragment : Fragment(R.layout.fragment_download_list) {

    private var binding: FragmentDownloadListBinding? = null
    private var adapter: DownloadAdapter? = null
    private var showRunning = false
    private var sortMode = SortMode.TIME
    private var showTime = true
    private var kindFilter = KindFilter.ALL

    private enum class SortMode(val label: String) {
        TIME("按时间"),
        NAME("按名称"),
        SIZE("按大小")
    }

    /** 「分类显示」：按 MIME / 扩展名归类，不额外持久化新字段。 */
    private enum class KindFilter(val label: String) {
        ALL("全部"),
        VIDEO("视频"),
        AUDIO("音频"),
        OTHER("其他")
    }

    private val uiPrefs by lazy {
        requireContext().getSharedPreferences("olfact_ui", android.content.Context.MODE_PRIVATE)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = FragmentDownloadListBinding.bind(view)
        binding = b
        // 排序、「显示时间」与分类记在本地，下次进页面不重置。
        sortMode = SortMode.entries.getOrElse(uiPrefs.getInt("dl_sort", 0)) { SortMode.TIME }
        showTime = uiPrefs.getBoolean("dl_show_time", true)
        kindFilter = KindFilter.entries.getOrElse(uiPrefs.getInt("dl_kind", 0)) { KindFilter.ALL }

        b.tabDoneBox.setOnClickListener { showRunning = false; render() }
        b.tabRunningBox.setOnClickListener { showRunning = true; render() }
        b.back.setOnClickListener { Nav.pop() }
        b.more.setOnClickListener { showMenu() }
        b.newTask.setOnClickListener {
            AddDownloadSheet.show(requireContext()) { url, name -> enqueue(url, name) }
        }
        b.clearAll.setOnClickListener {
            val title = if (showRunning) "清空下载中" else "清空已下载"
            val message = if (showRunning) {
                "将删除所有进行中的任务记录（不删除文件），继续？"
            } else {
                "将删除所有已完成任务的记录（不删除文件），继续？"
            }
            Dialogs.confirm(requireContext(), title, message, danger = true, positiveLabel = "清空") {
                clearCurrent()
            }
        }

        // 原版空态基本是留白（截图 06）：不要大图标、不要额外按钮，只留一句轻提示。
        b.empty.showIcon(false)
        b.empty.setTextSizeSp(13f)
        b.empty.hideAction()

        val a = DownloadAdapter(
            onOpen = { Nav.push(DownloadDetailFragment.newInstance(it.id)) },
            onMore = { task, anchor -> showRowMenu(task, anchor) },
            showTime = { showTime },
            onRetry = { task -> OlfactServices.downloads?.resume(task.id) }
        )
        adapter = a
        b.list.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(requireContext())
        b.list.adapter = a

        OlfactServices.downloads?.changes?.let { flow ->
            viewLifecycleOwner.lifecycleScope.launch {
                // 队列侧已经把进度推送到 5 次/秒以内，这里直接渲染即可；
                // 不再用 sample()：它会丢掉最后一条状态，导致列表卡在 99%。
                flow.collect { render() }
            }
        }
        render()
    }

    /** 长按列表行的操作菜单：每一项都对应真实动作。 */
    private fun showRowMenu(task: DownloadTask, anchor: View) {
        val items = mutableListOf<String>()
        items += "下载详情"
        when (task.state) {
            DownloadState.FAILED, DownloadState.PAUSED -> items += "继续下载"
            DownloadState.RUNNING -> items += "暂停下载"
            DownloadState.DONE -> items += "复制文件路径"
            else -> Unit
        }
        // 「分享」与「打开所在目录」：原版下载详情页的两个动作（P2-10 / D6），
        // 此前列表里只有复制路径，用户拿不到文件也进不了目录。
        if (task.state == DownloadState.DONE && task.savePath.isNotBlank()) {
            items += "分享文件"
            items += "打开所在目录"
        }
        items += "复制下载地址"
        items += "删除任务"
        cn.olfact.core.uikit.AnchoredMenu.show(anchor, items) { index ->
            when (items[index]) {
                "下载详情" -> Nav.push(DownloadDetailFragment.newInstance(task.id))
                "继续下载" -> OlfactServices.downloads?.resume(task.id)
                "暂停下载" -> OlfactServices.downloads?.pause(task.id)
                "复制文件路径" -> copyToClipboard("文件路径", task.savePath.ifBlank { "尚未保存到本地" })
                "分享文件" -> shareFile(task)
                "打开所在目录" -> openContainingDir(task)
                "复制下载地址" -> copyToClipboard("下载地址", task.url)
                "删除任务" -> Dialogs.confirm(
                    requireContext(),
                    "删除任务",
                    "只删除任务记录，不删除已下载文件。",
                    danger = true
                ) {
                    OlfactServices.downloads?.remove(task.id, false)
                    render()
                }
            }
        }
    }

    /** 分享已下载的文件：FileProvider 只暴露 Download/，拿不到 uri 就明确说原因。 */
    private fun shareFile(task: DownloadTask) {
        val ctx = requireContext()
        val path = task.savePath
        val file = runCatching { cn.olfact.download.DownloadPaths.resolveExisting(ctx, path) }.getOrNull()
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

    /** 进应用内文件管理，并定位到该文件所在目录。 */
    private fun openContainingDir(task: DownloadTask) {
        val ctx = requireContext()
        val file = runCatching { cn.olfact.download.DownloadPaths.resolveExisting(ctx, task.savePath) }.getOrNull()
        if (file == null) {
            Nav.push(FileManagerFragment.newInstance())
            return
        }
        Nav.push(FileManagerFragment.newInstance(file.parentFile?.absolutePath))
    }

    private fun copyToClipboard(label: String, text: String) {
        if (text.isBlank()) {
            Nav.toast("没有可复制的$label")
            return
        }
        val cm = requireContext().getSystemService(android.content.ClipboardManager::class.java)
        cm?.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
        Nav.toast("已复制$label")
    }

    private fun enqueue(url: String, name: String?) {
        if (url.isBlank()) return
        val center = OlfactServices.downloads
        if (center == null) {
            Nav.toast("下载模块未就绪，请稍后重试")
            return
        }
        center.enqueue(url, name?.ifBlank { null })
        showRunning = true
        render()
    }

    private fun clearCurrent() {
        val center = OlfactServices.downloads
        if (center == null) {
            Nav.toast("下载模块未就绪，请稍后重试")
            return
        }
        if (showRunning) {
            center.tasks().filter { it.state != DownloadState.DONE }.forEach { center.remove(it.id, false) }
        } else {
            center.clearFinished()
        }
        render()
    }

    private fun render() {
        val b = binding ?: return
        val ctx = requireContext()
        val downloads = OlfactServices.downloads
        val a = adapter ?: return
        if (downloads == null) {
            b.empty.visibility = View.VISIBLE
            b.empty.showIcon(false)
            b.empty.text = "下载模块未就绪，请返回稍后重试"
            b.empty.setAction("返回") { Nav.pop() }
            a.submit(emptyList())
            return
        }
        b.empty.hideAction()

        val all = downloads.tasks()
        val failed = all.count { it.state == DownloadState.FAILED }
        val banner = b.failureBanner
        if (showRunning && failed > 0) {
            banner.visibility = View.VISIBLE
            banner.text = "$failed 个失败 · 全部重试"
            banner.setOnClickListener {
                all.filter { it.state == DownloadState.FAILED }.forEach { downloads.resume(it.id) }
                Nav.toast("已把 $failed 个失败任务重新加入队列")
                render()
            }
        } else {
            banner.visibility = View.GONE
            banner.setOnClickListener(null)
        }

        val byState = if (showRunning) {
            all.filter { it.state != DownloadState.DONE }
        } else {
            all.filter { it.state == DownloadState.DONE }
        }
        val filtered = if (kindFilter == KindFilter.ALL) byState else byState.filter { kindOf(it) == kindFilter }
        val list = when (sortMode) {
            SortMode.TIME -> filtered.sortedByDescending { it.createdAt }
            SortMode.NAME -> filtered.sortedBy { it.name.lowercase() }
            SortMode.SIZE -> filtered.sortedByDescending { it.totalBytes }
        }

        // 选中 tab：绿色 16sp 加粗 + 12x2dp 指示条；未选中灰色。
        val accent = ContextCompat.getColor(ctx, R.color.media_accent)
        val normal = ContextCompat.getColor(ctx, R.color.media_tab_normal)
        b.tabDone.setTextColor(if (showRunning) normal else accent)
        b.tabRunning.setTextColor(if (showRunning) accent else normal)
        b.tabDone.setTypeface(null, if (showRunning) android.graphics.Typeface.NORMAL else android.graphics.Typeface.BOLD)
        b.tabRunning.setTypeface(null, if (showRunning) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        b.tabDoneInd.visibility = if (showRunning) View.INVISIBLE else View.VISIBLE
        b.tabRunningInd.visibility = if (showRunning) View.VISIBLE else View.INVISIBLE

        b.empty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        if (list.isEmpty()) {
            b.empty.text = if (showRunning) {
                if (kindFilter == KindFilter.ALL) "没有正在下载的任务" else "没有符合「${kindFilter.label}」的下载中任务"
            } else {
                if (kindFilter == KindFilter.ALL) "暂无下载" else "没有符合「${kindFilter.label}」的已下载文件"
            }
            a.submit(emptyList())
            return
        }

        a.submit(list)
    }

    private fun kindOf(task: DownloadTask): KindFilter {
        val name = task.name.lowercase()
        val ext = name.substringAfterLast('.', "")
        val mime = task.mimeType?.lowercase().orEmpty()
        return when {
            mime.startsWith("video/") || mime.contains("mpegurl") || mime.contains("dash+xml") ||
                ext in VIDEO_EXT -> KindFilter.VIDEO
            mime.startsWith("audio/") || ext in AUDIO_EXT -> KindFilter.AUDIO
            else -> KindFilter.OTHER
        }
    }

    /**
     * 右上角 ⋮ 菜单：对齐原版 `05-下载列表-菜单` 的六项
     * （排序方式 / 批量删除 / 文件管理 / 显示时间 / 分类显示 / 更多设置），
     * 形态是锚在按钮下方的白色浮层，不再是底部 Sheet。
     */
    private fun showMenu() {
        val anchor = binding?.more ?: return
        val items = listOf("排序方式", "批量删除", "文件管理", "显示时间", "分类显示", "更多设置")
        cn.olfact.core.uikit.AnchoredMenu.show(anchor, items) { index ->
            when (items[index]) {
                "排序方式" -> Dialogs.choose(
                    requireContext(),
                    "排序方式",
                    SortMode.entries.map { it.label },
                    sortMode.ordinal
                ) { picked ->
                    sortMode = SortMode.entries[picked]
                    uiPrefs.edit().putInt("dl_sort", sortMode.ordinal).apply()
                    render()
                }
                "批量删除" -> {
                    val all = OlfactServices.downloads?.tasks().orEmpty()
                    val target = if (showRunning) all.filter { it.state != DownloadState.DONE }
                    else all.filter { it.state == DownloadState.DONE }
                    if (target.isEmpty()) {
                        Nav.toast("当前列表是空的")
                    } else {
                        Dialogs.confirm(
                            requireContext(),
                            "批量删除",
                            "将删除当前列表的 ${target.size} 条任务记录（不删除文件）。",
                            danger = true
                        ) {
                            target.forEach { OlfactServices.downloads?.remove(it.id, false) }
                            render()
                        }
                    }
                }
                "文件管理" -> fileManager()
                "显示时间" -> {
                    showTime = !showTime
                    uiPrefs.edit().putBoolean("dl_show_time", showTime).apply()
                    render()
                }
                "分类显示" -> Dialogs.choose(
                    requireContext(),
                    "分类显示",
                    KindFilter.entries.map { it.label },
                    kindFilter.ordinal
                ) { picked ->
                    kindFilter = KindFilter.entries[picked]
                    uiPrefs.edit().putInt("dl_kind", kindFilter.ordinal).apply()
                    render()
                }
                "更多设置" -> Nav.push(cn.olfact.app.ui.settings.SettingsPageFragment.newInstance("download"))
            }
        }
    }

    /**
     * 「文件管理」：下载目录在 Android/data 下，系统文件管理器（Android 11+）看不到，
     * 所以进应用内的 [FileManagerFragment]（浏览 / 打开 / 分享 / 删除 / 改名）。
     */
    private fun fileManager() {
        Nav.push(FileManagerFragment.newInstance())
    }

    companion object {
        /** A4 类型筛选：视频/音频的扩展名兜底（MIME 缺失或为 null 时用）。 */
        private val VIDEO_EXT = setOf("mp4", "webm", "mkv", "flv", "m3u8", "mpd", "ts", "mov", "avi", "m4v", "3gp")
        private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "ogg", "flac", "wav", "opus", "mka", "amr")
    }

    override fun onDestroyView() {
        binding?.list?.adapter = null
        adapter = null
        binding = null
        super.onDestroyView()
    }
}
