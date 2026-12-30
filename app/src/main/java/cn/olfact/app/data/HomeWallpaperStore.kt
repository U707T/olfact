package cn.olfact.app.data

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.webkit.MimeTypeMap
import cn.olfact.app.R
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.home.HomeWallpaper
import cn.olfact.core.home.IconPalette
import java.io.File

/**
 * 首页壁纸的读写：设置项（模式/自定义路径/图标颜色）+ 已导入壁纸文件（应用私有目录 `files/wallpapers`）。
 *
 * 放在应用私有目录而不是公开相册：
 * - 首页壁纸只需要本应用可见，放外部目录要处理存储权限/MediaStore 迁移；
 * - 删除/覆盖由应用自己负责，不会动用户的相册原图。
 * 原版「壁纸管理」支持导入/删除/预览，[import] 只做流复制（不引图片库），预览解码交给界面层按屏幕降采样。
 */
object HomeWallpaperStore {

    private const val DIR_NAME = "wallpapers"

    /** 导入过程中的临时文件后缀：写完整并校验通过后才 rename 成正式壁纸。 */
    private const val TEMP_SUFFIX = ".tmp"

    /** 随机壁纸的换图节流：从设置页返回首页不算「重新进入」，5 分钟内保持同一张。 */
    private const val RANDOM_HOLD_MS = 5L * 60 * 1000

    @Volatile
    private var lastRandomPath: String? = null

    @Volatile
    private var lastRandomAt: Long = 0L

    fun mode(context: Context): String = HomeWallpaper.normalizeMode(AppSettings.get(K.HOME_WALLPAPER))

    fun setMode(context: Context, mode: String) {
        AppSettings.set(K.HOME_WALLPAPER, HomeWallpaper.normalizeMode(mode))
        AppLog.i("home", "主页壁纸模式 → ${HomeWallpaper.modeLabel(mode)}")
    }

