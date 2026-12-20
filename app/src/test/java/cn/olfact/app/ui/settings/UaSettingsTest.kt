package cn.olfact.app.ui.settings

import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.app.data.RuntimeFlags
import cn.olfact.app.data.UaSettings
import cn.olfact.core.api.InMemorySettingsRepository
import cn.olfact.web.browser.BrowserConfig
import cn.olfact.web.browser.SiteConfig
import cn.olfact.web.browser.UaManager
import cn.olfact.web.browser.UaMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * UA 切换纯 JVM 回归（不依赖 Android / Robolectric）：
 *
 * - 预设顺序、短标签与 UA 映射；
 * - [UaManager.normalizePreset] 对大小写 / 别名 / 脏值的归一；
 * - 旧安装迁移（没有 `web.ua_preset` 时按自定义 UA > 桌面模式 > 系统推导）；
 * - [UaSettings.select] 同步旧键 `web.desktop` / `web.custom_ua` 与刷新标记；
 * - 自定义 UA 为空时回落系统 UA；
 * - 站点级优先级：站点自定义 UA > 站点 UA 预设 > 全局预设 > 旧 uaMode。
 *
 * 用 [InMemorySettingsRepository] 替换 [AppSettings.repo]，测试结束恢复，避免污染其它用例。
 */
class UaSettingsTest {

    private val repoField = AppSettings::class.java.getDeclaredField("repo").apply {
        isAccessible = true
    }
    private val memoryValues = InMemorySettingsRepository::class.java.getDeclaredField("values").apply {
        isAccessible = true
    }
    private var originalRepo: Any? = null

    @Before
    fun setUp() {
        originalRepo = runCatching { repoField.get(AppSettings) }.getOrNull()
        repoField.set(AppSettings, InMemorySettingsRepository)
        clearMemory()
        RuntimeFlags.reloadPagesOnResume = false
    }

    @After
    fun tearDown() {
        clearMemory()
        RuntimeFlags.reloadPagesOnResume = false
        repoField.set(AppSettings, originalRepo)
    }

    @Suppress("UNCHECKED_CAST")
    private fun clearMemory() {
        (memoryValues.get(InMemorySettingsRepository) as MutableMap<String, Any>).clear()
    }

    // ------------------------------------------------------------------ 预设模型

    @Test
    fun `presets keep via order and expected labels`() {
        assertEquals(
            listOf(
                "跟随系统", "Android 手机", "Android 平板", "iPhone", "iPad",
                "桌面（Windows）", "桌面（macOS）", "自定义"
            ),
            UaSettings.presets.map { it.label }
        )
        assertEquals(
            listOf(
                "system", "android_phone", "android_tablet", "iphone", "ipad",
                "windows", "mac", "custom"
            ),
            UaSettings.presets.map { it.id }
        )
        // 每个预设都有说明；除系统/自定义外都有具体 UA。
        UaSettings.presets.forEach { preset ->
            assertTrue("${preset.id} 应有说明", preset.summary.isNotBlank())
            if (preset.id !in setOf(UaManager.PRESET_SYSTEM, UaManager.PRESET_CUSTOM)) {
                assertNotNull("${preset.id} 应有 UA", preset.ua)
            }
        }
        assertEquals(8, UaSettings.presets.map { it.id }.toSet().size)
    }

    @Test
    fun `normalize preset maps aliases case and dirty values`() {
        assertEquals(UaManager.PRESET_SYSTEM, UaManager.normalizePreset(null))
        assertEquals(UaManager.PRESET_SYSTEM, UaManager.normalizePreset(""))
        assertEquals(UaManager.PRESET_SYSTEM, UaManager.normalizePreset("   "))
        assertEquals(UaManager.PRESET_SYSTEM, UaManager.normalizePreset("auto"))
        assertEquals(UaManager.PRESET_SYSTEM, UaManager.normalizePreset("default"))
        assertEquals(UaManager.PRESET_SYSTEM, UaManager.normalizePreset("mobile"))
        assertEquals(UaManager.PRESET_ANDROID_PHONE, UaManager.normalizePreset("  Android  "))
        assertEquals(UaManager.PRESET_ANDROID_PHONE, UaManager.normalizePreset("phone"))
        assertEquals(UaManager.PRESET_ANDROID_TABLET, UaManager.normalizePreset("tablet"))
        assertEquals(UaManager.PRESET_IPHONE, UaManager.normalizePreset("ios"))
        assertEquals(UaManager.PRESET_IPAD, UaManager.normalizePreset(" IPAD "))
        assertEquals(UaManager.PRESET_WINDOWS, UaManager.normalizePreset("desktop"))
        assertEquals(UaManager.PRESET_WINDOWS, UaManager.normalizePreset("PC"))
        assertEquals(UaManager.PRESET_WINDOWS, UaManager.normalizePreset("windows_chrome"))
        assertEquals(UaManager.PRESET_MAC, UaManager.normalizePreset("macOS"))
        assertEquals(UaManager.PRESET_MAC, UaManager.normalizePreset("mac_safari"))
        assertEquals(UaManager.PRESET_CUSTOM, UaManager.normalizePreset(" CUSTOM "))
        // 未知/脏值回落系统，不能让页面拿到空 UA。
        assertEquals(UaManager.PRESET_SYSTEM, UaManager.normalizePreset("safari"))
        assertEquals(UaManager.PRESET_SYSTEM, UaManager.normalizePreset("nonsense"))
        assertEquals("跟随系统", UaManager.presetLabel("nonsense"))
        assertEquals("iPhone", UaManager.presetLabel(" IOS "))
    }

