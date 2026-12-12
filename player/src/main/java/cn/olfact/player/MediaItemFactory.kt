package cn.olfact.player

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory

/**
 * 把 [PlaybackSource] 变成 Media3 的 MediaItem + DataSource。
 * UA / Referer / 自定义头都在这里落地——很多站点的 m3u8 少了 Referer 直接 403。
 *
 * 请求头分两类：
 * - 非敏感头（UA/Referer/Origin/自定义）作为 DataSource 默认属性，允许跟到任何域；
 * - 敏感头（Cookie/Authorization）只在请求 URL 与媒体 URL 同源时附加，
 *   避免 HLS 分片/密钥解析到第三方 CDN 时把会话凭据带过去（与下载链路同一口径）。
 */
@androidx.annotation.OptIn(UnstableApi::class)
class MediaItemFactory(private val defaultUserAgent: String? = null) {

    fun httpDataSourceFactory(source: PlaybackSource): DataSource.Factory {
        val headers = LinkedHashMap<String, String>()
        source.headers.forEach { (key, value) ->
            if (key.isNotBlank() && value.isNotBlank() &&
                !key.equals("User-Agent", true) && !key.equals("Referer", true)
            ) {
                headers[key] = value
            }
        }
        (source.referer ?: source.headers.entries.firstOrNull { it.key.equals("Referer", true) }?.value)
            ?.takeIf { it.isNotBlank() }?.let { headers["Referer"] = it }

        val ua = source.userAgent
            ?: source.headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
            ?: defaultUserAgent

        val sensitive = headers.filterKeys { PlaybackRequestHeaders.isSensitive(it) }
        val bare = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(CONNECT_TIMEOUT_MS)
            .setReadTimeoutMs(READ_TIMEOUT_MS)
            .setDefaultRequestProperties(PlaybackRequestHeaders.nonSensitive(headers))
            .apply { if (!ua.isNullOrBlank()) setUserAgent(ua) }

        if (sensitive.isEmpty()) return bare
        // 带会话凭据的播放请求改走自定义 DataSource：Media3 默认实现会在一次 open 内部
        // 跟随重定向并沿用同一份请求头，逐跳剥离只能自己实现（见 SecureHttpDataSource）。
        val safe = SecureHttpDataSource.Factory(
            userAgent = ua,
            connectTimeoutMs = CONNECT_TIMEOUT_MS,
            readTimeoutMs = READ_TIMEOUT_MS,
            defaultHeaders = PlaybackRequestHeaders.nonSensitive(headers),
        )
        // 每个资源（播放列表 / 分片 / 密钥）打开前判断同源：跨源就不带 Cookie/Authorization。
        val resolver = object : ResolvingDataSource.Resolver {
            override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
                val extra = PlaybackRequestHeaders.sensitiveFor(
                    headers = sensitive,
                    mediaUrl = source.url,
                    requestUrl = dataSpec.uri.toString()
                )
                if (extra.isEmpty()) return dataSpec
                return dataSpec.buildUpon()
                    .setHttpRequestHeaders(dataSpec.httpRequestHeaders + extra)
                    .build()
            }
        }
        return ResolvingDataSource.Factory(safe, resolver)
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
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 20_000
    }
}
