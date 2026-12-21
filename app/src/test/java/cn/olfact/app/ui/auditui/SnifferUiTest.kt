package cn.olfact.app.ui.auditui

import cn.olfact.app.ui.player.SnifferUi
import cn.olfact.app.ui.player.SnifferUi.CategoryFilter
import cn.olfact.app.ui.player.SnifferUi.Sort
import cn.olfact.core.api.MediaItem
import cn.olfact.core.api.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「嗅探结果」面板纯逻辑测试：分类、可播放判断、搜索、排序、计数、展示文案、cURL 与请求头脱敏。
 * 不依赖 Android / player 模块（[SnifferUi] 只引 MediaItem 契约与 JDK）。
 */
class SnifferUiTest {

    private fun item(
        url: String = "https://cdn.example.com/video.mp4",
        type: MediaType = MediaType.OTHER,
        title: String? = null,
        pageUrl: String? = "https://site.example.com/watch",
        pageTitle: String? = null,
        mimeType: String? = null,
        contentLength: Long? = null,
        durationMs: Long? = null,
        headers: Map<String, String> = emptyMap(),
        isEncrypted: Boolean = false,
        extras: Map<String, String> = emptyMap(),
    ) = MediaItem(
        url = url, type = type, title = title, pageUrl = pageUrl, pageTitle = pageTitle,
        mimeType = mimeType, contentLength = contentLength, durationMs = durationMs,
        headers = headers, isEncrypted = isEncrypted, extras = extras,
    )

    // ------------------------------------------------------------------ 分类

    @Test
    fun categoryUsesExtrasWireValueFirst() {
        val json = item(url = "https://api.example.com/x.mp4", mimeType = "video/mp4", extras = mapOf("category" to "xhr"))
        assertEquals(CategoryFilter.XHR, SnifferUi.categoryOf(json))
        // style / font 归入「其他」
        assertEquals(CategoryFilter.OTHER, SnifferUi.categoryOf(item(extras = mapOf("category" to "style"))))
        assertEquals(CategoryFilter.OTHER, SnifferUi.categoryOf(item(extras = mapOf("category" to "font"))))
        assertEquals(CategoryFilter.OTHER, SnifferUi.categoryOf(item(extras = mapOf("category" to "other"))))
        // 未知 wire 值回落到类型/扩展名推断
        assertEquals(CategoryFilter.VIDEO, SnifferUi.categoryOf(item(type = MediaType.MP4, extras = mapOf("category" to "bogus"))))
    }

    @Test
    fun categoryFallsBackToMediaTypeThenExtensionThenMime() {
        assertEquals(CategoryFilter.VIDEO, SnifferUi.categoryOf(item(type = MediaType.HLS, url = "https://c.example/live")))
        assertEquals(CategoryFilter.VIDEO, SnifferUi.categoryOf(item(type = MediaType.DASH)))
        assertEquals(CategoryFilter.VIDEO, SnifferUi.categoryOf(item(type = MediaType.MP4)))
        assertEquals(CategoryFilter.AUDIO, SnifferUi.categoryOf(item(type = MediaType.AUDIO)))
        assertEquals(CategoryFilter.VIDEO, SnifferUi.categoryOf(item(url = "https://c.example/a/seg-1.TS?token=1")))
        assertEquals(CategoryFilter.AUDIO, SnifferUi.categoryOf(item(url = "https://c.example/song.M4A")))
        assertEquals(CategoryFilter.IMAGE, SnifferUi.categoryOf(item(url = "https://c.example/p.JPG")))
        assertEquals(CategoryFilter.DOCUMENT, SnifferUi.categoryOf(item(url = "https://c.example/doc.pdf")))
        assertEquals(CategoryFilter.SCRIPT, SnifferUi.categoryOf(item(url = "https://c.example/app.js")))
        // 无扩展名、无 MIME、无 category 的裸地址无法判断，归「其他」
        assertEquals(CategoryFilter.OTHER, SnifferUi.categoryOf(item(url = "https://api.example.com/v1/feed")))
        assertEquals(CategoryFilter.XHR, SnifferUi.categoryOf(item(url = "https://api.example.com/v1/feed", mimeType = "application/json; charset=utf-8")))
        assertEquals(CategoryFilter.IMAGE, SnifferUi.categoryOf(item(url = "https://c.example/img", mimeType = "image/webp")))
        assertEquals(CategoryFilter.OTHER, SnifferUi.categoryOf(item(url = "https://c.example/unknown.bin")))
        // 上报来源兜底：xhr / fetch → 接口
        assertEquals(CategoryFilter.XHR, SnifferUi.categoryOf(item(url = "https://api.example.com/thing", extras = mapOf("detectedBy" to "fetch"))))
        assertEquals(CategoryFilter.OTHER, SnifferUi.categoryOf(item(url = "https://api.example.com/thing", extras = mapOf("detectedBy" to "dom"))))
        // extras["ext"] 优先于 URL 扩展名
        assertEquals(CategoryFilter.IMAGE, SnifferUi.categoryOf(item(url = "https://c.example/download?id=1", extras = mapOf("ext" to "png"))))
    }

