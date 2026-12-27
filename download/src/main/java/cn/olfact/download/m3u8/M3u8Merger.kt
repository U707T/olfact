package cn.olfact.download.m3u8

import cn.olfact.download.ChunkMerger
import cn.olfact.download.util.Files
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

data class MergeOutcome(val file: File, val remuxed: Boolean, val message: String? = null)

/** Tests can inject a merger without Android's media runtime. */
fun interface SegmentMerger {
    fun merge(segments: List<File>, outputBase: File, extraInitSegment: File?): MergeOutcome
}

/** 一条待合并轨道的完整分片；[init] 为 null 表示自包含 TS 分片，非 null 表示 fMP4 初始化段。 */
data class TrackFiles(
    val init: File?,
    val segments: List<File>,
    val fragmentedMp4: Boolean = init != null,
)

/** 多轨（视频 + 外置音频 / DASH 音视频）合并。失败必须抛出异常，调用方不能只保存单轨却报告完成。 */
fun interface TrackMerger {
    fun merge(tracks: List<TrackFiles>, outputBase: File): MergeOutcome
}

/**
 * 音视频合并的默认实现：交给 [TsRemuxer]（Media3 Mp4Muxer）重新封装。
 * 与 [M3u8Merger] 不同，这里不做纯字节拼接降级——把视频和音频硬拼在一起不是可播放文件。
 */
class M3u8TrackMerger(
    private val checkActive: () -> Unit = {},
    private val remuxer: (List<TrackFiles>, File) -> File = { tracks, output ->
        TsRemuxer.remuxTracks(
            tracks.map { TsRemuxer.TrackSource(listOfNotNull(it.init) + it.segments, it.fragmentedMp4) },
            output,
            checkActive,
        )
    },
) : TrackMerger {
    override fun merge(tracks: List<TrackFiles>, outputBase: File): MergeOutcome {
        require(tracks.isNotEmpty()) { "没有可合并的轨道" }
        tracks.forEach { track ->
            require(track.segments.isNotEmpty() && track.segments.all { it.isFile && it.length() > 0 }) { "分片缺失或为空" }
            require(track.init == null || (track.init.isFile && track.init.length() > 0)) { "初始化分片缺失" }
        }
        outputBase.parentFile?.mkdirs()
        val staged = File.createTempFile("mux-", ".tmp", outputBase.parentFile)
        try {
            checkActive()
            remuxer(tracks, staged)
            checkActive()
            if (staged.length() <= 0) throw IOException("合并输出为空")
            val file = Files.publish(staged, File(outputBase.parentFile, outputBase.name + ".mp4"), checkActive)
            return MergeOutcome(file, true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IOException("音视频合并失败：${e.message ?: "未知错误"}", e)
        } finally {
            staged.delete()
        }
    }
}

/** Remux to MP4 when possible, otherwise keep a complete concatenated stream. */
class M3u8Merger(
    private val checkActive: () -> Unit = {},
    private val remuxer: (List<File>, File) -> File = { segments, output -> TsRemuxer.remux(segments, output, checkActive) },
) : SegmentMerger {
    override fun merge(segments: List<File>, outputBase: File, extraInitSegment: File?): MergeOutcome {
        require(segments.isNotEmpty() && segments.all { it.isFile && it.length() > 0 }) { "分片缺失或为空" }
        require(extraInitSegment == null || (extraInitSegment.isFile && extraInitSegment.length() > 0)) { "初始化分片缺失" }
        val inputs = listOfNotNull(extraInitSegment) + segments
        outputBase.parentFile?.mkdirs()
        val staged = File.createTempFile("hls-", ".tmp", outputBase.parentFile)
        try {
            checkActive()
            val result = try {
                remuxer(inputs, staged)
                checkActive()
                if (staged.length() > 0) {
                    return MergeOutcome(Files.publish(staged, File(outputBase.parentFile, outputBase.name + ".mp4"), checkActive), true)
                }
                "remux 输出为空"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.message ?: "remux 失败"
            }
            checkActive()
            ChunkMerger.merge(inputs, staged, checkActive = checkActive)
            checkActive()
            val extension = if (extraInitSegment != null) "mp4" else "ts"
            val file = Files.publish(staged, File(outputBase.parentFile, outputBase.name + ".$extension"), checkActive)
            return MergeOutcome(file, false, "已降级为拼接 ${if (extraInitSegment != null) "fMP4" else "TS"}：$result")
        } finally {
            staged.delete()
        }
    }
}
