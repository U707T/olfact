package cn.olfact.download.dash

/** 静态 MPD 里选中的媒体轨道类型（字幕、图片等其它 AdaptationSet 不下载）。 */
enum class MpdTrackKind { VIDEO, AUDIO }

/**
 * 一条可下载轨道：初始化段（`SegmentTemplate@initialization` / `SegmentList/Initialization`）加按序分片。
 * [sequence] 是分片在轨道内的序号（从 0 开始），只用于进度/排序。
 */
data class MpdSegment(val url: String, val sequence: Long)

data class MpdTrack(
    val kind: MpdTrackKind,
    val id: String,
    val bandwidth: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val codecs: String? = null,
    val mimeType: String? = null,
    val initializationUrl: String? = null,
    val segments: List<MpdSegment> = emptyList(),
)

/** MPD 解析结果：已按最高画质选好视频、按最高码率选好音频；两者都可能是 null（但不会同时为空）。 */
data class MpdManifest(
    val video: MpdTrack? = null,
    val audio: MpdTrack? = null,
) {
    val tracks: List<MpdTrack> get() = listOfNotNull(video, audio)
}