    @Test
    fun blobAndDataUrlsAreNotMisclassifiedByTheirPayload() {
        val blob = item(url = "blob:https://site.example.com/abc-def", extras = mapOf("category" to "video", "mse" to "1"))
        assertEquals(CategoryFilter.VIDEO, SnifferUi.categoryOf(blob))
        assertTrue(SnifferUi.isBlobStream(blob))
        assertEquals("", SnifferUi.extOf(blob))
        assertFalse(SnifferUi.isBlobStream(item(url = "https://c.example/v.mp4")))
    }

    // ------------------------------------------------------------------ 可播放

    @Test
    fun playableFollowsMediaTypeOnly() {
        assertTrue(SnifferUi.isPlayable(item(type = MediaType.HLS)))
        assertTrue(SnifferUi.isPlayable(item(type = MediaType.DASH)))
        assertTrue(SnifferUi.isPlayable(item(type = MediaType.MP4)))
        assertTrue(SnifferUi.isPlayable(item(type = MediaType.AUDIO)))
        // .ts 分片 / blob 即使类别是视频也不可播放
        val segment = item(url = "https://c.example/seg.ts", extras = mapOf("category" to "video"))
        assertEquals(CategoryFilter.VIDEO, SnifferUi.categoryOf(segment))
        assertFalse(SnifferUi.isPlayable(segment))
        assertFalse(SnifferUi.isPlayable(item(url = "blob:https://site.example.com/x", extras = mapOf("category" to "video", "mse" to "1"))))
    }

    // ------------------------------------------------------------------ 搜索

    @Test
    fun queryMatchesTitleUrlTypeCategoryAndHostIgnoringCase() {
        val video = item(
            url = "https://cdn.example.com/Movies/My%20Film.mp4?token=abc",
            type = MediaType.MP4,
            title = "My Film 1080p",
            mimeType = "video/mp4",
            extras = mapOf("category" to "video", "ext" to "mp4"),
        )
        assertTrue(SnifferUi.matchesQuery(video, ""))
        assertTrue(SnifferUi.matchesQuery(video, "   "))
        assertTrue(SnifferUi.matchesQuery(video, "film"))
        assertTrue(SnifferUi.matchesQuery(video, "MOVIES"))
        assertTrue(SnifferUi.matchesQuery(video, "cdn.example.com"))
        assertTrue(SnifferUi.matchesQuery(video, "mp4"))
        assertTrue(SnifferUi.matchesQuery(video, "视频"))
        assertTrue(SnifferUi.matchesQuery(video, "video/mp4"))
        assertTrue(SnifferUi.matchesQuery(video, "site.example.com"))
        // 多个词是 AND
        assertTrue(SnifferUi.matchesQuery(video, "film 1080p"))
        assertFalse(SnifferUi.matchesQuery(video, "film 720p"))
        assertFalse(SnifferUi.matchesQuery(video, "audio"))
        // 正则元字符按字面量处理，不抛异常
        assertFalse(SnifferUi.matchesQuery(video, "a+b("))
        assertTrue(SnifferUi.matchesQuery(video, "My%20Film"))
    }

