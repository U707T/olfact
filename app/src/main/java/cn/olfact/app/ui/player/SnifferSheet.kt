package cn.olfact.app.ui.player

import android.app.Activity
import android.util.TypedValue
import android.widget.Button
import android.widget.TextView
import androidx.core.content.ContextCompat
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.K
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.download.DownloadListFragment
import cn.olfact.core.api.MediaItem
import cn.olfact.core.api.MediaType
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.uikit.ListRow
import cn.olfact.core.uikit.Sheet
import cn.olfact.core.uikit.dpF

/** Results belong to the current tab and page; each row has a separate download action. */
object SnifferSheet {
    private var current: Sheet? = null

    /** 「最近嗅探」面板里最多展示的条数（持久化上限见 [SnifferFeed.RECENT_LIMIT]）。 */
    private const val RECENT_SHOWN = 12

    fun dismiss() {
        current?.dismiss()
        current = null
    }

    fun show(activity: Activity) {
        dismiss()
        val tab = BrowserSession.current()
        val enabled = AppSettings.get(K.SNIFF_ENABLED)
        val available = OlfactServices.snifferFactory != null
        val pageItems = if (enabled && available && tab != null) {
            SnifferFeed.forPage(tab.id, tab.url)
        } else {
            emptyList()
        }
        // 跨页保留的最近结果（不含请求头）；当前页已经列出的不重复展示。
        val pageUrls = pageItems.mapTo(HashSet()) { it.url }
        val recent = if (enabled && available) {
            SnifferFeed.recentEntries(RECENT_SHOWN).filterNot { it.url in pageUrls }
        } else {
            emptyList()
        }

        val sheet = Sheet(activity).title("嗅探结果")
        current = sheet
        sheet.setOnDismissListener { if (current === sheet) current = null }
        when {
            !enabled -> sheet.subtitle("嗅探已关闭，可在「嗅探和播放器」设置中开启")
            !available -> sheet.subtitle("当前浏览引擎不支持资源嗅探")
            pageItems.isEmpty() && recent.isEmpty() ->
                sheet.subtitle("当前页暂无结果。播放媒体或重新加载此页后再查看。")
            pageItems.isEmpty() ->
                sheet.subtitle("当前页暂无结果，下面是最近嗅探（不含 Cookie/请求头，切页或重启后仍在）。")
        }
        if (pageItems.isNotEmpty() || recent.isNotEmpty()) {
            val tabId = tab?.id ?: -1L
            val incognito = tab?.incognito == true
            val rows = android.widget.LinearLayout(activity).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                pageItems.forEach { item -> addView(row(activity, tabId, incognito, item, sheet)) }
                if (recent.isNotEmpty()) {
                    val label = if (pageItems.isEmpty()) "最近嗅探" else "最近嗅探（其它页面）"
                    addView(sectionHeader(activity, label))
                    recent.forEach { entry -> addView(row(activity, tabId, incognito, entry.toMediaItem(), sheet)) }
                }
            }
            sheet.add(android.widget.ScrollView(activity).apply { addView(rows) })
        }
        sheet.show()
    }

    /** B1：行副标题补「类型（加密）· 大小 · 时长」；缺失项不显示空分隔符。 */
    private fun subtitleOf(item: MediaItem): String {
        val parts = ArrayList<String>(4)
        val kind = kindLabel(item.type)
        parts += if (item.isEncrypted) "$kind（加密）" else kind
        item.contentLength?.takeIf { it > 0L }?.let { parts += DownloadListFragment.formatSize(it) }
        item.durationMs?.takeIf { it > 0L }?.let { parts += cn.olfact.player.PlayerMath.formatDuration(it) }
        parts += item.url
        return parts.joinToString(" · ")
    }

    private fun sectionHeader(activity: Activity, text: String): TextView = TextView(activity).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(ContextCompat.getColor(activity, R.color.text_secondary))
        setPadding(activity.dpF(20f), activity.dpF(14f), activity.dpF(20f), activity.dpF(4f))
    }

    private fun row(
        activity: Activity,
        tabId: Long,
        incognito: Boolean,
        item: MediaItem,
        sheet: Sheet
    ): ListRow = ListRow(activity).apply {
        title = item.title?.ifBlank { null } ?: item.url.substringBefore('?').substringAfterLast('/')
        subtitle = subtitleOf(item)
        setIcon(if (item.type == MediaType.HLS) R.drawable.ic_play else R.drawable.ic_file)
        onRowClick = {
            sheet.dismiss()
            Nav.push(PlayerFragment.newInstance(item.url, item.title.orEmpty(), tabId, item.pageUrl, incognito))
        }
        val label = title
        addTrailing(Button(activity).apply {
            text = "下载"
            contentDescription = "下载 $label"
            setOnClickListener {
                val center = OlfactServices.downloads
                if (center == null) {
                    Nav.toast("下载模块尚未就绪")
                } else {
                    val request = mediaDownloadContext(item.pageUrl, "", item.headers, item.mimeType)
                    center.enqueue(item.url, item.title?.ifBlank { null }, request.pageUrl, request.referer,
                        request.userAgent, request.mimeType, request.headers)
                    sheet.dismiss()
                }
            }
        })
    }

    private fun kindLabel(kind: MediaType) = when (kind) {
        MediaType.HLS -> "HLS"
        MediaType.MP4 -> "MP4"
        MediaType.DASH -> "DASH"
        MediaType.AUDIO -> "音频"
        MediaType.OTHER -> "媒体"
    }
}
