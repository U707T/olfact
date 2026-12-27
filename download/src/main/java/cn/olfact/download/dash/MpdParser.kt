package cn.olfact.download.dash

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.ceil

/**
 * 手写静态 DASH MPD 解析：覆盖常见 VOD 清单，不引第三方库。
 *
 * 支持：单 Period、静态（type=static）、多层 BaseURL、SegmentTemplate
 * （`$Number$` / `$Time$` / `$RepresentationID$` / `$Bandwidth$`，含数字宽度格式与 `$$` 转义）、
 * `SegmentTimeline`（含 r=-1 重复）、SegmentList。
 *
 * 明确拒绝（抛 [IllegalArgumentException]）：直播/动态 MPD、多 Period、DRM（ContentProtection）、
 * SegmentBase/SegmentIndex、带 mediaRange 的 SegmentList、非 MP4 容器、缺少时长且无法确定分片数的模板。
 */
object MpdParser {

    fun parse(content: String, manifestUrl: String): MpdManifest {
        val text = content.removePrefix("\uFEFF").trim()
        require(text.isNotEmpty()) { "MPD 内容为空" }
        val root = try {
            parseXml(text).documentElement
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: Exception) {
            throw IllegalArgumentException("MPD 解析失败：${e.message ?: "XML 格式错误"}", e)
        }
        require(root != null && root.tagName == "MPD") { "不是有效的 DASH MPD 文件" }
        val type = root.attr("type").ifBlank { "static" }
        require(type.equals("static", ignoreCase = true)) { "暂不支持直播或动态 DASH（MPD type=$type）" }
        require(descendants(root, "ContentProtection").isEmpty()) { "暂不支持带 DRM/内容保护的 DASH" }
        val periods = childElements(root, "Period")
        require(periods.isNotEmpty()) { "MPD 里没有 Period" }
        require(periods.size == 1) { "暂不支持多 Period 的 DASH" }
        val period = periods.single()
        val mpdBase = resolveBase(manifestUrl, root)
        val periodBase = resolveBase(mpdBase, period)
        val totalDurationSec = parseIsoDuration(period.attr("duration"))
            ?: parseIsoDuration(root.attr("mediaPresentationDuration"))

        val videos = ArrayList<MpdTrack>()
        val audios = ArrayList<MpdTrack>()
        childElements(period, "AdaptationSet").forEach { adaptation ->
            val adaptationBase = resolveBase(periodBase, adaptation)
            val adaptationMime = adaptation.attr("mimeType").ifBlank { null }
            val adaptationContentType = adaptation.attr("contentType").ifBlank { null }
            childElements(adaptation, "Representation").forEach { representation ->
                val repBase = resolveBase(adaptationBase, representation)
                val mime = representation.attr("mimeType").ifBlank { adaptationMime }
                val codecs = representation.attr("codecs").ifBlank { adaptation.attr("codecs").ifBlank { null } }
                val kind = classify(mime, adaptationContentType, codecs) ?: return@forEach
                require(isMp4Container(mime)) { "暂不支持该类型的 DASH 媒体：${mime ?: "未知容器"}" }
                val track = buildTrack(kind, representation, adaptation, repBase, totalDurationSec, mime, codecs)
                when (kind) {
                    MpdTrackKind.VIDEO -> videos += track
                    MpdTrackKind.AUDIO -> audios += track
                }
            }
        }
        val bestVideo = videos.maxWithOrNull(
            compareBy<MpdTrack> { it.height }.thenBy { it.bandwidth }.thenBy { it.width }
        )
        val bestAudio = audios.maxByOrNull { it.bandwidth }
        require(bestVideo != null || bestAudio != null) { "MPD 里没有可下载的视频或音频轨道" }
        return MpdManifest(video = bestVideo, audio = bestAudio)
    }

    // ---------- 轨道构建 ----------

