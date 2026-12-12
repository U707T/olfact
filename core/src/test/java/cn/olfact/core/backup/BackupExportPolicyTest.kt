package cn.olfact.core.backup

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 审计 🔵-3：SAF 导出失败时不能误删用户已有的目标文件。 */
class BackupExportPolicyTest {

    @Test
    fun `只有写入前为空文档才允许失败后删除`() {
        assertTrue("本次新建的空文档可以删", BackupExportPolicy.shouldDeleteAfterFailure(0L))
        assertFalse("已有内容的旧文件不能删", BackupExportPolicy.shouldDeleteAfterFailure(1024L))
        assertFalse("尺寸未知时保守保留", BackupExportPolicy.shouldDeleteAfterFailure(null))
        assertFalse("异常尺寸同样保守保留", BackupExportPolicy.shouldDeleteAfterFailure(-1L))
    }
}
