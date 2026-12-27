package cn.olfact.download.m3u8

import java.net.URI
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.roundToLong

/**
 * 手写 m3u8 解析：够用、可单测、不引第三方库。
 * 支持 master / media、AES-128 密钥、EXT-X-MAP、BYTERANGE、CUE-OUT 广告区间。
 */
object M3u8Parser {

    fun parse(content: String, baseUrl: String): M3u8Playlist {
        val text = content.removePrefix("\uFEFF")
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        require(lines.firstOrNull()?.startsWith("#EXTM3U") == true) { "不是有效的 m3u8 文件" }

        val variants = mutableListOf<M3u8Variant>()
        val segments = mutableListOf<M3u8Segment>()
        val externalAudioGroupIds = linkedSetOf<String>()
        val audioRenditions = mutableListOf<M3u8Rendition>()

        var targetDuration = 0
        var mediaSequence = 0L
        var ended = false
        var pendingVariant: M3u8Variant? = null
        var pendingDurationMs = -1L
        var pendingTitle: String? = null
        var pendingDiscontinuity = false
        var pendingByteRangeLength: Long? = null
        var pendingByteRangeOffset: Long? = null
        var currentKey: M3u8Key? = null
        var currentMap: String? = null
        var currentMapKey: M3u8Key? = null
        var mapRangeLength: Long? = null
        var mapRangeOffset: Long? = null
        var lastRangeUri: String? = null
        var lastRangeEnd: Long? = null
        var adStart = 0
        var adRemainingMs = 0L
        var programTimeMs: Long? = null
        var pendingDateRange: Map<String, String>? = null
        // 直到区间确实闭合才标记；错误的大时长不能把剩下整部片截掉。
        fun finishBreak() {
            for (i in adStart until segments.size) segments[i] = segments[i].copy(adBreak = true)
            adRemainingMs = 0L
        }
        var sequence = 0L
        var hasEncryption = false

        for (line in lines) {
            when {
                line.startsWith("#EXT-X-STREAM-INF") -> {
                    pendingVariant = parseVariant(line)
                }

                line.startsWith("#EXT-X-TARGETDURATION") -> {
                    targetDuration = attribute(line).toIntOrNull() ?: 0
                }

                line.startsWith("#EXT-X-MEDIA-SEQUENCE") -> {
                    mediaSequence = attribute(line).toLongOrNull() ?: 0L
                    sequence = mediaSequence
                }

                line.startsWith("#EXT-X-ENDLIST") -> ended = true

                line.startsWith("#EXT-X-DISCONTINUITY") && !line.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE") -> {
                    pendingDiscontinuity = true
                }

                line.startsWith("#EXT-X-KEY") -> {
                    currentKey = parseKey(line, baseUrl)
                    if (currentKey?.isEncrypted == true) hasEncryption = true
                }

                line.startsWith("#EXT-X-MEDIA:") -> {
                    val attrs = parseAttributes(line.substringAfter(':'))
                    val type = attrs["TYPE"].orEmpty().uppercase(Locale.ROOT)
                    val rendition = M3u8Rendition(
                        type = type,
                        groupId = attrs["GROUP-ID"],
                        name = attrs["NAME"],
                        uri = attrs["URI"]?.takeIf { it.isNotBlank() }?.let { resolve(baseUrl, it) },
                        default = attrs["DEFAULT"].equals("YES", ignoreCase = true),
                        autoselect = attrs["AUTOSELECT"].equals("YES", ignoreCase = true),
                        language = attrs["LANGUAGE"],
                        channels = attrs["CHANNELS"],
                    )
                    if (type == "AUDIO" && !rendition.uri.isNullOrBlank()) {
                        audioRenditions += rendition
                        rendition.groupId?.let(externalAudioGroupIds::add)
                    }
                }

                line.startsWith("#EXT-X-MAP") -> {
                    val attrs = parseAttributes(line.substringAfter(':'))
                    currentMap = attrs["URI"]?.let { resolve(baseUrl, it) }
                    currentMapKey = currentKey
                    val range = attrs["BYTERANGE"]
                    mapRangeLength = range?.substringBefore('@')?.toLongOrNull()
                    mapRangeOffset = range?.substringAfter('@', "0")?.toLongOrNull()
                    if (range != null) requireValidRange(mapRangeLength, mapRangeOffset)
                }

                line.startsWith("#EXT-X-BYTERANGE") -> {
                    val value = attribute(line)
                    val length = value.substringBefore('@').toLongOrNull()
                    val offset = value.substringAfter('@', "").toLongOrNull()
                    pendingByteRangeLength = length
                    pendingByteRangeOffset = offset
                }

                line.startsWith("#EXTINF") -> {
                    val value = attribute(line).substringBefore(',').trim()
                    pendingDurationMs = durationMs(value) ?: 0L
                    pendingTitle = attribute(line).substringAfter(',', "").trim().ifEmpty { null }
                }

                line.startsWith("#EXT-X-PROGRAM-DATE-TIME:") -> programTimeMs = parseHlsDate(attribute(line))

                line == "#EXT-X-CUE-OUT" || line.startsWith("#EXT-X-CUE-OUT:") -> {
                    pendingDateRange = null
                    adStart = segments.size
                    adRemainingMs = cueOutDurationMs(line) ?: 0L
                }

                line.startsWith("#EXT-X-CUE-IN") -> {
                    pendingDateRange = null
                    if (adRemainingMs > 0) finishBreak()
                }

                line.startsWith("#EXT-X-DATERANGE") -> {
                    val attrs = parseAttributes(line.substringAfter(':'))
                    if (isExplicitAdDaterange(attrs)) {
                        pendingDateRange = attrs
                        adRemainingMs = 0L
                    }
                }

                line.startsWith("#") -> Unit // 其它标签忽略

                else -> {
                    // 普通行：要么是 variant，要么是分片
                    val variant = pendingVariant
                    if (variant != null) {
                        variants += variant.copy(uri = resolve(baseUrl, line))
                        pendingVariant = null
                    } else {
                        val duration = if (pendingDurationMs >= 0) pendingDurationMs else 0L
                        pendingDateRange?.let { attrs ->
                            adStart = segments.size
                            adRemainingMs = daterangeDurationMs(attrs, programTimeMs) ?: 0L
                            pendingDateRange = null
                        }
                        programTimeMs = programTimeMs?.takeIf { duration > 0 && it <= Long.MAX_VALUE - duration }?.plus(duration)
                        val uri = resolve(baseUrl, line)
                        val rangeLength = pendingByteRangeLength
                        val rangeOffset = if (rangeLength != null) {
                            pendingByteRangeOffset ?: lastRangeEnd?.takeIf { lastRangeUri == uri }
                        } else null
                        if (rangeLength != null) requireValidRange(rangeLength, rangeOffset)
                        segments += M3u8Segment(
                            uri = uri,
                            durationMs = duration,
                            sequence = sequence,
                            discontinuity = pendingDiscontinuity,
                            key = currentKey,
                            mapUri = currentMap,
                            byteRangeLength = pendingByteRangeLength,
                            byteRangeOffset = rangeOffset,
                            mapByteRangeLength = mapRangeLength,
                            mapByteRangeOffset = mapRangeOffset,
                            mapKey = currentMapKey,
                            title = pendingTitle,
                        )
                        lastRangeUri = if (rangeLength != null) uri else null
                        lastRangeEnd = if (rangeLength != null && rangeOffset != null) rangeOffset + rangeLength else null
                        sequence++
                        pendingDurationMs = -1L
                        pendingTitle = null
                        pendingDiscontinuity = false
                        pendingByteRangeLength = null
                        pendingByteRangeOffset = null
                        if (duration <= 0 || duration > adRemainingMs) {
                            adRemainingMs = 0L // 缺时长或横跨广告结束点，不能安全剪切。
                        } else {
                            adRemainingMs -= duration
                            if (adRemainingMs == 0L) finishBreak()
                        }
                    }
                }
            }
        }