    // ------------------------------------------------------------------ 过滤 / 排序

    private val list = listOf(
        item(url = "https://c.example/small.mp4", type = MediaType.MP4, title = "B 视频", contentLength = 500L, extras = mapOf("category" to "video")),
        item(url = "https://c.example/unknown.mp4", type = MediaType.MP4, title = "A 视频", contentLength = null, extras = mapOf("category" to "video")),
        item(url = "https://c.example/big.mp4", type = MediaType.MP4, title = "C 视频", contentLength = 9_000_000L, extras = mapOf("category" to "video")),
        item(url = "https://c.example/song.mp3", type = MediaType.AUDIO, title = "Song", contentLength = 3_000_000L, extras = mapOf("category" to "audio")),
        item(url = "https://c.example/a.png", title = "pic", contentLength = 10_000L, extras = mapOf("category" to "image")),
        item(url = "https://api.example.com/feed", title = "feed", extras = mapOf("category" to "xhr")),
    )

    @Test
    fun newestKeepsOriginalOrder() {
        assertEquals(list, SnifferUi.filterAndSort(list, CategoryFilter.ALL, "", Sort.NEWEST))
    }

    @Test
    fun filterByCategoryAndQuery() {
        val videos = SnifferUi.filterAndSort(list, CategoryFilter.VIDEO, "", Sort.NEWEST)
        assertEquals(3, videos.size)
        assertTrue(videos.all { SnifferUi.categoryOf(it) == CategoryFilter.VIDEO })
        val big = SnifferUi.filterAndSort(list, CategoryFilter.VIDEO, "big", Sort.NEWEST)
        assertEquals(listOf("https://c.example/big.mp4"), big.map { it.url })
        // 类别与搜索同时生效：音频类别里搜「big」为空
        assertTrue(SnifferUi.filterAndSort(list, CategoryFilter.AUDIO, "big", Sort.NEWEST).isEmpty())
        // 只有 ALL 能看到全部 6 条
        assertEquals(6, SnifferUi.filterAndSort(list, CategoryFilter.ALL, "", Sort.NEWEST).size)
        assertTrue(SnifferUi.filterAndSort(list, CategoryFilter.OTHER, "", Sort.NEWEST).isEmpty())
    }

    @Test
    fun sizeSortDescendingWithUnknownLast() {
        val sorted = SnifferUi.filterAndSort(list, CategoryFilter.ALL, "", Sort.SIZE)
        assertEquals(
            listOf(
                "https://c.example/big.mp4",
                "https://c.example/song.mp3",
                "https://c.example/a.png",
                "https://c.example/small.mp4",
                "https://c.example/unknown.mp4",
                "https://api.example.com/feed",
            ),
            sorted.map { it.url },
        )
        // 未知大小（null 或 <= 0）都排在最后
        val ties = listOf(
            item(url = "https://c.example/z", contentLength = 0L),
            item(url = "https://c.example/a", contentLength = 1024L),
            item(url = "https://c.example/b", contentLength = null),
        )
        assertEquals(
            listOf("https://c.example/a", "https://c.example/z", "https://c.example/b"),
            SnifferUi.filterAndSort(ties, CategoryFilter.ALL, "", Sort.SIZE).map { it.url },
        )
    }

