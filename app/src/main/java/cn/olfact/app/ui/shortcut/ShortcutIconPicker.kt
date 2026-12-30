package cn.olfact.app.ui.shortcut

import android.app.Dialog
import android.content.Context
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import cn.olfact.app.R
import cn.olfact.app.ui.common.InputDialogKit
import cn.olfact.core.home.HomeShortcutIconCandidate
import cn.olfact.core.uikit.accentSoftColor
import cn.olfact.core.uikit.accentTextColor
import cn.olfact.core.uikit.dpF

/** 从网页提取到的图标候选列表：带真实缩略图预览与分辨率，点一行即采用。 */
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
            text = "从 ${host.ifBlank { "当前网页" }} 找到 ${candidates.size} 个可用图标，按清晰度从高到低排列"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(context, R.color.settings_text_secondary))
            setPadding(context.dpF(16f), 0, context.dpF(16f), context.dpF(10f))
            includeFontPadding = false
        })

        val listHost = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        var dialog: Dialog? = null
        candidates.forEachIndexed { index, candidate ->
            listHost.addView(iconCandidateRow(context, pageUrl, candidate, index) { url ->
                onPick(url)
                dialog?.dismiss()
            })
        }
        // 候选多时限制列表高度并允许滚动，避免弹窗把取消按钮挤出屏幕。
        if (candidates.size > MAX_VISIBLE_ROWS) {
            // 高度取「5 行」与「屏幕 45%」的较小值：矮屏/横屏下不再把取消按钮顶出屏幕。
            val listHeight = minOf(
                context.dpF(MAX_VISIBLE_ROWS * 64f),
                (context.resources.displayMetrics.heightPixels * 0.45f).toInt()
            ).coerceAtLeast(context.dpF(160f))
            card.addView(
                ScrollView(context).apply {
                    addView(
                        listHost,
                        android.widget.FrameLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        )
                    )
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    listHeight
                )
            )
        } else {
            card.addView(listHost)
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

    private const val MAX_VISIBLE_ROWS = 5

    private fun iconCandidateRow(
        context: Context,
        pageUrl: String,
        candidate: HomeShortcutIconCandidate,
        index: Int,
        onPick: (String) -> Unit
    ): LinearLayout {
        val previewPx = context.dpF(46f)
        return LinearLayout(context).apply {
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
            alpha = 0.72f

            val preview = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = null
            }
            addView(preview, LinearLayout.LayoutParams(previewPx, previewPx).apply {
                marginEnd = context.dpF(12f)
            })
            val pickAction = TextView(context).apply {
                text = "加载中"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(ContextCompat.getColor(context, R.color.settings_text_hint))
                setPadding(context.dpF(10f), context.dpF(8f), 0, context.dpF(8f))
            }
            var ready = false
            ShortcutIconStyle.applyNetwork(
                context = context,
                view = preview,
                iconUrl = candidate.url,
                referer = pageUrl,
                targetPx = previewPx.coerceAtMost(192),
                iconPx = previewPx,
                fallbackCircle = context.accentSoftColor(),
                fallbackGlyphRes = R.drawable.mj_ic_globe,
                fallbackGlyphColor = android.graphics.Color.WHITE,
                onLoaded = {
                    ready = true
                    isEnabled = true
                    alpha = 1f
                    pickAction.text = "选用"
                    pickAction.setTextColor(context.accentTextColor())
                    contentDescription = "采用图标：${candidate.title}"
                },
                onFailed = {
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
                val size = if (candidate.width > 0 && candidate.height > 0) {
                    "${candidate.width}×${candidate.height} · "
                } else {
                    ""
                }
                text = size + candidate.url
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
}