    @Test
    fun `preset ua mapping covers every built in preset`() {
        val system = "SYS-MOBILE-UA"
        assertEquals(system, UaManager.uaForPreset(UaManager.PRESET_SYSTEM, system))
        assertTrue(UaManager.uaForPreset(UaManager.PRESET_ANDROID_PHONE, system).contains("Android 14"))
        assertTrue(UaManager.uaForPreset(UaManager.PRESET_ANDROID_PHONE, system).contains("Mobile Safari"))
        assertTrue(UaManager.uaForPreset(UaManager.PRESET_ANDROID_TABLET, system).contains("Pixel Tablet"))
        assertTrue(UaManager.uaForPreset(UaManager.PRESET_IPHONE, system).contains("iPhone"))
        assertTrue(UaManager.uaForPreset(UaManager.PRESET_IPAD, system).contains("iPad"))
        assertEquals(UaManager.DESKTOP_UA, UaManager.uaForPreset(UaManager.PRESET_WINDOWS, system))
        assertTrue(UaManager.uaForPreset(UaManager.PRESET_WINDOWS, system).contains("Windows NT 10.0"))
        assertTrue(UaManager.uaForPreset(UaManager.PRESET_MAC, system).contains("Macintosh"))
        // 自定义：去首尾空白；空/空白回落系统移动 UA。
        assertEquals("MyAgent/1.0", UaManager.uaForPreset(UaManager.PRESET_CUSTOM, system, "  MyAgent/1.0 "))
        assertEquals(system, UaManager.uaForPreset(UaManager.PRESET_CUSTOM, system, null))
        assertEquals(system, UaManager.uaForPreset(UaManager.PRESET_CUSTOM, system, "   "))
        // 脏预设 id 回落系统。
        assertEquals(system, UaManager.uaForPreset("unknown", system, "ignored"))
    }

    // ------------------------------------------------------------------ 旧安装迁移与读写

    @Test
    fun `legacy install without preset key derives from custom then desktop then system`() {
        // 新装：全部默认 → 跟随系统。
        assertEquals(UaManager.PRESET_SYSTEM, UaSettings.currentPreset())

        // 旧版只勾了桌面模式 → Windows 桌面预设。
        AppSettings.set(K.DESKTOP_MODE, true)
        assertEquals(UaManager.PRESET_WINDOWS, UaSettings.currentPreset())

        // 旧版填了自定义 UA → 自定义优先于桌面模式。
        AppSettings.set(K.WEB_CUSTOM_UA, "LegacyAgent/2.0 (Linux; Android 14)")
        assertEquals(UaManager.PRESET_CUSTOM, UaSettings.currentPreset())

        // 清空自定义后回到桌面模式推导。
        AppSettings.set(K.WEB_CUSTOM_UA, "   ")
        assertEquals(UaManager.PRESET_WINDOWS, UaSettings.currentPreset())
    }

    @Test
    fun `stored preset wins over legacy keys`() {
        AppSettings.set(K.DESKTOP_MODE, true)
        AppSettings.set(K.WEB_CUSTOM_UA, "LegacyAgent/2.0")
        AppSettings.set(K.WEB_UA_PRESET, " iphone ")
        assertEquals(UaManager.PRESET_IPHONE, UaSettings.currentPreset())
        // 旧键不丢，但新键生效。
        assertEquals("LegacyAgent/2.0", AppSettings.get(K.WEB_CUSTOM_UA))
        assertTrue(AppSettings.get(K.DESKTOP_MODE))
    }

