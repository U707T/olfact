package cn.olfact.app.ui.browser

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.WebView
import cn.olfact.app.data.ActiveSurface
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.HistoryStore
import cn.olfact.app.data.InjectionBus
import cn.olfact.app.data.K
import cn.olfact.app.data.ModuleBackends
import cn.olfact.app.data.UaSettings
import cn.olfact.core.api.BrowserSurface
import cn.olfact.core.api.BrowserSurfaceHost
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.script.GmJsInterface
import cn.olfact.core.script.RunAt
import cn.olfact.core.script.ScriptSourceImpl
import cn.olfact.web.browser.BrowserChromeClient
import cn.olfact.web.browser.BrowserClient
import cn.olfact.web.browser.BrowserConfig
import cn.olfact.web.browser.BrowserEvents
import cn.olfact.web.browser.BrowserView
import cn.olfact.web.browser.DownloadNames
import cn.olfact.web.browser.UaManager
import cn.olfact.web.browser.UaMode
import cn.olfact.web.doh.SessionSticky
import java.util.UUID

/**
 * 从 Context 解析可用的 Activity。
 *
 * Fragment 的 `requireContext()` 通常就是 Activity 本身，也可能是包着 Activity 的
 * ContextWrapper；Application / ContextImpl 解析不到，返回 null。WebView 必须用这里解析出的
 * Activity 创建，否则 AutofillManager 关联不到 Activity（系统密码管理器不弹/填充无效）。
 */
internal fun hostActivityOf(context: Context): android.app.Activity? {
    var current: Context? = context
    var depth = 0
    while (current is android.content.ContextWrapper && depth++ < 16) {
        if (current is android.app.Activity) return current
        current = current.baseContext
    }
    return current as? android.app.Activity
}

/**
 * B2 渲染器接到 [BrowserSurface] 上的适配器：一个实例 = 一个标签页。
 *
 * 与 [DefaultBrowserSurface] 的区别：这里的 WebView 是 B2 的 `BrowserView`，
 * 走拦截 → 嗅探 → DoH 粘性 → 脚本注入的完整链路；兜底类只在 web 模块缺失时使用。
 *
 * **可复用**：`createView` 只建一次 WebView，[view] 把同一个 View 交回给新容器；
 * Fragment 的 View 重建时通过 [attachHost] 换掉宿主回调（旧 host 引用的是已销毁的 View）。
 * 这样「进设置再返回」不会重新加载网页。
 */
class WebBrowserSurface(context: Context) : BrowserSurface {

    /** 进程级/Application 用途（配置仓库、权限检查、历史落盘等）；不用于创建 WebView。 */
    private val appContext: Context = context.applicationContext

    /**
     * 创建 WebView 的宿主 Context（Activity）。
     *
     * 工厂由 [cn.olfact.app.data.BackendInstall] 用 Application Context 构造，而 WebView 挂在
     * Application Context 上时没有 Activity/窗口关联：AutofillManager 关联不到 Activity，系统
     * 密码管理器不弹建议，点击填充也无效。界面层在 [createView] 前通过 [withHostContext] 注入
     * Fragment 的 Activity Context；缓存复用/已创建的 WebView 保留原 Activity Context。
     */
    @Volatile
    private var hostContext: Context = context

    private val main = Handler(Looper.getMainLooper())
    private var web: BrowserView? = null
    private var chrome: BrowserChromeClient? = null
    private var customViewHost: BrowserSurfaceHost? = null
    private var recoveryContainer: android.view.ViewGroup? = null
    /** 最近一次主线程回调/loadUrl 记录的地址；后台线程经 [url] 读取。 */
    @Volatile
    private var lastUrl: String? = null
    /**
     * 最近一次主文档标题（主线程回调里更新）。
     *
     * 供 [title] 从任意线程读取：WebView.getTitle()/getUrl() 只能在创建它的主线程调用，
     * 后台线程调用会抛异常（真机日志 WebViewMethodCalledOnWrongThreadViolation）。
     */
    @Volatile
    private var lastTitle: String? = null
    private var detectSink: ((String) -> Unit)? = null
    private var mediaSniffer: cn.olfact.core.api.MediaSniffer? = null
    /**
     * 响应侧嗅探探测（一个标签页一个；销毁/进程回收时关闭，取消排队中的探测）。
     *
     * [cn.olfact.web.browser.ResponseProbe.close] 之后不可再恢复（线程池已 shutdown），
     * 所以渲染进程回收后必须换一个新实例：以前是 `val`，[onRenderProcessGone] close 后
     * [recoverView] 重建 WebView 仍把已关闭的实例交给客户端，响应头嗅探从此永久失效。
     */
    private var snifferProbe = cn.olfact.web.browser.ResponseProbe()
    private val sticky = ModuleBackends.sessionSticky
    /** 站点级配置（A 组设置页与这里共用同一个实例，见 SiteConfigStore.get）。 */
    private val siteStore = cn.olfact.web.browser.SiteConfigStore.get(appContext)

