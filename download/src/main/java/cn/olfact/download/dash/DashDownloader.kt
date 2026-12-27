package cn.olfact.download.dash

import cn.olfact.download.DownloadEngine
import cn.olfact.download.DownloadResult
import cn.olfact.download.DownloadSpec
import cn.olfact.download.m3u8.M3u8TrackMerger
import cn.olfact.download.m3u8.TrackFiles
import cn.olfact.download.m3u8.TrackMerger
import cn.olfact.download.util.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * DASH（MPD）下载：解析静态清单 → 下载最高视频/音频轨道的 init 与分片 → Media3 Mp4Muxer 合并。
 * 分片按内容地址缓存到 `workDir` 下，进程被杀后重进可续传；合并失败直接抛错，不产出半成品。
 */
class DashDownloader(
    private val client: OkHttpClient = Http.defaultClient(),
    private val workDir: File,
    private val maxConcurrent: Int = 4,
    /** 音视频合轨；null 时使用 Media3 Mp4Muxer 实现的 [M3u8TrackMerger]。 */
    private val merger: TrackMerger? = null,
) {
    fun interface ProgressListener {
        fun onProgress(segmentsDone: Int, segmentsTotal: Int, bytesDownloaded: Long)
    }

    suspend fun download(
        spec: DownloadSpec,
        target: File,
        progress: ProgressListener? = null,
    ): DownloadResult = withContext(Dispatchers.IO) {
        val context = coroutineContext
        val manifest = loadManifest(spec)
        val tracks = manifest.tracks
        if (tracks.isEmpty()) throw IOException("MPD 里没有可下载的轨道")
        tracks.forEach { track ->
            if (track.segments.isEmpty()) throw IOException("MPD 的 ${track.kind.name.lowercase()} 轨道没有分片")
        }

        val total = tracks.sumOf { it.segments.size }
        val bytes = AtomicLong(0)
        val done = AtomicLong(0)
        val semaphore = Semaphore(maxConcurrent.coerceIn(1, 8))
        progress?.onProgress(0, total, 0)

        val downloaded = tracks.map { track ->
            val dir = File(workDir, "dash-${track.kind.name.lowercase()}-${safeName(track.id)}").also { it.mkdirs() }
            val initFile = track.initializationUrl?.let { url ->
                val file = File(dir, "init-${sha256(url)}.mp4")
                if (!file.exists() || file.length() == 0L) fetchToFile(spec, url, file)
                file
            }
            val files = coroutineScope {
                track.segments.map { segment ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            context.ensureActive()
                            val file = File(dir, "${sha256(segment.url)}.segment")
                            if (!file.exists() || file.length() == 0L) {
                                fetchToFile(spec, segment.url, file)
                            }
                            bytes.addAndGet(file.length())
                            progress?.onProgress(done.incrementAndGet().toInt(), total, bytes.get())
                            file
                        }
                    }
                }.awaitAll()
            }
            track to (initFile to files)
        }

        context.ensureActive()
        val outputBase = File(target.parentFile, target.nameWithoutExtension)
        target.parentFile?.mkdirs()
        val outcome = (merger ?: M3u8TrackMerger(checkActive = { context.ensureActive() })).merge(
            downloaded.map { (_, files) ->
                TrackFiles(init = files.first, segments = files.second, fragmentedMp4 = true)
            },
            outputBase,
        )
        if (!outcome.file.isFile || outcome.file.length() == 0L) throw IOException("DASH 合并后的文件为空")
        val labels = downloaded.joinToString("+") { it.first.kind.name.lowercase() }
        DownloadResult(
            file = outcome.file,
            bytes = outcome.file.length(),
            engine = DownloadEngine.DASH,
            message = "已合并 DASH 轨道（$labels）" + (outcome.message?.let { "；$it" } ?: ""),
        )
    }

    private suspend fun loadManifest(spec: DownloadSpec): MpdManifest =
        Http.execute(client, Http.request(spec, spec.url)) { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}：${spec.url}")
            val body = response.body ?: throw IOException("响应为空：${spec.url}")
            MpdParser.parse(body.string(), response.request.url.toString())
        }

    /** 下载单个分片到 [target]：先写 `.part`，成功后再改名，失败重试；取消时立刻停止。 */
    private suspend fun fetchToFile(spec: DownloadSpec, url: String, target: File) {
        val context = coroutineContext
        val staged = File(target.parentFile, target.name + ".part")
        var attempt = 0
        while (true) {
            context.ensureActive()
            attempt++
            try {
                Http.execute(client, Http.request(spec, url)) { response ->
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}：$url")
                    val body = response.body ?: throw IOException("响应为空：$url")
                    body.byteStream().use { input ->
                        staged.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                context.ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                    if (staged.length() == 0L) throw IOException("分片数据为空：$url")
                }
                context.ensureActive()
                if (!staged.renameTo(target)) throw IOException("无法保存分片")
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attempt >= MAX_ATTEMPTS) throw e
                delay(RETRY_BASE_DELAY_MS * attempt)
            } finally {
                staged.delete()
            }
        }
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    private fun safeName(id: String): String =
        id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifEmpty { "track" }

    companion object {
        private const val MAX_ATTEMPTS = 3
        private const val RETRY_BASE_DELAY_MS = 700L
    }
}
