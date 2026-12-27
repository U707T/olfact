package cn.olfact.download.m3u8

import cn.olfact.download.DownloadEngine
import cn.olfact.download.DownloadResult
import cn.olfact.download.DownloadSpec
import cn.olfact.download.util.Http
import cn.olfact.download.util.Http.await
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
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/** Playlist -> ad filter -> resumable segments -> decrypt -> merge. */
class M3u8Downloader(
    private val client: OkHttpClient = Http.defaultClient(),
    private val workDir: File,
    private val maxConcurrent: Int = 4,
    private val merger: SegmentMerger? = null,
    /** 外置音轨（视频 + 音频）合并；null 时使用 Media3 Mp4Muxer 实现的 [M3u8TrackMerger]。 */
    private val trackMerger: TrackMerger? = null,
) {
    fun interface ProgressListener {
        fun onProgress(segmentsDone: Int, segmentsTotal: Int, bytesDownloaded: Long)
    }

    suspend fun download(
        spec: DownloadSpec,
        target: File,
        adConfig: AdFilterConfig = AdFilterConfig(),
        /** false = 不合并，把分片与本地播放列表留在 `<目标名>.segments/`（原版「M3U8自动合并」开关）。 */
        merge: Boolean = true,
        /** false = 保留计划文件名（不改扩展名）；true = 按真实容器名保留（remux 降级成 ts 时不会错标 mp4）。 */
        autoRename: Boolean = true,
        progress: ProgressListener? = null,
    ): DownloadResult = withContext(Dispatchers.IO) {
        val context = coroutineContext
        val first = loadPlaylist(spec, spec.url)
        var audioRendition: M3u8Rendition? = null
        val media = if (first.isMaster) {
            val variant = first.variantFor(MAX_HEIGHT) ?: first.bestVariant()
                ?: throw IOException("master playlist 里没有可用清晰度")
            variant.audioGroupId?.let { groupId ->
                val selected = first.audioRenditionFor(groupId)
                if (selected != null) {
                    audioRendition = selected
                } else if (groupId in first.externalAudioGroupIds) {
                    throw IOException("HLS 外置音轨缺失：音频组 $groupId 里没有可用的音轨 URI")
                }
            }
            loadPlaylist(spec, variant.uri)
        } else first
        if (media.segments.isEmpty()) throw IOException("m3u8 里没有分片")
        // 直播/event 型播放列表没有 #EXT-X-ENDLIST：窗口会滑动，抓一次只拿到当前片段。
        // 以前照样写 COMPLETED、通知"下载完成"，记录里没有任何"这只是片段"的信息。
        if (!media.ended) throw IOException("直播或未结束的播放列表暂不支持下载（缺少 #EXT-X-ENDLIST）")

        // 外置音轨：同一 master 里 EXT-X-MEDIA TYPE=AUDIO 指向独立音频播放列表，必须与视频一起下载并合并。
        val audio = audioRendition?.uri?.let { uri ->
            val playlist = loadPlaylist(spec, uri)
            if (playlist.segments.isEmpty()) throw IOException("外置音轨播放列表里没有分片")
            if (!playlist.ended) throw IOException("外置音轨是直播或未结束的播放列表（缺少 #EXT-X-ENDLIST）")
            playlist
        }
        if (audio != null && !merge) {
            throw IOException("外置音轨需要合并为单个可播放文件；当前已关闭自动合并，请开启后再下载")
        }

        // 外置音轨与视频是两个独立的时间线：只剪掉视频侧的广告段会让音画错位，
        // 因此有外置音轨时跳过广告过滤，保证两条轨道分片一一对应。
        val filterResult = AdBreakFilter.filter(
            media.segments,
            if (audio != null) AdFilterConfig(enabled = false) else adConfig,
        )
        val segments = filterResult.segments
        validateEncryption(segments)
        val audioSegments = audio?.segments.orEmpty()
        validateEncryption(audioSegments)
        val maps = segments.map { Triple(it.mapUri, it.mapByteRangeLength, it.mapByteRangeOffset) }.distinct()
        if (maps.size > 1) throw IOException("暂不支持中途切换初始化分片的 HLS")
        val audioMaps = audioSegments.map { Triple(it.mapUri, it.mapByteRangeLength, it.mapByteRangeOffset) }.distinct()
        if (audioMaps.size > 1) throw IOException("暂不支持中途切换初始化分片的外置音轨")

        val segmentDir = File(workDir, "segments").also { it.mkdirs() }
        val audioSegmentDir = if (audio != null) File(workDir, "audio-segments").also { it.mkdirs() } else null
        val bytes = AtomicLong(0)
        val done = AtomicLong(0)
        val total = segments.size + audioSegments.size
        val semaphore = Semaphore(maxConcurrent.coerceIn(1, 8))
        val keyCache = ConcurrentHashMap<String, ByteArray>()
        suspend fun keyFor(key: M3u8Key?): ByteArray? {
            if (key == null || !key.isEncrypted) return null
            val uri = key.uri ?: throw IOException("AES-128 密钥地址为空")
            return keyCache[uri] ?: fetchBytesWithRetry(spec, uri).also {
                if (it.size != 16) throw IOException("AES-128 密钥必须是 16 字节")
                keyCache[uri] = it
            }
        }

        suspend fun downloadTrack(list: List<M3u8Segment>, dir: File): Pair<List<File>, File?> {
            val initSegment = list.firstOrNull { it.mapUri != null }
            val init = initSegment?.let { segment ->
                val file = File(dir, "init-${mapCacheKey(segment)}.mp4")
                if (!file.exists() || file.length() == 0L) {
                    val mapKey = segment.mapKey
                    val key = keyFor(mapKey)
                    if (key != null && mapKey?.ivHex == null) {
                        throw IOException("加密初始化分片缺少 IV")
                    }
                    fetchToFile(spec, segment.mapUri!!, file, key,
                        key?.let { Aes128Decryptor.parseIv(mapKey?.ivHex, segment.sequence) },
                        segment.mapByteRangeOffset, segment.mapByteRangeLength)
                }
                file
            }
            val files = coroutineScope {
                list.map { segment ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            context.ensureActive()
                            // Content identity, not filtered list index: changed playlists/filters must not reuse old segments.
                            val file = File(dir, "${cacheKey(segment)}.segment")
                            if (!file.exists() || file.length() == 0L) {
                                val key = keyFor(segment.key)
                                fetchToFile(spec, segment.uri, file, key,
                                    key?.let { Aes128Decryptor.parseIv(segment.key?.ivHex, segment.sequence) },
                                    segment.byteRangeOffset, segment.byteRangeLength)
                            }
                            bytes.addAndGet(file.length())
                            progress?.onProgress(done.incrementAndGet().toInt(), total, bytes.get())
                            file
                        }
                    }
                }.awaitAll()
            }
            return files to init
        }

        progress?.onProgress(0, total, 0)
        val (files, initFile) = downloadTrack(segments, segmentDir)
        val audioTrack = audio?.let { playlist ->
            downloadTrack(playlist.segments, audioSegmentDir ?: error("missing audio dir"))
        }
        context.ensureActive()
        val outputBase = File(target.parentFile, target.nameWithoutExtension)
        target.parentFile?.mkdirs()

        // 外置音轨必须重新封装为单个可播放文件；失败直接抛错，不能只留下视频却报告完成。
        if (audio != null && audioTrack != null) {
            val outcome = (trackMerger ?: M3u8TrackMerger(checkActive = { context.ensureActive() }))
                .merge(
                    listOf(
                        TrackFiles(initFile, files),
                        TrackFiles(audioTrack.second, audioTrack.first),
                    ),
                    outputBase,
                )
            if (outcome.file.length() == 0L) throw IOException("合并后的文件为空")
            return@withContext DownloadResult(
                outcome.file, outcome.file.length(), DownloadEngine.M3U8, buildString {
                    if (filterResult.dropped > 0) append("已过滤 ${filterResult.dropped} 个广告分片")
                    if (filterResult.fallbackToAll) append("（广告过滤命中全部，已回退完整列表）")
                    val label = listOfNotNull(audioRendition.name, audioRendition.language)
                        .map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("/")
                    if (isNotEmpty()) append("；")
                    append("已合并外置音轨")
                    if (label.isNotEmpty()) append("（$label）")
                    outcome.message?.let { if (isNotEmpty()) append("；"); append(it) }
                },
            )
        }

        // 单一 extractor 和原始字节拼接都无法修复跨断点的 PTS，交给 HLS 播放器处理。
        if (!merge || segments.indices.any { it > 0 && segments[it].discontinuity }) {
            val playlist = publishPlaylist(outputBase, media.targetDurationSec, segments, files, initFile) {
                context.ensureActive()
            }
            val reason = if (merge) "时间戳可能不连续，已改存本地播放列表" else "未合并"
            val filtered = if (filterResult.dropped > 0) "已过滤 ${filterResult.dropped} 个广告分片；" else ""
            return@withContext DownloadResult(
                playlist, playlist.length() + bytes.get() + (initFile?.length() ?: 0L), DownloadEngine.M3U8,
                "$filtered$reason：已保留 ${files.size} 个分片，播放列表 ${playlist.name}"
            )
        }
        val outcome = (merger ?: M3u8Merger(checkActive = { context.ensureActive() }))
            .merge(files, outputBase, initFile)
        if (outcome.file.length() == 0L) throw IOException("合并后的文件为空")
        // 即使关闭自动改名，也不能把合并后的二进制文件伪装成 HLS 文本列表。
        val finalFile = if (autoRename || target.extension.lowercase(Locale.ROOT) in setOf("m3u8", "m3u")) {
            outcome.file
        } else {
            val planned = cn.olfact.download.DownloadPolicy.renamePlan(
                outcome.file.absolutePath,
                target.extension
            )
            val dest = planned?.let { File(it) } ?: outcome.file
            if (dest.absolutePath == outcome.file.absolutePath) {
                outcome.file
            } else {
                cn.olfact.download.util.Files.publish(outcome.file, dest) { context.ensureActive() }
            }
        }
        DownloadResult(finalFile, finalFile.length(), DownloadEngine.M3U8, buildString {
            if (filterResult.dropped > 0) append("已过滤 ${filterResult.dropped} 个广告分片")
            if (filterResult.fallbackToAll) append("（广告过滤命中全部，已回退完整列表）")
            outcome.message?.let { if (isNotEmpty()) append("；"); append(it) }
        }.ifEmpty { null })
    }

    private fun validateEncryption(segments: List<M3u8Segment>) {
        segments.forEach { segment ->
            listOfNotNull(segment.key, segment.mapKey).forEach { key ->
                if (key.isEncrypted && (!key.isAes128 || key.uri == null ||
                        (key.keyFormat != null && key.keyFormat != "identity"))) {
                    throw IOException("不支持的 HLS 加密方式：${key.method}")
                }
            }
        }
    }

    private fun publishPlaylist(
        base: File, targetSeconds: Int, segments: List<M3u8Segment>, files: List<File>,
        init: File?, checkActive: () -> Unit,
    ): File {
        val longest = segments.maxOf { it.durationMs }
        val target = maxOf(1L, targetSeconds.toLong(), (longest - 1) / 1000 + 1)
        for (index in 0..9999) {
            checkActive()
            val stem = if (index == 0) base.name else "${base.name}($index)"
            val playlist = File(base.parentFile, "$stem.m3u8")
            val folder = File(base.parentFile, "$stem.segments")
            if (playlist.exists() || folder.exists()) continue
            if (!folder.mkdir()) {
                if (folder.exists()) continue
                throw IOException("无法创建本地分片目录")
            }
            var published = false
            var reserved = false
            try {
                if (!playlist.createNewFile()) continue
                reserved = true
                val prefix = URLEncoder.encode(folder.name, "UTF-8").replace("+", "%20") + "/"
                val staged = File(folder, "index.tmp")
                staged.bufferedWriter().use { writer ->
                    writer.append("#EXTM3U\n#EXT-X-VERSION:${if (init == null) 3 else 6}\n")
                    writer.append("#EXT-X-TARGETDURATION:$target\n")
                    if (init != null) {
                        init.copyTo(File(folder, "init.mp4"))
                        writer.append("#EXT-X-MAP:URI=\"${prefix}init.mp4\"\n")
                    }
                    segments.forEachIndexed { i, segment ->
                        checkActive()
                        val name = i.toString().padStart(4, '0') + if (init == null) ".ts" else ".m4s"
                        files[i].copyTo(File(folder, name))
                        if (segment.discontinuity) writer.append("#EXT-X-DISCONTINUITY\n")
                        val seconds = if (segment.durationMs > 0) segment.durationMs / 1000.0 else target.toDouble()
                        writer.append(String.format(Locale.US, "#EXTINF:%.3f,\n", seconds))
                        writer.append("$prefix$name\n")
                    }
                    writer.append("#EXT-X-ENDLIST\n")
                }
                checkActive()
                // 已用 createNewFile 占名：Windows 的 renameTo 不能覆盖已存在的文件，
                // 先删掉空占位再发布，失败时 finally 会一并清理分片目录。
                if (!playlist.delete() || !staged.renameTo(playlist)) throw IOException("无法发布本地播放列表")
                published = true
                return playlist
            } finally {
                if (!published) {
                    if (reserved) playlist.delete()
                    folder.deleteRecursively()
                }
            }
        }
        throw IOException("无法为本地播放列表分配空闲文件名")
    }

    private suspend fun loadPlaylist(spec: DownloadSpec, url: String): M3u8Playlist =
        Http.execute(client, Http.request(spec, url)) { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}：$url")
            val body = response.body ?: throw IOException("响应为空：$url")
            M3u8Parser.parse(body.string(), response.request.url.toString())
        }

    private suspend fun fetchBytesWithRetry(spec: DownloadSpec, url: String): ByteArray {
        var attempt = 0
        while (true) {
            coroutineContext.ensureActive()
            attempt++
            try {
                return Http.execute(client, Http.request(spec, url)) { response ->
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}：$url")
                    (response.body ?: throw IOException("响应为空：$url")).bytes()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attempt >= MAX_ATTEMPTS) throw e
                delay(RETRY_BASE_DELAY_MS * attempt)
            }
        }
    }

    /** Only fully received/decrypted segments become resumable cache entries. */
    private suspend fun fetchToFile(
        spec: DownloadSpec,
        url: String,
        target: File,
        key: ByteArray?,
        iv: ByteArray?,
        offset: Long?,
        length: Long?,
    ): Long {
        val context = coroutineContext
        val staged = File(target.parentFile, target.name + ".part")
        var attempt = 0
        while (true) {
            context.ensureActive()
            attempt++
            try {
                val end = if (length != null && offset != null) offset + length - 1 else null
                val range = end?.let { "bytes=$offset-$it" }
                Http.execute(client, Http.request(spec, url, range)) { response ->
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}：$url")
                    if (end != null) Http.requireRange(response, offset!!, end)
                    val body = response.body ?: throw IOException("响应为空：$url")
                    val raw = body.byteStream()
                    val input = if (key != null && iv != null) {
                        val cipher = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
                        cipher.init(javax.crypto.Cipher.DECRYPT_MODE,
                            javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.IvParameterSpec(iv))
                        javax.crypto.CipherInputStream(raw, cipher)
                    } else raw
                    input.use { ins ->
                        staged.outputStream().use { outs ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                context.ensureActive()
                                val count = ins.read(buffer)
                                if (count < 0) break
                                outs.write(buffer, 0, count)
                            }
                        }
                    }
                    if (staged.length() == 0L || (key == null && length != null && staged.length() != length)) {
                        throw IOException("分片数据不完整：$url")
                    }
                }
                context.ensureActive()
                if (!staged.renameTo(target)) throw IOException("无法保存分片")
                return target.length()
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

    private fun mapCacheKey(segment: M3u8Segment): String = MessageDigest.getInstance("SHA-256")
        .digest(listOf(segment.mapUri, segment.mapByteRangeOffset, segment.mapByteRangeLength, segment.mapKey)
            .joinToString("|").toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    private fun cacheKey(segment: M3u8Segment): String = MessageDigest.getInstance("SHA-256")
        .digest(segment.toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    companion object {
        private const val MAX_ATTEMPTS = 3
        private const val RETRY_BASE_DELAY_MS = 700L
        private const val MAX_HEIGHT = 1080
    }
}
