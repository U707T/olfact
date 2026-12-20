package cn.olfact.core.home

/**
 * 「检查更新」的纯逻辑：解析 GitHub Release API 响应 + 版本号比较。
 *
 * 网络请求在 app 侧（`cn.olfact.app.data.UpdateChecker`，用 HttpURLConnection，不额外引依赖），
 * 这里只做最容易出错、也最值得单测的两件事：
 * 1. 从 JSON 里取 `tag_name` / `html_url` / `body`（不引 JSON 库，见 [JsonText]）；
 * 2. 版本号比较——当前版本是 `1.0.0-rc27` 这种「语义化 + rc 序号」的写法，不能用字符串比大小
 *    （`rc9` > `rc10` 会错），也不能忽略预发布段（`1.0.0` 必须比 `1.0.0-rc28` 新）。
 */
object UpdateCheck {

    /** GitHub Release 里我们关心的三个字段。 */
    data class Release(val version: String, val url: String, val notes: String?)

    /** 默认更新源（与计划 §3.1 的 `about.update_url` 默认值一致）。 */
    const val DEFAULT_URL = "https://api.github.com/repos/U707T/olfact/releases/latest"

    /** 解析 `GET /repos/:owner/:repo/releases/latest` 的响应；没有 tag_name 视为无效响应。 */
    fun parseLatest(json: String?): Release? {
        if (json.isNullOrBlank()) return null
        val fields = JsonText.objects(json).firstOrNull() ?: return null
        val tag = fields["tag_name"]?.trim().orEmpty()
        if (tag.isEmpty()) return null
        val url = fields["html_url"]?.trim().orEmpty()
        val notes = notesOf(fields)
        return Release(normalizeVersion(tag), url, notes)
    }

    /**
     * 解析 `GET /repos/:owner/:repo/releases` 的数组响应：跳过草稿，取版本号最高的一个。
     *
     * 为什么需要列表解析：GitHub 的 `/releases/latest` **只返回正式版**（draft/prerelease 都不算），
     * 而 olfact 目前每个版本都带 `-rc` 并标为 prerelease，该端点会一直返回 404，
     * 「检查更新」永远提示失败。回退到列表接口后按版本号挑最新，不依赖返回顺序。
     */
    fun parseReleaseList(json: String?): Release? {
        if (json.isNullOrBlank()) return null
        var best: Release? = null
        for (fields in JsonText.objects(json)) {
            if (fields["draft"]?.trim().equals("true", ignoreCase = true)) continue
            val tag = fields["tag_name"]?.trim().orEmpty()
            if (tag.isEmpty()) continue
            val candidate = Release(
                normalizeVersion(tag),
                fields["html_url"]?.trim().orEmpty(),
                notesOf(fields)
            )
            if (best == null || compare(candidate.version, best.version) > 0) best = candidate
        }
        return best
    }

    /** GitHub 在 Release 没有正文时给 `"body": null`；JsonText 把非字符串字面量原样保留成 "null"，这里当作没有。 */
    private fun notesOf(fields: Map<String, String>): String? =
        fields["body"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }

    /**
     * 把默认的 GitHub `/releases/latest` 地址改写成列表地址（`?per_page=30`）。
     * 返回 null 表示不是该形状（例如用户自定义的更新源），调用方保持原行为。
     */
    fun releaseListUrl(url: String): String? {
        val trimmed = url.trim()
        val match = Regex(
            """^(https?://api\.github\.com/repos/[^/]+/[^/]+/releases)/latest/?$""",
            RegexOption.IGNORE_CASE
        ).matchEntire(trimmed) ?: return null
        return match.groupValues[1] + "?per_page=30"
    }

    /** `v1.0.0-rc28` / `V1.0.0-rc28` / `1.0.0-rc28` 统一成 `1.0.0-rc28`。 */
    fun normalizeVersion(raw: String?): String = raw?.trim()?.removePrefix("v")?.removePrefix("V")?.trim().orEmpty()

    /**
     * 语义化比较：数值段逐段比，相等时「正式版 > 预发布版」，预发布段按自然序比较
     * （`rc9 < rc10`、`beta2 < rc1`）。
     *
     * @return <0 表示 [a] 比 [b] 旧，0 相等，>0 更新。
     */
    fun compare(a: String, b: String): Int {
        val left = parse(a)
        val right = parse(b)
        val size = maxOf(left.numbers.size, right.numbers.size)
        for (index in 0 until size) {
            val x = left.numbers.getOrElse(index) { 0 }
            val y = right.numbers.getOrElse(index) { 0 }
            if (x != y) return x.compareTo(y)
        }
        // 数值段相同：没有预发布段的是正式版，正式版更高（1.0.0 > 1.0.0-rc28）。
        val lp = left.pre
        val rp = right.pre
        if (lp == null && rp == null) return 0
        if (lp == null) return 1
        if (rp == null) return -1
        return naturalCompare(lp, rp)
    }

    /** [latest] 是否比 [current] 新。空/非法版本一律按「不更新」，避免误弹提示。 */
    fun isNewer(current: String, latest: String): Boolean {
        val currentText = normalizeVersion(current)
        val latestText = normalizeVersion(latest)
        if (currentText.isEmpty() || latestText.isEmpty()) return false
        if (currentText.none { it.isDigit() } || latestText.none { it.isDigit() }) return false
        return compare(currentText, latestText) < 0
    }

    /**
     * 自动检查更新的时间闸门：默认每 22 小时最多查一次（留 2 小时容差，
     * 避免用户在启动时间附近反复冷启动时每次都打 GitHub API 触发限流）。
     */
    const val AUTO_CHECK_INTERVAL_MS = 22L * 60 * 60 * 1000

    fun shouldAutoCheck(lastCheckAt: Long, now: Long): Boolean =
        lastCheckAt <= 0L || now - lastCheckAt >= AUTO_CHECK_INTERVAL_MS || now < lastCheckAt

    private data class Parsed(val numbers: List<Int>, val pre: String?)

    private fun parse(raw: String): Parsed {
        val text = normalizeVersion(raw)
        val dash = text.indexOf('-')
        val core = if (dash >= 0) text.substring(0, dash) else text
        val pre = if (dash >= 0) text.substring(dash + 1).trim().ifEmpty { null } else null
        val numbers = core.split('.').map { part ->
            // `28`、`28a` 这类混合段只取前导数字；全非数字段记 0。
            part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        }
        return Parsed(numbers, pre)
    }

    /** 自然序：连续数字按数值比，其余按字符比（"rc9" < "rc10"）。 */
    private fun naturalCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var ei = i
                while (ei < a.length && a[ei].isDigit()) ei++
                var ej = j
                while (ej < b.length && b[ej].isDigit()) ej++
                val na = a.substring(i, ei).toLongOrNull() ?: 0L
                val nb = b.substring(j, ej).toLongOrNull() ?: 0L
                if (na != nb) return na.compareTo(nb)
                i = ei
                j = ej
            } else {
                if (ca != cb) return ca.lowercaseChar().compareTo(cb.lowercaseChar())
                i++
                j++
            }
        }
        return (a.length - i).compareTo(b.length - j)
    }
}
