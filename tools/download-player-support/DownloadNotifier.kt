package cn.olfact.download.notify
import cn.olfact.download.DownloadRecord
class DownloadNotifier {
    val cancelled = ArrayList<String>()
    fun cancel(id: String) { cancelled += id }
    fun notifyProgress(record: DownloadRecord, force: Boolean = false) = Unit
    fun notifyCompleted(record: DownloadRecord, strong: Boolean = false) = Unit
    fun notifyFailed(record: DownloadRecord) = Unit
}
