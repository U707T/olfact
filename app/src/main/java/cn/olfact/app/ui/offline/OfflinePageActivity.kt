package cn.olfact.app.ui.offline

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import cn.olfact.app.R
import cn.olfact.app.data.OfflinePage
import cn.olfact.app.data.OfflinePageStore
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.accentTextColor
import android.widget.Toast

/**
 * 打开一份离线页面快照（原版二级菜单「离线页面」的详情页）。
 *
 * 用 [WebView.loadDataWithBaseURL] 把 `filesDir/offline/<id>.html` 当作页面内容，
 * baseUrl 传保存时的原网址——这样页面里的相对路径（图片 / CSS）仍按原站解析并联网加载。
 * 与保存口径一致：**HTML 快照，不打包资源**，所以断网时只有文字与内联样式。
 *
 * 安全取舍：快照里可能残留 `<script>`，但这里关闭 JS，避免保存下来的页面在本地
 * 再次执行脚本/发起跳转；点页面里的链接交给系统浏览器（原版「离线页面」也只读快照）。
 */
class OfflinePageActivity : AppCompatActivity() {

    private var record: OfflinePage? = null
    private var webView: WebView? = null
    private var header: LinearLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        cn.olfact.app.ui.theme.ThemePalette.apply(this)
        super.onCreate(savedInstanceState)
        val id = intent?.getStringExtra(EXTRA_ID).orEmpty()
        val page = OfflinePageStore.find(this, id)
        val html = OfflinePageStore.read(this, id)
        if (page == null || html.isNullOrBlank()) {
            Toast.makeText(this, "离线页面不存在或文件已损坏", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        record = page
        // targetSdk 35+ 强制 edge-to-edge：自己接管 inset，否则标题栏会被状态栏压住。
        WindowCompat.setDecorFitsSystemWindows(window, false)
        buildUi(page)
        applyWindowInsets()
        webView?.loadDataWithBaseURL(page.url, html, "text/html", "utf-8", page.url)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val web = webView
                if (web != null && web.canGoBack()) {
                    web.goBack()
                } else {
                    isEnabled = false
                    finish()
                }
            }
        })
    }

    // ------------------------------------------------------------------ UI

    private fun buildUi(page: OfflinePage) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(this@OfflinePageActivity, R.color.page_bg))
        }
        val bar = buildHeader(page)
        header = bar
        root.addView(
            bar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        val web = WebView(this).apply {
            setBackgroundColor(ContextCompat.getColor(this@OfflinePageActivity, R.color.card))
            settings.apply {
                // 快照只读：脚本/本地存储一律关闭，远程图片与 CSS 仍按 baseUrl 加载。
                javaScriptEnabled = false
                domStorageEnabled = false
                databaseEnabled = false
                allowFileAccess = false
                allowContentAccess = false
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                useWideViewPort = true
                loadWithOverviewMode = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                textZoom = 100
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest
                ): Boolean {
                    // 快照里的链接不在这个只读查看器里导航：http(s) 交给系统浏览器，其它协议忽略。
                    val uri = request.url
                    if (uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) {
                        runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                    }
                    return true
                }
            }
        }
        webView = web
        root.addView(
            web,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )
        setContentView(root)
    }

    /** 简单标题栏：返回 + 标题 + 分享 / 删除。 */
    private fun buildHeader(page: OfflinePage): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpF(6f), dpF(6f), dpF(6f), dpF(6f))
            setBackgroundColor(ContextCompat.getColor(this@OfflinePageActivity, R.color.card))
        }
        bar.addView(action("返回") { finish() })
        bar.addView(
            TextView(this).apply {
                text = page.title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(ContextCompat.getColor(this@OfflinePageActivity, R.color.text_primary))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dpF(8f), 0, dpF(8f), 0)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        bar.addView(action("分享") { sharePage() })
        bar.addView(action("删除") { confirmDelete() })
        return bar
    }

    private fun action(label: String, action: () -> Unit): TextView = TextView(this).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(this@OfflinePageActivity.accentTextColor())
        gravity = Gravity.CENTER
        setPadding(dpF(10f), dpF(8f), dpF(10f), dpF(8f))
        isClickable = true
        isFocusable = true
        background = ContextCompat.getDrawable(
            this@OfflinePageActivity,
            cn.olfact.core.R.drawable.uikit_ripple_row
        )
        setOnClickListener { action() }
    }

    /** 标题栏让出状态栏/挖孔，WebView 底部让出导航栏（与 ReaderActivity 的 inset 口径一致）。 */
    private fun applyWindowInsets() {
        val root = findViewById<ViewGroup>(android.R.id.content).getChildAt(0) ?: return
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            root.updatePadding(left = bars.left, right = bars.right)
            header?.updatePadding(top = dpF(6f) + bars.top)
            webView?.updatePadding(bottom = bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    // ------------------------------------------------------------------ 动作

    private fun sharePage() {
        val page = record ?: return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, page.title)
            putExtra(Intent.EXTRA_TEXT, "${page.title}\n${page.url}")
        }
        runCatching {
            startActivity(Intent.createChooser(intent, "分享离线页面"))
        }.onFailure { Toast.makeText(this, "没有可用的分享应用", Toast.LENGTH_SHORT).show() }
    }

    private fun confirmDelete() {
        val page = record ?: return
        Dialogs.confirm(
            this,
            "删除离线页面",
            "删除「${page.title}」？保存的 HTML 快照会被删除，无法恢复。",
            danger = true,
            positiveLabel = "删除"
        ) {
            OfflinePageStore.delete(this, page.id)
            Toast.makeText(this, "已删除", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    override fun onDestroy() {
        webView?.let { web ->
            runCatching {
                web.stopLoading()
                (web.parent as? ViewGroup)?.removeView(web)
                web.loadUrl("about:blank")
                web.destroy()
            }
        }
        webView = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_ID = "offline_page_id"

        fun newIntent(context: Context, id: String): Intent =
            Intent(context, OfflinePageActivity::class.java).putExtra(EXTRA_ID, id)
    }
}