    /** Pending picker callback is independent of the Activity's temporary host detach. */
    private var pendingFileChooserCancellation: (() -> Unit)? = null

    private fun cancelPendingFileChooser() {
        val cancel = pendingFileChooserCancellation
        pendingFileChooserCancellation = null
        cancel?.invoke()
    }

    /** 当前宿主；View 重建后由 [attachHost] 替换。 */
    private var host: BrowserSurfaceHost? = null

    /**
     * 边缘手势返回转交宿主的回调（由 [BrowserFragment] 绑定到 [BrowserFragment.handleBack]）。
     *
     * 手势返回不能直接 `goBack()`：宿主还要处理「返回不重载」的站点级/全局开关。
     * 未设置时退回原来的 goBack，保证独立使用该渲染器的场景仍可后退。
     */
    var onBackRequested: (() -> Unit)? = null

    private var tabId: String = UUID.randomUUID().toString()
    private var sessionTabId: Long = -1L
    private var incognito: Boolean = false
    /** 每个 BrowserView 固定一份，不写进页面全局；只交给 script-audit 的包装代码作闭包常量。 */
    private var gmCapability: String = UUID.randomUUID().toString()
    private var gmAttachedView: BrowserView? = null
    private val gmEmitter = GmEmitRouter<BrowserView>(
        current = { web },
        evaluate = { target, js -> runCatching { target.evaluateJavascript(js, null) } },
        post = { delivery -> main.post(delivery) }
    )

    /**
     * 界面层注入 Activity Context。必须在首次 [createView] 之前调用才生效；已创建的 WebView
     * 保留它创建时的 Activity Context，不在这里重建（缓存页面状态不能丢）。
     */
    override fun withHostContext(context: Context): BrowserSurface {
        // WebView 的 Context 创建后不可更换；已经建过 WebView 的渲染器（缓存复用）保持原宿主。
        if (web != null) return this
        // 只接受能解析到 Activity 的 Context：Application Context 没有窗口/Activity 关联，
        // 正是本 bug 的来源，传进来也不能覆盖已有的 Activity。
        hostActivityOf(context)?.let { hostContext = it }
        return this
    }

    /** 当前用于创建 WebView 的宿主 Context（测试/诊断用）。 */
    internal fun hostContextForTest(): Context = hostContext

