package cn.olfact.app.ui.theme

import android.app.Activity
import androidx.annotation.ColorRes
import androidx.annotation.StyleRes
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K

/**
 * 主题色：只替换选中、进度、链接与少量强调按钮的颜色，页面底色/文字不随色卡变化。
 * 默认仍是原版绿色，其他色卡为可选项。
 *
 * 每个 palette 对应一个 [Theme.Olfact.*] 主题样式；Activity 在 `super.onCreate` 前调用 [apply]，
 * 样式只覆盖强调色四元组，日/夜明度由 `values-night/theme_colors.xml` 自动切换。
 */
enum class ThemePalette(
    val id: String,
    val label: String,
    val description: String,
    @StyleRes val styleRes: Int,
    @ColorRes val colorRes: Int,
    @ColorRes val onColorRes: Int
) {
    DEFAULT("default", "原版", "原版绿 · 默认保持原有观感", R.style.Theme_Olfact_Default, R.color.theme_default, R.color.theme_default_on),
    CINNABAR("cinnabar", "朱砂", "温润赤陶，近 Claude 的暖色气质", R.style.Theme_Olfact_Cinnabar, R.color.theme_cinnabar, R.color.theme_cinnabar_on),
    INDIGO("indigo", "黛青", "沉静青蓝，适合长文阅读", R.style.Theme_Olfact_Indigo, R.color.theme_indigo, R.color.theme_indigo_on),
    PINE("pine", "松烟", "松绿灰调，克制耐看", R.style.Theme_Olfact_Pine, R.color.theme_pine, R.color.theme_pine_on),
    OCHRE("ochre", "赭石", "旧书暖棕，柔和复古", R.style.Theme_Olfact_Ochre, R.color.theme_ochre, R.color.theme_ochre_on),
    VIOLET("violet", "靛紫", "安静紫调，夜间更通透", R.style.Theme_Olfact_Violet, R.color.theme_violet, R.color.theme_violet_on),
    ROSE("rose", "玫瑰", "低饱和玫红，轻快不退让", R.style.Theme_Olfact_Rose, R.color.theme_rose, R.color.theme_rose_on),
    COBALT("cobalt", "海蓝", "清爽钴蓝，信息密度更清醒", R.style.Theme_Olfact_Cobalt, R.color.theme_cobalt, R.color.theme_cobalt_on),
    TEAL("teal", "青瓷", "青绿釉色，冷静有呼吸感", R.style.Theme_Olfact_Teal, R.color.theme_teal, R.color.theme_teal_on);

    companion object {
        fun fromId(id: String?): ThemePalette =
            entries.firstOrNull { it.id == id } ?: DEFAULT

        fun current(): ThemePalette = fromId(AppSettings.get(K.THEME_COLOR))

        /** 必须在 Activity.super.onCreate 之前调用，才能覆盖 AppCompat 解析到的主题属性。 */
        fun apply(activity: Activity) {
            activity.setTheme(current().styleRes)
        }
    }
}
