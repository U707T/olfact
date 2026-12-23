package cn.olfact.web.browser

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import cn.olfact.core.backup.MergeReport
import cn.olfact.core.backup.SiteConfigRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap

private val Context.siteConfigDataStore: DataStore<Preferences> by preferencesDataStore(name = "olfact_sites")

/**
 * 按域名的站点配置（JS / 图片 / 夜间 / UA / DoH + 广告拦截、用户脚本、嗅探提示、
 * 下载确认、外部唤起、定位、返回不重载、强制新窗口）。
 *
 * 用 DataStore 存一份 JSON 映射：站点条目通常是几十条，整表读写的成本远低于引入 Room。
 * 读路径走内存缓存，[configFor] 可以在 UI 线程直接调用。
 *
 * 备份/恢复入口是 [exportForBackup] / [importForBackup]：它们与界面读写同一份缓存和
 * DataStore（`olfact_sites` 是**独立** DataStore，不在 `olfact_settings` 里，所以旧备份
 * 的 settings 段永远拿不到它，必须单独成段）。
 */
class SiteConfigStore(private val context: Context) {

    private val key = stringPreferencesKey(KEY_SITES)

    /** 缓存放 companion：界面/渲染器可能各建一个实例，缓存分裂就会出现「设置改了但网页不生效」。 */
    private val cache: ConcurrentHashMap<String, SiteConfig> get() = CACHE

    private val loaded: Boolean get() = LOADED

    /**
     * 读一次 DataStore 填缓存。
     *
     * @return 读取是否成功。失败时**不**把缓存当空表写回：以前 `update()` 在加载失败后
     * 会拿空缓存 + 新站点整表 persist，等于把用户其它站点的配置抹掉（发版复核）。
     */
    suspend fun load(): Boolean {
        val result = runCatching { context.siteConfigDataStore.data.first()[key] }
        if (result.isFailure) {
            loading.set(false)
            return false
        }
        cache.clear()
        cache.putAll(SiteConfigBackup.decodeJson(result.getOrNull()))
        LOADED = true
        loading.set(false)
        notifyLoaded()
        return true
    }

    fun isLoaded(): Boolean = loaded

    /**
     * 首次加载完成后回调一次（切主线程）。
     *
     * 冷启动时主框架（`MainActivity.applyEyeCare`）比渲染器更早读 [configFor]，
     * 那时缓存还是空的，站点级护眼会按全局值渲染且没有人再算一遍（AUD-05）。
     * 已经加载过则立即回调，语义等同「配置已就绪」。
     *
     * @return 取消注册；调用方（Activity）在销毁时调用，避免持有已死的界面。
     */
    fun whenLoaded(block: () -> Unit): () -> Unit {
        if (LOADED) {
            block()
            return {}
        }
        pendingLoaded += block
        return { pendingLoaded.remove(block) }
    }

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
            runCatching { runBlocking { load() } }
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

    suspend fun update(config: SiteConfig): Boolean {
        val normalized = SiteConfig.normalizeHost(config.host)
        if (normalized.isEmpty()) return false
        if (!loaded && !load()) return false
        val merged = HashMap(cache)
        if (config.isDefault()) merged.remove(normalized) else merged[normalized] = config.copy(host = normalized)
        persist(merged)
        return true
    }

    suspend fun remove(host: String): Boolean {
        val normalized = SiteConfig.normalizeHost(host)
        if (!loaded && !load()) return false
        val merged = HashMap(cache)
        merged.remove(normalized)
        persist(merged)
        return true
    }

    val all: Flow<List<SiteConfig>>
        get() = context.siteConfigDataStore.data.map { prefs ->
            SiteConfigBackup.decodeJson(prefs[key]).values.sortedBy { it.host }
        }

    // ------------------------------------------------------------------ 备份

    /**
     * 备份在 IO 线程读取持久化快照，避免缓存刷新时短暂的空表被写入备份。
     * 读取失败必须中止备份（包括恢复前快照），不能当作没有站点配置。
     */
    fun exportForBackup(): List<SiteConfigRecord> {
        val raw = try {
            runBlocking { context.siteConfigDataStore.data.first()[key] }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw java.io.IOException("读取网站配置失败", e)
        }
        return backupRecords(raw)
    }

    /**
     * 备份恢复：按 host 合并——同 host 以备份为准、本机独有的站点保留、不删除任何条目。
     * 写回 DataStore 并刷新缓存，返回后 [configFor] 立刻拿到恢复的配置。
     */
    fun importForBackup(records: List<SiteConfigRecord>, preferIncoming: Boolean = true): MergeReport {
        if (records.isEmpty()) return MergeReport("siteConfigs")
        return runBlocking {
            // 读不到本机配置时不要合并：拿空表当基线会把恢复包里的条目当成全部，
            // 本机独有的站点在随后的 persist 里被整表覆盖掉。
            if (!LOADED && !load()) {
                return@runBlocking MergeReport("siteConfigs", skipped = records.size)
            }
            val (merged, report) = SiteConfigBackup.merge(cache, records, preferIncoming)
            if (report.changed > 0) persist(merged)
            report
        }
    }

    private suspend fun persist(sites: Map<String, SiteConfig>) {
        context.siteConfigDataStore.edit { prefs ->
            prefs[key] = SiteConfigBackup.encodeJson(sites.values.sortedBy { it.host })
        }
        cache.clear()
        cache.putAll(sites)
        LOADED = true
        notifyLoaded()
    }

    /** 一次性回调队列：`load()` 在后台线程收尾，界面回调统一切到主线程执行。 */
    private fun notifyLoaded() {
        if (pendingLoaded.isEmpty()) return
        val callbacks = pendingLoaded.toList()
        pendingLoaded.clear()
        MAIN_HANDLER.post { callbacks.forEach { runCatching { it() } } }
    }

    companion object {
        private const val KEY_SITES = "sites_json"

        internal fun backupRecords(raw: String?): List<SiteConfigRecord> {
            if (raw == null) return emptyList()
            val sites = SiteConfigBackup.decodeJson(raw)
            // 界面解码器容错返回空表；备份不能把损坏或跳过的记录当作正常空表。
            val count = runCatching { org.json.JSONArray(raw).length() }.getOrNull()
            if (count != sites.size) throw java.io.IOException("网站配置损坏，无法完整备份")
            return SiteConfigBackup.toRecords(sites.values)
        }

        /** 进程级缓存：多个实例共享（见 [cache] 的说明）。 */
        private val CACHE = ConcurrentHashMap<String, SiteConfig>()

        @Volatile
        private var LOADED = false

        private val loading = java.util.concurrent.atomic.AtomicBoolean(false)

        /** 等首次加载的界面回调（[whenLoaded]）。 */
        private val pendingLoaded = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

        /** 延迟初始化：类初始化阶段不碰 Looper，纯 JVM 环境加载本类也不会立刻失败。 */
        private val MAIN_HANDLER by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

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

        /**
         * 清掉进程级缓存与单例：只给单测用（Robolectric 每个用例换应用实例/文件目录），
         * 生产代码不调用。
         */
        fun clearCacheForTests() {
            CACHE.clear()
            LOADED = false
            loading.set(false)
            pendingLoaded.clear()
            shared = null
        }
    }
}
