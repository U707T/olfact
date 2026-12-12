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
import cn.olfact.core.uikit.EmptyView
import kotlinx.coroutines.launch

/**
 * 下载列表：已下载 / 下载中两档，右上角 ⋮ 是原版那个六项菜单。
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

    /** A4 的类型筛选：按 MIME / 扩展名归类，不额外持久化新字段。 */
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
        // 排序与「显示时间」记在本地，下次进页面不重置
        sortMode = SortMode.entries.getOrElse(uiPrefs.getInt("dl_sort", 0)) { SortMode.TIME }
        showTime = uiPrefs.getBoolean("dl_show_time", true)
        kindFilter = KindFilter.entries.getOrElse(uiPrefs.getInt("dl_kind", 0)) { KindFilter.ALL }

        b.tabDone.setOnClickListener { showRunning = false; render() }
        b.tabRunning.setOnClickListener { showRunning = true; render() }
        b.back.setOnClickListener { Nav.pop() }
        b.more.setOnClickListener { showMenu() }
        b.newTask.setOnClickListener { AddDownloadSheet.show(requireContext()) { url, name -> enqueue(url, name) } }
        b.clearAll.setOnClickListener {
            val title = if (showRunning) "清空下载中" else "清空已下载"
            val message = if (showRunning) {
                "将删除所有进行中的任务记录（不删除文件），继续？"
            } else {
                "将删除所有已完成任务的记录（不删除文件），继续？"
            }
            Dialogs.confirm(requireContext(), title, message, danger = true, positiveLabel = "清空") { clearCurrent() }
        }

        b.empty.setIcon(R.drawable.ic_download)

        val a = DownloadAdapter(
            onOpen = { Nav.push(DownloadDetailFragment.newInstance(it.id)) },
            onDelete = { task ->
                Dialogs.confirm(
                    requireContext(),
                    "删除任务",
                    "只删除任务记录，不删除已下载文件。",
                    danger = true
                ) {
                    OlfactServices.downloads?.remove(task.id, false)
                    render()
                }
            },
            subtitleOf = { subtitleOf(it) },
            trailingOf = { trailingOf(it) },
            onTrailing = { task ->
                // B6：列表行尾部「重试」直接回到 RUNNING，不再要求先进详情页。
                OlfactServices.downloads?.resume(task.id)
            }
        )
        adapter = a
        b.list.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(requireContext())
        b.list.adapter = a
        b.list.addItemDecoration(cn.olfact.core.uikit.InsetDivider(requireContext()))

        OlfactServices.downloads?.changes?.let { flow ->
            viewLifecycleOwner.lifecycleScope.launch {
                // 队列侧已经把进度推送到 5 次/秒以内，这里直接渲染即可；
                // 不再用 sample()：它会丢掉最后一条状态，导致列表卡在 99%。
                flow.collect { render() }
            }
        }
        render()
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
            b.empty.text = "下载模块未就绪，请返回稍后重试"
            b.empty.setAction("返回") { Nav.pop() }
            a.submit(emptyList())
            return
        }
        b.empty.setAction("新增下载") {
            AddDownloadSheet.show(requireContext()) { url, name -> enqueue(url, name) }
        }
        val all = downloads.tasks()
        val failed = all.count { it.state == DownloadState.FAILED }
        val banner = b.failureBanner
        if (showRunning && failed > 0) {
            // B6：失败项本来混在「下载中」里，先给一个一眼可见的数量 + 批量重试入口。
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
        val byState = if (showRunning) all.filter { it.state != DownloadState.DONE } else all.filter { it.state == DownloadState.DONE }
        val filtered = if (kindFilter == KindFilter.ALL) byState else byState.filter { kindOf(it) == kindFilter }
        val list = when (sortMode) {
            SortMode.TIME -> filtered.sortedByDescending { it.createdAt }
            SortMode.NAME -> filtered.sortedBy { it.name.lowercase() }
            SortMode.SIZE -> filtered.sortedByDescending { it.totalBytes }
        }

        b.tabDone.setTextColor(ContextCompat.getColor(ctx, if (showRunning) R.color.text_secondary else R.color.text_accent))
        b.tabRunning.setTextColor(ContextCompat.getColor(ctx, if (showRunning) R.color.text_accent else R.color.text_secondary))
        // 选中项下方 2dp 绿色指示条（原版有，之前只有文字变色）
        val underline = ContextCompat.getDrawable(ctx, R.drawable.bg_tab_underline)
        b.tabDone.background = if (showRunning) null else underline
        b.tabRunning.background = if (showRunning) underline else null
        b.tabDone.setPadding(0, 0, dp(20), dp(5))
        b.tabRunning.setPadding(0, 0, 0, dp(5))

        b.empty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        if (list.isEmpty()) {
            b.empty.text = if (showRunning) {
                if (kindFilter == KindFilter.ALL) "没有正在下载的任务" else "没有符合「${kindFilter.label}」的下载中任务"
            } else {
                if (kindFilter == KindFilter.ALL) getString(R.string.empty_downloads) else "没有符合「${kindFilter.label}」的已下载文件"
            }
            a.submit(emptyList())
            return
        }

        a.submit(list)
    }

    private fun subtitleOf(task: DownloadTask): String {
        val base = when (task.state) {
            DownloadState.DONE -> "已完成 · ${formatSize(task.totalBytes)}"
            DownloadState.RUNNING -> "${formatSize(task.doneBytes)} / ${formatSize(task.totalBytes)} · ${formatSize(task.speedBytesPerSec)}/s"
            DownloadState.PAUSED -> "已暂停 · ${task.progress}%"
            DownloadState.QUEUED -> "排队中"
            DownloadState.MERGING -> "合并分片中…"
            // B6：列表行只放截断后的原因，完整错误去详情页看/复制。
            DownloadState.FAILED -> "失败：${shortError(task.error)}"
        }
        if (!showTime) return base
        val at = if (task.finishedAt > 0) task.finishedAt else task.createdAt
        return "$base · ${timeFormat.format(java.util.Date(at))}"
    }

    /** 失败原因压成一行短文本：换行变空格、最多 40 字（完整串在详情页）。 */
    private fun shortError(error: String?): String {
        val raw = error.orEmpty().replace('\n', ' ').replace('\r', ' ').trim().ifBlank { "未知错误" }
        return if (raw.length <= 40) raw else raw.take(39) + "…"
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

    private fun trailingOf(task: DownloadTask): String = when (task.state) {
        DownloadState.DONE -> ""
        DownloadState.FAILED -> "重试"
        else -> "${task.progress}%"
    }

    /**
     * 右上角 ⋮ 菜单：对齐原版 `05-下载列表-菜单` 的六项
     * （排序方式 / 批量删除 / 文件管理 / 显示时间 / 分类显示 / 更多设置），
     * 形态是锚在按钮下方的白色浮层，不再是底部 Sheet。
     */
    private fun showMenu() {
        val anchor = binding?.more ?: return
        val items = listOf("排序方式", "筛选类型", "批量删除", "文件管理", "显示时间", "分类显示", "更多设置")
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
                "筛选类型" -> Dialogs.choose(
                    requireContext(),
                    "筛选类型",
                    KindFilter.entries.map { it.label },
                    kindFilter.ordinal
                ) { picked ->
                    kindFilter = KindFilter.entries[picked]
                    uiPrefs.edit().putInt("dl_kind", kindFilter.ordinal).apply()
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
                "分类显示" -> {
                    showRunning = !showRunning
                    render()
                }
                "更多设置" -> Nav.push(cn.olfact.app.ui.settings.SettingsPageFragment.newInstance("download"))
            }
        }
    }

    /**
     * 「文件管理」：下载目录在 Android/data 下，系统文件管理器（Android 11+）看不到，
     * 所以给两个真实可用的出口——复制路径（粘给 MT 管理器之类）/ 尝试拉起系统文件管理器。
     */
    private fun fileManager() {
        val ctx = requireContext()
        val dir = java.io.File(ctx.getExternalFilesDir(null), "Download/olfact")
        Dialogs.choose(ctx, "文件管理", listOf("复制目录路径", "尝试打开系统文件管理器"), 0) { index ->
            if (index == 0) {
                val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(
                    android.content.ClipData.newPlainText("download-dir", dir.absolutePath)
                )
                Nav.toast("目录路径已复制")
                return@choose
            }
            val opened = runCatching {
                startActivity(
                    android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                        setDataAndType(
                            android.net.Uri.parse("content://com.android.externalstorage.documents/root/primary"),
                            "vnd.android.document/directory"
                        )
                    }
                )
                true
            }.getOrDefault(false)
            if (!opened) {
                Nav.toast("系统文件管理器打不开该目录，路径：${dir.absolutePath}")
            }
        }
    }

    companion object {
        private val timeFormat = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())

        /** A4 类型筛选：视频/音频的扩展名兜底（MIME 缺失或为 null 时用）。 */
        private val VIDEO_EXT = setOf("mp4", "webm", "mkv", "flv", "m3u8", "mpd", "ts", "mov", "avi", "m4v", "3gp")
        private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "ogg", "flac", "wav", "opus", "mka", "amr")

        fun formatSize(bytes: Long): String {
            if (bytes <= 0) return "0 B"
            val units = arrayOf("B", "KB", "MB", "GB")
            var v = bytes.toDouble()
            var i = 0
            while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
            return String.format(java.util.Locale.getDefault(), "%.1f %s", v, units[i])
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onDestroyView() {
        binding?.list?.adapter = null
        adapter = null
        binding = null
        super.onDestroyView()
    }
}
