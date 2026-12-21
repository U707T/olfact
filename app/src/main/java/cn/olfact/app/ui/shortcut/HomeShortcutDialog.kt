package cn.olfact.app.ui.shortcut

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import cn.olfact.app.R
import cn.olfact.app.data.HomeShortcutStore
import cn.olfact.app.data.HomeWallpaperStore
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.app.ui.common.ImeInput
import cn.olfact.app.ui.common.InputDialogKit
import cn.olfact.core.home.HomeShortcut
import cn.olfact.core.home.HomeShortcutCodec
import cn.olfact.core.home.HomeShortcutType
import cn.olfact.core.uikit.accentSoftColor
import cn.olfact.core.uikit.accentTextColor
import cn.olfact.core.uikit.dpF

/**
 * 首页快捷方式新增/编辑弹窗，对齐原版 6.82 `pop_shortcut_popup`（`ShortcutInputPopup`）。
 *
 * 原版是一个单页居中弹窗，而不是把名称、网址、图标拆成三个连续的系统输入框：
 * - 名称 / 地址 / 图标地址 三个 14sp 输入框；
 * - 可点按的「显示样式」行（默认 / 统计 / 诗词），原版点开「选择显示样式」；
 * - 底部 50dp 取消/确认。
 *
 * 新增成功后当场落在 `home_shortcuts.json`，首页立即重建这一块；取消不改任何数据。
 */
object HomeShortcutDialog {

    const val TAG_NAME = "shortcut_edit_name"
    const val TAG_URL = "shortcut_edit_url"
    const val TAG_ICON = "shortcut_edit_icon"
    const val TAG_ICON_PREVIEW = "shortcut_edit_icon_preview"
    const val TAG_EXTRACT = "shortcut_edit_extract"
    const val TAG_TYPE = "shortcut_edit_type"
    const val TAG_CONFIRM = "shortcut_edit_confirm"
    const val TAG_CANCEL = "shortcut_edit_cancel"

