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
import cn.olfact.app.data.UaSettings
import cn.olfact.core.api.BrowserSurface
import cn.olfact.core.api.BrowserSurfaceHost
import cn.olfact.web.browser.SiteConfigStore
import cn.olfact.web.browser.UaManager

/**
 * 兜底渲染器：一个配置好的 WebView。
 *
 * 这不是 web 模块的替代品——UA、DoH 代理、广告拦截、脚本注入、嗅探都在 B2 的渲染器里。
 * 当 `OlfactServices.browserSurface` 为 null 时（B2 尚未合入），用它保证界面可走通、外链能打开。
 */
class DefaultBrowserSurface(context: Context) : BrowserSurface {

    /** 进程级/Application 用途（配置仓库、历史落盘等）；不用于创建 WebView。 */
    private val appContext: Context = context.applicationContext

    /**
     * 创建 WebView 的宿主 Context。兜底渲染器由 BrowserFragment 用 requireContext() 构造，
     * 本身就是 Activity；仍支持 withHostContext 注入（测试/其它宿主）。
     */
    @Volatile
    private var hostContext: Context = context

    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private var recoveryContainer: android.view.ViewGroup? = null
    /** 最近一次主线程回调/loadUrl 记录的地址；后台线程经 [url] 读取。 */
    @Volatile
    private var lastUrl: String? = null
    /** 最近一次主文档标题（主线程回调更新）；后台线程读 [title] 时用。 */
    @Volatile
    private var lastTitle: String? = null
    private var host: BrowserSurfaceHost? = null
    private var incognito = false

    override fun withHostContext(context: Context): BrowserSurface {
        // WebView 的 Context 创建后不可更换；已经建过 WebView 的渲染器（缓存复用）保持原宿主。
        if (web != null) return this
        // 只接受能解析到 Activity 的 Context；Application Context 不能用于创建 WebView。
        hostActivityOf(context)?.let { hostContext = it }
        return this
    }

    /** 当前用于创建 WebView 的宿主 Context（测试/诊断用）。 */
    internal fun hostContextForTest(): Context = hostContext

    @SuppressLint("SetJavaScriptEnabled")
    override fun createView(host: BrowserSurfaceHost): View {
        this.host = host
        web?.let { return it }
        incognito = cn.olfact.app.data.BrowserSession.current()?.incognito == true
        // WebView 必须挂在 Activity 上：AutofillManager 才能把网页表单关联到 Activity。
        val viewContext = hostContext
        val wv = WebView(viewContext)
        // 明确声明本 WebView 参与系统自动填充（部分 OEM ROM 默认值不是 YES）。
        androidx.core.view.ViewCompat.setImportantForAutofill(
            wv,
            View.IMPORTANT_FOR_AUTOFILL_YES
        )
        wv.isFocusable = true
        wv.isFocusableInTouchMode = true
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
            // 全局 UA 预设（含自定义/旧桌面模式回落）；站点级覆盖在导航时按 host 再算。
            userAgentString = UaSettings.effectiveUa(appContext)
        }
        // 站点配置按域名覆盖：站点自定义 UA > 站点 UA 预设 > 全局预设。
        val siteStore = SiteConfigStore.get(appContext)
        siteStore.ensureLoaded()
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
                    lastTitle = null
                    // 同一 WebView 跨域名导航：进入站点前按 host 重新解析 UA。
                    applyUserAgentFor(view, it)
                    this@DefaultBrowserSurface.host?.onPageStarted(it)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                url?.let {
                    lastUrl = it
                    view?.title?.takeIf { it.isNotBlank() }?.let { lastTitle = it }
                    this@DefaultBrowserSurface.host?.onPageFinished(it)
                    if (!incognito) HistoryStore.record(appContext, view?.title.orEmpty(), it)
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
                if (newProgress > 60) {
                    val title = view?.title
                    if (!title.isNullOrBlank()) lastTitle = title
                    this@DefaultBrowserSurface.host?.onTitle(title)
                }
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
        // 站点 UA 必须在本次导航发起前生效：onPageStarted 晚于请求发出，本次请求会带旧 UA。
        // 主渲染器 BrowserView.loadUrl 同样在 loadUrl 前应用；这里让兜底渲染器口径一致。
        applyUserAgentFor(view, url)
        view.loadUrl(url)
    }

    override fun reload() {
        val current = web
        if (current != null) {
            applyUserAgentFor(current, lastUrl)
            current.reload()
        } else {
            lastUrl?.let(::loadUrl)
        }
    }

    override fun stopLoading() {
        web?.stopLoading()
    }

    override fun canGoBack(): Boolean = web?.canGoBack() == true

    override fun goBack() {
        // 后退/前进的目标地址此刻拿不到；保留现有 UA，等目标页 onPageStarted 再按 host 校正。
        // 不能在这里用 lastUrl（当前页）的 UA 去套目标页，会把上一站的 UA 带错。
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
            userAgentString = UaSettings.effectiveUa(appContext)
        }
        applyUserAgentFor(web, lastUrl)
    }

    /**
     * 兜底渲染器的按域名 UA：站点自定义 UA > 站点 UA 预设 > 全局 UA 切换。
     * 与 [cn.olfact.web.browser.BrowserView.applyUserAgent] 的口径一致。
     */
    private fun applyUserAgentFor(view: WebView?, url: String?) {
        val target = view ?: return
        val host = url?.let { runCatching { android.net.Uri.parse(it).host }.getOrNull() }
        val site = host?.takeIf { it.isNotBlank() }?.let { SiteConfigStore.get(appContext).configFor(it) }
        // 优先级 1：站点自定义 UA（无论预设是什么都最优先）。
        val siteCustomUa = site?.customUa?.takeIf { it.isNotBlank() }
        if (siteCustomUa != null) {
            target.settings.userAgentString = siteCustomUa
            return
        }
        val globalPreset = UaSettings.currentPreset()
        // 优先级 2：站点 UA 预设 / 旧「桌面版 UA」三态；优先级 3：全局「UA 切换」预设。
        val preset: String = site?.effectiveUaPreset(globalPreset) ?: globalPreset
        target.settings.userAgentString = UaManager.uaForPreset(
            preset = preset,
            systemMobileUa = UaManager.systemMobileUa(appContext),
            customUa = AppSettings.get(K.WEB_CUSTOM_UA)
        )
    }

    /** 与 [WebBrowserSurface.title] 同口径：后台线程不直接调 WebView。 */
    override fun title(): String? =
        if (Looper.myLooper() == Looper.getMainLooper()) web?.title ?: lastTitle else lastTitle

    /** 与 [WebBrowserSurface.url] 同口径：后台线程返回主线程回调缓存的地址。 */
    override fun url(): String? =
        if (Looper.myLooper() == Looper.getMainLooper()) web?.url ?: lastUrl else lastUrl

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
        lastTitle = null
        lastUrl = null
        web?.apply {
            stopLoading()
            loadUrl("about:blank")
            destroy()
        }
        web = null
        // 销毁后不再持有 Activity 引用，避免缓存淘汰/关标签后泄漏。
        hostContext = appContext
    }

    companion object {
        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    }
}
