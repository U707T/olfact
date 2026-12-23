package cn.olfact.app.ui.bookmark

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import androidx.core.content.ContextCompat
import cn.olfact.app.R
import cn.olfact.app.data.Bookmark
import cn.olfact.app.data.BookmarkStore
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.app.ui.common.ImeInput
import cn.olfact.app.ui.common.InputDialogKit
import cn.olfact.app.ui.shortcut.HomeShortcutActions
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.accentTextColor

/**
 * 书签新增/编辑弹窗，对齐原版 6.82 的 `pop_input_bookmark_add`（`BookmarkEditPopup`）。
 *
 * 原版字段：标题 / 网页地址 / 图标地址 / 文件夹 /（仅新增）「添加到主页」勾选框。
 * 主菜单「加书签」、书签页「新建书签 / 编辑书签」、历史长按「加入书签」和网页长按「加入书签」
 * 全部走这个入口，不再各写一套「直接入库」的简化实现。
 *
 * 两种打开方式：
 * - [add]：标题/网址预填，文件夹默认当前目录，显示「添加到主页」并提供文件夹选择；
 * - [edit]：回填原书签，隐藏「添加到主页」，保存时按原 id 更新。
 */
object BookmarkEditDialog {

    const val TAG_TITLE = "bookmark_edit_title"
    const val TAG_URL = "bookmark_edit_url"
    const val TAG_ICON = "bookmark_edit_icon"
    const val TAG_FOLDER = "bookmark_edit_folder"
    const val TAG_FOLDER_PICK = "bookmark_edit_folder_pick"
    const val TAG_ADD_HOME = "bookmark_edit_add_home"
    const val TAG_CONFIRM = "bookmark_edit_confirm"
    const val TAG_CANCEL = "bookmark_edit_cancel"

    fun add(
        context: Context,
        initialTitle: String = "",
        initialUrl: String = "",
        initialIcon: String = "",
        initialFolder: String = "默认",
        onSaved: ((Bookmark) -> Unit)? = null
    ): Dialog = show(
        context = context,
        existing = null,
        initialTitle = initialTitle,
        initialUrl = initialUrl,
        initialIcon = initialIcon,
        initialFolder = initialFolder,
        showShortcut = true,
        onSaved = onSaved
    )

    fun edit(
        context: Context,
        bookmark: Bookmark,
        onSaved: ((Bookmark) -> Unit)? = null
    ): Dialog = show(
        context = context,
        existing = bookmark,
        initialTitle = bookmark.title,
        initialUrl = bookmark.url,
        initialIcon = bookmark.icon,
        initialFolder = bookmark.folder,
        showShortcut = false,
        onSaved = onSaved
    )

    private fun show(
        context: Context,
        existing: Bookmark?,
        initialTitle: String,
        initialUrl: String,
        initialIcon: String,
        initialFolder: String,
        showShortcut: Boolean,
        onSaved: ((Bookmark) -> Unit)?
    ): Dialog {
        val card = InputDialogKit.card(context)
        val isEditing = existing != null
        card.addView(InputDialogKit.title(context, if (isEditing) "编辑书签" else "新增书签"))

        fun field(hint: String, text: String, inputType: Int, topDp: Int = 0, bottomDp: Int = 10): EditText =
            InputDialogKit.field(context, hint, 16f, inputType).apply {
                setText(text)
                setSelection(text.length)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = context.dpF(topDp.toFloat())
                    bottomMargin = context.dpF(bottomDp.toFloat())
                    marginStart = context.dpF(5f)
                    marginEnd = context.dpF(5f)
                }
            }

        val titleEdit = field(
            "请输入书签标题",
            initialTitle,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
            topDp = 0
        )
        titleEdit.tag = TAG_TITLE
        card.addView(titleEdit)

        val urlEdit = field(
            "请输入网页地址",
            initialUrl,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        )
        urlEdit.tag = TAG_URL
        card.addView(urlEdit)

        val iconEdit = field(
            "请输入图标地址",
            initialIcon,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        )
        iconEdit.tag = TAG_ICON
        card.addView(iconEdit)

