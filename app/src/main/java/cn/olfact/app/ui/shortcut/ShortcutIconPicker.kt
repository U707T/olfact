package cn.olfact.app.ui.shortcut

import android.app.Dialog
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import cn.olfact.app.R
import cn.olfact.app.ui.common.InputDialogKit
import cn.olfact.core.home.HomeShortcutIconCandidate
import cn.olfact.core.uikit.accentSoftColor
import cn.olfact.core.uikit.accentTextColor
import cn.olfact.core.uikit.dpF

/** 从网页提取到的图标候选列表：带真实缩略图预览，点一行即采用。 */
object ShortcutIconPicker {
    const val TAG_ROW_PREFIX = "shortcut_icon_candidate_"
    const val TAG_CANCEL = "shortcut_icon_picker_cancel"

    fun show(
        context: Context,
        pageUrl: String,
        candidates: List<HomeShortcutIconCandidate>,
        onPick: (String) -> Unit
    ): Dialog {
        val card = InputDialogKit.card(context)
        card.addView(InputDialogKit.title(context, "选择快捷方式图标"))
        val host = runCatching { java.net.URI(pageUrl).host }.getOrNull().orEmpty()
        card.addView(TextView(context).apply {
            text = "从 ${host.ifBlank { "当前网页" }} 提取到 ${candidates.size} 个候选，点按可用项采用"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(context, R.color.settings_text_secondary))
            setPadding(context.dpF(16f), 0, context.dpF(16f), context.dpF(10f))
            includeFontPadding = false
        })

        var dialog: Dialog? = null
        candidates.forEachIndexed { index, candidate ->
            card.addView(iconCandidateRow(context, candidate, index) { url ->
                onPick(url)
                dialog?.dismiss()
            })
        }
        card.addView(View(context).apply {
            setBackgroundColor(ContextCompat.getColor(context, R.color.settings_divider))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (context.resources.displayMetrics.density * 0.5f).toInt().coerceAtLeast(1)
            )
        })
        card.addView(TextView(context).apply {
            text = "取消"
            tag = TAG_CANCEL
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(ContextCompat.getColor(context, R.color.settings_text_secondary))
            gravity = Gravity.CENTER
            background = ContextCompat.getDrawable(context, R.drawable.settings_ripple_dialog_row)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, context.dpF(46f)
            )
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, context.dpF(46f)))

        val shown = InputDialogKit.show(context, card)
        dialog = shown
        // 图标选择不需要键盘；避免沿用编辑弹窗的输入法状态盖住候选列表。
        shown.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)
        card.findViewWithTag<View>(TAG_CANCEL)?.setOnClickListener { dialog.dismiss() }
        return shown
    }

    private fun iconCandidateRow(
        context: Context,
        candidate: HomeShortcutIconCandidate,
        index: Int,
        onPick: (String) -> Unit
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dpF(64f)
        setPadding(context.dpF(14f), context.dpF(8f), context.dpF(12f), context.dpF(8f))
        background = ContextCompat.getDrawable(context, R.drawable.settings_ripple_dialog_row)
        tag = TAG_ROW_PREFIX + index
        isClickable = true
        isFocusable = true
        contentDescription = "采用图标：${candidate.title}"
        isEnabled = false
        isClickable = false
        alpha = 0.72f

        val preview = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(context.dpF(10f), context.dpF(10f), context.dpF(10f), context.dpF(10f))
            setImageResource(R.drawable.mj_ic_globe)
            imageTintList = android.content.res.ColorStateList.valueOf(context.accentTextColor())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(context.accentSoftColor())
            }
            clipToOutline = true
            contentDescription = null
        }
        addView(preview, LinearLayout.LayoutParams(context.dpF(46f), context.dpF(46f)).apply {
            marginEnd = context.dpF(12f)
        })
        val pickAction = TextView(context).apply {
            text = "加载中"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(ContextCompat.getColor(context, R.color.settings_text_hint))
            setPadding(context.dpF(10f), context.dpF(8f), 0, context.dpF(8f))
        }
        var ready = false
        ShortcutIconLoader.loadInto(
            context = context,
            url = candidate.url,
            view = preview,
            targetPx = 112,
            onLoaded = {
                preview.setPadding(0, 0, 0, 0)
                preview.imageTintList = null
                preview.scaleType = ImageView.ScaleType.CENTER_CROP
                ready = true
                isEnabled = true
                isClickable = true
                alpha = 1f
                pickAction.text = "选用"
                pickAction.setTextColor(context.accentTextColor())
                contentDescription = "采用图标：${candidate.title}"
            },
            onFailed = {
                preview.alpha = 0.55f
                pickAction.text = "不可用"
                pickAction.setTextColor(ContextCompat.getColor(context, R.color.settings_text_hint))
                contentDescription = "${candidate.title}，无法加载为快捷方式图标"
            }
        )

        val copy = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        copy.addView(TextView(context).apply {
            text = candidate.title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(ContextCompat.getColor(context, R.color.settings_text_primary))
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        copy.addView(TextView(context).apply {
            text = candidate.url
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(ContextCompat.getColor(context, R.color.settings_text_secondary))
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(0, context.dpF(3f), 0, 0)
        })
        addView(copy, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(pickAction)
        setOnClickListener {
            if (ready) onPick(candidate.url)
        }
    }
}
