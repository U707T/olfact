package cn.olfact.app.ui.player

/** Request metadata needed by downloads of sniffed, referer-protected media. */
internal data class MediaDownloadContext(
    val pageUrl: String,
    val referer: String,
    val userAgent: String?,
    val mimeType: String?,
    val headers: Map<String, String>
)

internal fun mediaDownloadContext(
    sniffedPageUrl: String?,
    currentPageUrl: String,
    headers: Map<String, String>,
    mimeType: String?
): MediaDownloadContext {
    fun header(name: String): String? = headers.entries
        .firstOrNull { it.key.equals(name, ignoreCase = true) }
        ?.value
        ?.takeIf { it.isNotBlank() }

    val pageUrl = sniffedPageUrl?.takeIf { it.isNotBlank() } ?: currentPageUrl
    return MediaDownloadContext(
        pageUrl = pageUrl,
        referer = header("Referer") ?: pageUrl,
        userAgent = header("User-Agent"),
        mimeType = mimeType,
        headers = headers.toMap()
    )
}

/**
 * 按播放/下载共同顺序合并请求头：后层覆盖前层，输入 Map 不被修改。
 *
 * HTTP 头名大小写不敏感：后层若用不同大小写给出同一个头（如 `Referer` / `referer`），
 * 必须替换前层而不是留下两条，否则 [mediaDownloadContext] 取 UA / Referer 时仍会拿到旧值。
 */
internal fun mergeReplayHeaders(vararg layers: Map<String, String>): Map<String, String> {
    val merged = LinkedHashMap<String, String>()
    for (layer in layers) {
        for ((rawKey, value) in layer) {
            if (rawKey.isBlank()) continue
            val earlierKey = merged.keys.firstOrNull { it.equals(rawKey, ignoreCase = true) }
            if (earlierKey != null && earlierKey != rawKey) merged.remove(earlierKey)
            merged[rawKey] = value
        }
    }
    return merged
}

/** 单条嗅探下载的提示：只有拿到真实入队结果才说已加入队列，失败绝不报成功。 */
internal fun sniffedDownloadResultMessage(success: Boolean, error: String?): String =
    if (success) {
        "已加入下载队列"
    } else {
        "添加下载失败：${error?.trim()?.takeIf { it.isNotEmpty() } ?: "未知错误"}"
    }

/**
 * 批量嗅探下载的汇总提示。
 *
 * [actual] 为 true 表示成功数来自真实入队回调；false 表示只确认了请求已提交，不能宣称已入队。
 */
internal fun sniffedDownloadBatchMessage(
    successes: Int,
    failures: Int,
    blobSkipped: Int = 0,
    actual: Boolean = true,
): String {
    val parts = ArrayList<String>(3)
    if (successes > 0) parts += if (actual) "已加入下载队列 $successes 个" else "已提交下载请求 $successes 个"
    if (blobSkipped > 0) parts += "跳过 blob 流 $blobSkipped 个（无法直接下载，请使用播放器/录屏）"
    if (failures > 0) parts += "$failures 个加入失败"
    return parts.joinToString("；").ifEmpty { "没有可下载的资源" }
}

/** 嗅探批量下载的纯状态计数；submission 拒绝与实际入队失败统一计入 failed。 */
internal class SniffedDownloadTally(private val expected: Int) {
    init { require(expected >= 0) }
    var succeeded: Int = 0
        private set
    var failed: Int = 0
        private set

    @Synchronized fun rejected() { if (!isComplete()) failed++ }
    @Synchronized fun finished(success: Boolean) {
        if (isComplete()) return
        if (success) succeeded++ else failed++
    }
    @Synchronized fun isComplete(): Boolean = succeeded + failed >= expected
}

/**
 * 嗅探批量下载的汇总器：只有每个候选都拿到真实入队结果（或提交本身被拒）后才产出一次提示。
 * 真实回调晚到、重复，或回调在提交循环中同步返回，都不会提前/重复弹出提示。
 */
internal class SniffedDownloadBatch(
    expected: Int,
    private val blobSkipped: Int = 0,
    private val actual: Boolean = true,
) {
    private val tally = SniffedDownloadTally(expected)
    private var reported = false

    @Synchronized fun onResult(success: Boolean): String? {
        tally.finished(success)
        return completeMessage()
    }

    @Synchronized fun onRejected(): String? {
        tally.rejected()
        return completeMessage()
    }

    @Synchronized fun summaryIfComplete(): String? = completeMessage()

    private fun completeMessage(): String? {
        if (reported || !tally.isComplete()) return null
        reported = true
        return sniffedDownloadBatchMessage(tally.succeeded, tally.failed, blobSkipped, actual)
    }
}
