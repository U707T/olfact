package cn.olfact.app.data

import android.content.Context
import cn.olfact.core.backup.MergeReport
import cn.olfact.core.home.HomeShortcut
import cn.olfact.core.home.HomeShortcutCodec
import java.io.File

/**
 * 首页自定义快捷方式的落盘（任务书：JSON 持久化在 app/data 层）。
 *
 * 文件：`filesDir/home_shortcuts.json`，内容是与 [HomeShortcutCodec] 对应的对象数组。
 * 用文件而不是 SharedPreferences：数据本体就是一整段 JSON，备份/排查时可以直接 `adb pull` 看；
 * 读取失败（文件被改坏/磁盘异常）一律退回空列表，首页照常可用，不会因为快捷方式坏了就崩。
 *
 * 所有方法都是同步小文件读写（几十字节），调用点都在首页构建/编辑对话框里，量级可以接受。
 */
object HomeShortcutStore {

    private const val FILE_NAME = "home_shortcuts.json"

    private val lock = Any()

    @Volatile
    private var cached: List<HomeShortcut>? = null

    @Volatile
    private var cachedFor: String? = null

    /** 最近一次读取是否失败（文件存在但读不出来）：失败时禁止写回，避免用空列表覆盖原文件。 */
    @Volatile
    private var lastReadFailed = false

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE_NAME)

    fun all(context: Context): List<HomeShortcut> {
        val path = file(context).absolutePath
        cached?.let { if (cachedFor == path) return it }
        return synchronized(lock) {
            val hit = cached
            if (hit != null && cachedFor == path) {
                hit
            } else {
                read(context).also {
                    cached = it
                    cachedFor = path
                }
            }
        }
    }

    fun add(
        context: Context,
        name: String,
        url: String,
        icon: String
    ): Boolean = mutate(context) {
        HomeShortcutCodec.add(it, name, url, icon)
    }

    /**
     * 编辑已存在的一条。只有「目标不存在 / 网址非法」才返回 false；
     * 内容与现状完全一致（编辑弹窗里什么都没改就点确认）按保存成功处理。
     *
     * 为什么要在外面先校验一次：[HomeShortcutCodec.update] 对「网址非法」与「内容未变」都原样
     * 返回旧列表，而 [mutate] 的 `noChangeIsSuccess` 会把“未变”当成功——不先分开这两种情况，
     * 非法网址也会被当成保存成功。
     */
    fun update(
        context: Context,
        id: String,
        name: String,
        url: String,
        icon: String
    ): Boolean {
        val target = all(context).firstOrNull { it.id == id } ?: return false
        if (HomeShortcutCodec.normalizeShortcutUrl(url) == null) return false
        return mutate(context, noChangeIsSuccess = true) {
            HomeShortcutCodec.update(it, id, name, url, icon)
        }
    }

    fun remove(context: Context, id: String): Boolean = mutate(context) {
        HomeShortcutCodec.remove(it, id)
    }

    /** 同 URL 的快捷方式（原版添加书签到主页时判重）。 */
    fun containsUrl(context: Context, url: String): Boolean =
        HomeShortcutCodec.hasUrl(all(context), url)

    /**
     * 备份恢复：按 id 合并，**不删除本机已有快捷方式**。
     *
     * - 同 id 且内容不同：以备份为准（[preferIncoming]，恢复就是想要备份的状态）；
     * - 本机没有的 id：追加，直到 [HomeShortcutCodec.MAX_CUSTOM] 上限；
     * - 同 id 且内容相同：跳过；
     * - 不同 id 但 URL 与已有默认快捷方式重复：跳过，避免首页出现两个一样的入口
     *   （与书签「添加到主页」的判重一致）。
     *
     * 坏 URL / 非法 icon 的记录会被 [HomeShortcutCodec] 的清洗规则跳过，不会写坏首页配置。
     */
    fun importAll(
        context: Context,
        incoming: List<HomeShortcut>,
        preferIncoming: Boolean = true
    ): MergeReport {
        if (incoming.isEmpty()) return MergeReport("homeShortcuts")
        val app = context.applicationContext
        return synchronized(lock) {
            val path = file(app).absolutePath
            val current = cached?.takeIf { cachedFor == path } ?: read(app)
            if (lastReadFailed) {
                AppLog.w("home", "快捷方式文件读取失败，跳过本次恢复以免覆盖原数据")
                return@synchronized MergeReport("homeShortcuts", 0, 0, incoming.size)
            }
            val merged = LinkedHashMap<String, HomeShortcut>(current.size * 2)
            current.forEach { merged[it.id] = it }
            val existingUrls = current
                .mapTo(HashSet()) { it.url }
            var added = 0
            var updated = 0
            var skipped = 0
            var index = 0
            for (record in incoming) {
                index++
                val url = HomeShortcutCodec.normalizeShortcutUrl(record.url)
                if (url.isNullOrBlank()) {
                    skipped++
                    continue
                }
                val id = sanitizeId(record.id, index, merged.keys)
                val candidate = HomeShortcut(
                    id = id,
                    name = HomeShortcutCodec.sanitizeName(record.name),
                    url = url,
                    icon = HomeShortcutCodec.sanitizeIcon(record.icon)
                )
                val existing = merged[id]
                if (existing == null) {
                    if (merged.size >= HomeShortcutCodec.MAX_CUSTOM) {
                        skipped++
                        continue
                    }
                    if (!existingUrls.add(url)) {
                        // 换机后同一网址已在本机（id 不同）：不重复添加。
                        skipped++
                        continue
                    }
                    merged[id] = candidate
                    added++
                } else if (existing == candidate) {
                    skipped++
                } else if (preferIncoming) {
                    merged[id] = candidate
                    updated++
                } else {
                    skipped++
                }
            }
            if (added + updated > 0) {
                val next = merged.values.toList()
                backupLegacyFileOnce(app)
                if (writeLocked(app, next)) {
                    cached = next
                    cachedFor = path
                } else {
                    // 写盘失败：按实际落盘内容回退缓存，界面不会显示"恢复了但重启就没了"。
                    val onDisk = read(app)
                    cached = onDisk
                    cachedFor = path
                    return@synchronized MergeReport("homeShortcuts", 0, 0, incoming.size)
                }
            }
            MergeReport("homeShortcuts", added = added, updated = updated, skipped = skipped)
        }
    }

    /** Robolectric 每个用例会换文件目录；清掉按路径缓存的列表，避免跨用例串数据。 */
    internal fun clearCacheForTests() {
        synchronized(lock) {
            cached = null
            cachedFor = null
        }
    }

    /**
     * 落盘并返回是否成功；网址非法时返回 false 由对话框提示。
     *
     * [noChangeIsSuccess]：内容没有变化时不写盘，但“没变化”是否算成功由调用场景决定——
     * 编辑弹窗里用户什么都没改直接点确认就是这种情况，必须算成功（否则会提示「保存失败」且弹窗
     * 不关）；新增/删除时内容没变化意味着被拒（网址非法、入口已满、id 不存在），仍算失败。
     */
    private fun mutate(
        context: Context,
        noChangeIsSuccess: Boolean = false,
        transform: (List<HomeShortcut>) -> List<HomeShortcut>
    ): Boolean {
        val app = context.applicationContext
        return synchronized(lock) {
            val path = file(app).absolutePath
            val current = cached?.takeIf { cachedFor == path } ?: read(app).also {
                cached = it
                cachedFor = path
            }
            if (lastReadFailed) {
                AppLog.w("home", "快捷方式文件读取失败，拒绝写回以免覆盖原数据")
                return@synchronized false
            }
            val next = transform(current)
            if (next == current) return@synchronized noChangeIsSuccess
            // 旧版本可能带有「统计/诗词」样式条目，解码时会被跳过；首次写盘前先留一份原文件，
            // 用户想找回时还有机会（不是静默丢掉）。
            backupLegacyFileOnce(app)
            val ok = writeLocked(app, next)
            if (ok) {
                cached = next
                cachedFor = path
            } else {
                AppLog.w("home", "保存自定义快捷方式失败")
            }
            ok
        }
    }

    /**
     * 备份记录里的 id：缺省时生成一个不与现有/本批重复的 id；显式 id 只去掉首尾空白。
     * 空白 id 若照抄会让多条记录互相覆盖，等于丢数据。
     */
    private fun sanitizeId(raw: String, index: Int, used: Collection<String>): String {
        val trimmed = raw.trim()
        if (trimmed.isNotEmpty()) return trimmed
        val taken = used.toHashSet()
        var candidate = "restored-$index"
        var counter = index
        while (candidate in taken) {
            counter++
            candidate = "restored-$counter"
        }
        return candidate
    }

    /** 先写临时文件再 rename：写到一半被杀不会留下半个 JSON（下次启动读不出来）。 */
    private fun writeLocked(context: Context, next: List<HomeShortcut>): Boolean = runCatching {
        val target = file(context)
        val temp = File(target.parentFile, "${target.name}.tmp")
        temp.writeText(HomeShortcutCodec.encode(next))
        if (!temp.renameTo(target)) {
            target.writeText(temp.readText())
            temp.delete()
        }
    }.isSuccess

    /** 首次写盘前把旧格式文件复制为 `.bak`（只保留一份，避免占空间）。 */
    private fun backupLegacyFileOnce(context: Context) {
        runCatching {
            val target = file(context)
            if (!target.isFile || target.length() <= 0) return@runCatching
            val backup = File(target.parentFile, "${target.name}.bak")
            if (!backup.isFile) target.copyTo(backup, overwrite = false)
        }
    }

    private fun read(context: Context): List<HomeShortcut> {
        lastReadFailed = false
        return runCatching {
            val file = file(context)
            if (!file.isFile) return emptyList()
            HomeShortcutCodec.decode(file.readText())
        }.getOrElse {
            // 读失败（IO 异常 / 权限）：标记后由 mutate 拒绝写回，绝不拿空列表覆盖原文件。
            AppLog.w("home", "读取自定义快捷方式失败：${it.message}")
            lastReadFailed = true
            emptyList()
        }
    }
}
