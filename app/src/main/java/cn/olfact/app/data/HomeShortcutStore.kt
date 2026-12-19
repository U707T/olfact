package cn.olfact.app.data

import android.content.Context
import cn.olfact.core.home.HomeShortcut
import cn.olfact.core.home.HomeShortcutCodec
import cn.olfact.core.home.HomeShortcutType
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
        icon: String,
        type: String = HomeShortcutType.DEFAULT
    ): Boolean = mutate(context) {
        HomeShortcutCodec.add(it, name, url, icon, type)
    }

    fun update(
        context: Context,
        id: String,
        name: String,
        url: String,
        icon: String,
        type: String? = null
    ): Boolean = mutate(context) {
        HomeShortcutCodec.update(it, id, name, url, icon, type)
    }

    fun remove(context: Context, id: String): Boolean = mutate(context) {
        HomeShortcutCodec.remove(it, id)
    }

    /** 同 URL 的默认快捷方式（原版添加书签到主页时判重）。 */
    fun containsUrl(context: Context, url: String): Boolean =
        HomeShortcutCodec.hasUrl(all(context), url)

    /** Robolectric 每个用例会换文件目录；清掉按路径缓存的列表，避免跨用例串数据。 */
    internal fun clearCacheForTests() {
        synchronized(lock) {
            cached = null
            cachedFor = null
        }
    }

    /** 写入成功且内容真的有变化才算成功；网址非法时返回 false 由对话框提示。 */
    private fun mutate(context: Context, transform: (List<HomeShortcut>) -> List<HomeShortcut>): Boolean {
        val app = context.applicationContext
        return synchronized(lock) {
            val path = file(app).absolutePath
            val current = cached?.takeIf { cachedFor == path } ?: read(app).also {
                cached = it
                cachedFor = path
            }
            val next = transform(current)
            if (next == current) return@synchronized false
            val ok = runCatching {
                val target = file(app)
                // 先写临时文件再 rename：写到一半被杀不会留下半个 JSON（下次启动读不出来）。
                val temp = File(target.parentFile, "${target.name}.tmp")
                temp.writeText(HomeShortcutCodec.encode(next))
                if (!temp.renameTo(target)) {
                    target.writeText(temp.readText())
                    temp.delete()
                }
            }.isSuccess
            if (ok) {
                cached = next
                cachedFor = path
            } else {
                AppLog.w("home", "保存自定义快捷方式失败")
            }
            ok
        }
    }

    private fun read(context: Context): List<HomeShortcut> = runCatching {
        val file = file(context)
        if (!file.isFile) return emptyList()
        HomeShortcutCodec.decode(file.readText())
    }.getOrElse {
        AppLog.w("home", "读取自定义快捷方式失败：${it.message}")
        emptyList()
    }
}
