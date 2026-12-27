package cn.olfact.web.browser

import cn.olfact.core.backup.MergeReport
import cn.olfact.core.backup.SiteConfigRecord
import org.json.JSONArray
import org.json.JSONObject

/**
 * 站点配置与备份记录 / DataStore JSON 之间的转换（纯函数，无 IO）。
 *
 * 放在 web 侧而不是 core：core 不认识 [SiteConfig]，备份格式用的是
 * `cn.olfact.core.backup.SiteConfigRecord` 这份纯数据契约；两边映射只此一处。
 * 抽成 object 也是为了单测能直接覆盖「导出 → 导回」「同 host 更新、缺失保留」，
 * 不需要 Robolectric + DataStore。
 */
object SiteConfigBackup {

    /**
     * DataStore 里的存储格式：`[{"host":..,"js":..,"images":..,...}]`。
     *
     * 新增站点开关的短键（保持旧 JSON 可读、新 JSON 只写非 null 项）：
     * - `ab` 广告拦截、`us` 用户脚本、`st` 嗅探提示、`wc` 下载确认、
     * - `oa` 允许打开应用、`al` 允许定位、`bn` 返回不重载、`fn` 强制新窗口。
     * - `css` 自定义 CSS（原文保存，保留换行/花括号）。
     * 旧条目没有这些键时读成 null（跟随全局），不需要迁移。
     */
    fun encodeJson(sites: Collection<SiteConfig>): String {
        val json = JSONArray()
        sites.forEach { site ->
            json.put(
                JSONObject().apply {
                    put("host", site.host)
                    site.javaScriptEnabled?.let { put("js", it) }
                    site.imagesEnabled?.let { put("images", it) }
                    site.nightMode?.let { put("night", it) }
                    site.desktopMode?.let { put("desktop", it) }
                    site.customUa?.let { put("ua", it) }
                    site.uaPreset?.takeIf { it.isNotBlank() }?.let { put("uap", it) }
                    site.dohEnabled?.let { put("doh", it) }
                    site.adBlockEnabled?.let { put("ab", it) }
                    site.userscriptEnabled?.let { put("us", it) }
                    site.sniffTipEnabled?.let { put("st", it) }
                    site.floatingSniffEnabled?.let { put("fs", it) }
                    site.webConfirmDownload?.let { put("wc", it) }
                    site.openApp?.let { put("oa", it) }
                    site.allowLocation?.let { put("al", it) }
                    site.eyeCareEnabled?.let { put("ec", it) }
                    site.customCss?.takeIf { it.isNotBlank() }?.let { put("css", it) }
                    site.backNoReload?.let { put("bn", it) }
                    site.forceNewWindow?.let { put("fn", it) }
                }
            )
        }
        return json.toString()
    }