    @Test
    fun `dirty stored preset normalizes to known id`() {
        AppSettings.set(K.WEB_UA_PRESET, "NONSENSE")
        assertEquals(UaManager.PRESET_SYSTEM, UaSettings.currentPreset())
        AppSettings.set(K.WEB_UA_PRESET, "IOS")
        assertEquals(UaManager.PRESET_IPHONE, UaSettings.currentPreset())
    }

    @Test
    fun `select syncs legacy keys and reload flag`() {
        RuntimeFlags.reloadPagesOnResume = false
        UaSettings.select(UaManager.PRESET_WINDOWS)
        assertEquals("windows", AppSettings.get(K.WEB_UA_PRESET))
        assertTrue("桌面预设应同步旧桌面开关", AppSettings.get(K.DESKTOP_MODE))
        assertTrue("选择预设应触发浏览器回前台刷新", RuntimeFlags.reloadPagesOnResume)

        RuntimeFlags.reloadPagesOnResume = false
        UaSettings.select(UaManager.PRESET_MAC)
        assertEquals("mac", AppSettings.get(K.WEB_UA_PRESET))
        assertTrue("macOS 桌面也同步旧桌面开关", AppSettings.get(K.DESKTOP_MODE))
        assertTrue(RuntimeFlags.reloadPagesOnResume)

        RuntimeFlags.reloadPagesOnResume = false
        UaSettings.select(UaManager.PRESET_IPHONE)
        assertEquals("iphone", AppSettings.get(K.WEB_UA_PRESET))
        assertFalse("非桌面预设应关闭旧桌面开关", AppSettings.get(K.DESKTOP_MODE))
        assertTrue(RuntimeFlags.reloadPagesOnResume)
    }

    @Test
    fun `select custom saves trimmed ua and keeps it when preset changes away and back`() {
        val custom = "Mozilla/5.0 (Linux; Android 14; Pixel 8; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/126.0.0.0 Mobile Safari/537.36"
        UaSettings.select(UaManager.PRESET_CUSTOM, "  $custom  ")
        assertEquals(UaManager.PRESET_CUSTOM, UaSettings.currentPreset())
        assertEquals(custom, AppSettings.get(K.WEB_CUSTOM_UA))
        assertFalse(AppSettings.get(K.DESKTOP_MODE))
        assertEquals("自定义", UaSettings.currentLabel())

        // 切走再切回：未传 customUa 时沿用已保存的自定义值。
        UaSettings.select(UaManager.PRESET_SYSTEM)
        UaSettings.select(UaManager.PRESET_CUSTOM)
        assertEquals(custom, AppSettings.get(K.WEB_CUSTOM_UA))
        assertEquals(custom, UaManager.uaForPreset(UaSettings.currentPreset(), "SYS", AppSettings.get(K.WEB_CUSTOM_UA)))
    }

    @Test
    fun `custom preset without ua falls back to system mobile ua`() {
        UaSettings.select(UaManager.PRESET_CUSTOM, "   ")
        assertEquals("", AppSettings.get(K.WEB_CUSTOM_UA))
        assertEquals(UaManager.PRESET_CUSTOM, UaSettings.currentPreset())
        assertEquals("自定义（未填写）", UaSettings.currentLabel())
        assertEquals(
            "SYS-MOBILE",
            UaManager.uaForPreset(UaSettings.currentPreset(), "SYS-MOBILE", AppSettings.get(K.WEB_CUSTOM_UA))
        )
        // 当前 UA：自定义为空 → 系统 UA。
        assertEquals("SYS-MOBILE", UaManager.uaForPreset("custom", "SYS-MOBILE", ""))
    }

    @Test
    fun `current label follows selected preset and selected windows matches desktop ua`() {
        UaSettings.select(UaManager.PRESET_IPAD)
        assertEquals("iPad", UaSettings.currentLabel())
        assertEquals("iPad", UaSettings.label(UaSettings.currentPreset()))
        assertTrue(UaManager.uaForPreset(UaSettings.currentPreset(), "SYS").contains("iPad"))

        UaSettings.select(UaManager.PRESET_WINDOWS)
        assertEquals("桌面（Windows）", UaSettings.currentLabel())
        assertEquals(UaManager.DESKTOP_UA, UaManager.uaForPreset(UaSettings.currentPreset(), "SYS"))
    }

    // ------------------------------------------------------------------ 渲染层优先级