    override fun createView(host: BrowserSurfaceHost): View {
        this.host = host
        // 同一个实例只建一次：第二次调用直接交回原 View。
        web?.let { return it }

        // 渲染进程回收后旧探测已 close（不可恢复），每次建新 WebView 都换一个可用实例。
        snifferProbe = cn.olfact.web.browser.ResponseProbe()
        tabId = UUID.randomUUID().toString()
        gmCapability = UUID.randomUUID().toString()
        gmAttachedView = null
        val tab = BrowserSession.current()
        sessionTabId = tab?.id ?: -1L
        incognito = tab?.incognito == true
        mediaSniffer = tab?.let { OlfactServices.snifferFactory?.invoke(it.id) }

        // WebView 必须挂在 Activity 上：AutofillManager 才能把网页表单关联到 Activity。
        val viewContext = hostContext
        val view = BrowserView(viewContext).apply {
            uaManager = UaManager(
                mobileUa = UaManager.systemMobileUa(viewContext),
                // 按站点 UA：A 组的「网站配置」写 SiteConfigStore，这里读同一份缓存。
                siteConfigs = { host -> host?.let { siteStore.configFor(it) } }
            )
            siteStore.ensureLoaded()
            siteConfigProvider = { host -> host?.let { siteStore.configFor(it) } }
            // 返回手势（原版外观手势里的「返回手势」）：只在确实能后退时消费触摸。
            onEdgeSwipeBack = {
                if (AppSettings.get(K.SWIPE_BACK) && web?.canGoBack() == true) {
                    chrome?.hideCustomView()
                    val back = onBackRequested
                    if (back != null) back() else web?.goBack()
                    true
                } else {
                    false
                }
            }
            applyConfig(configSnapshot())
            // 全资源嗅探：页面钩子（XHR/fetch/DOM/performance/MSE）上报经 JavaBridge 到达
            // SnifferSink.report，与网络请求、响应探测的结果在 SnifferFeed 合并去重。
            val sinkForPage = mediaSniffer as? cn.olfact.app.data.SnifferSink
            onPageResources = { resources -> sinkForPage?.report(resources) }
        }
        // 无痕只表示「不写历史 / URL 不落盘」：Cookie 与普通标签共用进程级 CookieManager。
        // 不再做容器交换——Android WebView 没有独立 Cookie profile 的 API，旧的
        // 「全局清空 Cookie + 按主框架 host 回填」会永久丢掉 PATH 限定 / 第三方 / SSO Cookie，
        // 让普通会话静默掉登录（审计 P0-1）。
        scriptSource()?.let { ensureGmBridge(view, it) }

        lateinit var client: BrowserClient
        val events = object : BrowserEvents {
            override fun onPageVisited(url: String, title: String) {
                if (!incognito) HistoryStore.record(appContext, title, url)
            }

            override fun onTitleChanged(tabId: String, title: String) {
                lastTitle = title
                client.updatePageTitle(title)
                this@WebBrowserSurface.host?.onTitle(title)
            }

            override fun onProgress(tabId: String, progress: Int) = this@WebBrowserSurface.host?.onProgress(progress) ?: Unit
        }

        cn.olfact.app.data.DohAdapter.installSiteDohOverride { hostName ->
            siteStore.configFor(hostName).dohEnabled
        }
        client = BrowserClient(
            tabId = tabId,
            configProvider = { configSnapshot() },
            // 每个子资源请求只读一个开关：不能为 sniff.enabled 去构造整份 BrowserConfig。
            snifferEnabled = { AppSettings.get(K.SNIFF_ENABLED) },
            incognito = incognito,
            sniffer = mediaSniffer,
            // 响应侧补全：真实 Content-Type / Content-Disposition / 大小（异步、有界、不阻塞请求）。
            responseProbe = snifferProbe,
            // 站点级开关（广告拦截 / 强制新窗口）：按 URL 归一 host 后读同一份缓存。
            siteConfigProvider = { url -> siteConfigFor(url) },
            logging = { AppSettings.get(K.WEB_LOG) },
            // 「强制新窗口打开」：链接改开新标签，原页面不动。
            onOpenNewWindow = { url -> openInNewTab(url) },
            adblock = object : cn.olfact.core.api.AdBlockHook {
                override fun shouldBlock(url: String, pageHost: String): Boolean =
                    OlfactServices.adBlock?.shouldBlock(url, pageHost) == true
                override fun shouldBlock(url: String, pageHost: String, type: String): Boolean =
                    OlfactServices.adBlock?.shouldBlock(url, pageHost, type) == true
                override fun cosmeticCss(pageHost: String): String =
                    if (AppSettings.get(K.AD_COSMETIC)) OlfactServices.adBlock?.cosmeticCss(pageHost).orEmpty() else ""
                override fun recordBlocked() { OlfactServices.adBlock?.recordBlocked() }
            },
            sticky = sticky,
            // 站点配置里的 DoH 覆盖优先于全局分流规则（原版「网站配置」里的本站加密 DNS）。
            dohPredicate = { hostName ->
                siteStore.configFor(hostName).dohEnabled ?: ModuleBackends.shouldUseDoh(hostName)
            },
            events = events,
            // Linux.do 原生加速只放行当前握手 DER 精确等于本进程原生叶子的证书。
            onSslError = { hostName, observedDer ->
                (OlfactServices.doh as? cn.olfact.app.data.DohAdapter)
                    ?.trustLinuxDoCertificate(hostName, observedDer) == true
            },
            onPageStarted = { url ->
                chrome?.hideCustomView()
                val previous = lastUrl
                lastUrl = url
                lastTitle = null
                val activeHost = this@WebBrowserSurface.host
                if (activeHost != null) activeHost.onPageStarted(url) else syncBackgroundUrl(previous, url)
                injectScripts(view, url)
            },
            onPageFinished = { url ->
                val previous = lastUrl
                lastUrl = url
                view.title?.takeIf { it.isNotBlank() }?.let { lastTitle = it }
                val activeHost = this@WebBrowserSurface.host
                if (activeHost != null) activeHost.onPageFinished(url) else syncBackgroundUrl(previous, url)
                injectLateScripts(view, url)
            },
            onUrlUpdated = { url ->
                val previous = lastUrl
                lastUrl = url
                val activeHost = this@WebBrowserSurface.host
                if (activeHost != null) activeHost.onUrl(url) else syncBackgroundUrl(previous, url)
            },
            onExternalScheme = { url ->
                // 站点级「允许唤起应用」覆盖全局 `ui.allow_open_app`：判断的是**发起跳转的页面**
                // 所在站点（不是 intent 目标地址），与「网站配置」的语义一致。
                val allowOpenApp = siteConfigFor(lastUrl).openApp ?: AppSettings.get(K.ALLOW_OPEN_APP)
                this@WebBrowserSurface.host != null &&
                    cn.olfact.app.data.openExternal(appContext, url, allowOpenApp)
            },
            onBeforeNavigate = { url -> injectScripts(view, url) },
            onError = { code, description, url -> this@WebBrowserSurface.host?.onError(code, description, url) ?: Unit },
            onRenderProcessGone = { dead ->
                // 渲染进程被系统杀掉：拆掉这个 WebView，提示用户重新加载，别让整个应用跟着崩
                releaseGmBinding(dead)
                sticky.closeTab(tabId)
                mediaSniffer?.close()
                mediaSniffer = null
                snifferProbe.close()
                (dead as? BrowserView)?.releaseSnifferBridge()
                (dead as? BrowserView)?.onPageResources = null
                chrome?.hideCustomView()
                chrome = null
                cancelPendingFileChooser()
                recoveryContainer = dead.parent as? android.view.ViewGroup
                recoveryContainer?.removeView(dead)
                detectSink?.let { InjectionBus.detach(it) }
                detectSink = null
                web = null
                this@WebBrowserSurface.host?.onProgress(100)
                this@WebBrowserSurface.host?.onError(-1, "页面进程已停止，请重试", lastUrl.orEmpty())
            }
        )
        view.webViewClient = client
        val chromeClient = BrowserChromeClient(
            tabId,
            events,
            onChooseFiles = { _, params, callback ->
                val activeHost = this@WebBrowserSurface.host
                if (activeHost == null) {
                    callback.onReceiveValue(null)
                } else {
                    var completed = false
                    var ownCancellation: (() -> Unit)? = null
                    fun complete(uris: List<android.net.Uri>?) {
                        if (completed) return
                        completed = true
                        if (pendingFileChooserCancellation === ownCancellation) {
                            pendingFileChooserCancellation = null
                        }
                        callback.onReceiveValue(uris?.toTypedArray())
                    }
                    val cancelRequest: () -> Unit = {
                        if (!completed) {
                            activeHost.onCancelFileChooser()
                            complete(null)
                        }
                    }
                    ownCancellation = cancelRequest
                    pendingFileChooserCancellation = cancelRequest
                    activeHost.onChooseFiles(
                        mimeTypes = params.acceptTypes.orEmpty().filter { it.isNotBlank() },
                        allowMultiple = params.mode == android.webkit.WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
                    ) { uris -> complete(uris) }
                }
                true
            },
            onShowCustomView = { customView, onExit ->
                val activeHost = this@WebBrowserSurface.host
                // 只有宿主真正接住（当前可见标签）才记住归属；被拒绝时不要留下悬挂的 owner。
                if (activeHost != null && activeHost.onShowCustomView(customView, onExit)) {
                    customViewHost = activeHost
                    true
                } else {
                    false
                }
            },
            onHideCustomView = {
                val owner = customViewHost
                customViewHost = null
                owner?.onHideCustomView()
            },
            // 页面 target=_blank / window.open：开新标签（原版行为），不丢新窗口。
            onNewWindowUrl = { url -> openInNewTab(url) },
            // 站点级「强制新窗口打开」：该站开启时允许无手势 window.open 也开新标签
            // （广告站默认不放行，避免一次进站刷出一串标签）。
            allowPopupWithoutGesture = { siteConfigFor(lastUrl).forceNewWindow == true },
            // 「允许网页获取位置」：站点级覆盖全局；参数 origin 决定读哪个站点的配置。
            // 关闭时明确拒绝，避免页面的定位请求一直悬着。
            allowLocation = { origin ->
                siteConfigFor(origin).allowLocation ?: configSnapshot().allowLocation
            },
            // 开关只是用户意愿；WebView 真正取坐标还需要宿主 App 的系统定位权限。
            hasLocationPermission = {
                android.content.pm.PackageManager.PERMISSION_GRANTED ==
                    androidx.core.content.ContextCompat.checkSelfPermission(
                        appContext,
                        android.Manifest.permission.ACCESS_FINE_LOCATION
                    ) ||
                    android.content.pm.PackageManager.PERMISSION_GRANTED ==
                    androidx.core.content.ContextCompat.checkSelfPermission(
                        appContext,
                        android.Manifest.permission.ACCESS_COARSE_LOCATION
                    )
            },
            // WebRTC 默认关闭：采集请求由原生层再次拒绝（页面内接口由 WebRtcGuard 移除）。
            webrtcEnabled = { configSnapshot().webrtcEnabled },
            hasCapturePermission = { resource ->
                val permission = when (resource) {
                    android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE -> android.Manifest.permission.CAMERA
                    android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE -> android.Manifest.permission.RECORD_AUDIO
                    else -> null
                }
                permission != null && android.content.pm.PackageManager.PERMISSION_GRANTED ==
                    androidx.core.content.ContextCompat.checkSelfPermission(appContext, permission)
            }
        )
        chrome = chromeClient
        view.webChromeClient = chromeClient

        view.onLongPress = { target, x, y ->
            this@WebBrowserSurface.host?.onLongPressAt(target.url ?: target.imageUrl, view.title, x, y)
        }
        view.onSelectionChanged = { text, left, top, right, bottom ->
            this@WebBrowserSurface.host?.onSelectionChanged(text, left, top, right, bottom)
        }
        view.onDownload = { request ->
            // 普通网页下载要使用触发 URL 的 WebView Cookie，登录态资源不能因缺少 Cookie 失败。
            // 长按菜单走同一个 helper，两个入口口径保持一致。
            val headers = BrowserDownloadMetadata.headersFor(request.url)
            val userAgent = request.userAgent
                ?: BrowserDownloadMetadata.defaultUserAgent(appContext)
            // Content-Disposition 里的文件名比 URL 末段靠谱得多（尤其是 /download?id=1 这种）。
            val suggestedName = DownloadNames.fromContentDisposition(request.contentDisposition)
            val pageUrl = request.pageUrl.orEmpty()
            val enqueue: (String?) -> Unit = { fileName ->
                OlfactServices.downloads?.enqueue(
                    url = request.url,
                    name = fileName,
                    pageUrl = pageUrl,
                    referer = pageUrl,
                    userAgent = userAgent,
                    mimeType = request.mimeType,
                    headers = headers
                )
            }
            // 原版 03「温馨提示」：网页触发的下载先确认（文件名可改），取消则不入队。
            // 确认弹窗需要 Activity 上下文；当前可见页面就是 Activity 的宿主，取不到时
            // 退回旧行为直接入队，避免把用户的下载请求静默丢掉。
            // 站点级「网页下载确认」覆盖全局 `dl.no_confirm`：true 强制确认、false 该站免确认。
            val siteConfirm = siteConfigFor(request.pageUrl ?: lastUrl).webConfirmDownload
            val activity = (cn.olfact.app.nav.Nav.current() as? androidx.fragment.app.Fragment)?.activity
            if (activity != null && !activity.isFinishing) {
                cn.olfact.app.ui.download.WebDownloadConfirm.show(
                    context = activity,
                    url = request.url,
                    suggestedName = suggestedName,
                    sizeBytes = request.contentLength,
                    forceConfirm = siteConfirm
                ) { fileName -> enqueue(fileName) }
            } else {
                // 拿不到 Activity 时（后台标签等）没有可用的确认宿主：无论站点要确认与否都直接入队，
                // 与旧行为一致（审计 P2-17 记录的边界，不在本次站点配置范围内）。
                enqueue(suggestedName)
            }
        }

        val sink: (String) -> Unit = { js -> view.evaluateJavascript(js, null) }
        detectSink = sink
        InjectionBus.attach(sink)

        web = view
        ActiveSurface.attach(this)
        return view
    }

