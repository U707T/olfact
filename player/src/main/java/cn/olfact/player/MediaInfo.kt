package cn.olfact.player

/**
 * 媒体元信息解析（纯 Kotlin，可离线单测）。
 *
 * 嗅探结果里「时长 / 大小」在原始响应里往往拿不到：
 * - HLS 的时长只能把 m3u8 里所有 `#EXTINF` 加起来；
 * - 大小只能看 `Content-Length` 或 `Content-Range` 的总量。
 * 网络取数据在 app 层做（[cn.olfact.app.ui.player.MediaInfoProbe]），本对象只负责解析，
 * 这样格式细节能进 JVM 测试，不依赖 Android/OkHttp。
 */
object MediaInfo {

    /** 解析 HLS 播放列表的总时长（毫秒）。不是媒体列表（master playlist）或解析不到时返回 -1。 */
    fun hlsDurationMs(playlist: String): Long {
        if (playlist.isBlank()) return TIME_UNSET
        var totalMs = 0L
        var segments = 0
        var masterPlaylist = false
        for (rawLine in playlist.lineSequence()) {
            val line = rawLine.trim()
            when {
                line.startsWith("#EXT-X-STREAM-INF") -> masterPlaylist = true
                line.startsWith("#EXTINF:") -> {
                    // #EXTINF:9.009,标题   —— 逗号后是可选标题，先截掉
                    val value = line.removePrefix("#EXTINF:").substringBefore(',').trim()
                    val seconds = value.toDoubleOrNull() ?: continue
                    if (seconds <= 0.0) continue
                    totalMs += (seconds * 1000.0).toLong()
                    segments++
                }
            }
        }
        if (masterPlaylist || segments == 0 || totalMs <= 0L) return TIME_UNSET
        return totalMs
    }

    /** `Content-Length` / `Content-Range: bytes 0-0/1234` 里取总字节数；未知返回 -1。 */
    fun contentLengthOf(contentLength: String?, contentRange: String?): Long {
        contentLength?.trim()?.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
        val range = contentRange?.trim().orEmpty()
        val total = range.substringAfter('/', "").trim().toLongOrNull() ?: return TIME_UNSET
        return if (total > 0L) total else TIME_UNSET
    }

    /** 需要一次额外请求才能补齐的字段。 */
    fun needsDurationProbe(durationMs: Long?): Boolean = durationMs == null || durationMs <= 0L

    fun needsSizeProbe(contentLength: Long?): Boolean = contentLength == null || contentLength <= 0L

    /** 人类可读大小；0 或未知返回 null（界面不显示空占位）。 */
    fun formatSize(bytes: Long): String? {
        if (bytes <= 0L) return null
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024 && unit < units.lastIndex) {
            value /= 1024
            unit++
        }
        return String.format(java.util.Locale.US, "%.1f %s", value, units[unit])
    }

    /** -1 = 未知，与 [PlaybackSource.TIME_UNSET] 对齐。 */
    const val TIME_UNSET = -1L
}
