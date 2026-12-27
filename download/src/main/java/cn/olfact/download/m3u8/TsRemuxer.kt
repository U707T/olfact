package cn.olfact.download.m3u8

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Mp4Muxer
import androidx.media3.muxer.Muxer
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.CancellationException

/**
 * TS / fMP4 → MP4 的 remux：解复用 → Mp4Muxer 封装。
 * 不做转码（不引 ffmpeg），所以只对 H.264/H.265 + AAC 这类 MP4 能装的编码有效；
 * 单轨 TS 失败由 [M3u8Merger] 降级为"仅拼接 .ts"；多轨（外置音轨 / DASH）没有拼接降级。
 */
@OptIn(UnstableApi::class)
object TsRemuxer {

    class RemuxException(message: String, cause: Throwable? = null) : Exception(message, cause)

    /** 一条待封装的轨道：多个分片按顺序拼成一条连续字节流；fMP4 时需要把初始化段放在最前。 */
    data class TrackSource(val files: List<File>, val fragmentedMp4: Boolean = false)

    fun remux(segments: List<File>, output: File, checkActive: () -> Unit = {}): File =
        remuxTracks(listOf(TrackSource(segments, fragmentedMp4 = false)), output, checkActive)

    /**
     * 多轨合并（HLS 外置音轨 / DASH 音视频）：每条轨道用独立的解复用器
     * （TS 用 [TsExtractor]，fMP4 用 [FragmentedMp4Extractor]），样本写入同一个 [Mp4Muxer]。
     * 任何一条轨道没有产出样本都视为失败，避免只留下视频却报告完成。
     */
    fun remuxTracks(tracks: List<TrackSource>, output: File, checkActive: () -> Unit = {}): File {
        if (tracks.isEmpty() || tracks.any { it.files.isEmpty() }) throw RemuxException("没有可 remux 的分片")
        output.parentFile?.mkdirs()
        if (output.exists()) output.delete()

        val stream = FileOutputStream(output)
        val muxer = try { Mp4Muxer.Builder(stream).build() } catch (e: Exception) {
            stream.close()
            output.delete()
            throw RemuxException("无法创建 MP4：${e.message}", e)
        }
        val extractors = ArrayList<Extractor>()
        try {
            tracks.forEachIndexed { index, source ->
                val files = source.files.filter { it.exists() && it.length() > 0 }
                if (files.isEmpty()) throw RemuxException("第 ${index + 1} 条轨道没有可 remux 的分片")
                val totalLength = files.sumOf { it.length() }
                val reader = MultiFileDataReader(files)
                try {
                    val extractorOutput = MuxerExtractorOutput(muxer)
                    val extractor: Extractor = if (source.fragmentedMp4) {
                        FragmentedMp4Extractor()
                    } else {
                        // 拼接后的 HLS 分片每段都有自己的 PAT/PMT，必须显式用 (mode, flags)。
                        // 注意单参构造函数是「payload reader flags」且已废弃：直接传 MODE_HLS
                        // 会被当成 FLAG_ALLOW_NON_IDR_KEYFRAMES，模式仍是 MODE_SINGLE_PMT。
                        TsExtractor(
                            TsExtractor.MODE_HLS,
                            0,
                            TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES
                        )
                    }
                    extractors += extractor
                    extractor.init(extractorOutput)
                    val input = DefaultExtractorInput(reader, 0, totalLength)
                    val positionHolder = PositionHolder()
                    var result = Extractor.RESULT_CONTINUE
                    while (result != Extractor.RESULT_END_OF_INPUT) {
                        checkActive()
                        result = extractor.read(input, positionHolder)
                        if (result == Extractor.RESULT_SEEK) {
                            val position = positionHolder.position.coerceAtLeast(0L)
                            throw RemuxException("解复用需要随机 seek（position=$position），无法合并")
                        }
                    }
                    checkActive()
                    extractorOutput.flush()
                    if (extractorOutput.samplesWritten == 0) {
                        throw RemuxException(
                            if (tracks.size == 1) "没有提取到媒体样本"
                            else "第 ${index + 1} 条轨道没有提取到媒体样本"
                        )
                    }
                } finally {
                    runCatching { reader.close() }
                }
            }
            checkActive()
            // close finalizes MP4 indexes; a close failure is a failed remux, not a playable result.
            muxer.close()
            stream.close()
        } catch (e: CancellationException) {
            runCatching { muxer.close() }
            runCatching { stream.close() }
            output.delete()
            throw e
        } catch (e: RemuxException) {
            runCatching { muxer.close() }
            runCatching { stream.close() }
            output.delete()
            throw e
        } catch (e: Throwable) {
            runCatching { muxer.close() }
            runCatching { stream.close() }
            output.delete()
            throw RemuxException("remux 失败：${e.message}", e)
        } finally {
            extractors.forEach { runCatching { it.release() } }
        }

        if (!output.exists() || output.length() == 0L) {
            output.delete()
            throw RemuxException("remux 输出为空")
        }
        return output
    }