    @Test
    fun typeSortGroupsByCategoryThenTitle() {
        val sorted = SnifferUi.filterAndSort(list, CategoryFilter.ALL, "", Sort.TYPE)
        // 顺序：视频（A/B/C 视频）→ 音频 → 图片 → 接口 → 其他
        assertEquals(
            listOf(
                "https://c.example/unknown.mp4",
                "https://c.example/small.mp4",
                "https://c.example/big.mp4",
                "https://c.example/song.mp3",
                "https://c.example/a.png",
                "https://api.example.com/feed",
            ),
            sorted.map { it.url },
        )
        assertEquals(CategoryFilter.VIDEO, SnifferUi.categoryOf(sorted.first()))
        assertEquals(CategoryFilter.XHR, SnifferUi.categoryOf(sorted.last()))
    }

    @Test
    fun filterAndSortByPreservesWrappedEntries() {
        val wrapped = list.mapIndexed { index, media -> index to media }
        val result = SnifferUi.filterAndSortBy(wrapped, { it.second }, CategoryFilter.VIDEO, "", Sort.SIZE)
        assertEquals(listOf(2, 0, 1), result.map { it.first })
    }

    @Test
    fun sortCyclesNewestSizeType() {
        assertEquals(Sort.SIZE, Sort.NEWEST.next())
        assertEquals(Sort.TYPE, Sort.SIZE.next())
        assertEquals(Sort.NEWEST, Sort.TYPE.next())
        assertEquals("排序：最新", SnifferUi.sortButtonLabel(Sort.NEWEST))
        assertEquals("排序：大小", SnifferUi.sortButtonLabel(Sort.SIZE))
        assertEquals("排序：类型", SnifferUi.sortButtonLabel(Sort.TYPE))
    }

    // ------------------------------------------------------------------ 计数

    @Test
    fun countsCoverEveryFilterIncludingAll() {
        val counts = SnifferUi.counts(list)
        assertEquals(CategoryFilter.entries.size, counts.size)
        assertEquals(6, counts[CategoryFilter.ALL])
        assertEquals(3, counts[CategoryFilter.VIDEO])
        assertEquals(1, counts[CategoryFilter.AUDIO])
        assertEquals(1, counts[CategoryFilter.IMAGE])
        assertEquals(0, counts[CategoryFilter.DOCUMENT])
        assertEquals(0, counts[CategoryFilter.SCRIPT])
        assertEquals(1, counts[CategoryFilter.XHR])
        assertEquals(0, counts[CategoryFilter.OTHER])
        // 空列表：每个页签都是 0
        val empty = SnifferUi.counts(emptyList())
        assertEquals(CategoryFilter.entries.size, empty.size)
        assertTrue(empty.values.all { it == 0 })
    }

    // ------------------------------------------------------------------ 大小 / 时长 / 标题

    @Test
    fun formatSizeUsesBinaryUnitsAndEmptyForUnknown() {
        assertEquals("", SnifferUi.formatSize(null))
        assertEquals("", SnifferUi.formatSize(0L))
        assertEquals("", SnifferUi.formatSize(-5L))
        assertEquals("1 B", SnifferUi.formatSize(1L))
        assertEquals("1023 B", SnifferUi.formatSize(1023L))
        assertEquals("1.0 KB", SnifferUi.formatSize(1024L))
        assertEquals("1.5 KB", SnifferUi.formatSize(1536L))
        assertEquals("1.0 MB", SnifferUi.formatSize(1024L * 1024L))
        assertEquals("12.4 MB", SnifferUi.formatSize((12.4 * 1024 * 1024).toLong()))
        assertEquals("1.0 GB", SnifferUi.formatSize(1024L * 1024L * 1024L))
        // 大数值不显示小数（>= 100 时取整）
        assertEquals("100 KB", SnifferUi.formatSize(100L * 1024L))
    }

    @Test
    fun formatDurationHandlesHoursAndUnknown() {
        assertEquals("", SnifferUi.formatDuration(null))
        assertEquals("", SnifferUi.formatDuration(0L))
        assertEquals("", SnifferUi.formatDuration(-1L))
        assertEquals("00:01", SnifferUi.formatDuration(1_500L))
        assertEquals("03:20", SnifferUi.formatDuration(200_000L))
        assertEquals("1:02:03", SnifferUi.formatDuration(3_723_000L))
    }

