package cn.olfact.web.browser

import android.graphics.Bitmap
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient

/** 进度 / 标题 / 图标 / 新窗口请求。 */
class BrowserChromeClient(
    private val tabId: String,
    private val events: BrowserEvents = BrowserEvents.NONE,
    private val onIcon: (Bitmap?) -> Unit = {},
    val onNewWindow: (() -> Unit)? = null,
    /**
     * 页面要开新窗口（`target=_blank` / `window.open`）时把目标地址交给外层开新标签。
     * null = 不支持，交回 WebView 自己处理（会丢标签页，与原版行为不一致）。
     */
    private val onNewWindowUrl: ((String) -> Unit)? = null,
    /**
     * 没有用户手势的 `window.open`（广告 / 定时脚本弹窗）是否也开新标签。
     *
     * 默认 false：只承接用户手势触发的新窗口，避免「进一个广告站刷出一串标签」。
     * 站点级/全局开关的兜底入口就是这里：外层接上配置后，个别站点可以放开无手势弹窗。
     */
    private val allowPopupWithoutGesture: () -> Boolean = { false },
    /**
     * 「允许网页获取位置」（参数为请求定位的 origin，供站点级覆盖）：关闭时明确拒绝；
     * 开启时还要系统已授予定位权限。
     */
    private val allowLocation: (String?) -> Boolean = { false },
    /** 系统定位权限是否已授予（WebView 定位依赖宿主 App 的权限，不能只靠开关）。 */
    private val hasLocationPermission: () -> Boolean = { true },
    /**
     * 是否允许 WebRTC（默认 false = 关闭，对齐 Via 的「Disable WebRTC」隐私项）。
     * 关闭时页面的一切媒体采集请求都被拒绝；开启时还要宿主已拿到系统采集权限。
     */
    private val webrtcEnabled: () -> Boolean = { false },
    /** 系统是否已授予某类采集权限（参数为 WebView 的 RESOURCE_*_CAPTURE 常量）。 */
    private val hasCapturePermission: (String) -> Boolean = { false },
    private val onChooseFiles: ((WebView, WebChromeClient.FileChooserParams, android.webkit.ValueCallback<Array<android.net.Uri>>) -> Boolean)? = null,
    private val onShowCustomView: ((android.view.View, () -> Unit) -> Boolean)? = null,
    private val onHideCustomView: (() -> Unit)? = null
) : WebChromeClient() {

    private companion object {
        /** 新窗口探针的回收时间：等不到导航回调也不能让临时 WebView 一直挂着。 */
        const val PROBE_TIMEOUT_MS = 1_500L
    }

    private val customViews = CustomViewSession<android.view.View>(
        present = { view, exit -> onShowCustomView?.invoke(view, exit) == true },
        dismiss = { onHideCustomView?.invoke() }
    )

    override fun onShowCustomView(view: android.view.View?, callback: CustomViewCallback) {
        if (view == null) {
            runCatching { callback.onCustomViewHidden() }
            return
        }
        customViews.show(view) { callback.onCustomViewHidden() }
    }

    @Suppress("DEPRECATION")
    override fun onShowCustomView(view: android.view.View?, requestedOrientation: Int, callback: CustomViewCallback) {
        // Keep the user's orientation policy, including for the legacy WebView entrypoint.
        onShowCustomView(view, callback)
    }

    override fun onHideCustomView() { hideCustomView() }

    /** Navigation, host detach, renderer loss and destruction share the same idempotent exit. */
    fun hideCustomView(): Boolean = customViews.hide()

    override fun onProgressChanged(view: WebView, newProgress: Int) {
        events.onProgress(tabId, newProgress)
    }

    override fun onReceivedTitle(view: WebView, title: String?) {
        if (!title.isNullOrBlank()) events.onTitleChanged(tabId, title)
    }

    override fun onReceivedIcon(view: WebView, icon: Bitmap?) {
        onIcon(icon)
    }

    override fun onShowFileChooser(
        webView: WebView,
        filePathCallback: android.webkit.ValueCallback<Array<android.net.Uri>>,
        fileChooserParams: FileChooserParams
    ): Boolean {
        val handler = onChooseFiles
        if (handler == null) {
            filePathCallback.onReceiveValue(null)
            return true
        }
        return runCatching { handler(webView, fileChooserParams, filePathCallback) }
            .getOrElse {
                filePathCallback.onReceiveValue(null)
                true
            }
    }

    /**
     * target=_blank / window.open：交给外层开新标签（返回 false 时 WebView 自己处理，会丢标签）。
     *
     * 过滤分成两层（审计 P1-2）：
     * - 只接受用户手势触发的窗口（[allowPopupWithoutGesture] 可放开），广告脚本的定时
     *   `window.open` 不会占标签；
     * - 只接受 http/https（[NewWindowPolicy]）：`about:blank` 再 document.write 的弹窗、
     *   `javascript:` / `intent:` 等一律丢弃。
     *
     * 无论是否放行，都照常走两段式并 `sendToTarget()`：直接返回 true 却不给 transport
     * 会让内核停在「半创建」的窗口状态；把临时 WebView 交回内核再丢弃是安全的下车方式。
     */
    override fun onCreateWindow(
        view: WebView,
        isDialog: Boolean,
        isUserGesture: Boolean,
        resultMsg: android.os.Message
    ): Boolean {
        val openUrl = onNewWindowUrl
        if (openUrl == null) {
            val legacy = onNewWindow ?: return false
            legacy()
            return false
        }
        // 无手势弹窗且没放开开关：策略上一定拒绝，直接不接这个窗口。
        // 以前要先造一个探针 WebView、等它导航、再丢弃——广告站十几个 window.open 就是
        // 十几次 WebView 初始化，首屏明显掉帧（审计 2026-12-22）。
        if (!isUserGesture && !allowPopupWithoutGesture()) return false
        // 标准两段式：给 WebViewTransport 塞一个临时 WebView，从它的导航回调里拿到真实地址，
        // 再把地址交给外层开新标签。直接返回 true 而不挂 transport 会让新窗口拿不到内核，
        // 页面 JS 里 window.open 之后的回调（window.opener 等）也会断。
        val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
        val probe = runCatching { WebView(view.context) }.getOrNull() ?: return false
        // 用主线程 Handler 而不是 probe.post：探针还没被内核 attach 时 View 的 RunQueue 不会执行，
        // 兜底回收就会失效（发版复核）。
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val consumed = java.util.concurrent.atomic.AtomicBoolean(false)
        probe.webViewClient = object : WebViewClient() {
            fun deliver(url: String?) {
                if (!consumed.compareAndSet(false, true)) return
                // 不在 WebViewClient 回调栈里销毁自身（内核不支持回调中 destroy）。
                main.post { runCatching { probe.destroy() } }
                val target = url?.takeIf { it.isNotBlank() } ?: return
                if (!NewWindowPolicy.shouldOpen(target, isUserGesture, allowPopupWithoutGesture())) return
                runCatching { openUrl(target) }
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                deliver(request.url?.toString())
                return true
            }

            @Deprecated("旧的 WebView 回调签名，低版本内核仍会走这里")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                deliver(url)
                return true
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                deliver(url)
            }
        }
        transport.webView = probe
        resultMsg.sendToTarget()
        // 兜底：弹窗始终没有产生导航回调（about:blank + document.write、被站点脚本取消）时，
        // 到点也要回收临时 WebView，别把「半创建」的窗口和内存一起挂着。
        main.postDelayed({
            if (consumed.compareAndSet(false, true)) runCatching { probe.destroy() }
        }, PROBE_TIMEOUT_MS)
        return true
    }

    /**
     * 网页请求定位：开关关闭时明确拒绝（WebView 默认静默忽略，页面会一直转圈）。
     */
    override fun onGeolocationPermissionsShowPrompt(
        origin: String?,
        callback: android.webkit.GeolocationPermissions.Callback
    ) {
        // 站点级「允许/禁止获取位置」覆盖全局设置；系统定位权限仍必须单独满足，
        // 否则页面拿到授权也取不到坐标（WebView 会一直空转）。
        if (allowLocation(origin) && hasLocationPermission()) {
            callback.invoke(origin, true, false)
        } else {
            callback.invoke(origin, false, false)
        }
    }

    /**
     * 网页请求摄像头/麦克风等媒体采集（WebRTC getUserMedia / getDisplayMedia）：
     * - 「允许 WebRTC」关闭（默认）→ 明确拒绝，页面不会一直挂在等待授权；
     * - 开启 → 只授予系统已授权的采集资源；未授权则拒绝（不静默放行任意站点）。
     *
     * 页面内的 RTCPeerConnection 等接口另由 [WebRtcGuard] 在 document-start 移除；
     * 两层共同保证「默认关闭 WebRTC」不只是一句开关文案。
     */
    override fun onPermissionRequest(request: android.webkit.PermissionRequest?) {
        if (request == null) return
        val granted = runCatching {
            WebRtcGuard.grantedResources(
                webrtcEnabled = webrtcEnabled(),
                requested = request.getResources() ?: emptyArray(),
                hasPermission = hasCapturePermission
            )
        }.getOrDefault(emptyArray())
        runCatching {
            if (granted.isEmpty()) request.deny() else request.grant(granted)
        }
    }
}

