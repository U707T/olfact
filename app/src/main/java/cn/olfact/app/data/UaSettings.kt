package cn.olfact.app.data

import android.content.Context
import cn.olfact.web.browser.UaManager

/**
 * UA 切换（Via 式简洁页的数据层）：把「预设 / 自定义 / 按站点」统一成一份可读状态。
 *
 * 存储仍只有三个既有键：
 * - [K.WEB_UA_PRESET]：本次新增的预设 id（空串 = 旧安装，按旧键推导）；
 * - [K.WEB_CUSTOM_UA]：自定义 UA（预设为 custom 时生效）；
 * - [K.DESKTOP_MODE]：兼容旧版「桌面模式」勾选，选择预设时同步写入，保证旧读取方一致。
 *
 * 旧安装（没有 web.ua_preset）按原优先级推导：自定义 UA > 桌面模式 > 系统移动 UA。
 * 所以升级后不会突然换 UA。
 */
object UaSettings {

    /** 页面按顺序展示的预设（system 排第一，自定义排最后）。 */
    val presets: List<UaManager.Preset>
        get() = UaManager.PRESETS

    /** 当前生效的预设 id；旧安装没有预设键时从旧键推导，不会回落到错误默认值。 */
    fun currentPreset(): String {
        val stored = AppSettings.get(K.WEB_UA_PRESET).trim()
        if (stored.isNotEmpty()) return UaManager.normalizePreset(stored)
        val custom = AppSettings.get(K.WEB_CUSTOM_UA).trim()
        return when {
            custom.isNotEmpty() -> UaManager.PRESET_CUSTOM
            AppSettings.get(K.DESKTOP_MODE) -> UaManager.PRESET_WINDOWS
            else -> UaManager.PRESET_SYSTEM
        }
    }

    /** 选择预设并一次性写齐三个键，避免「预设=桌面、旧开关=false」之类的分裂状态。 */
    fun select(preset: String, customUa: String? = null) {
        val normalized = UaManager.normalizePreset(preset)
        if (normalized == UaManager.PRESET_CUSTOM) {
            val custom = (customUa ?: AppSettings.get(K.WEB_CUSTOM_UA)).trim()
            AppSettings.set(K.WEB_CUSTOM_UA, custom)
        }
        AppSettings.set(K.WEB_UA_PRESET, normalized)
        AppSettings.set(K.DESKTOP_MODE, normalized == UaManager.PRESET_WINDOWS || normalized == UaManager.PRESET_MAC)
        RuntimeFlags.reloadPagesOnResume = true
    }

    /** 预设对应的完整 UA；system 用系统 WebView 默认移动 UA。 */
    fun uaFor(
        context: Context,
        preset: String = currentPreset(),
        customUa: String = AppSettings.get(K.WEB_CUSTOM_UA),
        systemUa: String = UaManager.systemMobileUa(context)
    ): String = UaManager.uaForPreset(preset, systemUa, customUa)

    /** 当前 UA（给「当前 UA」展示行用）。 */
    fun effectiveUa(context: Context): String = uaFor(context)

    /** 预设的短标签（给设置首页摘要、页面选中态用）。 */
    fun label(preset: String): String = UaManager.presetLabel(preset)

    /** 当前选中项的短标签；自定义但没填 UA 时如实说明。 */
    fun currentLabel(): String {
        val preset = currentPreset()
        if (preset == UaManager.PRESET_CUSTOM && AppSettings.get(K.WEB_CUSTOM_UA).isBlank()) {
            return "自定义（未填写）"
        }
        return UaManager.presetLabel(preset)
    }
}
