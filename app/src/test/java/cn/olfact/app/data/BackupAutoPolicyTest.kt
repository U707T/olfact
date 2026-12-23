package cn.olfact.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * APP-P1-03：恢复后「自动备份开 + WebDAV 地址在 + 密码空」必须暂停，不能照旧排程。
 * 纯 JVM 用例，不依赖 Android/WorkManager。
 */
class BackupAutoPolicyTest {

    @Test
    fun `地址在但密码为空时暂停自动备份`() {
        assertTrue(BackupAutoPolicy.shouldPause("twelve", "https://dav.example.com/dav", null))
        assertTrue("空字符串也等于没有密码", BackupAutoPolicy.shouldPause("daily", "https://dav.example.com/dav", ""))
        assertTrue("空白密码同样视为不可用", BackupAutoPolicy.shouldPause("weekly", "https://dav.example.com/dav", "  "))
    }

    @Test
    fun `匿名仅在本机明确选择后排程且恢复不能继承`() {
        val url = "https://dav.example.com/dav"
        assertFalse(BackupAutoPolicy.shouldPause("daily", url, null, username = "", anonymousConfirmed = true))
        assertTrue(BackupAutoPolicy.shouldPause("daily", url, null, username = ""))
        assertTrue(BackupAutoPolicy.shouldPause("daily", url, "unused", username = "  "))
        assertTrue(BackupAutoPolicy.shouldPause("daily", url, null, username = "user", anonymousConfirmed = true))
    }

    @Test
    fun `自动备份已关闭时不处理`() {
        assertFalse(BackupAutoPolicy.shouldPause("off", "https://dav.example.com/dav", null))
    }

    @Test
    fun `没有 WebDAV 地址时不处理（本地备份不依赖密码）`() {
        assertFalse(BackupAutoPolicy.shouldPause("daily", "", null))
        assertFalse(BackupAutoPolicy.shouldPause("daily", "   ", null))
    }

    @Test
    fun `本机有密码时不暂停`() {
        assertFalse(BackupAutoPolicy.shouldPause("twelve", "https://dav.example.com/dav", "secret"))
    }

    @Test
    fun `暂停原因文案固定`() {
        assertTrue(BackupAutoPolicy.MISSING_WEBDAV_PASSWORD.contains("WebDAV 密码"))
        assertTrue(BackupAutoPolicy.MISSING_WEBDAV_PASSWORD.contains("暂停自动备份"))
    }
}