    override fun view(): View? = web

    override fun attachHost(host: BrowserSurfaceHost?) {
        val previousHost = this.host
        // 切后台 / 系统文件选择器只是把宿主摘成 null，回来时再挂上同一个宿主：这条路径必须
        // 保住正在播放的网页全屏。只有真正换成另一个宿主（别的标签 / 页面）时才先收掉。
        if (shouldEndCustomViewOnHostChange(previousHost, host)) chrome?.hideCustomView()
        if (host != null && previousHost != null && previousHost !== host) {
            cancelPendingFileChooser()
        }
        this.host = host
        if (host == null) {
            web?.onPause()
            // 界面已经销毁：断开桥与「当前渲染器」，别让缓存中的 WebView 继续被当作前台页面。
            detectSink?.let { InjectionBus.detach(it) }
            ActiveSurface.clear(this)
            return
        }
        web?.onResume()
        // 重新回到前台：GM 桥与 AI 抓正文都要指向这一份渲染器。
        detectSink?.let { InjectionBus.attach(it) }
        ActiveSurface.attach(this)
    }

    private fun injectScripts(view: WebView, url: String) {
        val target = view as? BrowserView ?: return
        if (!userScriptsAllowedFor(url)) {
            // 站点级「禁用网页插件」：连 GM_* 原生桥一起摘掉，页面拿不到任何 GM 能力；
            // 隐私脚本（WebRTC 关闭 / DNT）与用户脚本开关无关，仍按空列表注册。
            if (siteConfigFor(url).userscriptEnabled == false && gmAttachedView === target) {
                releaseGmBinding(target)
            }
            target.applyDocumentStartScripts(emptyList())
            return
        }
        val source = scriptSource()
        if (source != null) ensureGmBridge(target, source)
        val scripts = if (source != null) {
            val list = source.documentStartScriptsFor(url, gmCapability).toMutableList()
            // 先锁住原生桥与回包入口，再注入用户脚本：页面脚本没有机会替换它们。
            source.gmBootstrapFor(url)?.let { list.add(0, it) }
            list
        } else emptyList()
        // 隐私脚本（WebRTC 关闭 / DNT）由 BrowserView.applyDocumentStartScripts 先行注册，
        // 即使脚本总开关关闭也生效。全资源嗅探的页面钩子也随同一批 document-start 注册。
        target.applyDocumentStartScripts(scripts)
    }

