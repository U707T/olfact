package cn.olfact.core.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import cn.olfact.core.api.SettingsKey
import cn.olfact.core.api.SettingsRepository
import cn.olfact.core.b4.B4Log
import cn.olfact.core.b4.StoreFiles
import cn.olfact.core.log.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val SETTINGS_STORE_NAME = "olfact_settings"

/** 同一份 preferences_pb 只能有一个 DataStore 实例（DataStore 会主动报错），按 applicationContext 记忆。 */
private val settingsStores = java.util.Collections.synchronizedMap(java.util.WeakHashMap<Context, DataStore<Preferences>>())

/** getOrPut 在同步 Map 上不是一次原子操作：两个线程同时首次访问会各建一个 store。 */
private val settingsStoreLock = Any()

private val Context.olfactSettingsStore: DataStore<Preferences>
    get() {
        val app = applicationContext
        settingsStores[app]?.let { return it }
        return synchronized(settingsStoreLock) {
            settingsStores[app] ?: createSettingsStore(app).also { settingsStores[app] = it }
        }
    }

/**
 * 建 store 时带上 corruption handler：`preferences_pb` 被写坏（断电 / 磁盘满 / 杀进程正好落在
 * rename 中间）时，没有 handler 的话 `CorruptionException` 会在每一次读和写时重新抛出——
 * 所有设置永久静默回到默认值、`set()` 永远不落盘、`awaitLoaded()` 白等超时，用户只能清应用数据。
 * 这里先把坏档改名归档保留现场，再交给 DataStore 用空 preferences 重建。
 */
private fun createSettingsStore(context: Context): DataStore<Preferences> {
    val file = context.preferencesDataStoreFile(SETTINGS_STORE_NAME)
    return PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { failure ->
            val archive = StoreFiles.quarantine(file)
            B4Log.w("settings", "设置文件损坏，已归档为 ${archive?.name ?: "（归档失败，原文件已被空档覆盖）"}，设置按默认值重建", failure)
            emptyPreferences()
        },
        produceFile = { file },
    )
}

