package cn.olfact.app.ui.download

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.ui.common.ImeInput
import cn.olfact.core.uikit.dpF
import cn.olfact.download.DownloadKeys
import cn.olfact.download.DownloadPolicy

/**
 * 网页下载请求确认（对照原版截图 03「温馨提示 / 是否允许网页中的下载请求 / 文件名 / 取消 · 确定」）。
 *
 * 浏览器壳层在收到 WebView 的下载请求后调用：
 * ```
 * WebDownloadConfirm.show(context, url, suggestedName, contentLength) { fileName ->
 *     // 这里再按现有逻辑 enqueue（Cookie / UA / Referer 透传不变）
 * }
 * ```
 * 文件名可编辑，确认后才继续入队；取消则什么都不做。
 */
object WebDownloadConfirm {

    fun show(
        context: Context,
        url: String,
        suggestedName: String?,
        sizeBytes: Long = -1L,
        /**
         * 站点级「网页下载确认」覆盖：true 强制确认、false 该站免确认、null 跟随全局
         * `dl.no_confirm`（来自 `SiteConfig.webConfirmDownload`）。
         */
        forceConfirm: Boolean? = null,
        onAllow: (fileName: String) -> Unit
    ) {
        val defaultName = suggestedName?.takeIf { it.isNotBlank() }
            ?: AddDownloadSheet.deriveNameFromUrl(url)
            ?: url.substringBefore('?').substringAfterLast('/')
        // 「下载无需弹窗确认」（原版 17）：开关打开后网页下载直接按建议文件名入队，
        // 不再拦截用户。判断放在 show() 里而不是调用方，是为了让浏览器侧那条
        // 已经写好的调用点（WebBrowserSurface）自动继承这个设置，不必再改一遍调用方。
        if (!shouldConfirmWebDownload(forceConfirm)) {
            onAllow(defaultName)
            return
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.media_bg_dialog)
            setPadding(dp(context, 22f), dp(context, 20f), dp(context, 22f), 0)
        }

        root.addView(TextView(context).apply {
            text = "温馨提示"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(ContextCompat.getColor(context, R.color.media_text_primary))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
        })

        root.addView(TextView(context).apply {
            text = "是否允许网页中的下载请求"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(ContextCompat.getColor(context, R.color.media_text_primary))
            gravity = Gravity.CENTER
            setPadding(0, dp(context, 14f), 0, 0)
        })

        val nameEdit = EditText(context).apply {
            setText(defaultName)
            setSelection(text.length)
            inputType = InputType.TYPE_CLASS_TEXT
            setTextSize(TypedValue.COMPLEX_UNIT_PX, context.resources.getDimension(R.dimen.media_field_text))
            setTextColor(ContextCompat.getColor(context, R.color.media_text_primary))
            setBackgroundResource(R.drawable.media_bg_field_line_green)
            maxLines = 2
            minHeight = dp(context, 44f)
            setPadding(dp(context, 2f), dp(context, 8f), dp(context, 2f), dp(context, 8f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(context, 18f) }
        }
        root.addView(nameEdit)

        if (sizeBytes > 0) {
            root.addView(TextView(context).apply {
                text = DownloadFormat.size(sizeBytes)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(ContextCompat.getColor(context, R.color.media_text_secondary))
                setPadding(0, dp(context, 8f), 0, 0)
            })
        }

        // 按钮条：上方 1dp 分隔线 + 中间竖分隔线（原版 03 的两个等宽文字按钮）。
        root.addView(View(context).apply {
            setBackgroundColor(ContextCompat.getColor(context, R.color.media_divider))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 1f)
            ).apply { topMargin = dp(context, 18f) }
        })

        val buttonRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 50f)
            )
        }
        fun actionButton(label: String): TextView = TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(ContextCompat.getColor(context, R.color.media_accent))
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
        }
        val cancel = actionButton("取消")
        val confirm = actionButton("确定")
        buttonRow.addView(cancel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        buttonRow.addView(View(context).apply {
            setBackgroundColor(ContextCompat.getColor(context, R.color.media_divider))
        }, LinearLayout.LayoutParams(dp(context, 1f), ViewGroup.LayoutParams.MATCH_PARENT))
        buttonRow.addView(confirm, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        root.addView(buttonRow)

        val dialog = AlertDialog.Builder(context).setView(root).create()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.setCanceledOnTouchOutside(false)
        cancel.setOnClickListener { dialog.dismiss() }
        confirm.setOnClickListener {
            val name = nameEdit.text.toString().trim().ifBlank { defaultName }
            dialog.dismiss()
            onAllow(name)
        }
        dialog.show()
        dialog.window?.apply {
            val width = (context.resources.displayMetrics.widthPixels -
                dp(context, 30f) * 2).coerceAtLeast(dp(context, 240f))
            setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        ImeInput.open(dialog, nameEdit)
    }

    private fun dp(context: Context, value: Float): Int = context.dpF(value)

    /**
     * 是否需要确认框。
     * 站点级设置优先（[forceConfirm] 非 null 时直接用它，正反两个方向都能覆盖全局）；
     * 设置没初始化（极早期调用）时按「需要确认」处理：宁可多问一次，也不要静默下载。
     */
    private fun shouldConfirmWebDownload(forceConfirm: Boolean?): Boolean = forceConfirm ?: runCatching {
        DownloadPolicy.needsWebConfirm(AppSettings.get(DownloadKeys.NO_CONFIRM))
    }.getOrDefault(true)
}
