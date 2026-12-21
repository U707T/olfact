package cn.olfact.app.ui.ai

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import cn.olfact.app.R
import cn.olfact.app.data.AppLog
import cn.olfact.app.nav.Nav
import cn.olfact.core.uikit.Sheet
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.accentTextColor

/**
 * AI 结果的流式面板：标题 + 状态行 + 可滚动的正文，结束时可复制。
 *
 * 用 [Sheet] 而不是新 Fragment：AI 结果是一次性的，不参与回栈；
 * 正文要能选中复制，所以用可滚动 + `textIsSelectable`。
 */
class AiSheet(private val activity: Activity, title: String) {

    private val sheet = Sheet(activity).title(title)

    private val statusView = TextView(activity).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(ContextCompat.getColor(activity, R.color.text_secondary))
        setPadding(activity.dpF(20f), 0, activity.dpF(20f), activity.dpF(8f))
        text = "准备中…"
    }

    private val bodyView = TextView(activity).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
        setTextIsSelectable(true)
        setLineSpacing(0f, 1.35f)
        setPadding(activity.dpF(20f), activity.dpF(4f), activity.dpF(20f), activity.dpF(16f))
        typeface = Typeface.DEFAULT
    }

    private val scroll = ScrollView(activity).apply {
        addView(bodyView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, activity.dpF(320f)
        )
    }

    private val cancelView = TextView(activity).apply {
        text = "取消任务"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(ContextCompat.getColor(activity, R.color.text_secondary))
        gravity = android.view.Gravity.CENTER
        setPadding(activity.dpF(16f), activity.dpF(14f), activity.dpF(16f), activity.dpF(18f))
        setOnClickListener {
            when {
                !finished -> {
                    request.cancel()
                    finish("已取消")
                }
                retryAction != null -> retry()
                else -> dismiss()
            }
        }
    }

    private val copyView = TextView(activity).apply {
        text = "复制结果"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(activity.accentTextColor())
        gravity = android.view.Gravity.CENTER
        setPadding(activity.dpF(16f), activity.dpF(14f), activity.dpF(16f), activity.dpF(18f))
        setOnClickListener {
            val text = bodyView.text?.toString().orEmpty()
            if (text.isBlank()) {
                Nav.toast("还没有结果")
            } else {
                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("ai", text))
                Nav.toast("已复制")
            }
        }
    }

    private val footer = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(cancelView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(copyView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    private val request = AiRequestHandle()
    private var finished = false
    private var dismissed = false

    /** 失败时的「重试」动作：复用同一次请求的参数，不清空已保存的输入。 */
    private var retryAction: (() -> Unit)? = null

    private val text = StringBuilder()
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var flushPending = false

    /**
     * 流式增量可能几十毫秒就来一段；每段都 setText 会整块重新排版。
     * 80ms 合并一次，既跟得上又不会把主线程压满。
     */
    private val flush = object : Runnable {
        override fun run() {
            flushPending = false
            if (dismissed) return
            bodyView.text = text.toString()
            scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    init {
        current?.dismiss()
        current = this
        sheet.setOnDismissListener {
            dismissed = true
            request.cancel()
            handler.removeCallbacks(flush)
            if (current === this) current = null
        }
        sheet.add(statusView)
        sheet.add(scroll)
        sheet.add(footer)
    }

    fun show() {
        if (activity.isFinishing) {
            dismiss()
            return
        }
        runCatching { sheet.show() }.onFailure {
            AppLog.w("ai", "面板打不开：${it.message}")
            dismiss()
        }
    }

    fun attach(job: kotlinx.coroutines.Job) {
        request.attach(job)
    }

    fun isActive(): Boolean = !dismissed && request.isActive

    fun setStatus(text: CharSequence) {
        if (isActive()) statusView.text = text
    }

    fun append(delta: String) {
        if (!isActive()) return
        text.append(delta)
        if (!flushPending) {
            flushPending = true
            handler.postDelayed(flush, 80L)
        }
    }

    /**
     * 结束一次请求。[retry] 非空时把左侧按钮变成「重试」，
     * 点击后清空正文/状态并重新执行保存的动作（复用同一次请求参数）。
     */
    fun finish(status: String, retry: (() -> Unit)? = null) {
        if (dismissed) return
        request.complete()
        finished = true
        retryAction = retry
        cancelView.text = if (retry != null) "重试" else "关闭"
        cancelView.isEnabled = true
        handler.removeCallbacks(flush)
        if (flushPending || bodyView.text.isNullOrEmpty()) flush.run()
        statusView.text = status
    }

    /** 重试：正文和状态清空后重新绑定一个新 Job；不清用户已确认过的请求参数。 */
    private fun retry() {
        val action = retryAction ?: return
        retryAction = null
        handler.removeCallbacks(flush)
        flushPending = false
        text.setLength(0)
        bodyView.text = ""
        finished = false
        request.reset()
        cancelView.text = "取消任务"
        statusView.text = "重试中…"
        action()
    }

    fun dismiss() {
        handler.removeCallbacks(flush)
        dismissed = true
        request.cancel()
        runCatching { sheet.dismiss() }
        if (current === this) current = null
    }

    companion object {
        /** 同一时间只保留一个 AI 结果面板。 */
        private var current: AiSheet? = null

        /** Activity 销毁时收起，避免静态引用持有已销毁的 Activity。 */
        fun dismissCurrent() {
            current?.dismiss()
            current = null
        }
    }
}
