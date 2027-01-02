package cn.olfact.app.data

import cn.olfact.app.ui.player.MediaInfoProbe
import cn.olfact.app.ui.player.SnifferFeed
import cn.olfact.app.ui.player.SnifferTip
import cn.olfact.core.api.MediaItem
import cn.olfact.core.api.MediaSniffer
import cn.olfact.core.api.MediaType

/**
 * One sink per renderer. Late requests from a destroyed renderer cannot repopulate its feed.
 *
 * 全资源嗅探：来自 [cn.olfact.web.browser.BrowserClient] 的网络请求、页面钩子（[report]）与
 * 响应探测的结果都汇聚到这里；无痕标签的结果不进入「最近嗅探」。只有可播放的媒体才触发浮条
 * 提示与时长/大小探测，图片/脚本/接口等资源只安静地进入列表，避免刷屏与多余请求。
 */
class SnifferSink(private val tabId: Long) : MediaSniffer {
    private var closed = false

    @Synchronized
    override fun onMediaDetected(item: MediaItem) {
        if (closed || !AppSettings.get(K.SNIFF_ENABLED)) return
        if (item.url.isBlank()) return
        // 无痕标签的结果不进入「最近嗅探」：切页/重启后不该还能看到它的播放地址。
        val incognito = BrowserSession.tabs.firstOrNull { it.id == tabId }?.incognito == true
        SnifferFeed.add(tabId, item, persist = !incognito)
        if (!isPlayable(item)) return
        // 命中即给一次可见提示（同 URL 30s 一次，开关 K.SNIFF_TIP）。
        SnifferTip.onMediaDetected(item)
        // 时长/大小通常不在嗅探响应头里，异步补一次（失败静默，不阻塞拦截线程）。
        MediaInfoProbe.enrich(item)
    }

    /**
     * 页面钩子上报的一批资源（WebView JavaBridge 线程调用）：转成 [MediaItem] 后逐条进入
     * [onMediaDetected]。页面上报不带请求头；blob:/data: 不触发响应探测（探测只认 http/https）。
     */
    fun report(resources: List<cn.olfact.web.browser.PageSnifferBridge.PageResource>) {
        if (closed || resources.isEmpty() || !AppSettings.get(K.SNIFF_ENABLED)) return
        val tab = BrowserSession.tabs.firstOrNull { it.id == tabId }
        val pageUrl = tab?.url?.takeIf { it.isNotBlank() }
        val pageTitle = tab?.title?.takeIf { it.isNotBlank() }
        for (resource in resources) {
            if (closed) return
            val reportedPage = SnifferFeed.resolveReportedPageUrl(resource.pageUrl, pageUrl)
            val item = cn.olfact.web.browser.PageSnifferBridge.toMediaItem(resource, reportedPage, pageTitle) ?: continue
            runCatching { onMediaDetected(item) }
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        SnifferFeed.clearTab(tabId)
    }

    private fun isPlayable(item: MediaItem): Boolean = when (item.type) {
        MediaType.HLS, MediaType.DASH, MediaType.MP4, MediaType.AUDIO -> true
        MediaType.OTHER -> false
    }
}