    /** 读 DataStore JSON；坏档/缺字段一律降级为空配置，不影响启动。 */
    fun decodeJson(raw: String?): Map<String, SiteConfig> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val array = JSONArray(raw)
            buildMap {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val host = SiteConfig.normalizeHost(item.optString("host"))
                    if (host.isEmpty()) continue
                    put(
                        host,
                        SiteConfig(
                            host = host,
                            javaScriptEnabled = item.optBooleanOrNull("js"),
                            imagesEnabled = item.optBooleanOrNull("images"),
                            nightMode = item.optBooleanOrNull("night"),
                            desktopMode = item.optBooleanOrNull("desktop"),
                            customUa = item.optString("ua").takeIf { it.isNotBlank() },
                            // 旧条目没有 "uap" 时为 null（跟随全局）；脏值由 UaManager.normalizePreset 归一。
                            uaPreset = item.optString("uap").takeIf { it.isNotBlank() },
                            dohEnabled = item.optBooleanOrNull("doh"),
                            // 旧条目没有这些键 = null = 跟随全局，行为与新增字段前完全一致。
                            adBlockEnabled = item.optBooleanOrNull("ab"),
                            userscriptEnabled = item.optBooleanOrNull("us"),
                            sniffTipEnabled = item.optBooleanOrNull("st"),
                            floatingSniffEnabled = item.optBooleanOrNull("fs"),
                            webConfirmDownload = item.optBooleanOrNull("wc"),
                            openApp = item.optBooleanOrNull("oa"),
                            allowLocation = item.optBooleanOrNull("al"),
                            eyeCareEnabled = item.optBooleanOrNull("ec"),
                            // 旧条目没有 "css" = 不注入自定义样式；显式 null 也不当成字符串 "null"。
                            customCss = if (item.isNull("css")) null else item.optString("css").takeIf { it.isNotBlank() },
                            backNoReload = item.optBooleanOrNull("bn"),
                            forceNewWindow = item.optBooleanOrNull("fn")
                        )
                    )
                }
            }
        }.getOrDefault(emptyMap())
    }

    /** 导出：只保留真正有站点级设置的条目，按 host 排序保证备份内容稳定。 */
    fun toRecords(sites: Collection<SiteConfig>): List<SiteConfigRecord> =
        sites.mapNotNull { site ->
            val host = SiteConfig.normalizeHost(site.host)
            if (host.isEmpty() || site.isDefault()) return@mapNotNull null
            SiteConfigRecord(
                host = host,
                javaScriptEnabled = site.javaScriptEnabled,
                imagesEnabled = site.imagesEnabled,
                nightMode = site.nightMode,
                desktopMode = site.desktopMode,
                customUa = site.customUa?.takeIf { it.isNotBlank() },
                uaPreset = site.uaPreset?.takeIf { it.isNotBlank() },
                dohEnabled = site.dohEnabled,
                adBlockEnabled = site.adBlockEnabled,
                userscriptEnabled = site.userscriptEnabled,
                sniffTipEnabled = site.sniffTipEnabled,
                floatingSniffEnabled = site.floatingSniffEnabled,
                webConfirmDownload = site.webConfirmDownload,
                openApp = site.openApp,
                allowLocation = site.allowLocation,
                eyeCareEnabled = site.eyeCareEnabled,
                customCss = site.customCss?.takeIf { it.isNotBlank() },
                backNoReload = site.backNoReload,
                forceNewWindow = site.forceNewWindow
            )
        }.sortedBy { it.host }

    /** 备份记录 → 站点配置；host 非法或全为空（等价于「跟随全局」）时返回 null。 */
    fun toSiteConfig(record: SiteConfigRecord): SiteConfig? {
        val host = SiteConfig.normalizeHost(record.host)
        if (host.isEmpty()) return null
        val config = SiteConfig(
            host = host,
            javaScriptEnabled = record.javaScriptEnabled,
            imagesEnabled = record.imagesEnabled,
            nightMode = record.nightMode,
            desktopMode = record.desktopMode,
            customUa = record.customUa?.takeIf { it.isNotBlank() },
            uaPreset = record.uaPreset?.takeIf { it.isNotBlank() },
            dohEnabled = record.dohEnabled,
            adBlockEnabled = record.adBlockEnabled,
            userscriptEnabled = record.userscriptEnabled,
            sniffTipEnabled = record.sniffTipEnabled,
            floatingSniffEnabled = record.floatingSniffEnabled,
            webConfirmDownload = record.webConfirmDownload,
            openApp = record.openApp,
            allowLocation = record.allowLocation,
            eyeCareEnabled = record.eyeCareEnabled,
            customCss = record.customCss?.takeIf { it.isNotBlank() },
            backNoReload = record.backNoReload,
            forceNewWindow = record.forceNewWindow
        )
        return config.takeUnless { it.isDefault() }
    }

    /**
     * 合并：**同 host 更新、本机独有保留、不删除任何条目**。
     *
     * 站点配置没有更新时间，冲突时按 [preferIncoming] 取备份值（备份就是用户想恢复的目标状态）；
     * 与现有完全相同的条目计入 skipped。
     */
    fun merge(
        current: Map<String, SiteConfig>,
        incoming: List<SiteConfigRecord>,
        preferIncoming: Boolean = true
    ): Pair<Map<String, SiteConfig>, MergeReport> {
        if (incoming.isEmpty()) return current to MergeReport("siteConfigs")
        val merged = LinkedHashMap(current)
        var added = 0
        var updated = 0
        var skipped = 0
        for (record in incoming) {
            val config = toSiteConfig(record)
            if (config == null) {
                skipped++
                continue
            }
            val existing = merged[config.host]
            when {
                existing == null -> {
                    merged[config.host] = config
                    added++
                }

                existing == config -> skipped++

                preferIncoming -> {
                    merged[config.host] = config
                    updated++
                }

                else -> skipped++
            }
        }
        return merged to MergeReport("siteConfigs", added = added, updated = updated, skipped = skipped)
    }

    private fun JSONObject.optBooleanOrNull(name: String): Boolean? =
        if (has(name) && !isNull(name)) optBoolean(name) else null
}