    @Test
    fun displayTitlePrefersTitleThenDecodedFileNameThenHostPath() {
        assertEquals("My Film", SnifferUi.displayTitle(item(title = "  My Film  ")))
        // 标题为空白时回落文件名，并做 URL 解码
        assertEquals("我的 电影.mp4", SnifferUi.displayTitle(item(title = "   ", url = "https://cdn.example.com/a/%E6%88%91%E7%9A%84%20%E7%94%B5%E5%BD%B1.mp4?x=1")))
        // 没有文件名（目录/接口）：末段作为文件名；目录地址回落 host + path
        assertEquals("feed", SnifferUi.displayTitle(item(url = "https://api.example.com/v1/feed?page=2")))
        assertEquals("api.example.com/v1/", SnifferUi.displayTitle(item(url = "https://api.example.com/v1/")))
        // blob 无文件名：保留完整 URL（截断到 240 内）
        assertTrue(SnifferUi.displayTitle(item(url = "blob:https://site.example.com/abc")).startsWith("blob:"))
        assertEquals("未命名资源", SnifferUi.displayTitle(item(url = "")))
    }

    @Test
    fun hostPathStripsSchemeQueryAndFragment() {
        assertEquals("cdn.example.com/a/b.mp4", SnifferUi.hostPath("https://cdn.example.com/a/b.mp4?token=1#t=3"))
        assertEquals("cdn.example.com/", SnifferUi.hostPath("https://cdn.example.com/"))
        assertEquals("cdn.example.com", SnifferUi.hostPath("https://cdn.example.com"))
        assertEquals("example.com/", SnifferUi.hostPath("example.com/"))
        assertTrue(SnifferUi.hostPath("https://c.example/" + "a".repeat(400)).endsWith("…"))
    }

    @Test
    fun badgePrefersExtensionThenTypeOrCategory() {
        assertEquals("M3U8", SnifferUi.badgeText(item(type = MediaType.HLS, url = "https://c.example/live.m3u8")))
        assertEquals("MP4", SnifferUi.badgeText(item(type = MediaType.MP4, url = "https://c.example/v.mp4")))
        assertEquals("JPG", SnifferUi.badgeText(item(url = "https://c.example/p.jpg")))
        assertEquals("JSON", SnifferUi.badgeText(item(url = "https://api.example.com/data.json")))
        assertEquals("JS", SnifferUi.badgeText(item(url = "https://c.example/app.js")))
        // 扩展名来自 extras["ext"]，大写显示
        assertEquals("PNG", SnifferUi.badgeText(item(url = "https://c.example/img?id=1", extras = mapOf("ext" to "png"))))
        // 无扩展名：按类别给文字
        assertEquals("M3U8", SnifferUi.badgeText(item(type = MediaType.HLS, url = "https://c.example/live")))
        assertEquals("音频", SnifferUi.badgeText(item(type = MediaType.AUDIO, url = "https://c.example/stream")))
        assertEquals("接口", SnifferUi.badgeText(item(url = "https://api.example.com/feed", extras = mapOf("category" to "xhr"))))
        // 扩展名过长（>5 位）不当作角标，回落到类型/类别
        assertEquals("接口", SnifferUi.badgeText(item(url = "https://api.example.com/data.verylongext", extras = mapOf("category" to "xhr"))))
    }

    @Test
    fun metaPartsIncludeOnlyKnownFields() {
        val full = item(
            type = MediaType.HLS,
            url = "https://c.example/v.m3u8",
            mimeType = "application/vnd.apple.mpegurl",
            contentLength = 12_400_000L,
            durationMs = 200_000L,
            isEncrypted = true,
            extras = mapOf("category" to "video", "probed" to "1"),
        )
        assertEquals(
            listOf("视频", "application/vnd.apple.mpegurl", "11.8 MB", "03:20", "加密", "探测"),
            SnifferUi.metaParts(full),
        )
        val bare = item(url = "https://c.example/thing", extras = mapOf("category" to "other"))
        assertEquals(listOf("其他"), SnifferUi.metaParts(bare))
        // 无 MIME 时显示扩展名
        assertEquals(listOf("图片", "PNG"), SnifferUi.metaParts(item(url = "https://c.example/a.png", extras = mapOf("category" to "image"))))
        // blob 标记
        assertTrue(SnifferUi.metaParts(item(url = "blob:https://s.example/x", extras = mapOf("category" to "video", "mse" to "1"))).contains("blob"))
    }

