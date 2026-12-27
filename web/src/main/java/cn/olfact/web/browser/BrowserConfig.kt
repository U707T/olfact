package cn.olfact.web.browser

/** UA 策略。PER_SITE 表示按域名表覆盖，表里没有就回落到 MOBILE。 */
enum class UaMode { MOBILE, DESKTOP, CUSTOM, PER_SITE }

/**
 * 一个标签页的浏览配置。由设置页 + 站点配置（[SiteConfig.mergeInto]）合成后交给
 * [BrowserView.applyConfig]。
 *
 * 站点级覆盖（JS / 无图 / 夜间 / 桌面 UA / 自定义 UA / DoH）**不放在这里**：
 * 它们随当前页 host 变化，而本对象是「全局基线」。`BrowserView` 在每次导航时用
 * [SiteConfig.mergeInto] 算出这一页的最终配置，见 `BrowserView.effectiveConfig`。
 */
data class BrowserConfig(
    val uaMode: UaMode = UaMode.MOBILE,
    val customUa: String? = null,
    /** Via 式全局 UA 预设（UaManager.PRESETS 的 id）；null/空/旧调用方回落 [uaMode]+[customUa]。 */
    val uaPreset: String? = null,
    val imagesEnabled: Boolean = true,
    val javaScriptEnabled: Boolean = true,
    val nightMode: Boolean = false,
    /** 站点级自定义 CSS（[SiteConfig.mergeInto] 合成）；null/空白 = 不注入。 */
    val customCss: String? = null,
    val textZoom: Int = 100,
    val incognito: Boolean = false,
    val searchTemplate: String = "https://www.bing.com/search?q=%s",
    /** true 时禁用第三方 Cookie（无痕默认开） */
    val blockThirdPartyCookies: Boolean = false,
    /** 强制页面缩放百分比（原版「强制缩放」）：100 = 不缩放。 */
    val pageZoom: Int = 100,
    /** 双击/双指缩放（原版「双指缩放」）：关闭时禁用 WebView 自带缩放手势。 */
    val doubleTapZoom: Boolean = false,
    /** 允许网页获取位置（原版「允许网页获取位置」）。 */
    val allowLocation: Boolean = false,
    /** 强制新窗口打开：页面内点链接改开新标签。 */
    val forceNewWindow: Boolean = false,
    /** 全屏时上滑临时唤出系统栏（原版外观手势里的「全屏上滑」）。 */
    val fullscreenScroll: Boolean = true,
    /**
     * 是否允许 WebRTC。**默认 false（关闭）**：页面拿不到 RTCPeerConnection 等接口，
     * 原生采集权限请求也拒绝。对齐 Via 的「Disable WebRTC」隐私项。
     */
    val webrtcEnabled: Boolean = false,
    /** 是否发送 DNT（Do Not Track）。默认开启，对应设置项「请勿跟踪」。 */
    val doNotTrack: Boolean = true,
    /**
     * 是否启用全资源嗅探（页面内资源钩子 + 响应头探测）。默认开启；关闭后 [BrowserClient]
     * 不再把任何请求交给嗅探器，[BrowserView] 也不注入页面钩子。
     */
    val snifferEnabled: Boolean = true
)