    @Test
    fun `site custom ua wins over every preset and legacy mode`() {
        val manager = UaManager(
            mobileUa = "SYS-MOBILE",
            siteConfigs = { host ->
                if (host == "site.example") SiteConfig("site.example", customUa = "SiteCustom/1.0")
                else null
            }
        )
        assertEquals(
            "SiteCustom/1.0",
            manager.uaFor("site.example", UaMode.MOBILE, null, UaManager.PRESET_WINDOWS)
        )
        assertEquals(
            "SiteCustom/1.0",
            manager.uaFor("site.example", UaMode.CUSTOM, "GlobalCustom/1.0", UaManager.PRESET_CUSTOM)
        )
        // 没有站点覆盖时走全局预设。
        assertTrue(
            manager.uaFor("other.example", UaMode.MOBILE, null, UaManager.PRESET_IPHONE).contains("iPhone")
        )
    }

    @Test
    fun `legacy caller without preset keeps mode and custom behavior`() {
        val manager = UaManager(mobileUa = "SYS-MOBILE")
        assertEquals("SYS-MOBILE", manager.uaFor(null, UaMode.MOBILE))
        assertEquals(UaManager.DESKTOP_UA, manager.uaFor(null, UaMode.DESKTOP))
        assertEquals("LegacyCustom/1.0", manager.uaFor(null, UaMode.CUSTOM, "LegacyCustom/1.0"))
        assertEquals("SYS-MOBILE", manager.uaFor(null, UaMode.CUSTOM, "   "))
        // 预设为空串 / 系统时回落到旧 mode（兼容旧调用方）。
        assertEquals(UaManager.DESKTOP_UA, manager.uaFor(null, UaMode.DESKTOP, null, ""))
        assertEquals(UaManager.DESKTOP_UA, manager.uaFor(null, UaMode.DESKTOP, null, UaManager.PRESET_SYSTEM))
    }

    @Test
    fun `site preset overrides global preset but not site custom ua`() {
        val base = BrowserConfig(uaPreset = UaManager.PRESET_WINDOWS, uaMode = UaMode.DESKTOP)
        // 站点只设了 UA 预设：覆盖全局预设，进入 iPhone UA。
        val sitePreset = SiteConfig("site.example", uaPreset = UaManager.PRESET_IPHONE)
            .mergeInto(base)
        assertEquals(UaManager.PRESET_IPHONE, sitePreset.uaPreset)
        assertTrue(
            UaManager.uaForPreset(sitePreset.uaPreset ?: "", "SYS-MOBILE").contains("iPhone")
        )
        // 站点同时设了自定义 UA：自定义最优先，预设被忽略（UaManager 先看站点 customUa）。
        val siteConfig = SiteConfig(
            "site.example",
            customUa = "SiteCustom/1.0",
            uaPreset = UaManager.PRESET_IPHONE
        )
        val siteBoth = siteConfig.mergeInto(base)
        assertEquals(UaMode.CUSTOM, siteBoth.uaMode)
        assertEquals("SiteCustom/1.0", siteBoth.customUa)
        assertEquals(UaManager.PRESET_IPHONE, siteBoth.uaPreset)
        val manager = UaManager("SYS-MOBILE", siteConfigs = { host ->
            if (host == "site.example") siteConfig else null
        })
        assertEquals(
            "SiteCustom/1.0",
            manager.uaFor("site.example", siteBoth.uaMode, siteBoth.customUa, siteBoth.uaPreset)
        )
        // 站点没有 UA 预设/自定义：保留全局预设。
        val untouched = SiteConfig("site.example", nightMode = true).mergeInto(base)
        assertEquals(UaManager.PRESET_WINDOWS, untouched.uaPreset)
        // 旧桌面三态仍生效：站点 false 覆盖全局桌面预设，回到移动 UA（system）。
        val mobile = SiteConfig("site.example", desktopMode = false).mergeInto(base)
        assertEquals(UaMode.MOBILE, mobile.uaMode)
        assertEquals(
            "站点「桌面版 UA=关闭」应覆盖全局 Windows 预设，回落系统移动 UA",
            UaManager.PRESET_SYSTEM,
            mobile.uaPreset
        )
        // 站点「桌面版 UA=开启」在全局是 iPhone 预设时仍应得到桌面 UA。
        val desktop = SiteConfig("site.example", desktopMode = true)
            .mergeInto(BrowserConfig(uaPreset = UaManager.PRESET_IPHONE, uaMode = UaMode.MOBILE))
        assertEquals(UaMode.DESKTOP, desktop.uaMode)
        assertEquals(UaManager.PRESET_WINDOWS, desktop.uaPreset)
        val ua = UaManager(
            mobileUa = "SYS-MOBILE",
            siteConfigs = { host ->
                if (host == "site.example") SiteConfig("site.example", desktopMode = true) else null
            }
        ).uaFor("site.example", desktop.uaMode, desktop.customUa, desktop.uaPreset)
        assertEquals(UaManager.DESKTOP_UA, ua)
        // 显式站点 UA 预设优先于旧的桌面版 UA 三态。
        val explicit = SiteConfig("site.example", desktopMode = false, uaPreset = UaManager.PRESET_IPAD)
            .mergeInto(base)
        assertEquals(UaManager.PRESET_IPAD, explicit.uaPreset)
    }