    private fun buildTrack(
        kind: MpdTrackKind,
        representation: Element,
        adaptation: Element,
        baseUrl: String,
        totalDurationSec: Double?,
        mimeType: String?,
        codecs: String?,
    ): MpdTrack {
        val id = representation.attr("id").ifBlank { "1" }
        val bandwidth = representation.attr("bandwidth").toLongOrNull() ?: 0L
        val width = representation.attr("width").toIntOrNull() ?: 0
        val height = representation.attr("height").toIntOrNull() ?: 0
        val template = templateSpec(adaptation, representation)
        val segmentList = childElements(representation, "SegmentList").firstOrNull()
            ?: childElements(adaptation, "SegmentList").firstOrNull()
        val built: Pair<String?, List<MpdSegment>> = when {
            template != null -> expandTemplate(template, baseUrl, id, bandwidth, totalDurationSec)
            segmentList != null -> expandSegmentList(segmentList, baseUrl, id, bandwidth)
            else -> {
                val hasSegmentBase = childElements(representation, "SegmentBase").isNotEmpty() ||
                    childElements(adaptation, "SegmentBase").isNotEmpty() ||
                    descendants(representation, "SegmentIndex").isNotEmpty() ||
                    descendants(adaptation, "SegmentIndex").isNotEmpty()
                if (hasSegmentBase) {
                    throw IllegalArgumentException("暂不支持 SegmentBase/SegmentIndex 类型的 DASH 分片")
                }
                throw IllegalArgumentException("MPD 中没有可用的分片信息（Representation id=$id）")
            }
        }
        return MpdTrack(
            kind = kind,
            id = id,
            bandwidth = bandwidth,
            width = width,
            height = height,
            codecs = codecs,
            mimeType = mimeType,
            initializationUrl = built.first,
            segments = built.second,
        )
    }

    /** 把 AdaptationSet 与 Representation 两级的 SegmentTemplate 属性合并（后者覆盖前者）。 */
    private fun templateSpec(adaptation: Element, representation: Element): TemplateSpec? {
        val adaptationTemplate = childElements(adaptation, "SegmentTemplate").firstOrNull()
        val representationTemplate = childElements(representation, "SegmentTemplate").firstOrNull()
        if (adaptationTemplate == null && representationTemplate == null) return null
        val attributes = LinkedHashMap<String, String>()
        adaptationTemplate?.let { attributes.putAll(attributesOf(it)) }
        representationTemplate?.let { attributes.putAll(attributesOf(it)) }
        val timeline = representationTemplate?.let { childElements(it, "SegmentTimeline").firstOrNull() }
            ?: adaptationTemplate?.let { childElements(it, "SegmentTimeline").firstOrNull() }
        return TemplateSpec(attributes, timeline)
    }

    private class TemplateSpec(val attributes: Map<String, String>, val timeline: Element?) {
        fun attr(name: String): String = attributes[name].orEmpty()
    }

    private fun expandTemplate(
        template: TemplateSpec,
        baseUrl: String,
        repId: String,
        bandwidth: Long,
        totalDurationSec: Double?,
    ): Pair<String?, List<MpdSegment>> {
        val mediaTemplate = template.attr("media").ifBlank {
            throw IllegalArgumentException("SegmentTemplate 缺少 media 属性")
        }
        val initTemplate = template.attr("initialization").ifBlank { null }
        val startNumber = template.attr("startNumber").toLongOrNull()?.takeIf { it >= 0 } ?: 1L
        val timescale = template.attr("timescale").toLongOrNull()?.takeIf { it > 0 } ?: 1L
        val duration = template.attr("duration").toLongOrNull()?.takeIf { it > 0 }
        val initUrl = initTemplate?.let { resolve(baseUrl, substituteUrl(it, repId, bandwidth, null, null)) }
        val segments = ArrayList<MpdSegment>()
        val timeline = template.timeline
        when {
            timeline != null -> {
                val entries = timelineEntries(timeline, totalDurationSec, timescale)
                entries.forEachIndexed { index, entry ->
                    val number = startNumber + index
                    val url = resolve(baseUrl, substituteUrl(mediaTemplate, repId, bandwidth, number, entry.first))
                    segments += MpdSegment(url, index.toLong())
                }
            }
            hasToken(mediaTemplate, "Time") -> {
                throw IllegalArgumentException("SegmentTemplate 使用 \$Time\$ 时必须提供 SegmentTimeline")
            }
            duration != null -> {
                val seconds = totalDurationSec
                    ?: throw IllegalArgumentException("MPD 缺少媒体时长，无法计算 SegmentTemplate 的分片数量")
                val count = ceil(seconds * timescale / duration).toLong().coerceAtLeast(1L)
                require(count <= MAX_SEGMENTS) { "DASH 分片数量过多：$count" }
                for (i in 0 until count) {
                    val number = startNumber + i
                    val url = resolve(baseUrl, substituteUrl(mediaTemplate, repId, bandwidth, number, null))
                    segments += MpdSegment(url, i)
                }
            }
            else -> throw IllegalArgumentException("SegmentTemplate 缺少 duration 或 SegmentTimeline")
        }
        require(segments.isNotEmpty()) { "SegmentTemplate 没有生成任何分片" }
        return initUrl to segments
    }

