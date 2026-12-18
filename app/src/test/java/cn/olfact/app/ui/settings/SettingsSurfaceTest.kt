package cn.olfact.app.ui.settings

import cn.olfact.app.data.AppLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置面纯逻辑回归：日志级别、语言名、下载器/播放器显示名。
 *
 * 这些值直接显示在设置页和「开发者选项」里，脏值会让用户看到「未设置」或日志页过滤空。
 */
class SettingsSurfaceTest {

    @Test
    fun `log level keys map to app log levels and fall back to info`() {
        assertEquals(AppLog.Level.DEBUG, SettingsSurface.parseLogLevel("debug"))
        assertEquals(AppLog.Level.INFO, SettingsSurface.parseLogLevel("info"))
        assertEquals(AppLog.Level.WARN, SettingsSurface.parseLogLevel("warn"))
        assertEquals(AppLog.Level.ERROR, SettingsSurface.parseLogLevel("error"))

        // 旧备份 / 手改配置里的脏值不能把日志页过滤成空
        assertEquals(AppLog.Level.INFO, SettingsSurface.parseLogLevel("verbose"))
        assertEquals(AppLog.Level.INFO, SettingsSurface.parseLogLevel(""))
        // 大小写与首尾空格按同一口径归一
        assertEquals(AppLog.Level.WARN, SettingsSurface.parseLogLevel("  WARN "))
    }

    @Test
    fun `log level options cover every app log level and are unique`() {
        val options = SettingsSurface.logLevelOptions()
        assertEquals(4, options.size)
        assertEquals(options.size, options.map { it.first }.toSet().size)
        assertEquals(
            listOf("debug", "info", "warn", "error"),
            options.map { it.first }
        )
        options.forEach { (key, label) ->
            // 每个选项都能被 parseLogLevel 解析，且文案非空
            assertTrue(label.isNotBlank())
            assertTrue(SettingsSurface.parseLogLevel(key) in AppLog.Level.entries)
        }
    }

    @Test
    fun `language label only claims simplified chinese`() {
        assertEquals("简体中文", SettingsSurface.languageLabel(""))
        assertEquals("简体中文", SettingsSurface.languageLabel("zh"))
        assertEquals("简体中文", SettingsSurface.languageLabel("zh-CN"))
        // 英文（含 en-US）明确标注「暂未提供」，比谎称已切换更有用
        assertEquals("English（暂未提供）", SettingsSurface.languageLabel("en-US"))
        assertEquals("English（暂未提供）", SettingsSurface.languageLabel("en"))
        // 其它语言没有资源，回落到内置中文
        assertEquals("简体中文", SettingsSurface.languageLabel("ja"))
    }

    @Test
    fun `downloader and player labels fall back to builtin`() {
        assertEquals("内置下载器", SettingsSurface.downloaderLabel("builtin"))
        assertEquals("系统下载器", SettingsSurface.downloaderLabel("system"))
        assertEquals("外部下载器", SettingsSurface.downloaderLabel("external"))
        assertEquals("内置下载器", SettingsSurface.downloaderLabel(""))
        assertEquals("内置下载器", SettingsSurface.downloaderLabel("unknown"))

        assertEquals("内置播放器", SettingsSurface.playerBackendLabel("builtin"))
        assertEquals("外部播放器", SettingsSurface.playerBackendLabel("external"))
        // 大小写/空格脏值按外部播放器处理（不能悄悄退回内置，否则用户以为设置没生效）
        assertEquals("外部播放器", SettingsSurface.playerBackendLabel("EXTERNAL "))
        assertEquals("内置播放器", SettingsSurface.playerBackendLabel(""))
    }
}
