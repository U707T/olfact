package cn.olfact.app.ui.browser

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.HistoryStore
import cn.olfact.app.data.K
import cn.olfact.core.api.BrowserSurface
import cn.olfact.core.api.BrowserSurfaceHost

/**
 * 兜底渲染器：一个配置好的 WebView。
 *
 * 这不是 web 模块的替代品——UA、DoH 代理、广告拦截、脚本注入、嗅探都在 B2 的渲染器里。
 * 当 `OlfactServices.browserSurface` 为 null 时（B2 尚未合入），用它保证界面可走通、外链能打开。
 */
class DefaultBrowserSurface(private val context: Context) : BrowserSurface {

    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private var recoveryContainer: android.view.ViewGroup? = null
    private var lastUrl: String? = null
    private var host: BrowserSurfaceHost? = null
    private var incognito = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun createView(host: BrowserSurfaceHost): View {
        this.host = host
        web?.let { return it }
        incognito = cn.olfact.app.data.BrowserSession.current()?.incognito == true
        val wv = WebView(context)
        wv.settings.apply {
            javaScriptEnabled = AppSettings.get(K.JS_ENABLED)
            domStorageEnabled = true
            loadsImagesAutomatically = !AppSettings.get(K.NO_IMAGE)
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            setSupportZoom(true)
            textZoom = AppSettings.get(K.TEXT_ZOOM)
            userAgentString = if (AppSettings.get(K.DESKTOP_MODE)) DESKTOP_UA else MOBILE_UA
        }
        wv.webViewClient = object : WebViewClient() {
            override fun onRenderProcessGone(
                view: android.webkit.WebView,
                detail: android.webkit.RenderProcessGoneDetail?
            ): Boolean {
                recoveryContainer = view.parent as? android.view.ViewGroup
                recoveryContainer?.removeView(view)
                runCatching { view.destroy() }
                web = null
                this@DefaultBrowserSurface.host?.onProgress(100)
                this@DefaultBrowserSurface.host?.onError(-1, "页面进程已停止，请重试", lastUrl.orEmpty())
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                url?.let {
                    lastUrl = it
                    this@DefaultBrowserSurface.host?.onPageStarted(it)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                url?.let {
                    lastUrl = it
                    this@DefaultBrowserSurface.host?.onPageFinished(it)
                    if (!incognito) HistoryStore.record(context, view?.title.orEmpty(), it)
                }
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                url?.takeIf { it.isNotBlank() }?.let {
                    lastUrl = it
                    this@DefaultBrowserSurface.host?.onUrl(it)
                }
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                this@DefaultBrowserSurface.host?.onProgress(newProgress)
                if (newProgress > 60) this@DefaultBrowserSurface.host?.onTitle(view?.title)
            }
        }
        wv.setOnLongClickListener {
            this@DefaultBrowserSurface.host?.onLongPress(wv.hitTestResult.extra, wv.title)
            true
        }
        web = wv
        return wv
    }

    override fun view(): View? = web

    override fun attachHost(host: BrowserSurfaceHost?) {
        this.host = host
        if (host == null) web?.onPause() else web?.onResume()
    }

    override fun loadUrl(url: String) {
        lastUrl = url
        var view = web
        if (view == null) {
            val container = recoveryContainer ?: return
            val currentHost = host ?: return
            view = createView(currentHost) as WebView
            recoveryContainer = null
            container.addView(view, 0, android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            ))
        }
        view.loadUrl(url)
    }

    override fun reload() {
        val current = web
        if (current != null) current.reload() else lastUrl?.let(::loadUrl)
    }

    override fun stopLoading() {
        web?.stopLoading()
    }

    override fun canGoBack(): Boolean = web?.canGoBack() == true

    override fun goBack() {
        web?.goBack()
    }

    override fun canGoForward(): Boolean = web?.canGoForward() == true

    override fun goForward() {
        web?.goForward()
    }

    override fun clearHistory() {
        web?.clearHistory()
    }

    override fun refreshConfig() {
        web?.settings?.apply {
            javaScriptEnabled = AppSettings.get(K.JS_ENABLED)
            loadsImagesAutomatically = !AppSettings.get(K.NO_IMAGE)
            textZoom = AppSettings.get(K.TEXT_ZOOM)
            userAgentString = AppSettings.get(K.WEB_CUSTOM_UA).ifBlank {
                if (AppSettings.get(K.DESKTOP_MODE)) DESKTOP_UA else MOBILE_UA
            }
        }
    }

    override fun title(): String? = web?.title

    override fun url(): String? = web?.url

    override fun evaluateJavascript(script: String, callback: (String) -> Unit) {
        val run = Runnable {
            val view = web ?: run { callback(""); return@Runnable }
            runCatching { view.evaluateJavascript(script) { value -> callback(value.orEmpty()) } }
                .onFailure { callback("") }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) run.run() else main.post(run)
    }

    override fun findAll(text: String) {
        web?.findAllAsync(text)
    }

    override fun findNext(forward: Boolean) {
        web?.findNext(forward)
    }

    override fun clearFind() {
        web?.clearMatches()
    }

    override fun destroy() {
        host = null
        recoveryContainer = null
        web?.apply {
            stopLoading()
            loadUrl("about:blank")
            destroy()
        }
        web = null
    }

    companion object {
        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    }
}