    private fun expandSegmentList(
        list: Element,
        baseUrl: String,
        repId: String,
        bandwidth: Long,
    ): Pair<String?, List<MpdSegment>> {
        val init = childElements(list, "Initialization").firstOrNull()
            ?.attr("sourceURL")?.ifBlank { null }
        val initUrl = init?.let { resolve(baseUrl, substituteUrl(it, repId, bandwidth, null, null)) }
        val urls = childElements(list, "SegmentURL")
        require(urls.isNotEmpty()) { "SegmentList 里没有 SegmentURL" }
        val segments = urls.mapIndexed { index, element ->
            require(element.attr("mediaRange").isBlank()) { "暂不支持带 mediaRange 的 DASH SegmentList" }
            val media = element.attr("media").ifBlank { throw IllegalArgumentException("SegmentURL 缺少 media 属性") }
            MpdSegment(resolve(baseUrl, substituteUrl(media, repId, bandwidth, index + 1L, null)), index.toLong())
        }
        return initUrl to segments
    }

    // ---------- SegmentTimeline ----------

    private fun timelineEntries(
        timeline: Element,
        totalDurationSec: Double?,
        timescale: Long,
    ): List<Pair<Long, Long>> {
        val sElements = childElements(timeline, "S")
        require(sElements.isNotEmpty()) { "SegmentTimeline 里没有 S 元素" }
        val entries = ArrayList<Pair<Long, Long>>()
        var time = 0L
        sElements.forEachIndexed { index, s ->
            s.attr("t").toLongOrNull()?.let { time = it }
            val duration = s.attr("d").toLongOrNull()?.takeIf { it > 0 }
                ?: throw IllegalArgumentException("SegmentTimeline 的 S 缺少 d 属性")
            var repeat = s.attr("r").toLongOrNull() ?: 0L
            if (repeat < 0) {
                val nextStart = sElements.getOrNull(index + 1)?.attr("t")?.toLongOrNull()
                repeat = when {
                    nextStart != null -> ((nextStart - time) / duration - 1).coerceAtLeast(0)
                    totalDurationSec != null ->
                        (ceil(totalDurationSec * timescale / duration).toLong() - 1).coerceAtLeast(0)
                    else -> throw IllegalArgumentException("SegmentTimeline 的重复次数无法确定")
                }
            }
            require(repeat < MAX_SEGMENTS && entries.size + repeat + 1 <= MAX_SEGMENTS) {
                "DASH 分片数量过多"
            }
            for (i in 0..repeat) {
                entries += time to duration
                if (time > Long.MAX_VALUE - duration) throw IllegalArgumentException("SegmentTimeline 时间溢出")
                time += duration
            }
        }
        return entries
    }

    // ---------- URL 模板 ----------

    private fun hasToken(template: String, token: String): Boolean =
        Regex("\\\$" + token + "(?:%[^$]*)?\\\$").containsMatchIn(template)

    /** 展开 DASH URL 模板：`$RepresentationID$`、`$Bandwidth$`、`$Number$`、`$Time$`（支持 `%05d` 宽度格式）。 */
    fun substituteUrl(
        template: String,
        repId: String,
        bandwidth: Long,
        number: Long?,
        time: Long?,
    ): String {
        var out = template
        out = Regex("\\\$RepresentationID(?:%[^$]*)?\\\$").replace(out) { repId }
        out = Regex("\\\$Bandwidth(?:%[^$]*)?\\\$").replace(out) { bandwidth.toString() }
        if (number != null) {
            out = Regex("\\\$Number(?:%0?(\\d+)d)?\\\$").replace(out) { match ->
                numberToken(match.groupValues[1], number)
            }
        }
        if (time != null) {
            out = Regex("\\\$Time(?:%0?(\\d+)d)?\\\$").replace(out) { match ->
                numberToken(match.groupValues[1], time)
            }
        }
        return out.replace("\$\$", "\$")
    }

    private fun numberToken(width: String, value: Long): String {
        val digits = width.toIntOrNull() ?: return value.toString()
        return String.format(java.util.Locale.US, "%0${digits}d", value)
    }

    // ---------- 类型判定 ----------

