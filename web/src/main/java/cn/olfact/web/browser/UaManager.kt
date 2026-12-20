package cn.olfact.web.browser

import android.content.Context
import android.webkit.WebSettings

/**
 * UA 策略：移动 / 桌面 / 自定义 / 按域名 + Via 式预设。
 *
 * 预设 id 与 Via 7.6.1 的「UA 切换」页面对齐（Android Phone / Android Tablet / iPhone /
 * iPad / Desktop / Custom）。旧调用方仍可只传 `mode + customUa`，行为不变；预设只作为
 * 额外优先级：站点自定义 UA > 全局预设 > 旧 `uaMode/customUa` 回落。
 */
class UaManager(
    private val mobileUa: String,
    private val siteConfigs: (String) -> SiteConfig? = { null }
) {

    fun uaFor(host: String?, mode: UaMode, customUa: String? = null, preset: String? = null): String {
        val siteUa = host?.let { siteConfigs(it)?.customUa }
        if (!siteUa.isNullOrBlank()) return siteUa
        val normalized = preset?.let(::normalizePreset).orEmpty()
        if (normalized.isNotEmpty() && normalized != PRESET_SYSTEM) {
            return uaForPreset(normalized, mobileUa, customUa)
        }
        return when (mode) {
            UaMode.MOBILE -> mobileUa
            UaMode.DESKTOP -> DESKTOP_UA
            UaMode.CUSTOM -> customUa?.takeIf { it.isNotBlank() } ?: mobileUa
            UaMode.PER_SITE -> mobileUa
        }
    }

    data class Preset(
        val id: String,
        val label: String,
        /** 一行说明（给简洁切换页的副标题）。 */
        val summary: String,
        /** null = 跟随系统 WebView 默认移动 UA。 */
        val ua: String?
    )

    companion object {
        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

        const val PRESET_SYSTEM = "system"
        const val PRESET_ANDROID_PHONE = "android_phone"
        const val PRESET_ANDROID_TABLET = "android_tablet"
        const val PRESET_IPHONE = "iphone"
        const val PRESET_IPAD = "ipad"
        const val PRESET_WINDOWS = "windows"
        const val PRESET_MAC = "mac"
        const val PRESET_CUSTOM = "custom"

        private const val ANDROID_PHONE_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/126.0.0.0 Mobile Safari/537.36"
        private const val ANDROID_TABLET_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel Tablet) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/126.0.0.0 Safari/537.36"
        private const val IPHONE_UA =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) " +
                "Version/17.5 Mobile/15E148 Safari/604.1"
        private const val IPAD_UA =
            "Mozilla/5.0 (iPad; CPU OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) " +
                "Version/17.5 Mobile/15E148 Safari/604.1"
        private const val MAC_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/126.0.0.0 Safari/537.36"

        /** 简洁切换页的预设顺序：系统 → 安卓手机/平板 → iPhone/iPad → 桌面 → 自定义。 */
        val PRESETS: List<Preset> = listOf(
            Preset(PRESET_SYSTEM, "跟随系统", "使用 WebView 默认移动 UA（推荐）", null),
            Preset(PRESET_ANDROID_PHONE, "Android 手机", "常见安卓手机 UA", ANDROID_PHONE_UA),
            Preset(PRESET_ANDROID_TABLET, "Android 平板", "安卓平板 UA，部分站点自动给平板版", ANDROID_TABLET_UA),
            Preset(PRESET_IPHONE, "iPhone", "iPhone Safari UA", IPHONE_UA),
            Preset(PRESET_IPAD, "iPad", "iPad Safari UA", IPAD_UA),
            Preset(PRESET_WINDOWS, "桌面（Windows）", "Windows Chrome UA，等同原「桌面模式」", DESKTOP_UA),
            Preset(PRESET_MAC, "桌面（macOS）", "macOS Chrome UA", MAC_UA),
            Preset(PRESET_CUSTOM, "自定义", "手动填写任意 UA 字符串", null)
        )

        /** 把旧 id / 大小写 / 脏值归一成已知预设；未知值回落系统 UA，不让页面拿到空 UA。 */
        fun normalizePreset(raw: String?): String {
            val key = raw?.trim()?.lowercase().orEmpty()
            if (key.isEmpty()) return PRESET_SYSTEM
            return when (key) {
                PRESET_SYSTEM, "auto", "default", "mobile" -> PRESET_SYSTEM
                PRESET_ANDROID_PHONE, "android", "phone" -> PRESET_ANDROID_PHONE
                PRESET_ANDROID_TABLET, "tablet" -> PRESET_ANDROID_TABLET
                PRESET_IPHONE, "ios" -> PRESET_IPHONE
                PRESET_IPAD -> PRESET_IPAD
                PRESET_WINDOWS, "desktop", "windows_chrome", "pc" -> PRESET_WINDOWS
                PRESET_MAC, "macos", "mac_safari" -> PRESET_MAC
                PRESET_CUSTOM -> PRESET_CUSTOM
                else -> PRESET_SYSTEM
            }
        }

        fun presetLabel(preset: String): String =
            PRESETS.firstOrNull { it.id == normalizePreset(preset) }?.label ?: "跟随系统"

        /** 预设对应的 UA 字符串；custom 取 customUa，空则回落系统移动 UA。 */
        fun uaForPreset(preset: String, systemMobileUa: String, customUa: String? = null): String {
            val normalized = normalizePreset(preset)
            if (normalized == PRESET_CUSTOM) {
                return customUa?.trim()?.takeIf { it.isNotEmpty() } ?: systemMobileUa
            }
            val presetUa = PRESETS.firstOrNull { it.id == normalized }?.ua
            return presetUa?.takeIf { it.isNotBlank() } ?: systemMobileUa
        }

        fun systemMobileUa(context: Context): String =
            runCatching { WebSettings.getDefaultUserAgent(context) }.getOrDefault(DESKTOP_UA)
    }
}