    /** document-end 阶段：`addDocumentStartJavaScript` 只覆盖文档开始，其余阶段要显式注入。 */
    private fun injectLateScripts(view: WebView, url: String) {
        if (!userScriptsAllowedFor(url)) return
        val target = view as? BrowserView ?: return
        val source = OlfactServices.scripts as? ScriptSourceImpl ?: return
        ensureGmBridge(target, source)
        runCatching {
            source.scriptsFor(url, RunAt.DOCUMENT_END, gmCapability).forEach { view.evaluateJavascript(it.js, null) }
            source.scriptsFor(url, RunAt.DOCUMENT_IDLE, gmCapability).forEach { view.evaluateJavascript(it.js, null) }
        }
    }

    private fun scriptSource(): ScriptSourceImpl? = OlfactServices.scripts as? ScriptSourceImpl

    /** 站点配置：空/非法地址得到「跟随全局」的空配置（[SiteConfigStore.configFor] 内部归一 host）。 */
    private fun siteConfigFor(url: String?): cn.olfact.web.browser.SiteConfig =
        siteStore.configFor(url.orEmpty())

    /**
     * 用户脚本是否允许在 [url] 执行：全局「启用 UserScript」与站点级开关取**交集**——
     * 站点只能关，不能绕过全局总开关（全局关闭时一律不注入）。
     */
    private fun userScriptsAllowedFor(url: String?): Boolean =
        cn.olfact.web.browser.SiteConfig.shouldInjectUserScripts(
            site = siteConfigFor(url),
            globalEnabled = AppSettings.get(K.SCRIPT_ENABLED)
        )