    /**
     * 把多个文件当成一个连续输入喂给 extractor：
     * HLS 分片的 PTS 是连续的，拼起来才能得到一条正确的时间线。
     */
    private class MultiFileDataReader(private val files: List<File>) : DataReader {
        private var index = 0
        private var current: RandomAccessFile? = null

        override fun read(buffer: ByteArray, offset: Int, readLength: Int): Int {
            while (index < files.size) {
                val raf = current ?: RandomAccessFile(files[index], "r").also { current = it }
                val read = raf.read(buffer, offset, readLength)
                if (read > 0) return read
                runCatching { raf.close() }
                current = null
                index++
            }
            return C.RESULT_END_OF_INPUT
        }

        fun close() {
            runCatching { current?.close() }
            current = null
        }
    }

    private class MuxerExtractorOutput(private val muxer: Muxer) : ExtractorOutput {
        private val tracks = HashMap<Int, MuxerTrackOutput>()

        override fun track(id: Int, type: Int): TrackOutput =
            tracks.getOrPut(id) { MuxerTrackOutput(muxer) }

        override fun endTracks() = Unit

        override fun seekMap(seekMap: SeekMap) = Unit

        fun flush() {
            tracks.values.forEach { it.flush() }
        }

        val samplesWritten: Int get() = tracks.values.sumOf { it.samplesWritten }
    }

    private class MuxerTrackOutput(private val muxer: Muxer) : TrackOutput {
        private var trackId = -1
        private var buffer = ByteArray(INITIAL_BUFFER)
        private var pending = 0
        var samplesWritten = 0
            private set

        override fun format(format: Format) {
            if (trackId < 0) {
                trackId = muxer.addTrack(format)
            }
        }

        override fun sampleData(
            input: DataReader,
            size: Int,
            loadingFinished: Boolean,
            sampleDataPart: Int,
        ): Int {
            ensureCapacity(pending + size)
            var read = 0
            while (read < size) {
                val count = input.read(buffer, pending + read, size - read)
                if (count == C.RESULT_END_OF_INPUT) break
                read += count
            }
            pending += read
            return read
        }

        override fun sampleData(data: ParsableByteArray, size: Int, sampleDataPart: Int) {
            ensureCapacity(pending + size)
            data.readBytes(buffer, pending, size)
            pending += size
        }

        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?,
        ) {
            if (trackId < 0) {
                pending = 0
                return
            }
            pending = consumeSample(buffer, pending, size, offset) { byteBuffer ->
                muxer.writeSampleData(trackId, byteBuffer, BufferInfo(timeUs, size, flags))
                samplesWritten++
            }
        }

        fun flush() {
            pending = 0
        }

        private fun ensureCapacity(required: Int) {
            if (buffer.size >= required) return
            var newSize = buffer.size
            while (newSize < required) newSize *= 2
            buffer = buffer.copyOf(newSize)
        }
    }

    private const val INITIAL_BUFFER = 256 * 1024
}
