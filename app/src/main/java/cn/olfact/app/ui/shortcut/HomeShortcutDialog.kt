package cn.olfact.app.ui.shortcut

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import cn.olfact.app.R
import cn.olfact.app.data.HomeShortcutStore
import cn.olfact.app.data.HomeWallpaperStore
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.ImeInput
import cn.olfact.app.ui.common.InputDialogKit
import cn.olfact.core.home.HomeShortcut
import cn.olfact.core.home.HomeShortcutCodec
import cn.olfact.core.uikit.accentSoftColor
import cn.olfact.core.uikit.accentTextColor
import cn.olfact.core.uikit.dpF

/**
 * 首页快捷方式新增/编辑弹窗，对齐原版 6.82 `pop_shortcut_popup`（`ShortcutInputPopup`）。
 *
 * 原版是一个单页居中弹窗，而不是把名称、网址、图标拆成三个连续的系统输入框：
 * - 名称 / 地址 / 图标地址 三个 14sp 输入框；
 * - 图标实时预览 + 「从网页提取图标」；
 * - 底部 50dp 取消/确认。
 *
 * 「显示样式：默认 / 统计 / 诗词」已移除：统计与诗词只是重复首页已有卡片，
 * 对快捷入口没有实际价值。所有快捷方式统一为圆形入口，旧数据里的该字段读取时忽略。
 *
 * 新增成功后当场落在 `home_shortcuts.json`，首页立即重建这一块；取消不改任何数据。
 */
object HomeShortcutDialog {

    const val TAG_NAME = "shortcut_edit_name"
    const val TAG_URL = "shortcut_edit_url"
    const val TAG_ICON = "shortcut_edit_icon"
    const val TAG_ICON_PREVIEW = "shortcut_edit_icon_preview"
    const val TAG_EXTRACT = "shortcut_edit_extract"
    const val TAG_CONFIRM = "shortcut_edit_confirm"
    const val TAG_CANCEL = "shortcut_edit_cancel"

    fun show(
        context: Context,
        existing: HomeShortcut? = null,
        onSaved: () -> Unit = {}
    ): Dialog {
        val card = InputDialogKit.card(context)
        var dialog: Dialog? = null
        card.addView(InputDialogKit.title(context, if (existing == null) "添加快捷方式" else "编辑快捷方式"))

        val fieldLp = { top: Int, bottom: Int ->
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = context.dpF(top.toFloat())
                bottomMargin = context.dpF(bottom.toFloat())
                marginStart = context.dpF(5f)
                marginEnd = context.dpF(5f)
            }
        }

        val nameEdit = InputDialogKit.field(
            context,
            "名称",
            14f,
            InputType.TYPE_CLASS_TEXT
        ).apply {
            setText(existing?.name.orEmpty())
            setSelection(text.length)
            layoutParams = fieldLp(2, 7)
            tag = TAG_NAME
        }
        card.addView(nameEdit)

        val urlEdit = InputDialogKit.field(
            context,
            "地址",
            14f,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        ).apply {
            setText(existing?.url.orEmpty())
            setSelection(text.length)
            layoutParams = fieldLp(0, 6)
            tag = TAG_URL
        }
        card.addView(urlEdit)

        val previewPx = context.dpF(42f)
        val iconPreview = ImageView(context).apply {
            tag = TAG_ICON_PREVIEW
            scaleType = ImageView.ScaleType.FIT_CENTER
            clipToOutline = true
            contentDescription = "图标预览"
        }
        val iconEdit = InputDialogKit.field(
            context,
            "图标链接 / #RRGGBB",
            14f,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        ).apply {
            val display = HomeShortcutCodec.iconDisplay(existing?.icon.orEmpty())
            setText(display)
            setSelection(text.length)
            tag = TAG_ICON
        }

        fun updatePreview(raw: String) {
            val value = raw.trim()
            val color = HomeShortcutCodec.colorArgb(value)
            val pageUrl = HomeShortcutCodec.normalizeUrl(urlEdit.text.toString())
            when {
                color != null -> {
                    ShortcutIconStyle.applyGlyph(
                        iconPreview, color, R.drawable.mj_ic_globe, Color.WHITE, previewPx
                    )
                }
                value.startsWith("http://", true) || value.startsWith("https://", true) -> {
                    ShortcutIconStyle.applyNetwork(
                        context = context,
                        view = iconPreview,
                        iconUrl = value,
                        referer = pageUrl,
                        targetPx = previewPx.coerceAtMost(192),
                        iconPx = previewPx,
                        fallbackCircle = context.accentSoftColor(),
                        fallbackGlyphRes = R.drawable.mj_ic_globe,
                        fallbackGlyphColor = context.accentTextColor()
                    )
                }
                else -> {
                    val builtin = HomeShortcutCodec.BUILTIN_ICONS.any { it.first == value }
                    ShortcutIconStyle.applyGlyph(
                        iconPreview,
                        context.accentSoftColor(),
                        if (builtin) HomeWallpaperStore.builtinIconRes(value) else R.drawable.mj_ic_globe,
                        context.accentTextColor(),
                        previewPx
                    )
                }
            }
        }