    /** 后台导航没有 host 可写 `tab.url`；只追赶仍停在旧地址上的标签，不覆盖别处刚设的新目标。 */
    private fun syncBackgroundUrl(previousReportedUrl: String?, url: String) {
        if (url.isBlank()) return
        val tab = BrowserSession.tabs.firstOrNull { it.id == sessionTabId } ?: return
        tab.url = backgroundTabUrlAfterVisit(tab.url, previousReportedUrl, url)
    }

    /**
     * 把固定名原生对象挂到这一个 WebView。回调绑定当前 view，不经过全局 InjectionBus：
     * 旧文档/已销毁/已失去渲染进程的 WebView 收不到其他页面请求的 GM 异步结果。
     * GM 开关或脚本总开关暂时关闭时也可先挂好；开关后开只需下次注入即可生效，不依赖重建。
     */
    private fun ensureGmBridge(view: BrowserView, source: ScriptSourceImpl) {
        if (gmAttachedView === view) return
        if (web != null && web !== view) return
        val capability = gmCapability
        view.addJavascriptInterface(
            GmJsInterface(
                bridge = source.bridge,
                emit = gmEmitter.emitterFor(view),
                capability = capability,
                // 每次调用都绑定当前 WebView 的所有者；多标签/后台标签不会串到后附着的页面。
                openTab = { url -> openInNewTab(url) },
            ),
            GM_BRIDGE_NAME
        )
        gmAttachedView = view
    }