    private val TYPE_LABELS = listOf("默认", "统计", "诗词")
    private val TYPE_CODES = listOf(
        HomeShortcutType.DEFAULT,
        HomeShortcutType.DATA,
        HomeShortcutType.POETRY
    )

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
            val initialUrl = if (existing?.type == HomeShortcutType.DEFAULT || existing == null) {
                existing?.url.orEmpty()
            } else {
                existing.url
            }
            setText(initialUrl)
            setSelection(text.length)
            layoutParams = fieldLp(0, 6)
            tag = TAG_URL
        }
        card.addView(urlEdit)

        val iconPreview = ImageView(context).apply {
            tag = TAG_ICON_PREVIEW
            scaleType = ImageView.ScaleType.FIT_CENTER
            clipToOutline = true
            contentDescription = "图标预览"
        }
        var selectedType = HomeShortcutType.normalize(existing?.type)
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
            iconPreview.setImageDrawable(null)
            iconPreview.imageTintList = null
            iconPreview.scaleType = ImageView.ScaleType.FIT_CENTER
            iconPreview.alpha = 1f
            iconPreview.setPadding(context.dpF(10f), context.dpF(10f), context.dpF(10f), context.dpF(10f))
            when {
                color != null -> {
                    iconPreview.setImageDrawable(null)
                    iconPreview.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(color)
                    }
                }
                value.startsWith("http://", true) || value.startsWith("https://", true) -> {
                    iconPreview.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(context.accentSoftColor())
                    }
                    iconPreview.setImageResource(R.drawable.mj_ic_globe)
                    iconPreview.imageTintList = ColorStateList.valueOf(context.accentTextColor())
                    ShortcutIconLoader.loadInto(
                        context = context,
                        url = value,
                        view = iconPreview,
                        targetPx = 96,
                        onLoaded = {
                            iconPreview.setPadding(0, 0, 0, 0)
                            iconPreview.imageTintList = null
                            iconPreview.scaleType = ImageView.ScaleType.CENTER_CROP
                        },
                        onFailed = { iconPreview.alpha = 0.55f }
                    )
                }
                else -> {
                    iconPreview.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(context.accentSoftColor())
                    }
                    val builtin = HomeShortcutCodec.BUILTIN_ICONS.any { it.first == value }
                    iconPreview.setImageResource(
                        if (builtin) HomeWallpaperStore.builtinIconRes(value) else R.drawable.mj_ic_globe
                    )
                    iconPreview.imageTintList = ColorStateList.valueOf(context.accentTextColor())
                }
            }
        }

        val iconRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = fieldLp(0, 10)
        }
        iconRow.addView(iconPreview, LinearLayout.LayoutParams(context.dpF(42f), context.dpF(42f)).apply {
            marginEnd = context.dpF(10f)
        })
        iconRow.addView(iconEdit, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(iconRow)
        iconEdit.doAfterTextChanged { text -> updatePreview(text?.toString().orEmpty()) }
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
            imageTintList = ColorStateList.valueOf(context.accentTextColor())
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
            LinearLayout.LayoutParams.MATCH_PARENT, context.dpF(36f)
        ).apply {
            marginStart = context.dpF(5f)
            marginEnd = context.dpF(5f)
            bottomMargin = context.dpF(8f)
        })
        extractRow.setOnClickListener {
            if (selectedType != HomeShortcutType.DEFAULT) {
                Nav.toast("统计 / 诗词样式不使用图标，改用「默认」样式后再提取")
                return@setOnClickListener
            }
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
            extractLabel.text = "正在提取…"
            ShortcutIconFetcher.fetchCandidates(
                pageUrl = normalized,
                onDone = { candidates ->
                    if (dialog?.isShowing != true) return@fetchCandidates
                    extractRow.isEnabled = true
                    extractRow.alpha = 1f
                    extractRow.isClickable = true
                    extractLabel.text = "从网页提取图标"
                    if (candidates.isEmpty()) {
                        Nav.toast("没有从网页提取到图标，可直接填写图标链接")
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

        val typeView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(ContextCompat.getColor(context, R.color.settings_text_primary))
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            text = "显示样式：${HomeShortcutType.label(selectedType)}"
            tag = TAG_TYPE
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }
        val typeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dpF(42f)
            setPadding(context.dpF(10f), 0, context.dpF(8f), 0)
            background = ContextCompat.getDrawable(context, R.drawable.settings_ripple_dialog_row)
            isClickable = true
            isFocusable = true
            contentDescription = "选择显示样式"
            addView(typeView)
            addView(InputDialogKit.dropArrow(context), LinearLayout.LayoutParams(context.dpF(24f), context.dpF(24f)))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                context.dpF(42f)
            ).apply {
                marginStart = context.dpF(5f)
                marginEnd = context.dpF(5f)
                bottomMargin = context.dpF(6f)
            }
            setOnClickListener {
                val checked = TYPE_CODES.indexOf(selectedType).coerceAtLeast(0)
                Dialogs.choose(context, "选择显示样式", TYPE_LABELS, checked) { index ->
                    selectedType = TYPE_CODES.getOrElse(index) { HomeShortcutType.DEFAULT }
                    typeView.text = "显示样式：${HomeShortcutType.label(selectedType)}"
                }
            }
        }
        card.addView(typeRow)

        // 紧凑弹窗：标题、输入、图标和类型之间用 6dp 分隔，不再堆 20dp 空白。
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
                if (selectedType == HomeShortcutType.DEFAULT && name.isEmpty()) {
                    nameEdit.error = "名称不能为空"
                    Nav.toast("名称不能为空")
                    invalid = true
                }
                val normalizedUrl = if (selectedType == HomeShortcutType.DEFAULT) {
                    HomeShortcutCodec.normalizeShortcutUrl(rawUrl, selectedType).also {
                        if (it == null) {
                            urlEdit.error = "请输入有效的 http/https 网址"
                            invalid = true
                        }
                    }
                } else {
                    rawUrl
                }
                val type = HomeShortcutType.normalize(selectedType)
                var icon = HomeShortcutCodec.sanitizeIcon(rawIcon)
                if (rawIcon.isNotEmpty() && icon.isEmpty() && type == HomeShortcutType.DEFAULT) {
                    iconEdit.error = "支持图片链接或 #RRGGBB 颜色"
                    invalid = true
                }
                if (invalid || normalizedUrl == null) return@buttonRow
                if (icon.isEmpty()) {
                    icon = HomeShortcutActions.autoColorIcon(HomeShortcutStore.all(context).size)
                }
                val appContext = context.applicationContext
                val saved = if (existing == null) {
                    HomeShortcutStore.add(appContext, name, normalizedUrl, icon, type)
                } else {
                    HomeShortcutStore.update(appContext, existing.id, name, normalizedUrl, icon, type)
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