/**
 * 新窗口请求的准入策略（纯逻辑，便于单测；真机入口是
 * [BrowserChromeClient.onCreateWindow]）。
 *
 * 1. 默认只接受**用户手势**触发的新窗口：广告站/定时脚本的 `window.open` 不进新标签，
 *    否则一次进站可能刷出一串标签；站点级/全局开关可由 [allowWithoutGesture] 放开。
 * 2. 只接受 http/https：`about:blank`（先开空白再 document.write 的弹窗）、
 *    `javascript:`、`intent:`、`data:`、`blob:` 一律不占标签。
 */
internal object NewWindowPolicy {

    fun shouldOpen(
        url: String?,
        isUserGesture: Boolean,
        allowWithoutGesture: Boolean = false
    ): Boolean {
        if (url.isNullOrBlank()) return false
        if (!isUserGesture && !allowWithoutGesture) return false
        return schemeOf(url) == "http" || schemeOf(url) == "https"
    }

    /**
     * 取 URL scheme。不用 `android.net.Uri`：单测的 mockable android.jar 里它是空实现，
     * 这里只需要 RFC 3986 的 scheme 前缀，直接按字符判定即可（非法/相对地址返回 null）。
     */
    private fun schemeOf(url: String): String? {
        val trimmed = url.trim()
        val colon = trimmed.indexOf(':')
        if (colon <= 0) return null
        val scheme = trimmed.substring(0, colon)
        if (!scheme.first().isLetter()) return null
        if (!scheme.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }) return null
        return scheme.lowercase()
    }
}
