package cn.olfact.web.browser

/**
 * 按域名的站点配置。字段为 null 表示“跟随全局”。
 *
 * 两类字段的消费方式不同：
 * - 进 [BrowserConfig] 的（JS / 无图 / 夜间 / UA / 定位 / 强制新窗口）：由
 *   [mergeInto] 合成后交给 `BrowserView.applyConfig`，随主框架导航重算；
 * - 只做「是否执行某动作」判断的（广告拦截 / 用户脚本 / 嗅探提示 / 下载确认 / 外部唤起 /
 *   返回不重载 / DoH）：调用点直接读本对象，不进 [BrowserConfig]（它们不改变 WebView 的渲染配置）。
 *   每个字段的消费点见字段自身的 KDoc。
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
    val dohEnabled: Boolean? = null,
    /**
     * 站点级广告拦截：false = 该站页面请求不经过广告拦截（元素隐藏也不注入）。
     * null = 跟随全局「广告拦截」总开关；true 也不能绕过全局总开关（管理器关闭时照旧不拦）。
     */
    val adBlockEnabled: Boolean? = null,
    /**
     * 站点级 UserScript：false = 该站不注入用户脚本，并摘掉 GM_* 原生桥。
     * 与全局「启用 UserScript」取**交集**：全局关闭时站点开启也不会注入。
     */
    val userscriptEnabled: Boolean? = null,
    /**
     * 站点级「嗅探提示」：false = 该站发现可播放资源时不弹浮条提示。
     * 嗅探结果仍照常记录（「最近嗅探」/嗅探面板不受影响）。
     */
    val sniffTipEnabled: Boolean? = null,
    /** 站点级「悬浮嗅探」：false = 该站不显示浮球；null = 跟随全局。 */
    val floatingSniffEnabled: Boolean? = null,
    /**
     * 站点级「网页下载确认」：true = 该站强制确认（即使全局「下载免确认」已开）；
     * false = 该站免确认（即使全局要求确认）；null = 跟随全局。
     */
    val webConfirmDownload: Boolean? = null,
    /** 站点级「允许网页打开应用」：覆盖全局 `ui.allow_open_app`（intent:// 等外部唤起）。 */
    val openApp: Boolean? = null,
    /** 站点级「允许网页获取位置」：覆盖全局 `ui.allow_location`；系统定位权限仍要单独检查。 */
    val allowLocation: Boolean? = null,
    /**
     * 站点级自定义 CSS：页面加载完成后注入为 `<style id="olfact-custom-css">` 的 textContent。
     * null/空白 = 不注入（也没有全局基线可跟随）；保存后刷新页面生效。
     */
    val customCss: String? = null,
    /** 站点级护眼：true = 该站强制开启，false = 该站关闭；null = 跟随全局。 */
    val eyeCareEnabled: Boolean? = null,
    /** 站点级「返回不重载」：false = 该站后退时重新加载上一页；覆盖全局 `ui.back_no_reload`。 */
    val backNoReload: Boolean? = null,
    /**
     * 站点级「强制新窗口打开」：覆盖全局 `ui.force_new_window`；
     * 该站开启时也放开「无手势 window.open」（见 `BrowserChromeClient`）。
     */
    val forceNewWindow: Boolean? = null
) {

    fun mergeInto(base: BrowserConfig): BrowserConfig = base.copy(
        javaScriptEnabled = javaScriptEnabled ?: base.javaScriptEnabled,
        imagesEnabled = imagesEnabled ?: base.imagesEnabled,
        nightMode = nightMode ?: base.nightMode,
        // 这两个是 [BrowserConfig] 里已有的开关，站点值覆盖全局值（真机消费点在
        // BrowserChromeClient 的定位回调与 BrowserClient 的「强制新窗口」判断）。
        allowLocation = allowLocation ?: base.allowLocation,
        forceNewWindow = forceNewWindow ?: base.forceNewWindow,
        uaMode = when {
            !customUa.isNullOrBlank() -> UaMode.CUSTOM
            desktopMode == true -> UaMode.DESKTOP
            desktopMode == false -> UaMode.MOBILE
            else -> base.uaMode
        },
        customUa = customUa ?: base.customUa,
        // 站点自定义样式只存在于站点配置（没有全局基线）；空白视同未设置。
        customCss = customCss?.takeIf { it.isNotBlank() } ?: base.customCss,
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
            desktopMode == null && customUa.isNullOrBlank() && uaPreset.isNullOrBlank() && dohEnabled == null &&
            adBlockEnabled == null && userscriptEnabled == null && sniffTipEnabled == null &&
            floatingSniffEnabled == null &&
            webConfirmDownload == null && openApp == null && allowLocation == null && eyeCareEnabled == null &&
            customCss.isNullOrBlank() && backNoReload == null && forceNewWindow == null

    companion object {
        fun normalizeHost(host: String): String =
            host.trim().lowercase()
                .removePrefix("http://")
                .removePrefix("https://")
                .substringBefore('/')
                .substringBefore(':')
                .trim('.')

        // ---------------------------------------------------------- 站点开关判定（纯函数）
        // 真机消费点（BrowserClient / WebBrowserSurface / SnifferTip）与单测共用同一份口径，
        // 避免「设置页文案、判定逻辑、测试」三处各写一遍。

        /**
         * 该站请求是否应经过广告拦截：只有站点显式 `false` 时跳过。
         * 全局「广告拦截」总开关关闭时管理器本身不拦，这里不重复判断。
         */
        fun shouldApplyAdBlock(site: SiteConfig?): Boolean = site?.adBlockEnabled ?: true

        /**
         * 该站是否注入用户脚本：与全局「启用 UserScript」取**交集**——
         * 全局关闭 → 不注入；全局开启但站点显式 `false` → 该站不注入。
         */
        fun shouldInjectUserScripts(site: SiteConfig?, globalEnabled: Boolean): Boolean =
            globalEnabled && site?.userscriptEnabled != false

        /**
         * 该站是否弹「发现可播放资源」提示：与全局「嗅探提示」取**交集**。
         * 只影响提示，嗅探结果仍记录（调用点在记录之后）。
         */
        fun shouldShowSniffTip(site: SiteConfig?, globalEnabled: Boolean): Boolean =
            globalEnabled && site?.sniffTipEnabled != false

        /** 该站是否显示悬浮嗅探浮球：全局开启且站点未显式关闭。 */
        fun shouldShowFloatingSniff(site: SiteConfig?, globalEnabled: Boolean): Boolean =
            globalEnabled && site?.floatingSniffEnabled != false
    }
}
