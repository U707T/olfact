package cn.olfact.app.data

import cn.olfact.app.ui.player.MediaInfoProbe
import cn.olfact.app.ui.player.SnifferFeed
import cn.olfact.app.ui.player.SnifferTip
import cn.olfact.core.api.MediaItem
import cn.olfact.core.api.MediaSniffer

/** One sink per renderer. Late requests from a destroyed renderer cannot repopulate its feed. */
class SnifferSink(private val tabId: Long) : MediaSniffer {
    private var closed = false

    @Synchronized
    override fun onMediaDetected(item: MediaItem) {
        if (closed || !AppSettings.get(K.SNIFF_ENABLED)) return
        // 无痕标签的结果不进入「最近嗅探」：切页/重启后不该还能看到它的播放地址。
        val incognito = BrowserSession.tabs.firstOrNull { it.id == tabId }?.incognito == true
        SnifferFeed.add(tabId, item, persist = !incognito)
        // P0-3：命中即给一次可见提示（同 URL 30s 一次，开关 K.SNIFF_TIP）。
        SnifferTip.onMediaDetected(item)
        // P1-5：时长/大小通常不在嗅探响应头里，异步补一次（失败静默，不阻塞拦截线程）。
        MediaInfoProbe.enrich(item)
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        SnifferFeed.clearTab(tabId)
    }
}
