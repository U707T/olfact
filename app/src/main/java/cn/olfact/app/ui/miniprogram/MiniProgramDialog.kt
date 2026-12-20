package cn.olfact.app.ui.miniprogram

import android.app.Dialog
import android.content.Context
import android.text.InputType
import android.view.View
import android.widget.LinearLayout
import cn.olfact.app.data.MiniProgram
import cn.olfact.app.data.MiniProgramStore
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.InputDialogKit
import cn.olfact.core.uikit.dpF

/**
 * 网页小程序的「新增 / 编辑」弹窗。
 *
 * 复用书签/快捷方式同一套 XPopup 骨架（[InputDialogKit]）：标题 + 名称/网址两个输入框 +
 * 底部取消/确认。颜色不手填：新增时按列表长度从原版色板轮换，编辑时保留原色。
 */
object MiniProgramDialog {

    const val TAG_NAME = "miniprogram_edit_name"
    const val TAG_URL = "miniprogram_edit_url"
    const val TAG_CONFIRM = "miniprogram_edit_confirm"
    const val TAG_CANCEL = "miniprogram_edit_cancel"

    fun show(
        context: Context,
        existing: MiniProgram? = null,
        onSaved: () -> Unit = {}
    ): Dialog {
        val card = InputDialogKit.card(context)
        card.addView(InputDialogKit.title(context, if (existing == null) "添加小程序" else "编辑小程序"))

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

        val nameEdit = InputDialogKit.field(context, "名称", 14f, InputType.TYPE_CLASS_TEXT).apply {
            setText(existing?.name.orEmpty())
            setSelection(text.length)
            layoutParams = fieldLp(5, 10)
            tag = TAG_NAME
        }
        card.addView(nameEdit)

        val urlEdit = InputDialogKit.field(
            context,
            "网址（可省略 https://）",
            14f,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        ).apply {
            setText(existing?.url.orEmpty())
            setSelection(text.length)
            layoutParams = fieldLp(0, 10)
            tag = TAG_URL
        }
        card.addView(urlEdit)

        // 与 HomeShortcutDialog 一致：输入段与按钮之间留 20dp + 一条分隔线。
        card.addView(View(context), LinearLayout.LayoutParams(1, context.dpF(10f)))
        card.addView(InputDialogKit.divider(context))

        var dialog: Dialog? = null
        card.addView(
            InputDialogKit.buttonRow(
                context = context,
                onCancel = { dialog?.dismiss() },
                onConfirm = {
                    nameEdit.error = null
                    urlEdit.error = null
                    val name = nameEdit.text.toString()
                    val url = urlEdit.text.toString()
                    val appContext = context.applicationContext
                    if (MiniProgramStore.normalizeUrl(url) == null) {
                        urlEdit.error = "请输入有效的 http/https 网址"
                        Nav.toast("请输入有效的 http/https 网址")
                        return@buttonRow
                    }
                    if (MiniProgramStore.sanitizeName(name) == null) {
                        nameEdit.error = "名称不能为空"
                        Nav.toast("名称不能为空")
                        return@buttonRow
                    }
                    val saved = if (existing == null) {
                        MiniProgramStore.add(appContext, name, url) != null
                    } else {
                        MiniProgramStore.update(appContext, existing.id, name, url, existing.iconColor)
                    }
                    if (!saved) {
                        Nav.toast(
                            if (existing == null) "添加失败：列表已满（上限 ${MiniProgramStore.MAX}）"
                            else "保存失败"
                        )
                        return@buttonRow
                    }
                    dialog?.dismiss()
                    Nav.toast(if (existing == null) "已添加小程序" else "已保存")
                    onSaved()
                },
                confirmLabel = "确认",
                cancelTag = TAG_CANCEL,
                confirmTag = TAG_CONFIRM
            )
        )

        dialog = InputDialogKit.show(context, card)
        if (existing == null) {
            nameEdit.requestFocus()
            nameEdit.setSelection(nameEdit.text.length)
        }
        return dialog
    }
}
