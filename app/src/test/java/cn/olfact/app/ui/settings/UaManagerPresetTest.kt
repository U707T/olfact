package cn.olfact.app.ui.settings

import cn.olfact.web.browser.UaManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * UA 预设 / 旧键兼容的纯 JVM 回归（不依赖 Android Context / DataStore）。
 *
 * 覆盖：
 * - 预设 id 归一（大小写、别名、脏值回落 system，绝不返回空 UA）；
 * - 每个预设映射出可用的 UA（iPhone/iPad/桌面/Android 的特征串）；
 * - custom 空值回落系统 UA；
 * - UaManager.uaFor 的优先级：站点自定义 UA > 预设 > 旧 uaMode 回落。
 */
class UaManagerPresetTest {

    private val systemUa = "Mozilla/5.0 (Linux; Android 14; Test Phone) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36"

    @Test
    fun `normalizePreset maps aliases and dirty values safely`() {
        assertEquals(UaManager.PRESET_SYSTEM, UaManager.normalizePreset(""))
        assertEquals(UaManager.PRESET_SYSTEM, UaManager.normalizePreset(null))
        assertEquals(UaManager.PRESET_SYSTEM, UaManager.normalizePreset("unknown-agent"))
        assertEquals(UaManager.PRESET_SYSTEM, UaManager.normalizePreset(" Mobile "))
        assertEquals(UaManager.PRESET_ANDROID_PHONE, UaManager.normalizePreset("android"))
        assertEquals(UaManager.PRESET_ANDROID_TABLET, UaManager.normalizePreset("Tablet"))
        assertEquals(UaManager.PRESET_IPHONE, UaManager.normalizePreset("iphone"))
        assertEquals(UaManager.PRESET_IPAD, UaManager.normalizePreset("IPAD"))
        assertEquals(UaManager.PRESET_WINDOWS, UaManager.normalizePreset("desktop"))
        assertEquals(UaManager.PRESET_WINDOWS, UaManager.normalizePreset("Windows"))
        assertEquals(UaManager.PRESET_MAC, UaManager.normalizePreset("macos"))
        assertEquals(UaManager.PRESET_CUSTOM, UaManager.normalizePreset(" CUSTOM "))
    }

    @Test
    fun `preset list is ordered and every preset maps to a non-empty UA`() {
        val ids = UaManager.PRESETS.map { it.id }
        assertEquals(
            listOf(
                UaManager.PRESET_SYSTEM,
                UaManager.PRESET_ANDROID_PHONE,
                UaManager.PRESET_ANDROID_TABLET,
                UaManager.PRESET_IPHONE,
                UaManager.PRESET_IPAD,
                UaManager.PRESET_WINDOWS,
                UaManager.PRESET_MAC,
                UaManager.PRESET_CUSTOM
            ),
            ids
        )
        assertEquals("跟随系统", UaManager.presetLabel(UaManager.PRESET_SYSTEM))
        UaManager.PRESETS.forEach { preset ->
            assertTrue("${preset.id} 标签非空", preset.label.isNotBlank())
            val ua = UaManager.uaForPreset(preset.id, systemUa, customUa = "Custom/1.0")
            assertTrue("${preset.id} UA 非空", ua.isNotBlank())
            assertFalse("${preset.id} UA 不应包含换行", ua.contains('\n'))
        }
    }

    @Test
    fun `each preset carries the expected platform signature`() {
        assertEquals(systemUa, UaManager.uaForPreset(UaManager.PRESET_SYSTEM, systemUa))
        assertTrue(UaManager.uaForPreset(UaManager.PRESET_ANDROID_PHONE, systemUa).contains("Android 14"))
        assertTrue(UaManager.uaForPreset(UaManager.PRESET_ANDROID_PHONE, systemUa).contains("Mobile"))
        assertTrue(UaManager.uaForPreset(UaManager.PRESET_ANDROID_TABLET, systemUa).contains("Tablet"))
        assertFalse(UaManager.uaForPreset(UaManager.PRESET_ANDROID_TABLET, systemUa).contains("Mobile Safari"))
        assertTrue(UaManager.uaForPreset(UaManager.PRESET_IPHONE, systemUa).contains("iPhone"))
        assertTrue(UaManager.uaForPreset(UaManager.PRESET_IPAD, systemUa).contains("iPad"))
        assertTrue(UaManager.uaForPreset(UaManager.PRESET_WINDOWS, systemUa).contains("Windows NT"))
        assertTrue(UaManager.uaForPreset(UaManager.PRESET_MAC, systemUa).contains("Macintosh"))
    }

    @Test
    fun `custom empty falls back to system UA`() {
        assertEquals(systemUa, UaManager.uaForPreset(UaManager.PRESET_CUSTOM, systemUa, customUa = ""))
        assertEquals(systemUa, UaManager.uaForPreset(UaManager.PRESET_CUSTOM, systemUa, customUa = "   "))
        assertEquals("MyAgent/1.0 (Test)", UaManager.uaForPreset(UaManager.PRESET_CUSTOM, systemUa, customUa = "MyAgent/1.0 (Test)"))
    }

    @Test
    fun `uaFor precedence is site custom then preset then legacy mode`() {
        val manager = UaManager(systemUa, siteConfigs = { host ->
            if (host == "site.example") cn.olfact.web.browser.SiteConfig(host, customUa = "SiteAgent/2.0") else null
        })
        // 站点自定义 UA 最高
        assertEquals("SiteAgent/2.0", manager.uaFor("site.example", cn.olfact.web.browser.UaMode.MOBILE, preset = UaManager.PRESET_IPHONE))
        // 预设优先于旧 uaMode
        assertEquals(
            UaManager.uaForPreset(UaManager.PRESET_IPHONE, systemUa),
            manager.uaFor("other.example", cn.olfact.web.browser.UaMode.DESKTOP, preset = UaManager.PRESET_IPHONE)
        )
        // 没有预设：旧行为不变（DESKTOP / CUSTOM / MOBILE）
        assertEquals(UaManager.DESKTOP_UA, manager.uaFor("other.example", cn.olfact.web.browser.UaMode.DESKTOP, preset = null))
        assertEquals("Legacy/1", manager.uaFor("other.example", cn.olfact.web.browser.UaMode.CUSTOM, customUa = "Legacy/1", preset = null))
        assertEquals(systemUa, manager.uaFor("other.example", cn.olfact.web.browser.UaMode.MOBILE, preset = null))
        // 预设 system 但旧 mode=DESKTOP：system 只是「不覆盖旧模式」，保持旧调用方语义
        assertEquals(UaManager.DESKTOP_UA, manager.uaFor("other.example", cn.olfact.web.browser.UaMode.DESKTOP, preset = UaManager.PRESET_SYSTEM))
    }

    @Test
    fun `dirty preset never yields empty UA`() {
        val manager = UaManager(systemUa)
        assertEquals(systemUa, manager.uaFor(null, cn.olfact.web.browser.UaMode.MOBILE, preset = "bogus"))
        assertTrue(manager.uaFor(null, cn.olfact.web.browser.UaMode.CUSTOM, customUa = "", preset = "bogus").isNotBlank())
    }
}
