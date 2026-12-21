package cn.olfact.app.data

import cn.olfact.core.api.SettingsKey
import cn.olfact.core.api.SettingsRepository
import kotlinx.coroutines.flow.MutableSharedFlow

/** Settings facade substitute; tests do not exercise app/Core/DataStore initialization. */
object K {
    val HISTORY_LIMIT = SettingsKey("ui.history_limit", "1000")
    val RESTORE_TABS = SettingsKey("ui.restore_tabs", "manual")
    val SEARCH_ENGINE = SettingsKey("ui.search_engine", "baidu")
    val SEARCH_CUSTOM = SettingsKey("ui.search_custom", "")
    val SEARCH_ENGINES = SettingsKey("ui.search_engines", "")
    val DOH_ENABLED = SettingsKey("doh.enabled", false)
    val DOH_MODE = SettingsKey("doh.mode", "smart")
    val DOH_UPSTREAM = SettingsKey("doh.upstream", "auto")
    val DOH_RULES = SettingsKey("doh.rules", "")
    // 轻量单测默认关闭，避免测试期间访问外部 CFluxDo 路由表。
    val DOH_LINUX_ACCEL = SettingsKey("doh.linux_accel", false)
    /** UA 切换（Via 式）：预设 id / 自定义 UA / 旧「桌面模式」兼容键。 */
    val WEB_UA_PRESET = SettingsKey("web.ua_preset", "")
    val WEB_CUSTOM_UA = SettingsKey("web.custom_ua", "")
    val DESKTOP_MODE = SettingsKey("web.desktop", false)
}
class MemorySettings : SettingsRepository {
    private val data = HashMap<String, Any?>()
    @Suppress("UNCHECKED_CAST") override fun <T> get(key: SettingsKey<T>): T = if (data.containsKey(key.name)) data[key.name] as T else key.default
    override fun <T> set(key: SettingsKey<T>, value: T) { data[key.name] = value }
    override val changes = MutableSharedFlow<String>()
    override fun reset() { data.clear() }
}
object AppSettings {
    /**
     * 与真实实现（`lateinit var repo: SettingsRepository`）保持可替换：
     * UaSettingsTest 通过反射把仓库换成 InMemorySettingsRepository，`val` 是 final 字段换不了。
     */
    var repo: SettingsRepository = MemorySettings()
    fun <T> get(key: SettingsKey<T>): T = repo.get(key)
    fun <T> set(key: SettingsKey<T>, value: T) = repo.set(key, value)
    fun reset() = repo.reset()
}