    @Test
    fun detectedByLabelsAreReadable() {
        assertEquals("网络请求", SnifferUi.detectedByLabel(item(extras = mapOf("detectedBy" to "network"))))
        assertEquals("页面元素", SnifferUi.detectedByLabel(item(extras = mapOf("detectedBy" to "dom"))))
        assertEquals("性能条目", SnifferUi.detectedByLabel(item(extras = mapOf("detectedBy" to "perf"))))
        assertEquals("XHR", SnifferUi.detectedByLabel(item(extras = mapOf("detectedBy" to "xhr"))))
        assertEquals("Fetch", SnifferUi.detectedByLabel(item(extras = mapOf("detectedBy" to "fetch"))))
        assertEquals("MediaSource", SnifferUi.detectedByLabel(item(extras = mapOf("detectedBy" to "mse"))))
        assertEquals("未知", SnifferUi.detectedByLabel(item()))
        assertEquals("custom", SnifferUi.detectedByLabel(item(extras = mapOf("detectedBy" to "custom"))))
    }

    // ------------------------------------------------------------------ 请求头脱敏 / cURL

    @Test
    fun maskedHeadersHideCredentialsButKeepOtherValues() {
        val media = item(
            headers = linkedMapOf(
                "Cookie" to "sid=secret; uid=42",
                "Authorization" to "Bearer top-secret-token",
                "Referer" to "https://site.example.com/watch",
                "User-Agent" to "Mozilla/5.0 Test",
                "X-Api-Key" to "key-123",
            )
        )
        val masked = SnifferUi.maskedHeaders(media)
        assertEquals(listOf("Cookie", "Authorization", "Referer", "User-Agent", "X-Api-Key"), masked.map { it.first })
        val cookie = masked[0].second
        val auth = masked[1].second
        assertFalse(cookie.contains("secret"))
        assertFalse(auth.contains("top-secret"))
        assertTrue(cookie.contains("已隐藏"))
        assertTrue(auth.contains("已隐藏"))
        assertTrue(masked[2].second == "https://site.example.com/watch")
        assertEquals("Mozilla/5.0 Test", masked[3].second)
        assertFalse(masked[4].second.contains("key-123"))
        // 大小写不敏感地识别敏感头
        val lower = SnifferUi.maskedHeaders(item(headers = mapOf("cookie" to "a=b", "authorization" to "Basic xyz")))
        assertTrue(lower.none { it.second.contains("a=b") || it.second.contains("xyz") })
        // 长值截断
        val long = SnifferUi.maskedHeaders(item(headers = mapOf("X-Custom" to "v".repeat(300)))).single().second
        assertTrue(long.endsWith("…"))
        assertTrue(long.length <= 118)
        // 空 headers
        assertTrue(SnifferUi.maskedHeaders(item()).isEmpty())
    }

