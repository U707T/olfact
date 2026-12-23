package android.webkit

import android.content.Context
import android.graphics.Bitmap
import android.util.AttributeSet
import android.view.MotionEvent
import java.io.InputStream

open class WebSettings {
    var javaScriptEnabled = false; var domStorageEnabled = false; var databaseEnabled = false
    var loadWithOverviewMode = false; var useWideViewPort = false; var builtInZoomControls = false
    var displayZoomControls = false; var javaScriptCanOpenWindowsAutomatically = false
    var mediaPlaybackRequiresUserGesture = false; var mixedContentMode = 0; var cacheMode = 0
    var blockNetworkImage = false; var textZoom = 100; var userAgentString = "stub-agent"
    var saveFormData = false
    fun setSupportMultipleWindows(enabled: Boolean) {}
    fun setSupportZoom(enabled: Boolean) {}
    companion object {
        const val MIXED_CONTENT_COMPATIBILITY_MODE = 2; const val LOAD_DEFAULT = -1
        fun getDefaultUserAgent(context: Context) = "stub-agent"
    }
}

open class WebView(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) : android.view.View() {
    private val owner = Thread.currentThread()
    private val ctx = context
    private var currentUrl: String? = null
    private val config = WebSettings()
    /** 与真机一致：View.getContext()。 */
    val context: Context get() = ctx
    var webViewClient: WebViewClient? = null
    var webChromeClient: WebChromeClient? = null
    open val url: String? get() { check(Thread.currentThread() == owner) { "WebView called on wrong thread" }; return currentUrl }
    open val settings: WebSettings get() { check(Thread.currentThread() == owner); return config }
    open val title: String? get() { check(Thread.currentThread() == owner); return "page title" }
    val favicon: Bitmap? = null
    var hitTestResult: HitTestResult? = null
    var isVerticalScrollBarEnabled = false; var isHorizontalScrollBarEnabled = false; var isLongClickable = false
    var isFocusable = false; var isFocusableInTouchMode = false
    val evaluatedScripts = ArrayList<String>()
    var windowFocus = true
    var viewAttached = true
    var viewShown = true
    var isTextEditor = false
    open fun loadUrl(url: String) { currentUrl = url }
    open fun loadUrl(url: String, additionalHttpHeaders: MutableMap<String, String>) { currentUrl = url }
    open fun onTouchEvent(event: MotionEvent) = false
    open fun destroy() {}
    /** 真机 WebView.reload() 不是 final：BrowserView 覆写它来先应用站点配置（P1-1）。 */
    open fun reload() {}; fun stopLoading() {}; fun removeAllViews() {}; fun setBackgroundColor(color: Int) {}
    fun setOnLongClickListener(listener: (WebView) -> Boolean) {}
    fun setDownloadListener(listener: (String, String?, String?, String?, Long) -> Unit) {}
    fun evaluateJavascript(script: String, callback: ((String?) -> Unit)?) { evaluatedScripts += script }
    fun requestFocusFromTouch(): Boolean = true
    fun hasFocus(): Boolean = false
    fun hasWindowFocus(): Boolean = windowFocus
    fun isAttachedToWindow(): Boolean = viewAttached
    fun isShown(): Boolean = viewShown
    fun onCheckIsTextEditor(): Boolean = isTextEditor
    fun setInitialScale(scaleInPercent: Int) {}
    fun addJavascriptInterface(obj: Any?, name: String) {}
    fun removeJavascriptInterface(name: String) {}
    /** 与真机一致：WebView 继承 View，`getResources()` 在 Kotlin 里就是 `resources`。 */
    val resources: android.content.res.Resources get() = ctx.resources
    /** target=_blank 的两段式开窗要用它把临时 WebView 交给 transport。 */
    inner class WebViewTransport {
        var webView: WebView? = null
    }
    class HitTestResult(val type: Int, val extra: String?) {
        companion object {
            const val SRC_ANCHOR_TYPE = 7; const val ANCHOR_TYPE = 1; const val SRC_IMAGE_ANCHOR_TYPE = 8
            const val IMAGE_ANCHOR_TYPE = 6; const val IMAGE_TYPE = 5; const val EDIT_TEXT_TYPE = 9
        }
    }
}

