package cn.olfact.app.data

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 进程内环形日志。崩溃与网络日志页读它；写满 300 条后丢最旧的。
 *
 * 不写文件：本机排查够用，且避免申请存储权限。
 * 线程：写入可能来自后台线程（下载 / GM 桥），条目与监听器都由 [lock] 保护；
 * 监听器回调在锁外执行，避免回调里再读日志造成死锁。
 */
object AppLog {

    enum class Level { DEBUG, INFO, WARN, ERROR }

    data class Entry(val at: Long, val level: Level, val tag: String, val message: String) {
        fun time(): String = formatTime(at)
    }

    /** 共享 formatter：日志页一次要渲染几百条，不能每条都 new 一个。 */
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private fun formatTime(at: Long): String = synchronized(timeFormat) {
        timeFormat.format(Date(at))
    }

    private const val CAPACITY = 300
    private val lock = Any()
    private val entries = ArrayDeque<Entry>()
    private val listeners = mutableListOf<() -> Unit>()

    /**
     * 采集阈值（由「开发者选项 → 日志级别」写入）。
     *
     * 低于该级别的日志**直接丢弃**，不占 300 条环形缓冲：设成「仅错误」后还照样记录
     * INFO/DEBUG 会把真正的错误挤出缓冲（审计 APP-P2-06）。默认 DEBUG = 不丢任何级别，
     * 只有用户在设置里主动调高才会过滤；日志页自己的显示过滤仍保留。
     */
    @Volatile
    private var threshold: Level = Level.DEBUG

    fun setThreshold(level: Level) {
        threshold = level
    }

    fun threshold(): Level = threshold

    /**
     * 设置项 `more.log_level`（debug / info / warn / error）→ [Level]。
     * 非法值（旧备份脏数据、未来新增的档位）按 INFO 处理，不会把日志屏清空。
     */
    fun fromSetting(raw: String): Level = when (raw.trim().lowercase()) {
        "debug" -> Level.DEBUG
        "warn" -> Level.WARN
        "error" -> Level.ERROR
        else -> Level.INFO
    }

    fun log(level: Level, tag: String, message: String) {
        if (level.ordinal < threshold.ordinal) return
        val snapshot = synchronized(lock) {
            entries.addFirst(Entry(System.currentTimeMillis(), level, tag, message))
            while (entries.size > CAPACITY) entries.removeLast()
            listeners.toList()
        }
        snapshot.forEach { runCatching { it() } }
    }

    fun d(tag: String, message: String) = log(Level.DEBUG, tag, message)
    fun i(tag: String, message: String) = log(Level.INFO, tag, message)
    fun w(tag: String, message: String) = log(Level.WARN, tag, message)
    fun e(tag: String, message: String) = log(Level.ERROR, tag, message)

    fun all(): List<Entry> = synchronized(lock) { entries.toList() }

    fun clear() {
        val snapshot = synchronized(lock) {
            entries.clear()
            listeners.toList()
        }
        snapshot.forEach { runCatching { it() } }
    }

    fun observe(listener: () -> Unit) {
        synchronized(lock) { listeners.add(listener) }
    }

    fun unobserve(listener: () -> Unit) {
        synchronized(lock) { listeners.remove(listener) }
    }
}
