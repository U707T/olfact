package cn.olfact.app.ui.shortcut

import android.content.Context
import cn.olfact.app.data.HomeShortcutStore
import cn.olfact.app.data.HomeWallpaperStore
import cn.olfact.core.home.HomeShortcutCodec
import cn.olfact.core.home.HomeShortcutType

/**
 * “把书签加到主页”与首页“新增快捷方式”共用的落库入口。
 *
 * 对齐原版 6.82 `BookmarkActivity.addToShortcut` 的细节：
 * - 同 URL 已在主页时提示「已经在主页啦！」且不写重复项；
 * - 新项使用随机/轮换圆底色（原版写 `color://<int>`），已有书签图标地址时一并带上；
 * - 成功提示「已加到主页」，失败绝不假装成功。
 */
object HomeShortcutActions {

    enum class Result {
        ADDED,
        EXISTS,
        INVALID,
        FULL
    }

    /**
     * 把一个书签（标题/地址/可选图标）加成主页默认样式快捷方式。
     * 这是「添加书签到主页」的唯一入口：主菜单书签弹窗的「添加到主页」勾选、
     * 书签长按「加到主页」、历史长按「加入书签」都汇到这里。
     */
    fun addFromBookmark(context: Context, title: String, url: String, icon: String = ""): Result {
        val normalized = HomeShortcutCodec.normalizeUrl(url) ?: return Result.INVALID
        if (HomeShortcutStore.containsUrl(context, normalized)) return Result.EXISTS
        val current = HomeShortcutStore.all(context)
        if (current.size >= HomeShortcutCodec.MAX_CUSTOM) return Result.FULL
        val resolvedIcon = HomeShortcutCodec.sanitizeIcon(icon).ifEmpty {
            autoColorIcon(current.size)
        }
        val name = title.ifBlank { normalized }
        return if (HomeShortcutStore.add(context, name, normalized, resolvedIcon, HomeShortcutType.DEFAULT)) {
            Result.ADDED
        } else {
            Result.INVALID
        }
    }

    /**
     * 原版书签文件夹长按「添加到主页」：快捷方式指向文件夹（点击回书签页并进入该目录）。
     * 地址用 `olfact://folder/...` 标记，点开由首页路由到书签列表对应目录，不当作网页加载。
     */
    fun addFromFolder(context: Context, name: String, folderPath: String): Result {
        val path = folderPath.trim().trim('/')
        if (path.isEmpty()) return Result.INVALID
        val url = HomeShortcutCodec.folderUrl(path)
        if (HomeShortcutStore.containsUrl(context, url)) return Result.EXISTS
        val current = HomeShortcutStore.all(context)
        if (current.size >= HomeShortcutCodec.MAX_CUSTOM) return Result.FULL
        return if (
            HomeShortcutStore.add(
                context,
                name.ifBlank { path.substringAfterLast('/') },
                url,
                autoColorIcon(current.size),
                HomeShortcutType.DEFAULT
            )
        ) {
            Result.ADDED
        } else {
            Result.INVALID
        }
    }

    /** 新快捷方式没有填写图标地址时，给一个和原版一致的纯色圆底。 */
    fun autoColorIcon(existingCount: Int): String =
        HomeShortcutCodec.canonicalColor(HomeWallpaperStore.circleColor(4 + existingCount))

    /** 原版提示语；返回 null 表示没有可提示的（调用方自会给出）。 */
    fun message(result: Result): String? = when (result) {
        Result.ADDED -> "已加到主页"
        Result.EXISTS -> "已经在主页啦！"
        Result.INVALID -> "网址无效"
        Result.FULL -> "快捷方式已达上限"
    }
}
