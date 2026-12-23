package cn.olfact.app.ui.browser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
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
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import cn.olfact.app.R
import cn.olfact.app.data.ActiveSurface
import cn.olfact.app.nav.Nav
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.accentTextColor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 查看源码（原版 `activity_html_source`，parity matrix C12）。
 *
 * 数据来源两条：
 * - [newIntent] 在浏览器暂停前用当前渲染器取 `outerHTML`（**动态后的** DOM，
 *   比重新 HTTP GET 更接近用户看到的页面，也绕开登录态/反爬）；
 * - 渲染器不可用（例如从外部调用、页面已关闭）时回落到按 URL 重新请求一次 HTML，
 *   失败就明确提示，不显示空白页。
 *
 * 用等宽字体 + 可选中 + 「复制全部 / 浏览器打开」两个动作，对齐原版源码页的能力边界。
 */
class SourceViewActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(cn.olfact.app.ui.common.FontScale.wrap(newBase))
    }

    private lateinit var content: TextView
    /** 失败态：以前把错误塞进 `<!-- -->` 和真源码混在一起，用户分不清是内容还是出错。 */
    private lateinit var scroll: ScrollView
    private lateinit var statusPanel: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var statusAction: TextView
    private lateinit var searchBar: cn.olfact.core.uikit.SheetSearchBar
    /** 未高亮的源码原文：查找时在它上面打高亮，清空查询就还原。 */
    private var rawSource: String = ""
    private var pageUrl: String = ""
    private var pageTitle: String? = null
    private var loaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        cn.olfact.app.ui.theme.ThemePalette.apply(this)
        super.onCreate(savedInstanceState)
        pageUrl = intent?.getStringExtra(EXTRA_URL).orEmpty()
        pageTitle = intent?.getStringExtra(EXTRA_TITLE)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(this@SourceViewActivity, R.color.page_bg))
        }

        root.addView(buildHeader())
        searchBar = cn.olfact.core.uikit.SheetSearchBar(this).apply {
            hint = "在源码里查找"
            setCornerRadiusDp(8)
            onQueryChanged = { query -> applyQuery(query) }
        }
        root.addView(
            searchBar,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(36)).apply {
                setMargins(dp(10), dp(6), dp(10), dp(2))
            }
        )
        statusPanel = buildStatusPanel()
        content = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(this@SourceViewActivity, R.color.text_primary))
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setLineSpacing(0f, 1.1f)
            setPadding(dp(14), dp(12), dp(14), dp(28))
            text = "正在获取源码…"
        }
        scroll = ScrollView(this).apply { addView(content) }
        root.addView(
            statusPanel,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        root.addView(
            scroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        setContentView(root)
        load()
    }

    /** 失败/空态：一句中文说明 + 「重试」；源码区隐藏，避免把错误当成内容读。 */
    private fun buildStatusPanel(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(28), dp(24), dp(28), dp(24))
        visibility = View.GONE
        statusText = TextView(this@SourceViewActivity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(ContextCompat.getColor(this@SourceViewActivity, R.color.text_secondary))
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.3f)
        }
        addView(statusText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        statusAction = TextView(this@SourceViewActivity).apply {
            text = "重试"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(this@SourceViewActivity.accentTextColor())
            gravity = Gravity.CENTER
            minimumHeight = dp(44)
            minimumWidth = dp(88)
            isFocusable = true
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = ContextCompat.getDrawable(
                this@SourceViewActivity,
                cn.olfact.core.R.drawable.uikit_ripple_row
            )
            setOnClickListener { load() }
        }
        addView(statusAction, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(14) })
    }

    private fun buildHeader(): ViewGroup {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setBackgroundColor(ContextCompat.getColor(this@SourceViewActivity, R.color.card))
        }
        bar.addView(action("关闭") { finish() })
        bar.addView(TextView(this).apply {
            text = pageTitle?.takeIf { it.isNotBlank() } ?: "查看源码"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(ContextCompat.getColor(this@SourceViewActivity, R.color.text_primary))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(8), 0, dp(8), 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // 动作文案缩短，给标题留出可读宽度（大字号下三个 4 字按钮会把标题压成省略号）。
        bar.addView(action("复制") { copySource() })
        bar.addView(action("外部打开") {
            if (pageUrl.isNotBlank()) {
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(pageUrl)))
            }
        })
        return bar
    }

    private fun action(label: String, action: () -> Unit): TextView = TextView(this).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(this@SourceViewActivity.accentTextColor())
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(8), dp(10), dp(8))
        isFocusable = true
        background = ContextCompat.getDrawable(this@SourceViewActivity, cn.olfact.core.R.drawable.uikit_ripple_row)
        setOnClickListener { action() }
    }

    private fun load() {
        showLoading()
        val state = ViewModelProvider(this)[SourceState::class.java]
        val token = intent?.getStringExtra(EXTRA_CAPTURE)
        if (state.capture == null && token != null && pending?.first == token) {
            state.capture = pending?.second
            pending = null
        }
        val capture = state.capture
        if (capture == null) {
            // 没有活着的渲染器：只能按 URL 重新请求，注明口径差异，别让用户以为这就是页面 DOM。
            loadFromNetwork()
            return
        }
        lifecycleScope.launch {
            val raw = withTimeoutOrNull(4_000) { capture.await() }.orEmpty()
            if (isFinishing || isDestroyed) return@launch
            val html = runCatching {
                org.json.JSONTokener(raw).nextValue() as? String
            }.getOrNull().orEmpty()
            if (html.isBlank()) {
                state.capture = null
                loadFromNetwork()
            } else {
                show("<!-- 动态 DOM（document.documentElement.outerHTML） -->\n$html")
            }
        }
    }

    private fun loadFromNetwork() {
        if (pageUrl.isBlank()) {
            showFailure("没有可重新请求的页面地址")
            return
        }
        showLoading("正在重新请求页面源码…")
        Thread {
            val result = runCatching {
                val connection = java.net.URL(pageUrl).openConnection() as java.net.HttpURLConnection
                connection.connectTimeout = 12_000
                connection.readTimeout = 12_000
                connection.instanceFollowRedirects = true
                connection.setRequestProperty(
                    "User-Agent",
                    BrowserDownloadMetadata.defaultUserAgent(this)
                        ?: "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/124.0.0.0 Safari/537.36"
                )
                BrowserDownloadMetadata.cookieFor(pageUrl)?.let { connection.setRequestProperty("Cookie", it) }
                try {
                    if (connection.responseCode !in 200..299) {
                        throw IllegalStateException("HTTP ${connection.responseCode}")
                    } else {
                        connection.inputStream.bufferedReader().use { reader ->
                            buildString {
                                val buffer = CharArray(16 * 1024)
                                var total = 0
                                while (true) {
                                    val read = reader.read(buffer)
                                    if (read <= 0) break
                                    total += read
                                    if (total > MAX_CHARS) {
                                        append("<!-- 源码超过 ${MAX_CHARS / 1024}K 字符，已截断 -->\n")
                                        break
                                    }
                                    append(buffer, 0, read)
                                }
                            }
                        }
                    }
                } finally {
                    connection.disconnect()
                }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess { text ->
                    // 原始 HTML 可能只有几行：给它补一层，提示这是「重新请求」的口径。
                    show("<!-- 静态源码（按 URL 重新请求，与页面动态 DOM 可能有差异） -->\n$text")
                }.onFailure { error -> showFailure(friendlyError(error)) }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun show(text: String) {
        loaded = true
        rawSource = text
        statusPanel.visibility = View.GONE
        scroll.visibility = View.VISIBLE
        val query = searchBar.input.text?.toString().orEmpty()
        if (query.isBlank()) content.text = text else applyQuery(query)
    }

    /**
     * 页内查找：命中处高亮 + 滚到第一处。
     *
     * 源码上限 2MB，以前只能靠滚或复制出去找；输入即搜，清空还原原文。
     */
    private fun applyQuery(query: String) {
        val source = rawSource
        if (source.isEmpty()) return
        if (query.isBlank()) {
            content.text = source
            return
        }
        val spannable = android.text.SpannableString(source)
        var from = source.indexOf(query, 0, ignoreCase = true)
        var first = -1
        while (from >= 0) {
            if (first < 0) first = from
            spannable.setSpan(
                android.text.style.BackgroundColorSpan(0x66FFC107),
                from,
                from + query.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            from = source.indexOf(query, from + query.length.coerceAtLeast(1), ignoreCase = true)
        }
        content.text = spannable
        if (first < 0) return
        content.post {
            val layout = content.layout ?: return@post
            val line = layout.getLineForOffset(first.coerceIn(0, source.length))
            scroll.scrollTo(0, (layout.getLineTop(line) - dp(16)).coerceAtLeast(0))
        }
    }

    private fun showLoading(message: String = "正在获取源码…") {
        loaded = false
        statusPanel.visibility = View.GONE
        scroll.visibility = View.VISIBLE
        content.text = message
    }

    /** 失败态：不复用 HTTP 原文，也不把错误写进 HTML 注释里。 */
    private fun showFailure(message: String) {
        loaded = false
        content.text = ""
        scroll.visibility = View.GONE
        statusPanel.visibility = View.VISIBLE
        statusText.text = message
    }

    private fun friendlyError(error: Throwable): String {
        val message = error.message.orEmpty()
        return when {
            message.startsWith("HTTP 404") || message.startsWith("HTTP 410") ->
                "服务器返回 $message，页面可能已被删除"
            message.startsWith("HTTP 403") ->
                "服务器拒绝访问（403），可能需要登录或换网络"
            message.startsWith("HTTP ") -> "服务器返回 $message，暂时取不到源码"
            message.contains("UnknownHost", ignoreCase = true) ->
                "找不到这个网址，检查是否输错"
            message.contains("timeout", ignoreCase = true) ||
                message.contains("timed out", ignoreCase = true) ->
                "连接超时，检查网络后重试"
            message.contains("SSL", ignoreCase = true) ||
                message.contains("certificate", ignoreCase = true) ->
                "这个网站的证书有问题，已停止加载"
            else -> "获取源码失败：${message.ifBlank { error.javaClass.simpleName }}"
        }
    }

    private fun copySource() {
        if (!loaded) {
            Nav.toast("源码还没取到")
            return
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("source", content.text))
        Nav.toast("源码已复制")
    }

    private fun dp(value: Int): Int = dpF(value.toFloat())

    // 配置变更保留正在读取的结果，不写入 Bundle。进程重建则回落到静态请求。
    class SourceState : ViewModel() {
        internal var capture: CompletableDeferred<String>? = null
    }

    companion object {
        private const val EXTRA_URL = "source_url"
        private const val EXTRA_TITLE = "source_title"
        private const val EXTRA_CAPTURE = "source_capture"
        // 主线程单槽交接；不持有 WebView 或 Activity，未启动的请求也只短暂保留。
        private var pending: Pair<String, CompletableDeferred<String>>? = null
        private const val MAX_CHARS = 2 * 1024 * 1024

        fun newIntent(context: Context, url: String, title: String?): Intent =
            Intent(context, SourceViewActivity::class.java).apply {
                putExtra(EXTRA_URL, url.takeIf { it.length <= 64 * 1024 })
                putExtra(EXTRA_TITLE, title?.take(512))
                val surface = ActiveSurface.current ?: return@apply
                if (url.isBlank() || surface.url() != url) return@apply
                val token = java.util.UUID.randomUUID().toString()
                val result = CompletableDeferred<String>()
                pending = token to result
                putExtra(EXTRA_CAPTURE, token)
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    if (pending?.first == token) pending = null
                }, 15_000)
                surface.evaluateJavascript(SOURCE_JS) { result.complete(it) }
            }

        const val SOURCE_JS =
            "(function(){try{var s=document.documentElement?document.documentElement.outerHTML:'';" +
                "return s.length>$MAX_CHARS?s.slice(0,$MAX_CHARS)+'\\n<!-- 源码过长，已截断 -->':s;}" +
                "catch(e){return '';}})()"
    }
}