        // 文件夹：输入框可手动输入新目录，右侧 44dp 箭头打开已有目录列表（原版 group_edit_text + group_img_view）。
        var folderOptions: List<String> = emptyList()
        val folderRow = RelativeLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                context.dpF(44f)
            ).apply {
                bottomMargin = context.dpF(10f)
                marginStart = context.dpF(5f)
                marginEnd = context.dpF(5f)
            }
        }
        val folderEdit = InputDialogKit.field(context, "文件夹", 16f, InputType.TYPE_CLASS_TEXT).apply {
            setText(initialFolder.ifBlank { "默认" })
            setSelection(text.length)
            setPadding(context.dpF(10f), 0, context.dpF(54f), 0)
            layoutParams = RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.MATCH_PARENT,
                RelativeLayout.LayoutParams.MATCH_PARENT
            )
            tag = TAG_FOLDER
        }
        folderRow.addView(folderEdit)
        val folderArrow = InputDialogKit.dropArrow(context).apply {
            layoutParams = RelativeLayout.LayoutParams(context.dpF(44f), context.dpF(44f)).apply {
                addRule(RelativeLayout.ALIGN_PARENT_END)
                addRule(RelativeLayout.CENTER_VERTICAL)
            }
            setPadding(context.dpF(10f), context.dpF(10f), context.dpF(10f), context.dpF(10f))
            setBackgroundResource(R.drawable.settings_ripple_dialog_row)
            contentDescription = "选择文件夹"
            isFocusable = true
            isClickable = true
            tag = TAG_FOLDER_PICK
            setOnClickListener {
                folderOptions = folderChoices(context, initialFolder, folderEdit.text.toString())
                val current = folderEdit.text.toString().trim().ifEmpty { "默认" }
                val checked = folderOptions.indexOf(current).coerceAtLeast(0)
                Dialogs.choose(context, "选择文件夹", folderOptions, checked) { index ->
                    val picked = folderOptions.getOrNull(index) ?: return@choose
                    folderEdit.setText(picked)
                    folderEdit.setSelection(folderEdit.text.length)
                }
            }
        }
        folderRow.addView(folderArrow)
        card.addView(folderRow)

        var shortcutCheck: CheckBox? = null
        if (showShortcut) {
            shortcutCheck = CheckBox(context).apply {
                text = "添加到主页"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(ContextCompat.getColor(context, R.color.settings_text_primary))
                buttonTintList = ColorStateList.valueOf(
                    context.accentTextColor()
                )
                tag = TAG_ADD_HOME
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = context.dpF(10f)
                    marginStart = context.dpF(5f)
                    marginEnd = context.dpF(5f)
                }
            }
            card.addView(shortcutCheck)
        }

        card.addView(InputDialogKit.divider(context))

        var dialog: Dialog? = null
        val buttons = InputDialogKit.buttonRow(
            context = context,
            onCancel = { dialog?.dismiss() },
            onConfirm = {
                val title = titleEdit.text.toString().trim()
                val rawUrl = urlEdit.text.toString().trim()
                titleEdit.error = null
                urlEdit.error = null
                if (title.isEmpty() || rawUrl.isEmpty()) {
                    if (title.isEmpty()) titleEdit.error = "请输入书签标题"
                    if (rawUrl.isEmpty()) urlEdit.error = "请输入网页地址"
                    Nav.toast("请输入完整信息")
                    return@buttonRow
                }
                val url = normalizeUrl(rawUrl)
                val icon = iconEdit.text.toString().trim()
                val folder = normalizeFolder(folderEdit.text.toString())
                val appContext = context.applicationContext
                // 编辑时把网址改成另一条书签已有的网址会得到两条同 URL 书签：
                // 备份恢复按 URL 去重会静默丢一条，拖拽排序按 URL 记序号也会串位。
                // 只在网址真的被改动时判重并阻止保存：历史遗留的同 URL 书签仍允许改标题/文件夹。
                // 新增分支行为不变，仍走下面的「复用同网址书签」逻辑。
                if (existing != null && url != existing.url) {
                    val conflict = BookmarkStore.findByUrl(url)
                    if (conflict != null && conflict.id != existing.id) {
                        urlEdit.error = "该网址已有书签"
                        Nav.toast("该网址已有书签")
                        return@buttonRow
                    }
                }
                val target = if (existing != null) {
                    BookmarkStore.update(appContext, existing.id, title, url, folder, icon)
                } else {
                    val same = BookmarkStore.findByUrl(url)
                    if (same != null) {
                        BookmarkStore.update(appContext, same.id, title, url, folder, icon)
                    } else {
                        BookmarkStore.add(appContext, title, url, folder, icon)
                    }
                }
                dialog?.dismiss()
                Nav.toast("保存成功")
                if (target != null) {
                    onSaved?.invoke(target)
                    if (showShortcut && shortcutCheck?.isChecked == true) {
                        val result = HomeShortcutActions.addFromBookmark(appContext, title, url, icon)
                        HomeShortcutActions.message(result)?.let { Nav.toast(it) }
                    }
                }
            },
            confirmLabel = "确认",
            cancelTag = TAG_CANCEL,
            confirmTag = TAG_CONFIRM
        )
        card.addView(buttons)

        dialog = InputDialogKit.show(context, card)
        // 输入类弹窗：不丢草稿；打开即聚焦标题并拉起键盘（沿用全局 ImeInput 的焦点重试）。
        dialog.setCanceledOnTouchOutside(false)
        ImeInput.focusAndShow(titleEdit)
        return dialog
    }

    /** 原版加书签：不写协议时自动补齐；http/https/file 原样保留。 */
    internal fun normalizeUrl(raw: String): String {
        val text = raw.trim()
        if (text.startsWith("http://", true) || text.startsWith("https://", true) ||
            text.startsWith("file://", true)
        ) {
            return text
        }
        if (text.contains("://")) return text
        return "https://$text"
    }

    internal fun normalizeFolder(raw: String): String {
        val text = raw.trim().trim('/')
        return if (text.isEmpty() || text == "默认") "默认" else text
    }

    /** 书签页上次停留的目录；没有记录或停在根目录时用「默认」。 */
    fun currentFolder(context: Context): String {
        val raw = context.getSharedPreferences("bookmark_ui", Context.MODE_PRIVATE)
            .getString("bookmarkSelectedGroup", "").orEmpty()
        return normalizeFolder(raw)
    }

    /**
     * 文件夹候选：默认目录 + 当前输入 + 所有书签目录及其祖先目录，去重后保持稳定顺序。
     * 原版从完整书签树生成 group 列表，这里用隐式目录字符串还原同一份路径集合。
     */
    internal fun folderChoices(context: Context, preferred: String, currentText: String): List<String> {
        val result = linkedSetOf("默认")
        fun addPath(path: String) {
            val clean = path.trim().trim('/')
            if (clean.isEmpty() || clean == "默认") return
            if (clean.startsWith("默认/")) {
                result.add(clean)
                return
            }
            var acc = ""
            clean.split('/').filter { it.isNotBlank() }.forEach { part ->
                acc = if (acc.isEmpty()) part else "$acc/$part"
                result.add(acc)
            }
        }
        addPath(preferred)
        addPath(currentText)
        BookmarkStore.items.forEach { addPath(it.folder) }
        return result.toList()
    }

}
