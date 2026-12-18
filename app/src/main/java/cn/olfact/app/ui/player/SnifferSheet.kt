package cn.olfact.app.ui.player

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.widget.Button
import android.widget.TextView
import androidx.core.content.ContextCompat
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.K
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.download.DownloadFormat
import cn.olfact.core.api.MediaItem
import cn.olfact.core.api.MediaType
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.uikit.ListRow
import cn.olfact.core.uikit.Sheet
import cn.olfact.core.uikit.dpF
import cn.olfact.player.PlaybackQueue
import cn.olfact.player.PlaybackQueueItem

/**
 * 嗅探结果浮层（对齐原版 `activit_media_list` / `item_media`）。
 *
 * 每行给：标题、类型（加密）、时长、大小、地址，以及「复制 / 下载」两个动作；
 * 点行进入播放页时会带上**整页的播放列表**（[PlaybackQueue]），所以从列表里点第 1 条后
 * 可以直接「下一个」连播，不用退回本面板再点一次（P0-4）。
 */
object SnifferSheet {
    private var current: Sheet? = null

    /** 「最近嗅探」面板里最多展示的条数（持久化上限见 [SnifferFeed.RECENT_LIMIT]）。 */
    private const val RECENT_SHOWN = 12

    private val mainHandler = Handler(Looper.getMainLooper())

    fun dismiss() {
        current?.dismiss()
        current = null
    }

    fun show(activity: Activity) {
        dismiss()
        // 打开面板即视为「看过嗅探结果」，主菜单角标清零。
        SnifferTip.markSeen()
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
            // 当前页的整页队列：按嗅探顺序（最早在前）建队列，当前点的是哪条就是哪条。
            val pageQueue = PlaybackQueue.of(
                pageItems.asReversed().map { it.toQueueItem() },
                currentUrl = null,
                maxItems = PlaybackQueue.MAX_ITEMS
            )
            val rows = android.widget.LinearLayout(activity).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                pageItems.forEach { item -> addView(row(activity, tabId, incognito, item, sheet, pageQueue)) }
                if (recent.isNotEmpty()) {
                    val label = if (pageItems.isEmpty()) "最近嗅探" else "最近嗅探（其它页面）"
                    addView(sectionHeader(activity, label))
                    recent.forEach { entry ->
                        // 最近嗅探没有请求头，队列也只给它自己，避免切到别的站点的地址。
                        addView(row(activity, tabId, incognito, entry.toMediaItem(), sheet, null))
                    }
                }
            }
            sheet.add(android.widget.ScrollView(activity).apply { addView(rows) })
        }
        sheet.show()
    }

    /** 把嗅探条目转成播放列表条目（带请求头，换片后仍能播防盗链地址）。 */
    private fun MediaItem.toQueueItem(): PlaybackQueueItem = PlaybackQueueItem(
        url = url,
        title = title?.takeIf { it.isNotBlank() },
        kindWire = when (type) {
            MediaType.HLS -> cn.olfact.player.MediaKind.HLS.wireName
            MediaType.DASH -> cn.olfact.player.MediaKind.DASH.wireName
            MediaType.MP4, MediaType.AUDIO -> cn.olfact.player.MediaKind.PROGRESSIVE.wireName
            MediaType.OTHER -> cn.olfact.player.MediaKind.UNKNOWN.wireName
        },
        mimeType = mimeType,
        pageUrl = pageUrl,
        pageTitle = pageTitle,
        referer = pageUrl,
        headers = LinkedHashMap(headers),
    )

    /** 行副标题：类型（加密）· 大小 · 时长 · 地址；缺失项不显示空分隔符。 */
    private fun subtitleOf(item: MediaItem): String {
        val parts = ArrayList<String>(4)
        val kind = kindLabel(item.type)
        parts += if (item.isEncrypted) "$kind（加密）" else kind
        item.contentLength?.takeIf { it > 0L }?.let { parts += DownloadFormat.size(it) }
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
        sheet: Sheet,
        queue: PlaybackQueue?
    ): ListRow = ListRow(activity).apply {
        title = item.title?.ifBlank { null } ?: item.url.substringBefore('?').substringAfterLast('/')
        subtitle = subtitleOf(item)
        setIcon(if (item.type == MediaType.HLS) R.drawable.ic_play else R.drawable.ic_file)
        onRowClick = {
            sheet.dismiss()
            Nav.push(
                PlayerFragment.newInstance(
                    url = item.url,
                    title = item.title.orEmpty(),
                    tabId = tabId,
                    pageUrl = item.pageUrl,
                    isPrivate = incognito,
                    mediaType = item.type.takeIf { it != MediaType.OTHER }?.name,
                    mimeType = item.mimeType,
                    queue = queue,
                )
            )
        }
        val label = title
        addTrailing(Button(activity).apply {
            text = "复制"
            contentDescription = "复制地址 $label"
            setOnClickListener {
                val cm = activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                    as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("url", item.url))
                Nav.toast("已复制媒体地址")
            }
        })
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
        // 时长/大小探测是异步的：面板打开时若还缺信息，补一次并在 1.5s / 4s 后刷新副标题。
        if (cn.olfact.player.MediaInfo.needsDurationProbe(item.durationMs) ||
            cn.olfact.player.MediaInfo.needsSizeProbe(item.contentLength)
        ) {
            MediaInfoProbe.enrich(item)
            val refresh = Runnable {
                val latest = SnifferFeed.find(tabId, item.pageUrl.orEmpty(), item.url) ?: item
                subtitle = subtitleOf(latest)
            }
            mainHandler.postDelayed(refresh, 1_500L)
            mainHandler.postDelayed(refresh, 4_000L)
        }
    }

    private fun kindLabel(kind: MediaType) = when (kind) {
        MediaType.HLS -> "HLS"
        MediaType.MP4 -> "MP4"
        MediaType.DASH -> "DASH"
        MediaType.AUDIO -> "音频"
        MediaType.OTHER -> "媒体"
    }
}
