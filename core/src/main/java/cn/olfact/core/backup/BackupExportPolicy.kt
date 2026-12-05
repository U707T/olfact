package cn.olfact.core.backup

/**
 * SAF 导出失败时的删除策略（审计 🔵-3）。
 *
 * `CreateDocument` 在不同文件管理器上可能被用来"覆盖已有文件"，所以写失败/取消后
 * 直接 `deleteDocument(uri)` 有概率把用户原有的旧备份删掉。只有确认目标在写入前是
 * 空文档（本次新建/被截断前为空）时，才允许删除自己写了一半的文件；尺寸未知或非空
 * 一律保留——本地目录里始终还有一份完整副本，宁可留一个半截文件，也不误删用户文件。
 */
object BackupExportPolicy {
    fun shouldDeleteAfterFailure(sizeBeforeWrite: Long?): Boolean = sizeBeforeWrite == 0L
}