        val iconRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = fieldLp(0, 10)
        }
        iconRow.addView(iconPreview, LinearLayout.LayoutParams(previewPx, previewPx).apply {
            marginEnd = context.dpF(10f)
        })
        iconRow.addView(iconEdit, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(iconRow)
        iconEdit.doAfterTextChanged { text -> updatePreview(text?.toString().orEmpty()) }
        urlEdit.doAfterTextChanged { updatePreview(iconEdit.text.toString()) }
        updatePreview(iconEdit.text.toString())

        val extractRow = LinearLayout(context).apply {
            tag = TAG_EXTRACT
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            minimumHeight = context.dpF(36f)
            setPadding(context.dpF(12f), 0, context.dpF(14f), 0)
            background = GradientDrawable().apply {
                cornerRadius = context.dpF(18f).toFloat()
                setColor(context.accentSoftColor())
            }
            isClickable = true
            isFocusable = true
            contentDescription = "从网页地址提取图标"
        }
        val extractIcon = ImageView(context).apply {
            setImageResource(R.drawable.mj_ic_image_down)
            imageTintList = android.content.res.ColorStateList.valueOf(context.accentTextColor())
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val extractLabel = TextView(context).apply {
            text = "从网页提取图标"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(context.accentTextColor())
            includeFontPadding = false
        }
        extractRow.addView(extractIcon, LinearLayout.LayoutParams(context.dpF(18f), context.dpF(18f)).apply {
            marginEnd = context.dpF(6f)
        })
        extractRow.addView(extractLabel)
        card.addView(extractRow, LinearLayout.LayoutParams(
            // 44dp 热区（视觉胶囊 36dp 居中）：这是获取图标的主要入口，36dp 容易点偏。
            LinearLayout.LayoutParams.MATCH_PARENT, context.dpF(44f)
        ).apply {
            marginStart = context.dpF(5f)
            marginEnd = context.dpF(5f)
            bottomMargin = context.dpF(4f)
        })
        extractRow.setOnClickListener {
            val normalized = HomeShortcutCodec.normalizeUrl(urlEdit.text.toString())
            if (normalized == null) {
                Nav.toast("请先填写有效的网页地址")
                urlEdit.requestFocus()
                return@setOnClickListener
            }
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
            imm?.hideSoftInputFromWindow(iconEdit.windowToken, 0)
            extractRow.isEnabled = false
            extractRow.alpha = 0.6f
            extractRow.isClickable = false
            extractLabel.text = "正在提取并检查图标…"
            ShortcutIconFetcher.fetchCandidates(
                context = context,
                pageUrl = normalized,
                onDone = { candidates ->
                    if (dialog?.isShowing != true) return@fetchCandidates
                    extractRow.isEnabled = true
                    extractRow.alpha = 1f
                    extractRow.isClickable = true
                    extractLabel.text = "从网页提取图标"
                    if (candidates.isEmpty()) {
                        Nav.toast("没有找到可用图标（部分网站只提供 SVG），可手动填写图标链接")
                    } else {
                        ShortcutIconPicker.show(context, normalized, candidates) { url ->
                            iconEdit.setText(url)
                            iconEdit.setSelection(iconEdit.text.length)
                        }
                    }
                },
                onError = { message ->
                    if (dialog?.isShowing != true) return@fetchCandidates
                    extractRow.isEnabled = true
                    extractRow.alpha = 1f
                    extractRow.isClickable = true
                    extractLabel.text = "从网页提取图标"
                    Nav.toast("提取图标失败：$message")
                }
            )
        }

        // 紧凑弹窗：标题、输入、图标之间用 6dp 分隔，不再堆 20dp 空白。
        card.addView(View(context), LinearLayout.LayoutParams(1, context.dpF(6f)))
        card.addView(InputDialogKit.divider(context))

        val buttons = InputDialogKit.buttonRow(
            context = context,
            onCancel = { dialog?.dismiss() },
            onConfirm = {
                nameEdit.error = null
                urlEdit.error = null
                iconEdit.error = null
                val name = nameEdit.text.toString().trim()
                val rawUrl = urlEdit.text.toString().trim()
                val rawIcon = iconEdit.text.toString().trim()
                var invalid = false
                if (name.isEmpty()) {
                    nameEdit.error = "名称不能为空"
                    Nav.toast("名称不能为空")
                    invalid = true
                }
                val normalizedUrl = HomeShortcutCodec.normalizeShortcutUrl(rawUrl).also {
                    if (it == null) {
                        urlEdit.error = "请输入有效的 http/https 网址"
                        invalid = true
                    }
                }
                var icon = HomeShortcutCodec.sanitizeIcon(rawIcon)
                if (rawIcon.isNotEmpty() && icon.isEmpty()) {
                    iconEdit.error = "支持图片链接或 #RRGGBB 颜色"
                    invalid = true
                }
                if (invalid || normalizedUrl == null) return@buttonRow
                if (icon.isEmpty()) {
                    icon = HomeShortcutActions.autoColorIcon(HomeShortcutStore.all(context).size)
                }
                val appContext = context.applicationContext
                val saved = if (existing == null) {
                    HomeShortcutStore.add(appContext, name, normalizedUrl, icon)
                } else {
                    HomeShortcutStore.update(appContext, existing.id, name, normalizedUrl, icon)
                }
                if (!saved) {
                    Nav.toast("保存失败：网址无效或自定义入口已满")
                    return@buttonRow
                }
                dialog?.dismiss()
                Nav.toast(if (existing == null) "已添加到主页" else "已保存")
                onSaved()
            },
            confirmLabel = "确认",
            cancelTag = TAG_CANCEL,
            confirmTag = TAG_CONFIRM
        )
        card.addView(buttons)

        dialog = InputDialogKit.show(context, card)
        dialog.setCanceledOnTouchOutside(false)
        if (existing == null) ImeInput.focusAndShow(nameEdit)
        return dialog
    }
}