/** Single process owner. Ordered writes preserve immediate reads without exposing a stale disk snapshot. */
class DataStoreSettingsRepository internal constructor(
    private val store: DataStore<Preferences>,
    scope: CoroutineScope,
) : SettingsRepository {
    constructor(
        context: Context,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    ) : this(context.applicationContext.olfactSettingsStore, scope)

    private class Edit(
        val values: Map<String, Any?> = emptyMap(),
        val clear: Boolean = false,
        val keep: Set<String> = emptySet(),
        val overwrite: Boolean = true,
        val acknowledgement: CompletableDeferred<Int>? = null,
        val isImport: Boolean = false,
        val clearOnChange: Map<String, Set<String>> = emptyMap(),
    ) {
        fun valuesToWrite(current: Map<String, Any>): Map<String, Any?> {
            val accepted = values.filter { (key, value) ->
                val old = current[key]
                if (isImport && old != null) overwrite && compatibleType(old, value) else true
            }
            if (clearOnChange.isEmpty()) return accepted
            return accepted.toMutableMap().apply {
                for ((key, value) in accepted) {
                    if (current[key] == value || (current[key] == null && value == "")) continue
                    clearOnChange[key]?.forEach { dependent -> put(dependent, null) }
                }
            }
        }
    }

    private val lock = Any()
    private val queue = Channel<Edit>(Channel.UNLIMITED)
    private val pending = LinkedHashSet<Edit>()
    private var persisted: Map<String, Any> = emptyMap()
    @Volatile private var snapshot: Map<String, Any> = emptyMap()

    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()
    private val emitter = MutableSharedFlow<String>(extraBufferCapacity = 64)
    override val changes: Flow<String> = emitter

    init {
        scope.launch {
            try {
                val initial = store.data.first().toValues()
                synchronized(lock) {
                    persisted = initial
                    publishSnapshot()
                }
                _loaded.value = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(e, "settings 读取失败，按默认值运行")
                // 读失败也要落定：否则 awaitLoaded() 每次白等到超时，调用方拿不到任何结论。
                _loaded.value = true
            }
            for (edit in queue) persist(edit)
        }.invokeOnCompletion { error ->
            synchronized(lock) {
                queue.close(error)
                pending.forEach { it.acknowledgement?.cancel() }
                pending.clear()
                publishSnapshot()
            }
        }
    }

    private fun enqueue(edit: Edit) = synchronized(lock) {
        queue.trySend(edit).getOrThrow()
        pending.add(edit)
        publishSnapshot()
    }

    private fun publishSnapshot() {
        val values = persisted.toMutableMap()
        for (edit in pending) {
            if (edit.acknowledgement?.isCancelled == true || edit.isImport) continue
            if (edit.clear) values.keys.retainAll(edit.keep)
            for ((key, value) in edit.values) {
                if (value == null) values.remove(key) else values[key] = value
            }
        }
        snapshot = values
    }

    private suspend fun persist(edit: Edit) {
        if (edit.acknowledgement?.isCancelled == true) {
            synchronized(lock) { pending.remove(edit); publishSnapshot() }
            return
        }
        try {
            var written = emptySet<String>()
            val updated = store.edit { prefs ->
                val values = edit.valuesToWrite(prefs.toValues())
                written = if (edit.clear) prefs.toValues().keys else values.keys
                if (edit.clear) {
                    prefs.asMap().keys
                        .map { it.name }
                        .filterNot { it in edit.keep }
                        .forEach { prefs.remove(stringPreferencesKey(it)) }
                }
                values.forEach { (key, value) -> prefs.writeValue(key, value) }
            }.toValues()
            synchronized(lock) {
                persisted = updated
                pending.remove(edit)
                publishSnapshot()
            }
            _loaded.value = true
            edit.acknowledgement?.complete(written.count { it in edit.values })
            written.forEach { emitter.emit(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            synchronized(lock) { pending.remove(edit); publishSnapshot() }
            edit.acknowledgement?.completeExceptionally(e)
            Log.e(e, "设置写入失败：${edit.values.keys}")
        }
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T> get(key: SettingsKey<T>): T {
        val raw = snapshot[key.name] ?: return key.default
        val default = key.default
        if (default != null && !compatibleType(default, raw)) {
            Log.w("设置项类型不匹配：${key.name}，回退默认值")
            return default
        }
        return raw as T
    }

    override fun <T> set(key: SettingsKey<T>, value: T) {
        enqueue(Edit(mapOf(key.name to value)))
    }

    override fun reset() {
        enqueue(Edit(clear = true))
    }

    override fun resetExcept(keep: Set<String>) {
        enqueue(Edit(clear = true, keep = keep))
    }

    /** Backups use the same snapshot visible to the UI. */
    fun exportMap(): Map<String, String> = snapshot.mapValues { (_, value) -> encodeValue(value) }

    /** Decode before writing and persist in one DataStore transaction. */
    suspend fun importMap(
        values: Map<String, String>,
        overwrite: Boolean = false,
        clearOnChange: Map<String, Set<String>> = emptyMap(),
    ): Int {
        val decoded = values.mapNotNull { (name, raw) -> decodeValue(raw)?.let { name to it } }.toMap()
        if (decoded.isEmpty()) return 0
        val acknowledgement = CompletableDeferred<Int>()
        enqueue(Edit(decoded, overwrite = overwrite, acknowledgement = acknowledgement, isImport = true, clearOnChange = clearOnChange))
        // 已经确认要写入的设置不能被调用方撤掉：WebDAV 账号/密码确认后立刻返回页面时，
        // 协程随 viewLifecycleOwner 取消，旧实现的 finally 会 cancel ack，persist() 直接丢弃
        // 这次 Edit（审计 2026-12-22 P3：新凭据静默丢失，自动备份仍用旧值）。
        return withContext(NonCancellable) {
            try {
                acknowledgement.await()
            } finally {
                if (!acknowledgement.isCompleted) acknowledgement.cancel()
            }
        }
    }

    /**
     * 等设置写盘队列清空（带超时）。
     *
     * `set()` 只是入队，真正落盘在 IO 协程；进程被划掉时最后几次改动可能还在队列里。
     * 供界面在 `onPause`/退出前尽力刷一次，超时就放弃（不能为了设置卡住生命周期）。
     */
    suspend fun flush(timeoutMs: Long = 500): Boolean {
        val drained = withTimeoutOrNull(timeoutMs) {
            while (true) {
                if (synchronized(lock) { pending.isEmpty() }) return@withTimeoutOrNull true
                kotlinx.coroutines.delay(10)
            }
            @Suppress("UNREACHABLE_CODE")
            true
        }
        return drained == true
    }

    suspend fun awaitLoaded(timeoutMs: Long = 3_000): Boolean =
        withTimeoutOrNull(timeoutMs) { loaded.first { it } } ?: false

    private fun Preferences.toValues(): Map<String, Any> =
        asMap().entries.associate { (key, value) -> key.name to value }

    private companion object {
        const val VALUE_SEP = "\u001F"

        fun compatibleType(first: Any, second: Any?): Boolean =
            if (first is Set<*>) second is Set<*> else second != null && first.javaClass == second.javaClass

        fun encodeValue(value: Any): String = when (value) {
            is Boolean -> "b:$value"
            is Int -> "i:$value"
            is Long -> "l:$value"
            is Float -> "f:$value"
            is Set<*> -> "ss:" + value.joinToString(VALUE_SEP)
            else -> "s:$value"
        }

        fun decodeValue(raw: String): Any? {
            val separator = raw.indexOf(':')
            if (separator <= 0) return null
            val body = raw.substring(separator + 1)
            return when (raw.substring(0, separator)) {
                "b" -> body.toBooleanStrictOrNull()
                "i" -> body.toIntOrNull()
                "l" -> body.toLongOrNull()
                "f" -> body.toFloatOrNull()?.takeIf { it.isFinite() }
                "ss" -> body.split(VALUE_SEP).filter { it.isNotEmpty() }.toSet()
                "s" -> body
                else -> null
            }
        }
    }

    private fun MutablePreferences.writeValue(name: String, value: Any?) {
        when (value) {
            null -> remove(stringPreferencesKey(name))
            is Boolean -> this[booleanPreferencesKey(name)] = value
            is Int -> this[intPreferencesKey(name)] = value
            is Long -> this[longPreferencesKey(name)] = value
            is Float -> this[floatPreferencesKey(name)] = value
            is String -> this[stringPreferencesKey(name)] = value
            is Set<*> -> this[stringSetPreferencesKey(name)] = value.filterIsInstance<String>().toSet()
            else -> throw IllegalArgumentException("不支持的设置类型：$name")
        }
    }
}