        val isMaster = variants.isNotEmpty() && segments.isEmpty()
        return M3u8Playlist(
            url = baseUrl,
            isMaster = isMaster,
            variants = variants,
            segments = segments,
            targetDurationSec = targetDuration,
            mediaSequence = mediaSequence,
            ended = ended,
            totalDurationMs = segments.sumOf { it.durationMs },
            hasEncryption = hasEncryption,
            externalAudioGroupIds = externalAudioGroupIds,
            audioRenditions = audioRenditions,
        )
    }

    private fun requireValidRange(length: Long?, offset: Long?) {
        require(length != null && length > 0 && offset != null && offset >= 0 && offset <= Long.MAX_VALUE - length) {
            "无效的 HLS 字节范围"
        }
    }

    private fun parseVariant(line: String): M3u8Variant {
        val attrs = parseAttributes(line.substringAfter(':', ""))
        return M3u8Variant(
            uri = "",
            bandwidth = attrs["BANDWIDTH"]?.toLongOrNull() ?: 0L,
            resolution = attrs["RESOLUTION"],
            codecs = attrs["CODECS"],
            frameRate = attrs["FRAME-RATE"]?.toDoubleOrNull(),
            audioGroupId = attrs["AUDIO"],
        )
    }

    private fun parseKey(line: String, baseUrl: String): M3u8Key {
        val attrs = parseAttributes(line.substringAfter(':', ""))
        val method = attrs["METHOD"] ?: "NONE"
        return M3u8Key(
            method = method,
            uri = attrs["URI"]?.let { resolve(baseUrl, it) },
            ivHex = attrs["IV"],
            keyFormat = attrs["KEYFORMAT"],
        )
    }

    /** CUE-OUT 的可确定时长：支持 `#EXT-X-CUE-OUT:30` 与 `#EXT-X-CUE-OUT:DURATION=30`；拿不到返回 null。 */
    private fun cueOutDurationMs(line: String): Long? {
        val value = attribute(line)
        return durationMs(value) ?: durationMs(parseAttributes(value)["DURATION"])
    }

    private fun durationMs(value: String?): Long? = value?.toDoubleOrNull()?.times(1000)
        ?.takeIf { it >= 1 && it < Long.MAX_VALUE }?.roundToLong()

    /** 绝对日期只能对齐媒体时间，不能用下载时钟，也不能假设标签紧挨对应分片。 */
    private fun daterangeDurationMs(attrs: Map<String, String>, programTimeMs: Long?): Long? {
        val duration = durationMs(attrs["DURATION"])
        if ("START-DATE" !in attrs && "END-DATE" !in attrs) return duration
        val start = parseHlsDate(attrs["START-DATE"]) ?: return null
        if (start != programTimeMs) return null
        if ("END-DATE" !in attrs) return duration
        val end = parseHlsDate(attrs["END-DATE"]) ?: return null
        return (end - start).takeIf { it > 0 && ("DURATION" !in attrs || duration == it) }
    }

    /**
     * 解析 DATERANGE 的 ISO 8601 时间（如 `2010-02-19T14:54:23.031+08:00`）。
     * 不用 java.time：模块 minSdk 24，未开 desugaring 时 API 24/25 会崩。
     */
    private fun parseHlsDate(raw: String?): Long? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return HLS_DATE_PATTERNS.firstNotNullOfOrNull { pattern ->
            val format = SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }
            val position = ParsePosition(0)
            format.parse(text, position)?.time?.takeIf { position.index == text.length }
        }
    }

    private fun attribute(line: String): String = line.substringAfter(':', "").trim()

    private val AD_DATERANGE_TOKEN = Regex(
        "(?:ad|ads|advert|adverts|advertise|advertised|advertisement|advertisements|advertising|" +
            "adbreak|admarker|adserver|adservice|adstream|preroll|midroll|postroll|" +
            "sponsor|sponsored|commercial|commercials)\\d*"
    )

    private val HLS_DATE_PATTERNS = listOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
        "yyyy-MM-dd'T'HH:mm:ssXXX",
    )

    /**
     * DATERANGE 的 ID/CLASS 是任意字符串（UUID、broadcast、download 都合法）。只有明确的广告词
     * 才构成广告语义，避免普通元数据把后续分片一直标成广告。
     */
    private fun isExplicitAdDaterange(attrs: Map<String, String>): Boolean {
        val xAd = attrs["X-AD"]
        if (xAd != null && !xAd.equals("false", ignoreCase = true) && xAd != "0") return true
        return listOfNotNull(attrs["CLASS"], attrs["ID"]).any { value ->
            value.split(Regex("[^A-Za-z0-9]+")).any { token ->
                token.isNotEmpty() && AD_DATERANGE_TOKEN.matches(token.lowercase(Locale.ROOT))
            }
        }
    }

    /** 解析 `A=1,B="x,y"`；引号内的逗号不切。 */
    fun parseAttributes(raw: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        var index = 0
        val length = raw.length
        while (index < length) {
            while (index < length && (raw[index] == ',' || raw[index] == ' ')) index++
            if (index >= length) break
            val keyStart = index
            while (index < length && raw[index] != '=') index++
            if (index >= length) break
            val key = raw.substring(keyStart, index).trim()
            index++ // skip '='
            val value: String
            if (index < length && raw[index] == '"') {
                index++
                val valueStart = index
                while (index < length && raw[index] != '"') index++
                value = raw.substring(valueStart, index)
                if (index < length) index++ // closing quote
            } else {
                val valueStart = index
                while (index < length && raw[index] != ',') index++
                value = raw.substring(valueStart, index).trim()
            }
            if (key.isNotEmpty()) result[key] = value
        }
        return result
    }

    fun resolve(baseUrl: String, reference: String): String {
        if (reference.startsWith("http://") || reference.startsWith("https://")) return reference
        return runCatching { URI(baseUrl).resolve(reference).toString() }.getOrDefault(reference)
    }
}
