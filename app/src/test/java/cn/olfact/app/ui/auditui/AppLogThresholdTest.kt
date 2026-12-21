package cn.olfact.app.ui.auditui

import cn.olfact.app.data.AppLog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 日志采集阈值（审计 APP-P2-06）：`more.log_level` 不只是日志页的默认过滤，
 * 还要控制「写不写进 300 条环形缓冲」——否则设成「仅错误」后 INFO/DEBUG 照样把错误挤出去。
 */
class AppLogThresholdTest {

    @Before
    fun reset() {
        AppLog.clear()
        AppLog.setThreshold(AppLog.Level.DEBUG)
    }

    @After
    fun restore() {
        AppLog.setThreshold(AppLog.Level.DEBUG)
        AppLog.clear()
    }

    @Test
    fun `threshold drops lower levels before they enter the buffer`() {
        AppLog.setThreshold(AppLog.Level.ERROR)
        AppLog.d("t", "debug-line")
        AppLog.i("t", "info-line")
        AppLog.w("t", "warn-line")
        AppLog.e("t", "error-line")

        assertEquals(listOf("error-line"), AppLog.all().map { it.message })
    }

    @Test
    fun `warn threshold keeps warn and error only`() {
        AppLog.setThreshold(AppLog.Level.WARN)
        AppLog.d("t", "debug-line")
        AppLog.i("t", "info-line")
        AppLog.w("t", "warn-line")
        AppLog.e("t", "error-line")

        assertEquals(listOf("error-line", "warn-line"), AppLog.all().map { it.message })
    }

    @Test
    fun `default threshold keeps every level`() {
        AppLog.d("t", "debug-line")
        AppLog.i("t", "info-line")

        assertEquals(2, AppLog.all().size)
    }

    @Test
    fun `setting values parse to levels and unknown values fall back to info`() {
        assertEquals(AppLog.Level.DEBUG, AppLog.fromSetting("debug"))
        assertEquals(AppLog.Level.INFO, AppLog.fromSetting(" info "))
        assertEquals(AppLog.Level.WARN, AppLog.fromSetting("WARN"))
        assertEquals(AppLog.Level.ERROR, AppLog.fromSetting("error"))
        assertEquals(AppLog.Level.INFO, AppLog.fromSetting(""))
        assertEquals(AppLog.Level.INFO, AppLog.fromSetting("verbose"))
        assertTrue(AppLog.fromSetting("error").ordinal > AppLog.fromSetting("warn").ordinal)
    }
}
