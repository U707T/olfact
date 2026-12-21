package cn.olfact.app.ui.tools

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import cn.olfact.app.R
import cn.olfact.app.data.AppPrivacy
import cn.olfact.core.backup.PrivacyCleanOption
import cn.olfact.core.backup.PrivacyCleanPlan
import cn.olfact.core.uikit.SettingItem
import cn.olfact.core.uikit.dpF

/**
 * 「清除数据」多选对话框（P2-8 / H10，原版 docs/refs/11「清除数据 … 缓存等」）。
 *
 * 只做 UI：勾选后交给 [AppPrivacy.clearData] 分项清理；选项与默认值在
 * `core/backup/PrivacyCleanPlan` 里，纯 JVM 单测覆盖映射完整性。
 *
 * 上次勾选记在进程内静态变量里（不新增设置键）：同一个“清除数据”入口再次打开时保持上次的选择，
 * 重启应用回到默认值——清理范围不该被悄悄持久化，避免下次误清更多数据。
 */
object ClearDataDialog {

    /** 进程内记忆上次勾选；null = 用默认勾选。 */
    @Volatile
    private var lastSelection: Set<PrivacyCleanOption>? = null

    /**
     * @param context 传 Activity（`Nav.context()` 即可）：Dialog 需要 Activity 的窗口主题。
     */
    fun show(context: Context) {
        if (context !is android.app.Activity) {
            // 拿不到 Activity 时不静默失败：用 Toast 说明，避免用户以为点了没反应。
            android.widget.Toast.makeText(context, "当前页面无法打开清除数据对话框", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val selection = (lastSelection ?: PrivacyCleanPlan.defaultSelection()).toMutableSet()

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.settings_bg_dialog)
            clipToOutline = true
        }
        card.addView(TextView(context).apply {
            text = "清除数据"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(ContextCompat.getColor(context, R.color.settings_text_primary))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(context.dpF(20f), context.dpF(16f), context.dpF(20f), context.dpF(6f))
        })
        card.addView(TextView(context).apply {
            text = "选择要清除的项目，勾选可多选"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(context, R.color.settings_text_hint))
            gravity = Gravity.CENTER
            setPadding(context.dpF(20f), 0, context.dpF(20f), context.dpF(8f))
        })

        // 选项区放进可滚动容器并限高：7 行 × 56dp + 标题/说明/按钮在 1.3× 字号或小屏上
        // 会超过屏高，把「取消 / 清除」顶出屏幕（UI 复核）。
        val optionsColumn = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        PrivacyCleanPlan.all.forEach { option ->
            val row = SettingItem(context).apply {
                title = option.label
                summary = summaryOf(option)
                mode = SettingItem.Mode.CHECKBOX
                isCheckedItem = option in selection
                onCheckedChange = { checked ->
                    if (checked) selection.add(option) else selection.remove(option)
                }
            }
            optionsColumn.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        val optionsScroll = android.widget.ScrollView(context).apply {
            isFillViewport = false
            overScrollMode = android.view.View.OVER_SCROLL_NEVER
            addView(optionsColumn, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        val metrics = context.resources.displayMetrics
        val maxWidth = (metrics.widthPixels * 0.88f).toInt().coerceAtMost(context.dpF(420f))
        // 先按可用宽度量一遍选项区，再取「内容高度」与「屏高 52%」的较小值：
        // 选项少时不出现大片空白，选项多/大字号时按钮仍在屏幕内。
        optionsColumn.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(maxWidth, android.view.View.MeasureSpec.AT_MOST),
            android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED)
        )
        val cap = (metrics.heightPixels * 0.52f).toInt()
        card.addView(optionsScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            optionsColumn.measuredHeight.coerceAtMost(cap)
        ))

        card.addView(divider(context))
        var dialogRef: Dialog? = null
        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                context.resources.getDimensionPixelSize(R.dimen.settings_dialog_button_height)
            )
        }
        buttons.addView(dialogButton(context, "取消", R.color.settings_text_secondary) { dialogRef?.dismiss() })
        buttons.addView(divider(context, vertical = true))
        buttons.addView(dialogButton(context, "清除", R.color.danger) {
            val picked = selection.toSet()
            if (picked.isEmpty()) {
                android.widget.Toast.makeText(context, "请至少选择一项", android.widget.Toast.LENGTH_SHORT).show()
                return@dialogButton
            }
            lastSelection = picked
            dialogRef?.dismiss()
            val summary = PrivacyCleanPlan.summary(picked)
            cn.olfact.app.ui.common.Dialogs.confirm(
                context,
                "清除数据",
                "将清除$summary，其中 Cookie 会让所有网站退出登录。继续？",
                danger = true,
                positiveLabel = "清除"
            ) {
                android.widget.Toast.makeText(context, "正在清除：$summary…", android.widget.Toast.LENGTH_SHORT).show()
                AppPrivacy.clearData(context.applicationContext, picked) { message ->
                    android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show()
                }
            }
        })
        card.addView(buttons)

        val dialog = Dialog(context)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setContentView(
            card,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.setCanceledOnTouchOutside(true)
        dialog.show()
        dialog.window?.let { window ->
            window.setDimAmount(0.42f)
            val metrics = context.resources.displayMetrics
            val width = (metrics.widthPixels * 0.88f).toInt().coerceAtMost(context.dpF(420f))
            window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
            window.setGravity(Gravity.CENTER)
        }
        dialogRef = dialog
    }

    private fun summaryOf(option: PrivacyCleanOption): String = when (option) {
        PrivacyCleanOption.CACHE -> "网页缓存与 WebView 内核缓存；不删除下载中的临时分片"
        PrivacyCleanOption.HISTORY -> "全部浏览历史"
        PrivacyCleanOption.COOKIES -> "所有网站退出登录"
        PrivacyCleanOption.WEB_STORAGE -> "网页 localStorage / IndexedDB 与表单记录"
        PrivacyCleanOption.TABS -> "下次启动不再恢复已保存的标签"
        PrivacyCleanOption.PLAYBACK -> "视频续播断点（倍速等偏好保留）"
        PrivacyCleanOption.SNIFF -> "最近嗅探到的媒体地址与标题"
    }

    private fun divider(context: Context, vertical: Boolean = false): View =
        View(context).apply {
            layoutParams = if (vertical) {
                LinearLayout.LayoutParams(1, ViewGroup.LayoutParams.MATCH_PARENT)
            } else {
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
            }
            setBackgroundColor(ContextCompat.getColor(context, R.color.settings_divider))
        }

    private fun dialogButton(context: Context, label: String, colorRes: Int, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(ContextCompat.getColor(context, colorRes))
            gravity = Gravity.CENTER
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            setOnClickListener { onClick() }
        }
}