    fun directory(context: Context): File = File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }

    /** 已导入壁纸，按修改时间从新到旧。 */
    fun files(context: Context): List<File> =
        directory(context).listFiles { file ->
            file.isFile && file.length() > 0 && !file.name.endsWith(TEMP_SUFFIX)
        }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()

    fun customPath(context: Context): String = AppSettings.get(K.HOME_WALLPAPER_PATH).trim()

    fun setCustomWallpaper(context: Context, file: File) {
        AppSettings.set(K.HOME_WALLPAPER_PATH, file.absolutePath)
        setMode(context, HomeWallpaper.MODE_CUSTOM)
        // 新导入的图应立刻可被随机模式选中，而不是被上一次随机结果 hold 住 5 分钟。
        invalidateRandomHold()
    }

    /** 清掉随机壁纸的「保持同一张」窗口，让下一次随机从最新文件列表里挑。 */
    fun invalidateRandomHold() {
        lastRandomPath = null
        lastRandomAt = 0L
    }

    /**
     * 导入一张壁纸：把系统选择器给的一次性 URI 复制进应用目录。
     *
     * @return 复制后的文件；失败返回 null（调用方提示原因，不静默丢）。
     */
    fun import(context: Context, uri: Uri): File? = runCatching {
        val app = context.applicationContext
        val resolver = app.contentResolver
        val mime = resolver.getType(uri)
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
            ?: MimeTypeMap.getFileExtensionFromUrl(uri.toString())
            ?: "jpg"
        val dir = directory(app)
        val name = "wallpaper-${System.currentTimeMillis()}.$ext"
        val target = File(dir, name)
        // 先写临时文件：copyTo 中途失败/进程被杀时，壁纸列表里不会出现半截图。
        val temp = File(dir, "$name$TEMP_SUFFIX")
        try {
            val input = resolver.openInputStream(uri) ?: return@runCatching null
            input.use { source ->
                temp.outputStream().use { output -> source.copyTo(output, 64 * 1024) }
            }
            // 解不出来说明不是图片：不进入壁纸目录，避免「导入成功但首页全黑」。
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(temp.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            // 完整复制且校验通过后才 rename 成正式文件：失败路径不会新增壁纸记录。
            if (!temp.renameTo(target)) return@runCatching null
            // 导入即应用（原版壁纸管理的默认行为），用户可以再切回随机/默认。
            setCustomWallpaper(app, target)
            AppLog.i("home", "已导入壁纸 ${target.name}（${bounds.outWidth}×${bounds.outHeight}）")
            target
        } catch (failure: Throwable) {
            // 复制/校验失败：临时文件与目标都清掉，调用方按「导入失败」提示。
            temp.delete()
            target.delete()
            throw failure
        } finally {
            temp.delete()
        }
    }.getOrNull()

    fun delete(context: Context, file: File): Boolean {
        val app = context.applicationContext
        val removed = runCatching { file.delete() }.getOrDefault(false)
        if (removed && customPath(app) == file.absolutePath) {
            AppSettings.set(K.HOME_WALLPAPER_PATH, "")
            if (mode(app) == HomeWallpaper.MODE_CUSTOM) setMode(app, HomeWallpaper.MODE_DEFAULT)
        }
        if (lastRandomPath == file.absolutePath) lastRandomPath = null
        return removed
    }

    /**
     * 当前应当铺在首页上的壁纸。
     *
     * - 默认模式返回 null（用原版静态首页）；
     * - 自定义模式返回设置里的文件（文件被删/失效也返回 null，退回默认而不是留一块黑）；
     * - 随机模式从已导入壁纸里挑一张，`RANDOM_HOLD_MS` 内复用同一张。
     */
    fun activeWallpaper(context: Context): File? {
        val app = context.applicationContext
        return when (mode(app)) {
            HomeWallpaper.MODE_CUSTOM -> customPath(app).takeIf { it.isNotEmpty() }
                ?.let { File(it) }?.takeIf { it.isFile && it.length() > 0 }
            HomeWallpaper.MODE_RANDOM -> randomWallpaper(app)
            else -> null
        }
    }

    private fun randomWallpaper(context: Context): File? {
        val files = files(context)
        if (files.isEmpty()) return null
        val now = System.currentTimeMillis()
        val held = lastRandomPath?.takeIf { path ->
            now - lastRandomAt < RANDOM_HOLD_MS && files.any { it.absolutePath == path }
        }
        if (held != null) return File(held)
        val picked = HomeWallpaper.pickRandom(
            files = files.map { it.absolutePath },
            previous = lastRandomPath,
            random = java.util.Random().nextInt()
        ) ?: return null
        lastRandomPath = picked
        lastRandomAt = now
        return File(picked)
    }

    fun modeLabel(context: Context): String = HomeWallpaper.modeLabel(AppSettings.get(K.HOME_WALLPAPER))

    // ------------------------------------------------------------ 主页图标颜色

    fun iconColor(context: Context): String = AppSettings.get(K.HOME_ICON_COLOR)

    fun setIconColor(context: Context, value: String) {
        AppSettings.set(K.HOME_ICON_COLOR, value.trim())
    }

    fun iconColorLabel(context: Context): String = HomeWallpaper.iconColorLabel(AppSettings.get(K.HOME_ICON_COLOR))

    /** null = 保留原版彩色图标；非 null 时首页用「圆底 + 字形」重绘。 */
    fun iconPalette(context: Context): IconPalette? =
        HomeWallpaper.iconPalette(AppSettings.get(K.HOME_ICON_COLOR))

    // ------------------------------------------------------------ 内置图标映射

    /**
     * 自定义快捷方式的内置图标 key → app 资源。
     * 与 [cn.olfact.core.home.HomeShortcutCodec.BUILTIN_ICONS] 的 key 一一对应；
     * core 不引用 Android 资源，所以映射只能放在这一层。
     */
    fun builtinIconRes(key: String): Int = when (key) {
        "star" -> R.drawable.mj_ic_star
        "download" -> R.drawable.mj_ic_download
        "history" -> R.drawable.mj_ic_history
        "settings" -> R.drawable.mj_ic_settings
        "ai" -> R.drawable.mj_ic_ai
        "code" -> R.drawable.mj_ic_code
        "video" -> R.drawable.mj_ic_play
        "file" -> R.drawable.mj_ic_file
        "cloud" -> R.drawable.mj_ic_cloud
        "search" -> R.drawable.mj_ic_search
        "bookmark" -> R.drawable.mj_ic_bookmark
        else -> R.drawable.mj_ic_globe
    }

    /** 内置快捷方式各圆底色（docs/refs/07-首页.jpg 取色）；自定义图标按 index 轮换。 */
    fun circleColor(index: Int): Int = CIRCLE_COLORS[Math.floorMod(index, CIRCLE_COLORS.size)]

    /** 首页统计卡右侧那张「壁纸卡」：无自定义壁纸时用原版内置图。 */
    fun sceneryPreview(context: Context): File? = activeWallpaper(context)

    fun openWallpaperFolderHint(): String =
        "壁纸保存在应用私有目录，卸载应用会一起删除；如需长期保留请另行备份原图。"

    /** 侧载/脚本导入用：直接读取列表数量。 */
    fun count(context: Context): Int = files(context).size

    private val CIRCLE_COLORS = intArrayOf(
        0xFF7D9DBE.toInt(), // 书签：雾蓝
        0xFF5F9C82.toInt(), // 下载：松绿
        0xFFA58CC3.toInt(), // 历史：灰紫
        0xFFD18C83.toInt(), // 设置：陶粉
        0xFFD9A15E.toInt(), // 自定义：赭金
        0xFF5FA5A8.toInt(), // 自定义：青瓷
        0xFFA99F91.toInt()  // 自定义：暖石
    )
}
