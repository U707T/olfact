package cn.olfact.web.browser

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

private val Context.siteConfigDataStore: DataStore<Preferences> by preferencesDataStore(name = "olfact_sites")

/**
 * 按域名的站点配置（JS / 图片 / 夜间 / 桌面 UA / DoH）。
 *
 * 用 DataStore 存一份 JSON 映射：站点条目通常是几十条，整表读写的成本远低于引入 Room。
 * 读路径走内存缓存，[configFor] 可以在 UI 线程直接调用。
 */
class SiteConfigStore(private val context: Context) {

    private val key = stringPreferencesKey(KEY_SITES)

    /** 缓存放 companion：界面/渲染器可能各建一个实例，缓存分裂就会出现「设置改了但网页不生效」。 */
    private val cache: ConcurrentHashMap<String, SiteConfig> get() = CACHE

    private val loaded: Boolean get() = LOADED

    suspend fun load() {
        val raw = runCatching { context.siteConfigDataStore.data.first()[key] }.getOrNull()
        cache.clear()
        cache.putAll(decode(raw))
        LOADED = true
        loading.set(false)
    }

    fun isLoaded(): Boolean = loaded

    /**
     * 非挂起地保证「已经尝试加载过」一次。
     *
     * 渲染器/主菜单都是同步取配置（[configFor] 在主线程调用），而 DataStore 只能异步读；
     * 这里在后台线程跑一次 [load]，界面先吃默认值、下一帧就吃到真实配置。
     * 重复调用是空操作。
     */
    fun ensureLoaded() {
        if (LOADED) return
        if (!loading.compareAndSet(false, true)) return
        Thread {
            runCatching { kotlinx.coroutines.runBlocking { load() } }
                .onFailure { loading.set(false) }
        }.apply {
            name = "olfact-site-config-load"
            isDaemon = true
            start()
        }
    }

    fun configFor(host: String): SiteConfig {
        val normalized = SiteConfig.normalizeHost(host)
        return cache[normalized] ?: SiteConfig(host = normalized)
    }

    suspend fun update(config: SiteConfig) {
        val normalized = SiteConfig.normalizeHost(config.host)
        if (normalized.isEmpty()) return
        if (!loaded) load()
        val merged = HashMap(cache)
        if (config.isDefault()) merged.remove(normalized) else merged[normalized] = config.copy(host = normalized)
        persist(merged)
    }

    suspend fun remove(host: String) {
        val normalized = SiteConfig.normalizeHost(host)
        if (!loaded) load()
        val merged = HashMap(cache)
        merged.remove(normalized)
        persist(merged)
    }

    val all: Flow<List<SiteConfig>>
        get() = context.siteConfigDataStore.data.map { prefs -> decode(prefs[key]).values.sortedBy { it.host } }

    private suspend fun persist(sites: Map<String, SiteConfig>) {
        val json = JSONArray()
        sites.values.forEach { site ->
            json.put(
                JSONObject().apply {
                    put("host", site.host)
                    site.javaScriptEnabled?.let { put("js", it) }
                    site.imagesEnabled?.let { put("images", it) }
                    site.nightMode?.let { put("night", it) }
                    site.desktopMode?.let { put("desktop", it) }
                    site.customUa?.let { put("ua", it) }
                    site.uaPreset?.takeIf { it.isNotBlank() }?.let { put("uap", it) }
                    site.dohEnabled?.let { put("doh", it) }
                }
            )
        }
        context.siteConfigDataStore.edit { prefs -> prefs[key] = json.toString() }
        cache.clear()
        cache.putAll(sites)
        LOADED = true
    }

    private fun decode(raw: String?): Map<String, SiteConfig> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val array = JSONArray(raw)
            buildMap {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val host = item.optString("host").takeIf { it.isNotBlank() } ?: continue
                    put(
                        host,
                        SiteConfig(
                            host = host,
                            javaScriptEnabled = item.optBooleanOrNull("js"),
                            imagesEnabled = item.optBooleanOrNull("images"),
                            nightMode = item.optBooleanOrNull("night"),
                            desktopMode = item.optBooleanOrNull("desktop"),
                            customUa = item.optString("ua").takeIf { it.isNotBlank() },
                            // 旧条目没有 "uap" 时为 null（跟随全局）；脏值由 UaManager.normalizePreset 归一。
                            uaPreset = item.optString("uap").takeIf { it.isNotBlank() },
                            dohEnabled = item.optBooleanOrNull("doh")
                        )
                    )
                }
            }
        }.getOrDefault(emptyMap())
    }

    private fun JSONObject.optBooleanOrNull(name: String): Boolean? =
        if (has(name) && !isNull(name)) optBoolean(name) else null

    private fun SiteConfig.isDefault(): Boolean =
        javaScriptEnabled == null && imagesEnabled == null && nightMode == null &&
            desktopMode == null && customUa == null && uaPreset.isNullOrBlank() && dohEnabled == null

    companion object {
        private const val KEY_SITES = "sites_json"

        /** 进程级缓存：多个实例共享（见 [cache] 的说明）。 */
        private val CACHE = ConcurrentHashMap<String, SiteConfig>()

        @Volatile
        private var LOADED = false

        private val loading = java.util.concurrent.atomic.AtomicBoolean(false)

        @Volatile
        private var shared: SiteConfigStore? = null

        /**
         * 跨组入口（A 组站点配置页 / B 组渲染器与主菜单）统一取这一份实例。
         * 传 Application context，避免持有 Activity。
         */
        fun get(context: Context): SiteConfigStore =
            shared ?: synchronized(this) {
                shared ?: SiteConfigStore(context.applicationContext).also { shared = it }
            }
    }
}
