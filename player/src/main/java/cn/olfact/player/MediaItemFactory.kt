package cn.olfact.player

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import cn.olfact.core.b4.B4Log

/**
 * 把 [PlaybackSource] 变成 Media3 的 MediaItem + DataSource。
 * UA / Referer / 自定义头都在这里落地——很多站点的 m3u8 少了 Referer 直接 403。
 */
@androidx.annotation.OptIn(UnstableApi::class)
class MediaItemFactory(private val defaultUserAgent: String? = null) {

    fun httpDataSourceFactory(source: PlaybackSource): DefaultHttpDataSource.Factory {
        val headers = LinkedHashMap<String, String>()
        val dropped = ArrayList<String>()
        source.headers.forEach { (key, value) ->
            if (key.isNotBlank() && value.isNotBlank() &&
                !key.equals("User-Agent", true) && !key.equals("Referer", true)
            ) {
                if (isSensitiveHeader(key)) dropped += key else headers[key] = value
            }
        }
        if (dropped.isNotEmpty()) {
            B4Log.w(TAG, "播放源含认证头 ${dropped.joinToString()}：Media3 无法逐跳剥离，已不下发（需要登录态的源请走下载引擎）")
        }
        (source.referer ?: source.headers.entries.firstOrNull { it.key.equals("Referer", true) }?.value)
            ?.takeIf { it.isNotBlank() }?.let { headers["Referer"] = it }

        val ua = source.userAgent
            ?: source.headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
            ?: defaultUserAgent

        return DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(CONNECT_TIMEOUT_MS)
            .setReadTimeoutMs(READ_TIMEOUT_MS)
            .setDefaultRequestProperties(headers)
            .apply { if (!ua.isNullOrBlank()) setUserAgent(ua) }
    }

    fun dataSourceFactory(source: PlaybackSource): DataSource.Factory = httpDataSourceFactory(source)

    fun mediaSourceFactory(source: PlaybackSource): DefaultMediaSourceFactory =
        DefaultMediaSourceFactory(dataSourceFactory(source))

    fun build(source: PlaybackSource): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(source.title ?: source.pageTitle)
            .setArtist(source.pageUrl?.let { hostOf(it) })
            .build()
        return MediaItem.Builder()
            .setUri(source.url)
            .setMediaMetadata(metadata)
            .apply { source.resolvedMimeType()?.let { setMimeType(it) } }
            .build()
    }

    private fun hostOf(url: String): String? = runCatching { java.net.URI(url).host }.getOrNull()

    companion object {
        private const val TAG = "player"
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 20_000

        /**
         * 和 `download/util/Http.kt` 同一份剥离名单。
         *
         * 嗅探到的 `Cookie`/`Authorization` 只对「当时那次请求的主机」有效，而 Media3 会把
         * `setDefaultRequestProperties` 里的头在**每一跳重定向**上原样再发一遍
         * （`allowCrossProtocolRedirects(true)` 时连跨协议重定向也照发），没有按跳剥离的钩子。
         * 自研链路自己接管重定向、origin 一变就 removeHeader，这里没有等价能力，所以干脆不下发：
         * 宁可少带一个头（需要登录态的源可能 403），也不把登录态送给重定向后的第三方主机。
         */
        private val SENSITIVE_HEADERS = setOf("cookie", "cookie2", "authorization", "proxy-authorization")

        private fun isSensitiveHeader(name: String): Boolean = name.lowercase() in SENSITIVE_HEADERS
    }
}
