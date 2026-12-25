package cn.olfact.app.ui.browser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.app.nav.Nav
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.accentTextColor
import cn.olfact.core.uikit.accentColor
import cn.olfact.web.browser.NetworkLogEntry
import cn.olfact.web.browser.WebRequestLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 网络日志（原版主菜单第 8 格，parity matrix C11）。
 *
 * 数据来自 `web` 模块的 [WebRequestLog]：`BrowserClient.shouldInterceptRequest` 采样
 * 最近 300 条请求（方法/URL/类型/状态/拦截处理耗时，被拦截的请求也会留痕）。
 * 打开本页时若「网页日志」开关没开，先提示怎么开——否则用户看到空白不知道是没开还是没请求。
 *
 * 为什么自己画行而不是 RecyclerView：最多 300 行、只在打开时渲染一次，
 * 手写行省掉一个 Adapter 文件，也避免和列表页的通用 adapter 抢所有权。
 */
class NetworkLogActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(cn.olfact.app.ui.common.FontScale.wrap(newBase))
    }

    private lateinit var listView: LinearLayout
    private lateinit var summary: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        cn.olfact.app.ui.theme.ThemePalette.apply(this)
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(this@NetworkLogActivity, R.color.page_bg))
        }
        root.addView(buildHeader())
        summary = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(this@NetworkLogActivity, R.color.text_secondary))
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        root.addView(summary)
        listView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, dp(10), dp(20))
        }
        root.addView(
            ScrollView(this).apply { addView(listView) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        setContentView(root)
        render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val entries = WebRequestLog.snapshot()
        val enabled = AppSettings.get(K.WEB_LOG)
        summary.text = when {
            !enabled -> "「网页日志」未开启：去 设置 → 更多设置 → 网页日志 打开（关闭时零开销，不采样）"
            entries.isEmpty() -> "还没有请求记录：刷新一个网页后再回来看"
            else -> "共 ${entries.size} 条（最多保留 ${WebRequestLog.buffer().capacity} 条）· 最新的在最上面"
        }
        summary.setOnClickListener {
            if (!enabled) Nav.toggleOverlay(cn.olfact.app.ui.settings.SettingsFragment())
        }

        listView.removeAllViews()
        if (entries.isEmpty()) return
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        // 倒序：排查时最关心「刚刚发生了什么」。
        entries.asReversed().forEach { entry ->
            listView.addView(buildRow(entry, time))
        }
    }

    private fun buildRow(entry: NetworkLogEntry, time: SimpleDateFormat): View {
        val ctx = this
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = cn.olfact.core.uikit.roundedBg(
                ContextCompat.getColor(ctx, R.color.card),
                dpF(10f).toFloat()
            )
            isFocusable = true
            setOnClickListener { copyEntry(entry) }
            setOnLongClickListener {
                copyDetail(entry)
                true
            }
        }
        val title = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        title.addView(tag(entry.method.uppercase(), if (entry.method.equals("GET", true)) ContextCompat.getColor(ctx, R.color.text_secondary) else ctx.accentColor()))
        title.addView(tag(entry.kind.label, ContextCompat.getColor(ctx, R.color.text_secondary)))
        if (entry.blocked) title.addView(tag("已拦截", ContextCompat.getColor(ctx, R.color.danger)))
        title.addView(TextView(ctx).apply {
            text = "${entry.host}${entry.path}"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            setPadding(dp(6), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(title)
        card.addView(TextView(ctx).apply {
            val status = entry.statusLabel
            text = buildString {
                append(time.format(Date(entry.atMillis)))
                if (status.isNotBlank()) append(" · ").append(status)
                append(" · ").append(entry.elapsedMs).append("ms")
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_hint))
            setPadding(0, dp(3), 0, 0)
        })
        return card.also {
            it.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
    }

    private fun tag(text: String, color: Int): TextView = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        setTextColor(color)
        gravity = Gravity.CENTER
        setPadding(dp(5), dp(1), dp(5), dp(1))
        background = cn.olfact.core.uikit.roundedBg(
            ContextCompat.getColor(this@NetworkLogActivity, R.color.soft),
            dpF(4f).toFloat()
        )
    }

    private fun copyEntry(entry: NetworkLogEntry) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("url", entry.url))
        Nav.toast("已复制请求地址")
    }

    /** 长按复制完整一行（含状态/拦截处理耗时），排查时直接贴给日志或 issue。 */
    private fun copyDetail(entry: NetworkLogEntry) {
        val text = buildString {
            append(entry.method).append(' ').append(entry.url).append('\n')
            append("类型：").append(entry.kind.label)
            append(" · 状态：").append(entry.statusLabel.ifBlank { "未知" })
            append(" · 拦截处理：").append(entry.elapsedMs).append("ms")
            if (entry.blocked) append(" · 已被广告拦截")
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("network_entry", text))
        Nav.toast("已复制这条请求")
    }

    private fun buildHeader(): ViewGroup {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setBackgroundColor(ContextCompat.getColor(this@NetworkLogActivity, R.color.card))
        }
        bar.addView(action("关闭") { finish() })
        bar.addView(TextView(this).apply {
            text = "网络日志"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(ContextCompat.getColor(this@NetworkLogActivity, R.color.text_primary))
            setPadding(dp(8), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(action("复制") { copyAll() })
        bar.addView(action("清空") {
            WebRequestLog.clear()
            render()
            Nav.toast("已清空网络日志")
        })
        return bar
    }

    private fun copyAll() {
        val entries = WebRequestLog.snapshot()
        if (entries.isEmpty()) {
            Nav.toast("没有可复制的记录")
            return
        }
        val text = entries.joinToString("\n") { entry ->
            buildString {
                append(entry.method).append(' ').append(entry.url)
                val status = entry.statusLabel
                if (status.isNotBlank()) append(" [").append(status).append(']')
                append(" (").append(entry.elapsedMs).append("ms)")
            }
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("network_log", text))
        Nav.toast("已复制 ${entries.size} 条请求")
    }

    private fun action(label: String, action: () -> Unit): TextView = TextView(this).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(this@NetworkLogActivity.accentTextColor())
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(8), dp(10), dp(8))
        isFocusable = true
        background = ContextCompat.getDrawable(this@NetworkLogActivity, cn.olfact.core.R.drawable.uikit_ripple_row)
        setOnClickListener { action() }
    }

    private fun dp(value: Int): Int = dpF(value.toFloat())

    companion object {
        fun newIntent(context: Context): Intent =
            Intent(context, NetworkLogActivity::class.java)
    }
}
