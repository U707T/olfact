package cn.olfact.app.ui.common

import android.util.TypedValue
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import cn.olfact.app.R
import cn.olfact.core.uikit.SettingGroup
import cn.olfact.core.uikit.SettingItem
import cn.olfact.core.uikit.dpF

/**
 * 设置子页里反复出现的块：分组卡片、说明文字、小节标题。
 *
 * 视觉对齐 docs/refs 原版：卡片白底 10dp 圆角（由 [SettingGroup] 提供），
 * 段落标题 13sp 灰、footer 12sp 更浅、卡片间距 16dp。
 */
fun Fragment.settingGroup(vararg rows: SettingItem): SettingGroup {
    val group = SettingGroup(requireContext())
    rows.forEach { group.addRow(it) }
    return group
}

fun Fragment.setting(
    title: String,
    value: String? = null,
    summary: String? = null,
    mode: SettingItem.Mode? = null,
    onClick: (() -> Unit)? = null
): SettingItem = SettingItem(requireContext()).apply {
    this.title = title
    this.value = value
    this.summary = summary
    // 原版规律：可点的行带右箭头；纯展示行（计数、状态）不带。
    this.mode = mode ?: if (onClick != null) SettingItem.Mode.CHEVRON else SettingItem.Mode.NONE
    this.onClickAction = onClick
}

/**
 * 布尔设置行。原版设置子页用的是 16dp 勾选框（紫色选中态），
 * 因此这里默认走 [SettingItem.Mode.CHECKBOX]；需要开关样式时显式传 mode。
 */
fun Fragment.toggle(
    title: String,
    checked: Boolean,
    summary: String? = null,
    mode: SettingItem.Mode = SettingItem.Mode.CHECKBOX,
    onChange: (Boolean) -> Unit
): SettingItem = SettingItem(requireContext()).apply {
    this.title = title
    this.summary = summary
    this.mode = mode
    isCheckedItem = checked
    onCheckedChange = onChange
}

fun Fragment.sectionTitle(text: String): TextView = TextView(requireContext()).apply {
    this.text = text
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
    setTextColor(ContextCompat.getColor(requireContext(), R.color.settings_text_secondary))
    setPadding(requireContext().dpF(4f), requireContext().dpF(20f), requireContext().dpF(4f), requireContext().dpF(8f))
}

fun Fragment.note(text: String): TextView = TextView(requireContext()).apply {
    this.text = text
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
    setTextColor(ContextCompat.getColor(requireContext(), R.color.settings_text_hint))
    setPadding(requireContext().dpF(4f), requireContext().dpF(8f), requireContext().dpF(4f), requireContext().dpF(4f))
    setLineSpacing(0f, 1.4f)
}

fun Fragment.cardBottomMargin(view: View, dp: Int = 16) {
    val lp = view.layoutParams as? LinearLayout.LayoutParams ?: LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    )
    lp.topMargin = requireContext().dpF(dp.toFloat())
    view.layoutParams = lp
}
