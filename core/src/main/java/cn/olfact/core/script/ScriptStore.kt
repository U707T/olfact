package cn.olfact.core.script

import cn.olfact.core.b4.B4Log
import cn.olfact.core.b4.StoreFiles
import cn.olfact.core.network.requireAtMost
import cn.olfact.core.network.withCancellableResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * 脚本仓库：`index.json`（元数据）+ `scripts/<id>.user.js`（脚本体）。
 *
 * 与 ROOM 的关系：任务书写"本地文件 + Room 索引"，但 Room 单库归 B1；
 * 为了让 B4 不碰 `core/storage`、也不阻塞 B1，这里用同样的原子 JSON 索引实现，
 * 接口（list/enable/delete/body）保持不变，后续要换 Room 只替换本类内部。
 */
class ScriptStore(
    private val dir: File,
    private val json: Json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
) {

    @Serializable
    private data class IndexFile(val version: Int = 1, val items: List<UserScript> = emptyList())

    private val indexFile = File(dir, "index.json")
    private val scriptsDir = File(dir, "scripts")

    private val _scripts = MutableStateFlow<List<UserScript>>(emptyList())
    val scripts: StateFlow<List<UserScript>> = _scripts.asStateFlow()

    /**
     * 脚本体内存缓存：每次页面加载都会 `body(id)`，脚本多了以后不能每个都读盘。
     *
     * 失效依据是文件 mtime + 大小：仓库自己的写操作（install/save/delete/restore/restoreOne）
     * 会主动清掉对应条目；外部直接改文件时，下一次读取按 stat 变化重读。
     * 容量有界（条数 + 字符总量），超大脚本体不缓存，避免常驻内存膨胀。
     */
    private data class BodyCacheEntry(val modified: Long, val length: Long, val text: String)

    private val bodyCache = object : LinkedHashMap<String, BodyCacheEntry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, BodyCacheEntry>?): Boolean =
            size > MAX_BODY_CACHE_ENTRIES
    }
    private var bodyCacheChars = 0L

    private data class MatchKey(val url: String, val runAt: RunAt)

    /** `enabledFor(url, runAt)` 的结果缓存（脚本 id 列表）；任何元数据变更都会清空。 */
    private val matchCache = object : LinkedHashMap<MatchKey, List<String>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<MatchKey, List<String>>?): Boolean =
            size > MAX_MATCH_CACHE_ENTRIES
    }

    init {
        StoreFiles.ensureDir(dir)
        StoreFiles.ensureDir(scriptsDir)
        load()
    }

    @Synchronized
    fun load(): List<UserScript> {
        clearBodyCache()
        val text = StoreFiles.readText(indexFile)
        val items = if (text.isNullOrBlank()) {
            emptyList()
        } else {
            val decoded = runCatching { json.decodeFromString(IndexFile.serializer(), text) }
                .onFailure { B4Log.w(TAG, "index.json 解析失败", it) }
                .getOrNull()
            if (decoded == null) {
                // 坏索引不能直接当空用：正文 scripts/*.user.js 还在磁盘上，而界面里已经没有入口，
                // 下一次安装/编辑还会用新列表把旧条目的 name/matches/enabled 永久覆盖。
                // 先把原文件改名归档，再按空索引重建，至少留一条可恢复的路。
                val archive = StoreFiles.quarantine(indexFile)
                B4Log.w(TAG, "脚本索引损坏，已归档为 ${archive?.name ?: "（归档失败，原文件将被空索引覆盖）"}；脚本正文仍在 scripts/ 目录下")
                runCatching { saveLocked(emptyList()) }.onFailure { B4Log.w(TAG, "重建空索引失败", it) }
                emptyList()
            } else {
                decoded.items
            }
        }
        // 文件被外部删掉时，索引里的条目也要清掉，避免"装了但注入空"
        val alive = items.filter { bodyFile(it.id).isFile }
        _scripts.value = alive
        synchronized(matchCache) { matchCache.clear() }
        if (alive.size != items.size) {
            runCatching { saveLocked(alive) }.onFailure { B4Log.w(TAG, "清理失效脚本索引失败", it) }
        }
        return alive
    }

    private fun saveLocked(items: List<UserScript>) {
        StoreFiles.writeAtomic(indexFile, json.encodeToString(IndexFile.serializer(), IndexFile(items = items)))
        _scripts.value = items
        // 元数据（含 enabled / matches / runAt）变了，URL 匹配结果必须整体失效。
        synchronized(matchCache) { matchCache.clear() }
    }

    /**
     * 正文和索引分属两个文件，无法做单次原子提交；索引提交失败时恢复原正文，
     * 新脚本则删除刚写入的正文。旧正文无法读取时在改写前终止，避免丢失回滚点。
     */
    private fun saveBodyAndIndex(id: String, code: String, items: List<UserScript>) {
        val target = bodyFile(id)
        val previous = when {
            !target.exists() -> null
            !target.isFile -> throw IllegalStateException("脚本正文路径不是文件: $target")
            else -> target.readText()
        }
        StoreFiles.writeAtomic(target, code)
        try {
            saveLocked(items)
            // 写盘成功：缓存里可能是刚写的新正文，也可能是旧正文，统一丢掉，下次读取按新 stat 重读。
            invalidateBody(id)
        } catch (failure: Throwable) {
            try {
                if (previous != null) {
                    StoreFiles.writeAtomic(target, previous)
                } else if (target.exists() && !target.delete()) {
                    throw IllegalStateException("无法删除未提交的脚本正文: $target")
                }
            } catch (rollbackFailure: Throwable) {
                failure.addSuppressed(rollbackFailure)
                B4Log.w(TAG, "脚本索引写入失败且正文回滚失败: $id", rollbackFailure)
            }
            // 回滚后磁盘上可能是旧正文；缓存里若已换成新正文必须丢掉，让下次读取重新按 stat 判断。
            invalidateBody(id)
            throw failure
        }
    }

    private fun requireDistinctFile(id: String) {
        val key = fileId(id)
        require(_scripts.value.none { it.id != id && fileId(it.id) == key }) { "脚本文件名冲突" }
    }

    fun bodyFile(id: String): File = File(scriptsDir, "${fileId(id)}.user.js")

    /** 仓库根目录（依赖缓存放在它下面的 `dependencies/`，跟脚本一起备份/清理）。 */
    fun directory(): File = dir

    /**
     * 文件名用的 id：只保留字母数字与 `-` `_`。
     *
     * id 可能来自备份文件（`restoreOne`）或界面传入，带 `/` 或 `..` 时
     * `File(scriptsDir, "$id.user.js")` 会写到脚本目录外面。
     * 与备份写入端的 sanitizeId 保持同一规则，保证读写一致。
     */
    private fun fileId(id: String): String =
        id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifEmpty { "script" }

    fun body(id: String): String? {
        val file = bodyFile(id)
        val modified = file.lastModified()
        val length = file.length()
        if (!file.isFile || modified <= 0L) {
            invalidateBody(id)
            return null
        }
        synchronized(bodyCache) {
            val hit = bodyCache[id]
            if (hit != null && hit.modified == modified && hit.length == length) return hit.text
        }
        val text = StoreFiles.readText(file) ?: run {
            invalidateBody(id)
            return null
        }
        synchronized(bodyCache) {
            // 读盘期间可能已被写操作更新：只有文件 stat 仍与读到的快照一致才放进缓存。
            val entry = BodyCacheEntry(modified, length, text)
            bodyCache.remove(id)?.let { bodyCacheChars -= it.text.length.toLong() }
            if (text.length <= MAX_BODY_CACHE_CHARS) {
                bodyCache[id] = entry
                bodyCacheChars += text.length.toLong()
                val iterator = bodyCache.entries.iterator()
                while (bodyCacheChars > MAX_BODY_CACHE_CHARS && iterator.hasNext()) {
                    val eldest = iterator.next()
                    if (eldest.key == id) continue
                    bodyCacheChars -= eldest.value.text.length.toLong()
                    iterator.remove()
                }
            }
        }
        return text
    }

    private fun invalidateBody(id: String) {
        synchronized(bodyCache) {
            bodyCache.remove(id)?.let { bodyCacheChars -= it.text.length.toLong() }
        }
    }

    private fun clearBodyCache() {
        synchronized(bodyCache) {
            bodyCache.clear()
            bodyCacheChars = 0L
        }
    }

    fun list(): List<UserScript> = _scripts.value

    fun find(id: String): UserScript? = _scripts.value.firstOrNull { it.id == id }

    /**
     * 安装或更新。返回 null 表示解析失败（调用方给用户提示）。
     */
    @Synchronized
    fun install(source: String, sourceUrl: String? = null): UserScriptParser.Parsed? {
        val parsed = UserScriptParser.parse(source, sourceUrl) ?: return null
        val existing = find(parsed.meta.id)
        val meta = parsed.meta.copy(
            enabled = existing?.enabled ?: true,
            installedAt = existing?.installedAt ?: parsed.meta.installedAt,
            updatedAt = System.currentTimeMillis()
        )
        requireDistinctFile(meta.id)
        val items = _scripts.value.toMutableList()
        val idx = items.indexOfFirst { it.id == meta.id }
        if (idx >= 0) items[idx] = meta else items.add(meta)
        saveBodyAndIndex(meta.id, parsed.body.ifBlank { source }, items.sortedBy { it.name.lowercase() })
        B4Log.d(TAG, "安装脚本 ${meta.name} (${meta.id})，${parsed.body.length} 字符")
        logGrantSummary(meta)
        parsed.warnings.forEach { B4Log.w(TAG, "脚本 ${meta.name}：$it") }
        return parsed.copy(meta = meta)
    }

    /** 从 URL 安装（GreasyFork 的 `*.user.js` 直链）。 */
    suspend fun installFromUrl(url: String, http: OkHttpClient): UserScript? = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
            http.newCall(request).withCancellableResponse { resp ->
                if (!resp.isSuccessful) {
                    B4Log.w(TAG, "下载脚本失败 HTTP ${resp.code}")
                    return@withCancellableResponse null
                }
                val text = resp.body.requireAtMost(MAX_BYTES.toLong()).string()
                val head = text.trimStart().take(64).lowercase()
                if (text.isBlank() || head.startsWith("<!doctype html") || head.startsWith("<html")) {
                    return@withCancellableResponse null
                }
        currentCoroutineContext().ensureActive()
        install(text, url)?.meta
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            B4Log.w(TAG, "下载脚本异常", e)
            null
        }
    }

    /** 更新下载可能先拿到只含元数据的 meta.js；完整脚本必须再单独下载。 */
    private data class UpdateDownload(
        val source: String? = null,
        val url: String,
        val error: String? = null,
    )

    private suspend fun downloadUpdate(url: String, http: OkHttpClient): UpdateDownload {
        return try {
            val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
            http.newCall(request).withCancellableResponse { resp ->
                if (!resp.isSuccessful) {
                    return@withCancellableResponse UpdateDownload(
                        url = url,
                        error = "下载更新失败 HTTP ${resp.code}",
                    )
                }
                val text = resp.body.requireAtMost(MAX_BYTES.toLong()).string()
                val head = text.trimStart().take(64).lowercase()
                if (text.isBlank() || head.startsWith("<!doctype html") || head.startsWith("<html")) {
                    UpdateDownload(url = url, error = "更新地址返回的不是脚本文本")
                } else {
                    UpdateDownload(source = text, url = url)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            B4Log.w(TAG, "检查脚本更新失败", e)
            UpdateDownload(url = url, error = "下载更新失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun parseUpdate(script: UpdateDownload): UserScriptParser.Parsed? {
        val source = script.source ?: return null
        return runCatching { UserScriptParser.parse(source, script.url) }
            .onFailure { B4Log.w(TAG, "解析脚本更新失败", it) }
            .getOrNull()
    }

    /**
     * 检查并安装脚本更新：按 `@updateURL`（优先）或 `@downloadURL` 下载脚本文本。
     *
     * `@updateURL` 可以指向只含元数据的 meta.js，此时必须继续请求远端或本地
     * `@downloadURL`，不能把元数据注释当成脚本正文安装。只有新版完整脚本才允许落盘。
     */
    suspend fun checkAndInstallUpdate(current: UserScript, http: OkHttpClient): UpdateResult =
        withContext(Dispatchers.IO) {
            val url = current.updateUrl?.takeIf { it.isNotBlank() }
                ?: current.downloadUrl?.takeIf { it.isNotBlank() }
                ?: return@withContext UpdateResult(UpdateStatus.NO_URL)
            var script = downloadUpdate(url, http)
            script.error?.let { return@withContext UpdateResult(UpdateStatus.FAILED, it) }
            var parsed = parseUpdate(script)
                ?: return@withContext UpdateResult(UpdateStatus.FAILED, "更新内容解析失败")
            if (parsed.body.isBlank()) {
                val downloadUrl = parsed.meta.downloadUrl?.takeIf { it.isNotBlank() }
                    ?: current.downloadUrl?.takeIf { it.isNotBlank() }
                    ?: return@withContext UpdateResult(
                        UpdateStatus.FAILED,
                        "更新地址只有元数据，且没有 @downloadURL",
                    )
                if (downloadUrl == script.url) {
                    return@withContext UpdateResult(
                        UpdateStatus.FAILED,
                        "更新地址只有元数据，@downloadURL 未指向完整脚本",
                    )
                }
                script = downloadUpdate(downloadUrl, http)
                script.error?.let { return@withContext UpdateResult(UpdateStatus.FAILED, it) }
                parsed = parseUpdate(script)
                    ?: return@withContext UpdateResult(UpdateStatus.FAILED, "完整更新脚本解析失败")
                if (parsed.body.isBlank()) {
                    return@withContext UpdateResult(
                        UpdateStatus.FAILED,
                        "下载地址没有可安装的脚本正文",
                    )
                }
            }
            val latest = parsed.meta
            if (latest.version.isBlank()) {
                return@withContext UpdateResult(UpdateStatus.FAILED, "远程脚本没有 @version，无法比较版本")
            }
            if (current.version.isNotBlank() && !ScriptVersion.isNewer(latest.version, current.version)) {
                return@withContext UpdateResult(
                    UpdateStatus.UP_TO_DATE,
                    "已是最新版本 ${current.version}"
                )
            }
            // 解析出的 id 与本地不同（脚本改了 @name/@namespace）时仍按当前脚本更新，避免装出重复条目。
            val installed = try {
                currentCoroutineContext().ensureActive()
                installDownloadedUpdate(current, parsed)
            } catch (e: Exception) {
                B4Log.w(TAG, "安装脚本更新失败", e)
                null
            }
            if (installed == null) {
                UpdateResult(UpdateStatus.FAILED, "更新安装失败")
            } else {
                UpdateResult(UpdateStatus.UPDATED, "已更新到 ${installed.version}", installed)
            }
        }

    /**
     * 网络请求期间用户可能已经删除、停用或编辑脚本。查找、修订核对和写盘必须在同一个
     * 仓库锁内完成，否则锁外 find 与 install 之间仍可能复活已删除条目。
     */
    @Synchronized
    private fun installDownloadedUpdate(
        requested: UserScript,
        parsed: UserScriptParser.Parsed,
    ): UserScript {
        val latest = find(requested.id)
            ?: throw IllegalStateException("检查更新期间脚本已被删除，未写回远端内容")
        check(latest.updatedAt == requested.updatedAt) {
            "检查更新期间脚本已变更，保留本地修改，请重新检查更新"
        }
        val meta = parsed.meta.copy(
            id = latest.id,
            enabled = latest.enabled,
            installedAt = latest.installedAt.takeIf { it > 0 }
                ?: requested.installedAt.takeIf { it > 0 }
                ?: parsed.meta.installedAt,
            updatedAt = System.currentTimeMillis()
        )
        requireDistinctFile(meta.id)
        val items = _scripts.value.toMutableList()
        val idx = items.indexOfFirst { it.id == meta.id }
        check(idx >= 0) { "检查更新期间脚本已被删除，未写回远端内容" }
        items[idx] = meta
        saveBodyAndIndex(
            meta.id,
            parsed.body,
            items.sortedBy { it.name.lowercase() },
        )
        B4Log.d(TAG, "更新脚本 ${meta.name} (${meta.id})，${parsed.body.length} 字符")
        logGrantSummary(meta)
        parsed.warnings.forEach { B4Log.w(TAG, "脚本 ${meta.name}：$it") }
        return meta
    }

    enum class UpdateStatus { UPDATED, UP_TO_DATE, NO_URL, FAILED }

    data class UpdateResult(
        val status: UpdateStatus,
        val message: String = "",
        val script: UserScript? = null
    )

    /**
     * 供界面层直接保存「元数据 + 脚本体」（脚本编辑器用）。
     *
     * 与 [install] 的区别：install 走 `==UserScript==` 头解析，适合导入 .user.js；
     * 这里接受已结构化的元数据，不做解析，写盘后立即可注入。
     */
    @Synchronized
    fun save(meta: UserScript, code: String): UserScript {
        val now = System.currentTimeMillis()
        val existing = find(meta.id)
        // 编辑器里粘贴的完整 .user.js：正文带元数据头时，名称/匹配/调度以头为准，
        // 否则「未命名脚本 + *://*/*」会把脚本真正想匹配的页面冲掉。
        val header = UserScriptParser.parse(code)
        val item = meta.mergeHeader(header).copy(
            installedAt = existing?.installedAt ?: meta.installedAt.takeIf { it > 0 } ?: now,
            updatedAt = now
        )
        requireDistinctFile(item.id)
        val items = _scripts.value.toMutableList()
        val idx = items.indexOfFirst { it.id == item.id }
        if (idx >= 0) items[idx] = item else items.add(item)
        saveBodyAndIndex(item.id, code, items.sortedBy { it.name.lowercase() })
        logGrantSummary(item)
        return item
    }

    /**
     * 有真实元数据头时，头部就是名称、匹配规则、授权与调度阶段的唯一来源（允许删规则）；
     * 裸脚本/无头编辑没有可用的头部声明，完整保留调用方元数据。启用状态、来源地址与
     * 安装时间始终以仓库里的为准。
     */
    private fun UserScript.mergeHeader(header: UserScriptParser.Parsed?): UserScript {
        if (header == null || !header.hasMetadata) return this
        val declared = header.meta
        return copy(
            name = declared.name,
            namespace = declared.namespace,
            version = declared.version,
            description = declared.description,
            author = declared.author,
            icon = declared.icon,
            matches = declared.matches,
            includes = declared.includes,
            excludes = declared.excludes,
            runAt = declared.runAt,
            grants = declared.grants,
            requires = declared.requires,
            resources = declared.resources,
            noFrames = declared.noFrames,
            updateUrl = declared.updateUrl,
            downloadUrl = declared.downloadUrl
        )
    }

    /**
     * `@grant` 只做记录 + 日志提示，不做逐项限权（GM 桥是整页可用的原生桥，
     * 页面上的脚本共享同一份 capability）。要真正沙箱化得把每个脚本放进独立
     * JS 引擎，那是 rc28 之后的工程，这里只保证用户能看到脚本申请了什么。
     */
    private fun logGrantSummary(meta: UserScript) {
        val summary = ScriptPermissions.summary(meta.grants)
        if (summary.isNotEmpty()) {
            B4Log.d(TAG, "脚本 ${meta.name} 的 @grant：${summary.joinToString("、")}")
        }
        ScriptPermissions.warnings(meta.grants).forEach { B4Log.w(TAG, "脚本 ${meta.name}：$it") }
    }

    /**
     * 备份恢复专用：把「元数据 + 脚本体」原样写回。
     *
     * 与 [save] 的区别：保留备份里的 installedAt / updatedAt / enabled，
     * 不把「更新时间」改成 now——否则恢复后所有脚本都变成「刚刚更新」，
     * 之后再按时间合并时永远分不出新旧。
     */
    @Synchronized
    fun restoreOne(meta: UserScript, code: String): UserScript {
        val item = meta.copy(
            installedAt = meta.installedAt.takeIf { it > 0 } ?: System.currentTimeMillis()
        )
        requireDistinctFile(item.id)
        val items = _scripts.value.toMutableList()
        val idx = items.indexOfFirst { it.id == item.id }
        if (idx >= 0) items[idx] = item else items.add(item)
        saveBodyAndIndex(item.id, code, items.sortedBy { it.name.lowercase() })
        return item
    }

    @Synchronized
    fun setEnabled(id: String, enabled: Boolean): Boolean {
        val items = _scripts.value.toMutableList()
        val idx = items.indexOfFirst { it.id == id }
        if (idx < 0) return false
        items[idx] = items[idx].copy(enabled = enabled, updatedAt = System.currentTimeMillis())
        saveLocked(items)
        return true
    }

    @Synchronized
    fun delete(id: String): Boolean {
        val items = _scripts.value.toMutableList()
        val removed = items.removeAll { it.id == id }
        if (!removed) return false
        saveLocked(items)
        if (items.none { fileId(it.id) == fileId(id) }) bodyFile(id).delete()
        invalidateBody(id)
        return true
    }

    @Synchronized
    fun rename(id: String, newName: String): Boolean {
        val items = _scripts.value.toMutableList()
        val idx = items.indexOfFirst { it.id == id }
        if (idx < 0) return false
        items[idx] = items[idx].copy(name = newName, updatedAt = System.currentTimeMillis())
        saveLocked(items)
        return true
    }

    /**
     * 命中该 URL 且处于 [runAt] 阶段、已启用的脚本。
     *
     * `@run-at document-body` 没有独立的注入时机（浏览内核只在 document-start、
     * document-end、document-idle 三处回调），按 document-end 处理；
     * 否则这类脚本在任何页面都不会执行，用户却看不到任何提示。
     */
    fun enabledFor(url: String, runAt: RunAt): List<UserScript> {
        // 每次页面加载都会调用；URL 匹配（含正则）结果按 (url, runAt) 有界缓存。
        // 在锁内取快照并计算，写操作在 saveLocked 里先更新 _scripts 再清空缓存，不会留下过期命中。
        synchronized(matchCache) {
            val ids = matchCache[MatchKey(url, runAt)] ?: _scripts.value.filter { script ->
                script.enabled && script.matches(url) && when (runAt) {
                    RunAt.DOCUMENT_END -> script.runAt == RunAt.DOCUMENT_END || script.runAt == RunAt.BODY_END
                    else -> script.runAt == runAt
                }
            }.map { it.id }.also { matchCache[MatchKey(url, runAt)] = it }
            if (ids.isEmpty()) return emptyList()
            val byId = _scripts.value.associateBy { it.id }
            return ids.mapNotNull { byId[it] }
        }
    }

    fun count(): Int = _scripts.value.size

    /** 备份/恢复用：直接替换整张索引（调用方负责 body 文件）。 */
    @Synchronized
    fun restore(items: List<UserScript>) {
        saveLocked(items)
    }

    companion object {
        private const val TAG = "ScriptStore"
        private const val MAX_BYTES = 2 * 1024 * 1024
        private const val MAX_BODY_CACHE_ENTRIES = 64
        private const val MAX_BODY_CACHE_CHARS = 4L * 1024 * 1024
        private const val MAX_MATCH_CACHE_ENTRIES = 64
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14) olfact/0.1 (userscript)"
    }
}
