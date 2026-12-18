package cn.olfact.download.notify

import cn.olfact.download.DownloadRecord

interface DownloadNotificationSink {
    fun notifyProgress(record: DownloadRecord, force: Boolean = false)
    /** [strong] = 「下载完成强提示」：Android 侧换成高优先级渠道，JVM 替身忽略。 */
    fun notifyCompleted(record: DownloadRecord, strong: Boolean = false)
    fun notifyFailed(record: DownloadRecord)
    fun cancel(recordId: String)
}
