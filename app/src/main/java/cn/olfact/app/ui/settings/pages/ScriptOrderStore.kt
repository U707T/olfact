package cn.olfact.app.ui.settings.pages

import cn.olfact.app.data.AppSettings
import cn.olfact.core.api.SettingsKey
import cn.olfact.core.api.UserScript
import cn.olfact.core.storage.DataStoreSettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 插件列表的**显示顺序**持久化，对齐原版 6.82 `JSListActivity` 的 `js_list_order`。
 *
 * 原版取证（`refreshData` / `lambda$initView2$1`）：
 * - 顺序存 LitePal `BigTextDO(key="js_list_order", value=JSON)`，内容是 `name -> index+1` 的 map；
 * - 读回时逐条 `setOrder`，**没有记录的脚本设 `Integer.MAX_VALUE`**，再 `Collections.sort`；
 *   `JsRule.compareTo` = 先比 `order`，相等再比 `name`；
 * - 没有这条记录时**完全不排序**（保持 `JSManager.listAllJsFileNames()` 的枚举顺序）。
 *
 * olfact 数据层的缺口：`UserScript`（core 与 api 两层）都没有 `order` 字段，
 * 所以顺序不能写在脚本元数据里。这里用 DataStore 设置项存同一个 map 形状（JSON 字符串），
 * 属于真实落盘（退出重进仍生效、随备份走），不是只存在内存里的假排序；键用脚本 `id`
 * 而不是原版的文件名，改名或重装同名脚本都不会丢顺序。
 */
internal object ScriptOrderStore {

    /** 与项目其它设置项同一份 DataStore；`script.list_order` 为新增的显示顺序项。 */
    private val KEY = SettingsKey("script.list_order", "")

    private val json = Json { ignoreUnknownKeys = true }

    /** 读回顺序表；损坏或没有记录时返回空表（调用方据此决定「不排序」）。 */
    fun load(): Map<String, Int> {
        val raw = runCatching { AppSettings.get(KEY) }.getOrNull().orEmpty()
        if (raw.isBlank()) return emptyMap()
        return runCatching { json.decodeFromString<Map<String, Int>>(raw) }
            .getOrDefault(emptyMap())
            .filterValues { it > 0 }
    }

    /**
     * 保存并等待真正落盘；空表直接清除记录（等价于原版没有 `js_list_order`）。
     *
     * 不能用 [AppSettings.set]：它只入队就返回，磁盘满 / IO 失败只会异步记日志，调用方会把
     * “已入队”误当成“已保存”。这里走带确认回执的 DataStore 事务，失败会抛给调用方展示。
     */
    suspend fun saveAndAwait(order: Map<String, Int>): Result<Unit> {
        return try {
            val repo = AppSettings.repo as? DataStoreSettingsRepository
                ?: throw IllegalStateException("设置存储未就绪")
            val text = if (order.isEmpty()) "" else json.encodeToString(order)
            val written = repo.importMap(mapOf(KEY.name to "s:$text"), overwrite = true)
            check(written == 1) { "顺序记录未写入" }
            Result.success(Unit)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }

    /** 兼容旧的即发即忘写入口；需要可靠确认的界面保存请用 [saveAndAwait]。 */
    @Deprecated("只入队不等待落盘；请使用 saveAndAwait")
    fun save(order: Map<String, Int>) {
        val text = if (order.isEmpty()) "" else json.encodeToString(order)
        runCatching { AppSettings.set(KEY, text) }
    }

    /**
     * 按顺序表排序：`order` 升序，缺失项排最后（`Int.MAX_VALUE`），同序再按名称。
     * 顺序表为空时**原样返回**——复刻原版「没有保存过排序就不排序」。
     */
    fun sorted(scripts: List<UserScript>, order: Map<String, Int>): List<UserScript> {
        if (order.isEmpty()) return scripts
        return scripts.sortedWith(
            compareBy<UserScript> { order[it.id] ?: Int.MAX_VALUE }.thenBy { it.name }
        )
    }
}