    /** 渲染进程回收/销毁时使旧接口的 capability 立即失效，并丢弃该 WebView 的迟到异步回包。 */
    private fun releaseGmBinding(view: WebView?) {
        if (view != null) runCatching { view.removeJavascriptInterface(GM_BRIDGE_NAME) }
        if (gmAttachedView === view) gmAttachedView = null
        gmCapability = UUID.randomUUID().toString()
    }

    private fun configSnapshot(): BrowserConfig {
        val night = when (AppSettings.get(K.NIGHT_WEB)) {
            "on" -> true
            "off" -> false
            else -> (appContext.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        }
        // 全局 UA 预设（Via 式「UA 切换」）：旧安装没有预设键时由 UaSettings 按旧键推导。
        // 旧 uaMode/customUa 与预设保持一致，避免「预设=跟随系统但旧自定义 UA 仍生效」。
        val uaPreset = UaSettings.currentPreset()
        val customUa = AppSettings.get(K.WEB_CUSTOM_UA).trim().ifBlank { null }
        return BrowserConfig(
            uaMode = when (uaPreset) {
                UaManager.PRESET_CUSTOM -> UaMode.CUSTOM
                UaManager.PRESET_WINDOWS, UaManager.PRESET_MAC -> UaMode.DESKTOP
                else -> UaMode.MOBILE
            },
            customUa = if (uaPreset == UaManager.PRESET_CUSTOM) customUa else null,
            uaPreset = uaPreset,
            imagesEnabled = !AppSettings.get(K.NO_IMAGE),
            javaScriptEnabled = AppSettings.get(K.JS_ENABLED),
            nightMode = night,
            textZoom = AppSettings.get(K.TEXT_ZOOM),
            incognito = incognito,
            blockThirdPartyCookies = AppSettings.get(K.PRIVACY_BLOCK_THIRD_PARTY),
            // rc28 行为开关：全部在渲染层生效（设置页只负责写入）。
            pageZoom = AppSettings.get(K.PAGE_ZOOM).coerceIn(25, 400),
            doubleTapZoom = AppSettings.get(K.DOUBLE_TAP_ZOOM),
            allowLocation = AppSettings.get(K.ALLOW_LOCATION),
            forceNewWindow = AppSettings.get(K.FORCE_NEW_WINDOW),
            fullscreenScroll = AppSettings.get(K.FULLSCREEN_SCROLL),
            // WebRTC 默认关闭（对齐 Via「Disable WebRTC」）；DNT 默认开启。
            webrtcEnabled = AppSettings.get(K.PRIVACY_WEBRTC_ENABLED),
            doNotTrack = AppSettings.get(K.PRIVACY_DO_NOT_TRACK),
            // 全资源嗅探（默认开启）：关闭时网络层不嗅探、页面钩子不注入。
            snifferEnabled = AppSettings.get(K.SNIFF_ENABLED)
        )
    }

    /**
     * 页面请求开新标签（`target=_blank` / 强制新窗口）。
     *
     * 后台标签：不抢当前页，否则地址栏/currentId 会错位。地址栏角标在这里刷新一次，
     * 用户点完链接能看到标签数 +1。
     */
    private fun openInNewTab(url: String): Boolean {
        if (url.isBlank()) return false
        // UserScript 的 GM_openInTab 走 JavaBridge 线程：标签会话（mutableList）、底栏 View、
        // SurfaceCache（命中淘汰时会 WebView.destroy()）都只能在主线程动。这里先切主线程，
        // 对 GM 侧仍按「已受理」返回 true（审计 2026-12-22 P1）。
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            main.post { openInNewTab(url) }
            return true
        }
        return runCatching {
            BrowserSession.openDerived(
                sourceTabId = sessionTabId.takeIf { it > 0L },
                url = url,
                selectNew = false
            )
            // 标签数角标 +1：用户点完链接能立刻看到新标签已经开了（不抢当前页）。
            // 宿主 Activity 才拿得到底栏刷新入口；Application Context 永远转不成 MainActivity。
            (hostContext as? cn.olfact.app.MainActivity)?.refreshBottomBar()
            true
        }.getOrDefault(false)
    }

    override fun loadUrl(url: String) {
        chrome?.hideCustomView()
        lastUrl = url
        val view = web ?: recoverView() ?: return
        // 地址栏 / 书签 / 首页搜索都走这里：先注册 document-start 脚本，再加载。
        injectScripts(view, url)
        view.loadUrl(url)
    }