interface WebResourceRequest {
    val url: android.net.Uri?
    val isForMainFrame: Boolean
    val method: String get() = "GET"
    val requestHeaders: Map<String, String>?
    val isRedirect: Boolean get() = false
}
annotation class JavascriptInterface
class WebResourceError(val errorCode: Int, val description: CharSequence?)
class WebResourceResponse(val mimeType: String?, val encoding: String?, val data: InputStream?) {
    var statusCode = 200
    var responseHeaders: Map<String, String>? = null
    fun setStatusCodeAndReasonPhrase(code: Int, reason: String) { statusCode = code }
}
class RenderProcessGoneDetail
open class WebViewClient {
    open fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? = null
    open fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = false
    open fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {}
    open fun onPageFinished(view: WebView, url: String) {}
    open fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {}
    open fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = false
    open fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail?) = false
    open fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {}
    open fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {}
    open fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: android.net.http.SslError) {}
}
/** 真机上是 `android.webkit.SslErrorHandler`：proceed 继续，cancel 中止。 */
class SslErrorHandler {
    var proceeded = false
        private set
    var canceled = false
        private set
    fun proceed() { proceeded = true }
    fun cancel() { canceled = true }
}
open class WebChromeClient {
    open class FileChooserParams
    /** Real SDK declares this as an interface; mirror it so stubs cannot hide that shape. */
    interface CustomViewCallback { fun onCustomViewHidden() }
    open fun onProgressChanged(view: WebView, newProgress: Int) {}
    open fun onReceivedTitle(view: WebView, title: String?) {}
    open fun onReceivedIcon(view: WebView, icon: Bitmap?) {}
    open fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message) = false
    open fun onShowFileChooser(
        webView: WebView,
        filePathCallback: ValueCallback<Array<android.net.Uri>>,
        fileChooserParams: FileChooserParams,
    ) = false
    open fun onShowCustomView(view: android.view.View?, callback: CustomViewCallback) {}
    open fun onShowCustomView(view: android.view.View?, requestedOrientation: Int, callback: CustomViewCallback) {
        onShowCustomView(view, callback)
    }
    open fun onHideCustomView() {}
    open fun onGeolocationPermissionsShowPrompt(
        origin: String?,
        callback: GeolocationPermissions.Callback,
    ) {}
    open fun onPermissionRequest(request: PermissionRequest?) {}
}

/**
 * 页面采集权限请求（真机上是 `android.webkit.PermissionRequest`，Android SDK 里它是
 * abstract class 而不是 interface）。这里同样做成 abstract class，测试里用 `: PermissionRequest()`。
 */
abstract class PermissionRequest {
    abstract fun getOrigin(): android.net.Uri?
    abstract fun getResources(): Array<String>
    abstract fun grant(resources: Array<String>)
    abstract fun deny()

    companion object {
        const val RESOURCE_VIDEO_CAPTURE = "android.webkit.resource.VIDEO_CAPTURE"
        const val RESOURCE_AUDIO_CAPTURE = "android.webkit.resource.AUDIO_CAPTURE"
        const val RESOURCE_MIDI_SYSEX = "android.webkit.resource.MIDI_SYSEX"
        const val RESOURCE_PROTECTED_MEDIA_ID = "android.webkit.resource.PROTECTED_MEDIA_ID"
    }
}

/** 定位授权回调（真机上是 `android.webkit.GeolocationPermissions.Callback`）。 */
object GeolocationPermissions {
    interface Callback {
        fun invoke(origin: String?, allow: Boolean, retain: Boolean)
    }
}
interface ValueCallback<T> { fun onReceiveValue(value: T?) }
class CookieManager private constructor() {
    fun setAcceptThirdPartyCookies(view: WebView, enabled: Boolean) {}
    fun removeAllCookies(callback: ((Boolean) -> Unit)?) { callback?.invoke(true) }
    fun flush() {}; fun getCookie(url: String): String? = null; fun setCookie(url: String, cookie: String) {}
    companion object { private val instance = CookieManager(); fun getInstance() = instance }
}
