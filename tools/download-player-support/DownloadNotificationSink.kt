package cn.olfact.download.notify

import cn.olfact.download.DownloadRecord

interface DownloadNotificationSink {
    fun notifyProgress(record: DownloadRecord, force: Boolean = false)
    fun notifyCompleted(record: DownloadRecord)
    fun notifyFailed(record: DownloadRecord)
    fun cancel(recordId: String)
}