    @Test
    fun curlCommandIncludesUrlAndAllHeadersWithRefererFallback() {
        val media = item(
            url = "https://cdn.example.com/a.mp4?token=1",
            pageUrl = "https://site.example.com/watch",
            headers = linkedMapOf(
                "Cookie" to "sid=abc",
                "User-Agent" to "Mozilla/5.0",
                "Referer" to "https://site.example.com/watch",
            ),
        )
        val curl = SnifferUi.curlCommand(media)
        assertTrue(curl.startsWith("curl 'https://cdn.example.com/a.mp4?token=1'"))
        assertTrue(curl.contains("-H 'Cookie: sid=abc'"))
        assertTrue(curl.contains("-H 'User-Agent: Mozilla/5.0'"))
        assertTrue(curl.contains("-H 'Referer: https://site.example.com/watch'"))
        // Referer 已存在时不重复补
        assertEquals(1, Regex("Referer:").findAll(curl).count())

        // 没有 Referer 请求头时用 pageUrl 兜底；没有 pageUrl 则不补
        val fallback = SnifferUi.curlCommand(item(url = "https://c.example/v.mp4", pageUrl = "https://site.example.com/p", headers = mapOf("User-Agent" to "UA")))
        assertTrue(fallback.contains("-H 'Referer: https://site.example.com/p'"))
        val noPage = SnifferUi.curlCommand(item(url = "https://c.example/v.mp4", pageUrl = null, headers = mapOf("User-Agent" to "UA")))
        assertFalse(noPage.contains("Referer"))
    }

    @Test
    fun curlCommandShellQuotesAndSanitizesValues() {
        val media = item(
            url = "https://c.example/a'b.mp4",
            pageUrl = null,
            headers = linkedMapOf(
                "X-Note" to "it's ok",
                "X-Line" to "one\r\ntwo",
                "X-Inject" to "v; rm -rf /",
            ),
        )
        val curl = SnifferUi.curlCommand(media)
        // 单引号按 POSIX 规则转义：' -> '\''
        assertTrue(curl.contains("'https://c.example/a'\\''b.mp4'"))
        assertTrue(curl.contains("-H 'X-Note: it'\\''s ok'"))
        // 换行被压成空格，不会把命令拆成多行 header
        assertTrue(curl.contains("-H 'X-Line: one two'"))
        assertFalse(curl.contains("one\r"))
        // 分号等 shell 元字符在单引号内保持字面量
        assertTrue(curl.contains("-H 'X-Inject: v; rm -rf /'"))
        // 每个 -H 都以 " \\\n  -H " 续行
        assertEquals(3, Regex("\\\\\\n  -H ").findAll(curl).count())
    }

    // ------------------------------------------------------------------ 刷新签名 / 键

    @Test
    fun signatureChangesWhenProbedMetadataArrives() {
        val before = item(url = "https://c.example/v.mp4", type = MediaType.MP4, title = "v", contentLength = null, durationMs = null)
        val afterSize = before.copy(contentLength = 12_400_000L)
        val afterDuration = before.copy(durationMs = 200_000L)
        val afterExtras = before.copy(extras = mapOf("probed" to "1"))
        val base = SnifferUi.signature(listOf(before))
        assertNotEquals(base, SnifferUi.signature(listOf(afterSize)))
        assertNotEquals(base, SnifferUi.signature(listOf(afterDuration)))
        assertNotEquals(base, SnifferUi.signature(listOf(afterExtras)))
        assertEquals(base, SnifferUi.signature(listOf(before.copy())))
        // 顺序也进入签名
        val a = item(url = "https://c.example/a.mp4")
        val b = item(url = "https://c.example/b.mp4")
        assertNotEquals(SnifferUi.signature(listOf(a, b)), SnifferUi.signature(listOf(b, a)))
        // 空列表签名稳定
        assertEquals(SnifferUi.signature(emptyList()), SnifferUi.signature(emptyList()))
    }

    @Test
    fun entryKeysDistinguishScopeTabAndPage() {
        val media = item(url = "https://c.example/v.mp4", pageUrl = "https://site.example.com/watch")
        val otherPage = media.copy(pageUrl = "https://site.example.com/other")
        assertEquals(SnifferUi.pageEntryKey(1L, media), SnifferUi.pageEntryKey(1L, media.copy()))
        assertNotEquals(SnifferUi.pageEntryKey(1L, media), SnifferUi.pageEntryKey(2L, media))
        assertNotEquals(SnifferUi.pageEntryKey(1L, media), SnifferUi.pageEntryKey(1L, otherPage))
        assertNotEquals(SnifferUi.pageEntryKey(1L, media), SnifferUi.recentEntryKey(media))
        assertEquals(SnifferUi.recentEntryKey(media), SnifferUi.recentEntryKey(media.copy(pageUrl = media.pageUrl)))
        assertNotEquals(SnifferUi.recentEntryKey(media), SnifferUi.recentEntryKey(otherPage))
    }

