package cn.olfact.core.home

/**
 * 首页壁纸与图标颜色的纯逻辑（原版 6.82 外观/手势页 4 项，见 docs/refs/19-设置-外观手势.jpg）。
 *
 * 只负责「取值/规整/挑选」，真正读写文件和设置项的 Android 侧在
 * [cn.olfact.app.data.HomeWallpaperStore]。这样随机壁纸的挑选规则可以被纯 JVM 单测钉死。
 */
object HomeWallpaper {

    /** 默认：原版静态首页（插画 + 浅色卡片），不铺壁纸。 */
    const val MODE_DEFAULT = "default"

    /** 自定义：使用用户选定的那一张壁纸。 */
    const val MODE_CUSTOM = "custom"

    /** 随机：每次进入首页从「壁纸管理」里挑一张（同一进程内不会连续两次同一张）。 */
    const val MODE_RANDOM = "random"

    /** 未知/空值一律按默认处理：旧版本升级上来时 `ui.home_wallpaper` 可能不存在。 */
    fun normalizeMode(raw: String?): String = when (raw?.trim()?.lowercase()) {
        MODE_CUSTOM -> MODE_CUSTOM
        MODE_RANDOM -> MODE_RANDOM
        else -> MODE_DEFAULT
    }

    fun modeLabel(raw: String?): String = when (normalizeMode(raw)) {
        MODE_CUSTOM -> "自定义"
        MODE_RANDOM -> "随机"
        else -> "默认"
    }

    fun enabled(raw: String?): Boolean = normalizeMode(raw) != MODE_DEFAULT

    /**
     * 随机挑一张。
     *
     * @param files 已导入壁纸（绝对路径或文件名，调用方只关心同一份标识）
     * @param previous 上一张（为空则不做去重）
     * @param random 随机源（调用方传 `Random.nextInt()`；单测传固定值）
     * @return 选中的标识；没有任何壁纸时返回 null，调用方应回退默认首页。
     */
    fun pickRandom(files: List<String>, previous: String?, random: Int): String? {
        val candidates = files.filter { it.isNotBlank() }
        if (candidates.isEmpty()) return null
        if (candidates.size == 1) return candidates[0]
        val pool = candidates.filterNot { it == previous }.ifEmpty { candidates }
        val index = Math.floorMod(random, pool.size)
        return pool[index]
    }

    /**
     * 解析「主页图标颜色」设置。
     *
     * 取值口径（与计划 §3.1 的 `ui.home_icon_color` 一致）：
     * - `""`     默认：保留原版四色彩色圆底图标；
     * - `light`  浅色：半透明白圆底 + 深色字形（配深色壁纸）；
     * - `dark`   深色：半透明黑圆底 + 白色字形（配浅色壁纸）；
     * - `#RRGGBB` / `#AARRGGBB`：统一自定义圆底色，字形按亮度自动黑/白。
     * 其它值按默认处理。
     */
    fun iconPalette(raw: String?): IconPalette? {
        val text = raw?.trim()?.lowercase().orEmpty()
        return when (text) {
            "" -> null
            "light" -> IconPalette(CIRCLE_LIGHT, GLYPH_DARK)
            "dark" -> IconPalette(CIRCLE_DARK, GLYPH_LIGHT)
            else -> {
                val argb = parseColor(text) ?: return null
                IconPalette(argb, if (isLight(argb)) GLYPH_DARK else GLYPH_LIGHT)
            }
        }
    }

    fun iconColorLabel(raw: String?): String {
        val text = raw?.trim()?.lowercase().orEmpty()
        return when {
            text.isEmpty() -> "默认"
            text == "light" -> "浅色"
            text == "dark" -> "深色"
            parseColor(text) != null -> formatColor(parseColor(text)!!)
            else -> "默认"
        }
    }

    /**
     * 供「自定义颜色」入口回填的规范写法：#AARRGGBB / #RRGGBB。
     *
     * 固定 Locale.US：`String.format` 走默认 Locale 时，阿拉伯语等区域会输出非 ASCII 数字，
     * 回填进输入框再解析就失败了（用户看到一串看不懂的字符）。
     */
    fun formatColor(argb: Int): String =
        if ((argb ushr 24) and 0xFF == 0xFF) String.format(java.util.Locale.US, "#%06X", argb and 0xFFFFFF)
        else String.format(java.util.Locale.US, "#%08X", argb)

    /** 解析 #RGB / #RRGGBB / #AARRGGBB；失败返回 null。 */
    fun parseColor(raw: String): Int? {
        val text = raw.trim()
        if (!text.startsWith("#")) return null
        val body = text.substring(1)
        if (body.length !in setOf(3, 6, 8) || !body.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
        val expanded = when (body.length) {
            // #RGB 简写要展开成 #FFRRGGBB（不足 8 位默认不透明），否则算出来的颜色没有 alpha。
            3 -> "FF" + body.map { "$it$it" }.joinToString("")
            6 -> "FF$body"
            else -> body
        }
        return expanded.toLongOrNull(16)?.toInt()
    }

    /** 相对亮度 > 0.6 视为浅色（决定字色用黑还是白）。 */
    fun isLight(argb: Int): Boolean {
        val alpha = (argb ushr 24) and 0xFF
        if (alpha != 0) {
            val a = alpha / 255f
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            // 与白色底混合后的等效亮度：半透明色也要按实际观感选字色。
            // 注意单位：这里返回 0..255 的通道值，[luminance] 里再归一化；除以 255 两次会把
            // 所有颜色都算成"深色"（白色壁纸下也会选白字）。
            val mix = { c: Int -> c * a + 255 * (1 - a) }
            return luminance(mix(r), mix(g), mix(b)) > LIGHT_THRESHOLD
        }
        return luminance(((argb ushr 16) and 0xFF).toFloat(), ((argb ushr 8) and 0xFF).toFloat(), (argb and 0xFF).toFloat()) >
            LIGHT_THRESHOLD
    }

    private fun luminance(r: Float, g: Float, b: Float): Float = (0.299f * r + 0.587f * g + 0.114f * b) / 255f

    private const val LIGHT_THRESHOLD = 0.6f

    /** 与首次启动的默认壁纸策略保持一致：默认无壁纸时首页用插画，不用随机。 */
    val DEFAULT_MODE = MODE_DEFAULT

    // 半透明白/黑：铺在壁纸上时既有辨识度，又不会把壁纸完全盖住。
    private const val CIRCLE_LIGHT = 0xCCFFFFFF.toInt()
    private const val CIRCLE_DARK = 0xCC2B2B2B.toInt()
    private const val GLYPH_DARK = 0xFF222222.toInt()
    private const val GLYPH_LIGHT = 0xFFFFFFFF.toInt()
}

/** 快捷入口图标的配色：[circleArgb] 圆底色、[glyphArgb] 字形色。 */
data class IconPalette(val circleArgb: Int, val glyphArgb: Int)