    override fun reload() {
        chrome?.hideCustomView()
        val current = web
        if (current != null) current.reload() else lastUrl?.let(::loadUrl)
    }

    private fun recoverView(): BrowserView? {
        val container = recoveryContainer ?: return null
        val currentHost = host ?: return null
        val view = createView(currentHost)
        recoveryContainer = null
        container.addView(view, 0, android.view.ViewGroup.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.MATCH_PARENT
        ))
        return web
    }

    override fun stopLoading() {
        web?.stopLoading()
    }

    override fun canGoBack(): Boolean = web?.canGoBack() == true

    override fun goBack() {
        chrome?.hideCustomView()
        web?.goBack()
    }

    override fun canGoForward(): Boolean = web?.canGoForward() == true

    override fun goForward() {
        chrome?.hideCustomView()
        web?.goForward()
    }

    override fun clearHistory() {
        web?.clearHistory()
    }

    /**
     * 设置变化后重新读取并应用配置。
     *
     * 之前配置只在 createView 时应用一次：改完「无图 / 夜间 / 字号 / 桌面 UA / JS」
     * 回到浏览器，页面虽然 reload 了，WebView 仍在用旧配置——看起来就是设置没生效。
     */
    override fun refreshConfig() {
        val view = web ?: return
        view.applyConfig(configSnapshot())
        // 嗅探开关变化后同步页面钩子：关闭时移除桥（不再收到页面结果）；开启时
        // injectScripts 会重新注册 document-start 钩子，当前文档由 injectSnifferFallback 补注入。
        // 关闭嗅探时同步取消已排队的响应头探测，避免关闭后仍有迟到探测请求/结果。
        snifferProbe.syncEnabled(AppSettings.get(K.SNIFF_ENABLED))
        cn.olfact.app.ui.player.MediaInfoProbe.syncEnabled(AppSettings.get(K.SNIFF_ENABLED))
        view.applyUserAgent(view.url)
        injectScripts(view, view.url.orEmpty())
        // 当前文档可能早已加载完（总开关在嗅探面板/设置里切换）：显式补注入一次，脚本幂等。
        view.injectSnifferIntoCurrentDocument()
    }

    /**
     * 当前标题。WebView 只能在主线程访问：后台线程（AI 抓正文的协程、脚本菜单）返回主线程
     * 回调缓存的 [lastTitle]，主线程仍以 WebView 实时值为准。
     */
    override fun title(): String? =
        if (Looper.myLooper() == Looper.getMainLooper()) web?.title ?: lastTitle else lastTitle

    /**
     * 当前地址。与 [title] 同口径：后台线程不碰 WebView，返回主线程回调缓存的 [lastUrl]。
     * 之前后台线程直接 web.url → WebViewMethodCalledOnWrongThreadViolation →
     * AI 总结/整页翻译/划词翻译抓正文全部抛错，提示「没有读取到网页正文」。
     */
    override fun url(): String? =
        if (Looper.myLooper() == Looper.getMainLooper()) web?.url ?: lastUrl else lastUrl

    override fun evaluateJavascript(script: String, callback: (String) -> Unit) {
        val run = Runnable {
            val view = web ?: run { callback(""); return@Runnable }
            runCatching { view.evaluateJavascript(script) { value -> callback(value.orEmpty()) } }
                .onFailure { callback("") }
        }
        // 调用方可能来自 GM 桥 / AI 的后台线程；WebView 只接受主线程调用。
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

    override fun exitCustomView(): Boolean = chrome?.hideCustomView() == true

    override fun destroy() {
        chrome?.hideCustomView()
        chrome = null
        cancelPendingFileChooser()
        host = null
        val dyingWeb = web
        releaseGmBinding(dyingWeb)
        sticky.closeTab(tabId)
        mediaSniffer?.close()
        mediaSniffer = null
        snifferProbe.close()
        dyingWeb?.releaseSnifferBridge()
        dyingWeb?.onPageResources = null
        ActiveSurface.clear(this)
        detectSink?.let { InjectionBus.detach(it) }
        detectSink = null
        host = null
        sessionTabId = -1L
        recoveryContainer = null
        lastTitle = null
        dyingWeb?.destroy()
        web = null
        lastUrl = null
        // 销毁后不再持有 Activity 引用（缓存淘汰/关标签/退出时由 SurfaceCache 调用），避免泄漏。
        hostContext = appContext
    }

    private companion object {
        const val GM_BRIDGE_NAME = "__olfactGmBridge"
    }
}