    private fun classify(mime: String?, contentType: String?, codecs: String?): MpdTrackKind? {
        val m = mime?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        val c = contentType?.trim()?.lowercase().orEmpty()
        if (m.startsWith("video/") || c == "video") return MpdTrackKind.VIDEO
        if (m.startsWith("audio/") || c == "audio") return MpdTrackKind.AUDIO
        if (m.isNotEmpty() || c.isNotEmpty()) return null // 字幕/图片等 AdaptationSet 忽略
        val firstCodec = codecs?.substringBefore(',')?.trim()?.lowercase().orEmpty()
        return when {
            firstCodec.startsWith("avc") || firstCodec.startsWith("hev") || firstCodec.startsWith("hvc") ||
                firstCodec.startsWith("vp") || firstCodec.startsWith("av01") -> MpdTrackKind.VIDEO
            firstCodec.startsWith("mp4a") || firstCodec.startsWith("ac-3") || firstCodec.startsWith("ec-3") ||
                firstCodec.startsWith("opus") || firstCodec.startsWith("vorbis") || firstCodec.startsWith("flac") ->
                MpdTrackKind.AUDIO
            else -> null
        }
    }

    private fun isMp4Container(mime: String?): Boolean {
        val m = mime?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        return m.isEmpty() || m in MP4_MIMES
    }

    // ---------- BaseURL ----------

    private fun resolveBase(parent: String, element: Element): String {
        val raw = childElements(element, "BaseURL").firstOrNull()?.textContent?.trim().orEmpty()
        return if (raw.isEmpty()) parent else resolve(parent, raw)
    }

    private fun resolve(baseUrl: String, reference: String): String {
        if (reference.startsWith("http://", ignoreCase = true) ||
            reference.startsWith("https://", ignoreCase = true)) return reference
        return runCatching { java.net.URI(baseUrl).resolve(reference).toString() }.getOrDefault(reference)
    }

    // ---------- XML ----------

    private fun parseXml(text: String): Document {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = false
        factory.isExpandEntityReferences = false
        runCatching { factory.isXIncludeAware = false }
        runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching { factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        val builder = factory.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> InputSource(StringReader("")) }
        builder.setErrorHandler(object : ErrorHandler {
            override fun warning(exception: SAXParseException) = Unit
            override fun error(exception: SAXParseException) = throw exception
            override fun fatalError(exception: SAXParseException) = throw exception
        })
        return builder.parse(InputSource(StringReader(text)))
    }

    private fun Element.attr(name: String): String = getAttribute(name).orEmpty().trim()

    private fun attributesOf(element: Element): Map<String, String> {
        val attributes = element.attributes
        val map = LinkedHashMap<String, String>()
        for (i in 0 until attributes.length) {
            val item = attributes.item(i) ?: continue
            map[item.nodeName] = item.nodeValue.orEmpty().trim()
        }
        return map
    }

    private fun childElements(parent: Element, tag: String): List<Element> {
        val result = ArrayList<Element>()
        val nodes = parent.childNodes
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            if (node.nodeType == Node.ELEMENT_NODE && (node as Element).tagName == tag) result += node
        }
        return result
    }

    private fun descendants(parent: Element, tag: String): List<Element> {
        val result = ArrayList<Element>()
        fun walk(element: Element) {
            val nodes = element.childNodes
            for (i in 0 until nodes.length) {
                val node = nodes.item(i)
                if (node.nodeType == Node.ELEMENT_NODE) {
                    val child = node as Element
                    if (child.tagName == tag) result += child
                    walk(child)
                }
            }
        }
        walk(parent)
        return result
    }

    // ---------- ISO 8601 时长 ----------

    private val ISO_DURATION = Regex(
        """^P(?:(\d+(?:\.\d+)?)D)?(?:T(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?)?$"""
    )

    private fun parseIsoDuration(raw: String): Double? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val match = ISO_DURATION.matchEntire(text) ?: return null
        if (match.groupValues.drop(1).all { it.isEmpty() }) return null
        val days = match.groupValues[1].toDoubleOrNull() ?: 0.0
        val hours = match.groupValues[2].toDoubleOrNull() ?: 0.0
        val minutes = match.groupValues[3].toDoubleOrNull() ?: 0.0
        val seconds = match.groupValues[4].toDoubleOrNull() ?: 0.0
        return days * 86400 + hours * 3600 + minutes * 60 + seconds
    }

    private val MP4_MIMES = setOf("video/mp4", "audio/mp4", "application/mp4")
    private const val MAX_SEGMENTS = 100_000L
}
