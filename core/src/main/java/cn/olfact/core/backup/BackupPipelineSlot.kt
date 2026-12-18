package cn.olfact.core.backup

/**
 * 线程安全地持有已安装的备份流水线。
 *
 * [missing] 是构建时不可用的 provider 依赖。没有新依赖可用时复用现有实例；
 * 上次缺失的依赖一旦出现（例如冷启动后台模块刚装好），就构建并发布新实例。
 */
class BackupPipelineSlot<T : Any> {

    data class Installed<T : Any>(val value: T, val rebuilt: Boolean)

    private val lock = Any()
    private var value: T? = null
    private var missingAtBuild: Set<String>? = null

    fun current(): T? = synchronized(lock) { value }

    fun getOrBuild(missing: Set<String>, build: (Set<String>) -> T): Installed<T> = synchronized(lock) {
        val existing = value
        val previousMissing = missingAtBuild
        if (existing != null && previousMissing != null && (previousMissing - missing).isEmpty()) {
            return Installed(existing, rebuilt = false)
        }
        val snapshot = missing.toSet()
        val built = build(snapshot)
        value = built
        missingAtBuild = snapshot
        Installed(built, rebuilt = true)
    }
}