    /**
     * 渲染器真实路径：BrowserView.applyUserAgent 先 `effectiveConfig(url)` = `site.mergeInto(global)`，
     * 再把 effective.uaMode / customUa / uaPreset 交给 `UaManager.uaFor(host, …)`。
     * 站点只设了 uaPreset=iphone、全局是 windows/desktop 时，必须得到 iPhone UA。
     */
    @Test
    fun `browser view effective path applies site preset over global desktop preset`() {
        val global = BrowserConfig(
            uaPreset = UaManager.PRESET_WINDOWS,
            uaMode = UaMode.DESKTOP
        )
        val site = SiteConfig("site.example", uaPreset = UaManager.PRESET_IPHONE)
        val effective = site.mergeInto(global)
        assertEquals(UaManager.PRESET_IPHONE, effective.uaPreset)
        val manager = UaManager(
            mobileUa = "SYS-MOBILE",
            siteConfigs = { host -> if (host == "site.example") site else null }
        )
        val ua = manager.uaFor("site.example", effective.uaMode, effective.customUa, effective.uaPreset)
        assertTrue("站点预设应覆盖全局 Windows 预设，实际=$ua", ua.contains("iPhone"))
        assertFalse("不应仍是桌面 UA", ua.contains("Windows NT"))

        // 同一站点换成全局 iPhone、站点预设为 Windows：反向也要生效。
        val globalIphone = BrowserConfig(uaPreset = UaManager.PRESET_IPHONE, uaMode = UaMode.MOBILE)
        val siteWindows = SiteConfig("site.example", uaPreset = UaManager.PRESET_WINDOWS)
        val effective2 = siteWindows.mergeInto(globalIphone)
        val ua2 = UaManager(
            mobileUa = "SYS-MOBILE",
            siteConfigs = { host -> if (host == "site.example") siteWindows else null }
        ).uaFor("site.example", effective2.uaMode, effective2.customUa, effective2.uaPreset)
        assertEquals(UaManager.DESKTOP_UA, ua2)

        // 未配置站点：沿用全局 Windows 预设。
        val ua3 = manager.uaFor("other.example", global.uaMode, global.customUa, global.uaPreset)
        assertEquals(UaManager.DESKTOP_UA, ua3)
    }

    @Test
    fun `site desktop false overrides legacy desktop base even when global preset is set`() {
        val merged = SiteConfig("example.com", desktopMode = false)
            .mergeInto(BrowserConfig(uaMode = UaMode.DESKTOP))
        assertEquals(UaMode.MOBILE, merged.uaMode)
        // 站点显式「桌面版 UA=关闭」归一为系统移动 UA 预设（uaFor 遇 system 再按 uaMode=MOBILE 回落），
        // 这样即使全局是 Windows 预设或自定义 UA，站点的「移动 UA」覆盖也真正生效。
        assertEquals(UaManager.PRESET_SYSTEM, merged.uaPreset)
        // 站点显式「桌面版 UA=关闭」且全局是 Windows 预设：站点覆盖为系统移动 UA。
        val overridden = SiteConfig("example.com", desktopMode = false)
            .mergeInto(BrowserConfig(uaMode = UaMode.DESKTOP, uaPreset = UaManager.PRESET_WINDOWS))
        assertEquals(UaMode.MOBILE, overridden.uaMode)
        assertEquals(UaManager.PRESET_SYSTEM, overridden.uaPreset)
        val ua = UaManager("SYS-MOBILE", siteConfigs = { SiteConfig("example.com", desktopMode = false) })
            .uaFor("example.com", overridden.uaMode, overridden.customUa, overridden.uaPreset)
        assertEquals("站点关闭桌面版 UA 应回到系统移动 UA", "SYS-MOBILE", ua)
    }
}
