package cn.olfact.player

/**
 * 播放页「更多 → 下载」的入队参数（M-P1）。
 *
 * 把 [PlaybackSource] 里已有的请求头/来源页翻译成 `OlfactServices.downloads.enqueue(...)`
 * 需要的字段。抽成纯函数是为了能离线单测：播放链路与下载链路对 Cookie/Referer 的口径
 * 不一致（审计 M-S1）时，这里是最容易出错的地方。
 *
 * Cookie 说明：嗅探到的 Cookie 在 [headers] 里原样透传；进程里最新的 Cookie 由下载队列在
 * 执行前用 `CookieManager` 再补一次（`DownloadQueue.specWithLiveCookies`），播放页不重复读，
 * 避免两处各写一套口径。
 */
data class PlaybackDownloadRequest(
    val url: String,
    val name: String?,
    val pageUrl: String,
    val referer: String,
    val userAgent: String?,
    val mimeType: String?,
    val headers: Map<String, String>,
)

/** 「下载」入口的可判定拒绝项；提前拦下来，避免「已加入下载队列」的假成功（审计 M-S2）。 */
enum class PlaybackDownloadBlock {
    /** 没有可下载的地址。 */
    NO_URL,

    /** 直播/未结束的 HLS：缺 `#EXT-X-ENDLIST`，下载器会拒绝。 */
    LIVE,

    /** DASH(mpd)：入队即被 require 拒绝（`DownloadQueue.DASH_UNSUPPORTED_MESSAGE`）。 */
    DASH,
}

/**
 * 播放源 → 下载入队参数。
 *
 * 优先级与 `app/ui/player/MediaDownloadContext.mediaDownloadContext` 相同：
 * 显式 referer > 头部里的 Referer > 来源页；UA 同理。标题优先用媒体标题，其次页面标题。
 */
fun PlaybackSource.toDownloadRequest(): PlaybackDownloadRequest {
    fun header(name: String): String? = headers.entries
        .firstOrNull { it.key.equals(name, ignoreCase = true) }
        ?.value
        ?.takeIf { it.isNotBlank() }

    val page = pageUrl?.takeIf { it.isNotBlank() }.orEmpty()
    return PlaybackDownloadRequest(
        url = url.trim(),
        name = title?.takeIf { it.isNotBlank() } ?: pageTitle?.takeIf { it.isNotBlank() },
        pageUrl = page,
        referer = referer?.takeIf { it.isNotBlank() } ?: header("Referer") ?: page,
        userAgent = userAgent?.takeIf { it.isNotBlank() } ?: header("User-Agent"),
        mimeType = resolvedMimeType() ?: mimeType,
        headers = headers.toMap(),
    )
}

/**
 * 下载前的可判定拒绝项；null = 可以入队。
 *
 * 只拦「已知必然失败」的情况：网络错误、防盗链、直播未结束等要等下载器执行后才知道，
 * 由下载中心如实报错，这里不预判。
 */
fun PlaybackSource.downloadBlock(detectedLive: Boolean = false): PlaybackDownloadBlock? {
    val path = url.substringBefore('?').substringBefore('#')
    return when {
        url.isBlank() -> PlaybackDownloadBlock.NO_URL
        live || detectedLive -> PlaybackDownloadBlock.LIVE
        kind == MediaKind.DASH ||
            mimeType?.contains("dash+xml", ignoreCase = true) == true ||
            path.endsWith(".mpd", ignoreCase = true) -> PlaybackDownloadBlock.DASH
        else -> null
    }
}
