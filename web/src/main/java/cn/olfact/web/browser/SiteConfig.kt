package cn.olfact.web.browser

/**
 * 按域名的站点配置。字段为 null 表示“跟随全局”。
 */
data class SiteConfig(
    val host: String,
    val javaScriptEnabled: Boolean? = null,
    val imagesEnabled: Boolean? = null,
    val nightMode: Boolean? = null,
    val desktopMode: Boolean? = null,
    val customUa: String? = null,
    /**
     * 站点级 UA 预设（[UaManager.PRESETS] 的 id）；null/空 = 跟随全局 UA 切换。
     * 优先级：站点自定义 UA > 站点 UA 预设 > 全局 UA 预设 > 旧 desktopMode / 全局 uaMode。
     */
    val uaPreset: String? = null,
    /** 该域名是否强制走 DoH（地址栏长按写入） */
    val dohEnabled: Boolean? = null
) {

    fun mergeInto(base: BrowserConfig): BrowserConfig = base.copy(
        javaScriptEnabled = javaScriptEnabled ?: base.javaScriptEnabled,
        imagesEnabled = imagesEnabled ?: base.imagesEnabled,
        nightMode = nightMode ?: base.nightMode,
        uaMode = when {
            !customUa.isNullOrBlank() -> UaMode.CUSTOM
            desktopMode == true -> UaMode.DESKTOP
            desktopMode == false -> UaMode.MOBILE
            else -> base.uaMode
        },
        customUa = customUa ?: base.customUa,
        // 站点级 UA 选择覆盖全局预设：显式站点预设 > 旧「桌面版 UA」三态 > 全局预设。
        uaPreset = effectiveUaPreset(base.uaPreset)
    )

    /**
     * 该站点实际应使用的 UA 预设 id：
     * - 显式站点 [uaPreset] 优先；
     * - 旧「桌面版 UA」三态在未设站点预设时仍生效：开启 → Windows 桌面预设，
     *   关闭 → 跟随系统移动 UA（`system`，同时 `uaMode` 被置为 MOBILE）；
     * - 都没设 → 跟随 [globalPreset]。
     *
     * 这样全局预设是 iPhone 时，站点里单独打开「桌面版 UA」仍能得到桌面 UA。
     */
    fun effectiveUaPreset(globalPreset: String?): String? = when {
        !uaPreset.isNullOrBlank() -> uaPreset
        desktopMode == true -> UaManager.PRESET_WINDOWS
        desktopMode == false -> UaManager.PRESET_SYSTEM
        else -> globalPreset
    }

    /** 所有字段都「跟随全局」= 空配置：不落盘、不导出。 */
    fun isDefault(): Boolean =
        javaScriptEnabled == null && imagesEnabled == null && nightMode == null &&
            desktopMode == null && customUa.isNullOrBlank() && uaPreset.isNullOrBlank() && dohEnabled == null

    companion object {
        fun normalizeHost(host: String): String =
            host.trim().lowercase()
                .removePrefix("http://")
                .removePrefix("https://")
                .substringBefore('/')
                .substringBefore(':')
                .trim('.')
    }
}