    // ------------------------------------------------------------------ 缩略图 / 预览分类

    @Test
    fun previewKindCoversVideoImageAudioAndSkipsNonPreviewable() {
        // 可播放视频：HLS / DASH / MP4 → VIDEO（抽帧缩略图 + 播放角标）
        assertEquals(SnifferUi.PreviewKind.VIDEO, SnifferUi.previewKind(item(type = MediaType.HLS, url = "https://c.example/live/master.m3u8")))
        assertEquals(SnifferUi.PreviewKind.VIDEO, SnifferUi.previewKind(item(type = MediaType.DASH, url = "https://c.example/v.mpd")))
        assertEquals(SnifferUi.PreviewKind.VIDEO, SnifferUi.previewKind(item(type = MediaType.MP4, url = "https://c.example/v.mp4")))
        // 音频 → AUDIO（内嵌封面，无封面时占位）
        assertEquals(SnifferUi.PreviewKind.AUDIO, SnifferUi.previewKind(item(type = MediaType.AUDIO, url = "https://c.example/a.mp3")))
        // 图片分类且 http(s) → IMAGE（真实缩略图，点开全屏）
        assertEquals(SnifferUi.PreviewKind.IMAGE, SnifferUi.previewKind(item(url = "https://c.example/p.jpg")))
        assertEquals(SnifferUi.PreviewKind.IMAGE, SnifferUi.previewKind(item(url = "https://c.example/img?id=1", extras = mapOf("category" to "image"))))
        // 非图片 / 非可播放视频（脚本、接口、文档、blob、data:）→ NONE，只画类别占位
        assertEquals(SnifferUi.PreviewKind.NONE, SnifferUi.previewKind(item(url = "https://c.example/app.js", extras = mapOf("category" to "script"))))
        assertEquals(SnifferUi.PreviewKind.NONE, SnifferUi.previewKind(item(url = "https://api.example.com/data.json", extras = mapOf("category" to "xhr"))))
        assertEquals(SnifferUi.PreviewKind.NONE, SnifferUi.previewKind(item(url = "https://c.example/doc.pdf", extras = mapOf("category" to "document"))))
        assertEquals(SnifferUi.PreviewKind.NONE, SnifferUi.previewKind(item(url = "blob:https://c.example/1", extras = mapOf("category" to "video"))))
        assertEquals(SnifferUi.PreviewKind.NONE, SnifferUi.previewKind(item(url = "data:image/png;base64,AAAA", extras = mapOf("category" to "image"))))
        assertEquals(SnifferUi.PreviewKind.NONE, SnifferUi.previewKind(item(url = "", extras = mapOf("category" to "image"))))
        // 与 isPreviewable / hasThumbnail 一致
        assertTrue(SnifferUi.isPreviewable(item(type = MediaType.HLS, url = "https://c.example/live.m3u8")))
        assertTrue(SnifferUi.isPreviewable(item(url = "https://c.example/p.jpg")))
        assertFalse(SnifferUi.isPreviewable(item(url = "https://c.example/app.js", extras = mapOf("category" to "script"))))
        assertFalse(SnifferUi.isPreviewable(item(url = "blob:https://c.example/1", extras = mapOf("category" to "video"))))
        assertTrue(SnifferUi.hasThumbnail(item(type = MediaType.MP4, url = "https://c.example/v.mp4")))
        assertFalse(SnifferUi.hasThumbnail(item(url = "https://c.example/app.js", extras = mapOf("category" to "script"))))
    }
}
