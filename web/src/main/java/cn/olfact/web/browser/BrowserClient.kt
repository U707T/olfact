package cn.olfact.web.browser

import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.SslErrorHandler
import android.webkit.WebView
import android.webkit.WebViewClient
import cn.olfact.core.api.AdBlockHook
import cn.olfact.core.api.MediaItem
import cn.olfact.core.api.MediaSniffer
import cn.olfact.core.adblock.ResourceType
import cn.olfact.web.doh.SessionSticky
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * 浏览请求链路：拦截 → 嗅探 → 粘性会话打点 → 页面生命周期回调。
 *
 * 三个钩子全部来自 `cn.olfact.core.api`，不 import 任何其他批次的实现。
 */
class BrowserClient(
    private val tabId: String,
    private val configProvider: () -> BrowserConfig,
    /**
     * 全资源嗅探开关（`sniff.enabled`）的轻量读取。
     *
     * `shouldInterceptRequest` 每个子资源请求都要判断一次；旧实现直接调 `configProvider()`
     * 只为读 `BrowserConfig.snifferEnabled`，而渲染器层每调用一次 configProvider 就会读取
     * ~14 个设置并新建一份完整 BrowserConfig。默认值保持旧行为，生产渲染器传单键读取。
     */
    private val snifferEnabled: () -> Boolean = { configProvider().snifferEnabled },
    private val incognito: Boolean = false,
    private val sniffer: MediaSniffer? = null,
    private val adblock: AdBlockHook? = null,
    private val sticky: SessionSticky? = null,
    private val dohPredicate: (String) -> Boolean = { false },
    private val events: BrowserEvents = BrowserEvents.NONE,
    /** 是否采样网络日志（`WEB_LOG` 开关）；关闭时零开销，不建对象也不取时间戳。 */
    private val logging: () -> Boolean = { false },
    /**
     * 「强制新窗口打开」：页面内点链接时改开新标签。
     *
     * 返回 true 表示外层已经接管这次导航（原页面保持不动）。重定向与同地址不放这里，
     * 否则登录回跳、SPA 路由会被拆成新标签。
     */
    private val onOpenNewWindow: ((String) -> Boolean)? = null,
    private val onPageStarted: (String) -> Unit = {},
    private val onPageFinished: (String) -> Unit = {},
    private val onError: (Int, String, String) -> Unit = { _, _, _ -> },
    private val onExternalScheme: (String) -> Boolean = { false },
    /**
     * 主框架即将开始导航（点链接 / JS 跳转）时回调。
     * document-start 脚本必须在文档开始加载**之前**注册，否则只对下一次导航生效。
     */
    private val onBeforeNavigate: (String) -> Unit = {},
    /** 渲染进程被杀（OOM/崩溃）：返回 true 表示我们处理了，避免整个应用被带走。 */
    private val onRenderProcessGone: (WebView) -> Unit = {},
    /**
     * 证书错误时的放行判定：返回 true 才 `proceed()`。
     *
     * 只给 Linux.do 原生加速用：那层在本地终止 TLS，证书由本进程现场生成的 CA 签发。
     * 回调带出「主机 + 实际握手 X.509 DER」，由 [cn.olfact.web.doh.DohManagerImpl]
     * 与本进程原生代理签发的叶子逐字节比对。取不到 DER 时不调用回调并直接取消；
     * CN 永远不能代替证书身份。系统/应用信任库不变。
     */
    private val onSslError: ((String, ByteArray) -> Boolean)? = null,
    /**
     * 主框架实际 URL 变化（重定向落定、history.pushState/replaceState、hash 路由、前进后退）。
     * 与 [onPageFinished] 不同，这条通路也覆盖不会重新加载文档的同页历史更新。
     */
    private val onUrlUpdated: (String) -> Unit = {},
    /** 响应侧补全（真实 MIME/大小/文件名）；null 时只用请求 URL 与页面钩子信息。 */
    private val responseProbe: ResponseProbe? = null,
    /**
     * 站点配置来源（`SiteConfigStore.configFor`）。**统一传当前页面 host**（已在页面切换时
     * 缓存/归一，见 `Page.host`），不再传整条 URL：URL 带 userinfo（`user:pass@host`）或没有
     * 路径/查询时，`SiteConfig.normalizeHost(fullUrl)` 会把 `user:pass@host`、`host?x=1`
     * 当成 host，站点级设置就查不到；传 host 也让每个子资源请求省掉一次 URL 归一化。
     * null 表示没有站点级覆盖。用于三件事：
     * - [shouldInterceptRequest]：该站关闭广告拦截时跳过请求拦截；子资源解析按 host；
     * - `onPageFinished`：该站关闭广告拦截时跳过元素隐藏；
     * - [shouldOpenNewWindow]：该站覆盖全局「强制新窗口打开」。
     */
    private val siteConfigProvider: (String) -> SiteConfig? = { null }
) : WebViewClient() {

    private data class Page(
        val url: String,
        val userAgent: String?,
        val title: String? = null,
        /** 主文档 host：`shouldInterceptRequest` 每个子资源都要用，只在页面切换时算一次。 */
        val host: String = ""
    )

    private val blockedCount = AtomicInteger()
    @Volatile private var page = Page("", null)
    /**
     * 当前主文档是否以网络层错误收场。Chromium 在 onReceivedError 之后仍会回调
     * onPageFinished，不能把失败地址写进历史（下一次 onPageStarted 重新开始计算）。
     */
    @Volatile private var mainFrameFailed = false

    /** WebChromeClient supplies title updates on the WebView owner thread. */
    fun updatePageTitle(title: String) {
        page = page.copy(title = title)
    }

    fun blockedRequestCount(): Int = blockedCount.get()

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val startedAt = System.nanoTime()
        val uri = request.url ?: return null
        val url = uri.toString()
        val host = uri.host.orEmpty()
        val pageSnapshot = page
        // 页面 host 在 onPageStarted 时已缓存（旧实现每个子资源请求都重新 Uri.parse 一次）。
        val pageHost = pageSnapshot.host.ifEmpty { hostOf(pageSnapshot.url) }
        var blocked = false
        var response: WebResourceResponse? = null

        if (host.isNotEmpty()) sticky?.touch(tabId, host)

        // 站点级「关闭广告拦截」：按**页面** host 取配置（广告拦截本来就是按 pageHost 匹配规则），
        // 关闭时该页所有子资源都不进拦截器；嗅探/网络日志不受影响。
        val pageSite = siteConfigFor(pageHost)
        val adBlockAllowed = SiteConfig.shouldApplyAdBlock(pageSite)
        val hook = adblock
        if (hook != null && adBlockAllowed && !request.isForMainFrame) {
            // 带上请求类型：Accept / Sec-Fetch-Dest 是 WebView 给的两个最可靠提示，
            // 否则 `$script/$image/$xmlhttprequest` 等带类型选项的订阅规则永远匹配不上。
            // 还要带上是否主框架：WebView 对 iframe 导航同样可能报 `document`，
            // 若误判成 DOCUMENT，`$subdocument` 漏拦而 `$document` 会误杀子框架。
            val headers = request.requestHeaders.orEmpty()
            val type = ResourceType.fromRequest(
                url,
                accept = headerValue(headers, "Accept"),
                secFetchDest = headerValue(headers, "Sec-Fetch-Dest"),
                isForMainFrame = request.isForMainFrame
            ).optionName
            val shouldBlock = runCatching { hook.shouldBlock(url, pageHost, type) }
                .getOrDefault(false)
            if (shouldBlock) {
                blocked = true
                blockedCount.incrementAndGet()
                runCatching { hook.recordBlocked() }
                response = blockedResponse()
            }
        }

        // 全资源嗅探（对齐 cat-catch：不按扩展名白名单过滤）。被拦截的请求不嗅探：广告请求里
        // 常带 .mp4 尾巴，报给嗅探面板就是脏数据。非 GET 也纳入（POST 的 API 响应同样是资源）。
        val snifferRef = sniffer
        if (!blocked && snifferRef != null && snifferEnabled()) {
            val headers = request.requestHeaders.orEmpty()
            // 分类只做一次：嗅探上报与响应探测共用同一份结论，探测不再按 URL 重算一遍。
            val classified = runCatching {
                ResourceClassifier.classify(
                    ResourceClassifier.Input(
                        url = url,
                        method = request.method ?: "GET",
                        secFetchDest = headerValue(headers, "Sec-Fetch-Dest"),
                        accept = headerValue(headers, "Accept"),
                        contentLength = headerValue(headers, "Content-Length")?.toLongOrNull(),
                        contentDisposition = headerValue(headers, "Content-Disposition")
                    )
                )
            }.getOrNull()
            if (classified != null) {
                runCatching {
                    val extras = LinkedHashMap<String, String>()
                    extras["category"] = classified.category.wire
                    classified.ext?.let { extras["ext"] = it }
                    extras["detectedBy"] = "network"
                    extras["method"] = (request.method ?: "GET").uppercase()
                    if (request.isForMainFrame) extras["mainFrame"] = "1"
                    val item = MediaItem(
                        url = url,
                        type = classified.mediaType,
                        title = if (request.isForMainFrame) pageSnapshot.title else classified.title,
                        pageUrl = if (request.isForMainFrame) url else pageSnapshot.url,
                        pageTitle = if (request.isForMainFrame) null else pageSnapshot.title,
                        mimeType = classified.mime,
                        contentLength = classified.contentLength,
                        headers = MediaTypes.replayHeaders(headers, pageSnapshot.userAgent),
                        extras = extras
                    )
                    snifferRef.onMediaDetected(item)
                }
            }
            // 响应侧补全：请求里看不到响应头，对可能有用的资源做异步、有界的 HEAD/Range 探测
            // （不阻塞本回调；SnifferFeed.add 会按 URL 合并结果）。主文档通常不需要探测。
            // 探测请求复用最初分类的提示（ext/category 与已知 MIME），合并时以真实响应头为准。
            val probe = responseProbe
            if (probe != null && !request.isForMainFrame && classified != null) {
                runCatching {
                    val probeExtras = LinkedHashMap<String, String>()
                    probeExtras["category"] = classified.category.wire
                    classified.ext?.let { probeExtras["ext"] = it }
                    val base = MediaItem(
                        url = url,
                        type = classified.mediaType,
                        pageUrl = pageSnapshot.url,
                        pageTitle = pageSnapshot.title,
                        // 分类结果里已有明确 MIME 时 shouldProbe 会直接判否，不必再探。
                        mimeType = classified.mime,
                        headers = MediaTypes.replayHeaders(headers, pageSnapshot.userAgent),
                        extras = probeExtras
                    )
                    if (ResponseProbe.shouldProbe(base, headers)) {
                        probe.probe(base) { enriched ->
                            runCatching { snifferRef.onMediaDetected(enriched) }
                        }
                    }
                }
            }
        }

        // 网络日志：返回前记一笔，被拦截的请求也留痕（原版日志正是用来抓这类问题的）。
        // shouldInterceptRequest 跑在 WebView 的 IO 线程，WebRequestLog 内部自己加锁。
        if (logging()) {
            runCatching {
                WebRequestLog.record(
                    method = request.method,
                    url = url,
                    headers = request.requestHeaders.orEmpty(),
                    isMainFrame = request.isForMainFrame,
                    // 仅统计本回调内的同步处理时间（拦截/嗅探/记录），不代表网络请求耗时；
                    // 界面把它展示为「拦截处理」。
                    elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L,
                    blocked = blocked,
                    status = if (blocked) 204 else 0
                )
            }
        }
        return response
    }

    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
        // 只处理「发行者不受信」，这是本地代理证书的形态；过期/域名不匹配等一律不放过。
        if (runCatching { error.primaryError }.getOrNull() != SslError.SSL_UNTRUSTED) {
            handler.cancel()
            return
        }
        val host = runCatching { Uri.parse(error.url).host }.getOrNull().orEmpty()
        val certificate = runCatching { error.certificate }.getOrNull()
        val der = runCatching { certificate?.let(::extractSslCertificateDer) }.getOrNull()
        // 平台/隐藏 API 取不到真实握手 DER 时必须 fail-closed，不能退回 CN 或“曾签发过”。
        val allow = host.isNotEmpty() && der != null && onSslError?.invoke(host, der) == true
        if (allow) handler.proceed() else handler.cancel()
    }

    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        mainFrameFailed = false
        // 站点配置（JS / 无图 / UA / 夜间）按新地址重算：点链接、JS 跳转、重定向都不经过
        // BrowserView.loadUrl，只有在这里补应用，跨站导航后的站点规则才会当页生效。
        // 必须排在下面前面隐私/嗅探兜底注入之前：兜底脚本要按这一页真正生效的配置执行。
        runCatching { (view as? BrowserView)?.onMainFrameStarted(url) }
        val host = hostOf(url)
        page = Page(url, view.settings.userAgentString, host = host)
        // WebRTC 关闭 / DNT：document-start 注册不可用时尽早补注入（幂等，不影响已有脚本）。
        runCatching { (view as? BrowserView)?.injectPrivacyFallback() }
        // 全资源嗅探的页面钩子：document-start 不可用时在页面开始时补注入（脚本幂等）。
        runCatching { (view as? BrowserView)?.injectSnifferFallback() }
        if (host.isNotEmpty()) {
            sticky?.onMainFrame(tabId, host, dohPredicate(host))
        }
        onPageStarted(url)
    }

    override fun onPageFinished(view: WebView, url: String) {
        super.onPageFinished(view, url)
        runCatching { (view as? BrowserView)?.injectSnifferFallback() }
        runCatching { (view as? BrowserView)?.injectSelectionWatcher() }
        val host = hostOf(url)
        (view as? BrowserView)?.reapplyPageSettings()
        if (host.isNotEmpty()) {
            // 该站关闭广告拦截时连元素隐藏（cosmetic）也跳过：只跳过请求拦截会把页面
            // 破坏成「广告位空白」而不是原样显示，用户关它的目的就是让站点恢复原状。
            val cosmeticAllowed = SiteConfig.shouldApplyAdBlock(siteConfigFor(host))
            val css = if (cosmeticAllowed) {
                runCatching { adblock?.cosmeticCss(host) }.getOrNull().orEmpty()
            } else {
                ""
            }
            if (css.isNotBlank()) (view as? BrowserView)?.injectCss(css)
        }
        if (!incognito && !mainFrameFailed) {
            val title = runCatching { view.title }.getOrNull().orEmpty()
            runCatching { events.onPageVisited(url, title) }
        }
        onPageFinished(url)
    }

    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
        super.doUpdateVisitedHistory(view, url, isReload)
        if (!url.isNullOrBlank()) onUrlUpdated(url)
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val uri = request.url ?: return false
        val scheme = uri.scheme?.lowercase()
        if ((scheme == "http" || scheme == "https") && request.isForMainFrame) {
            // 「强制新窗口打开」：用户点链接时改开新标签。重定向（isRedirect）与当前地址
            // 都不算「点了新页面」，交回 WebView 自己处理，否则登录回跳会多开一堆标签。
            if (!request.isRedirect && shouldOpenNewWindow(view, uri.toString())) return true
            // 在导航开始前注册 document-start 脚本，避免「点链接进的页面不执行脚本」。
            runCatching { onBeforeNavigate(uri.toString()) }
        }
        return when (scheme) {
            "http", "https", "about", "file", "data", "blob" -> false
            null -> false
            else -> {
                if (request.isForMainFrame) runCatching { onExternalScheme(uri.toString()) }
                true
            }
        }
    }

    override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
        // 不处理的话进程会被直接干掉；这里销毁这个 WebView，让界面自己决定后续（重建/提示）
        runCatching { onRenderProcessGone(view) }
        runCatching { view.destroy() }
        return true
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        super.onReceivedError(view, request, error)
        if (request.isForMainFrame) {
            mainFrameFailed = true
            onError(error.errorCode, error.description?.toString().orEmpty(), request.url?.toString().orEmpty())
        }
    }

    /**
     * HTTP 状态错误不等同于无法渲染网页。保留 WebView 中服务器返回的正文，
     * 让验证码、限流说明和错误页上的恢复链接仍可交互；网络层失败仍走 onReceivedError。
     */
    override fun onReceivedHttpError(
        view: WebView,
        request: WebResourceRequest,
        errorResponse: WebResourceResponse
    ) {
        super.onReceivedHttpError(view, request, errorResponse)
        // Intentionally do not call onError: the response body is still a usable page.
        // 网络日志补真实状态码：4xx/5xx 只有这个回调能拿到（真机上验证过 200 不回调）。
        if (logging()) {
            runCatching {
                WebRequestLog.updateStatus(
                    request.url?.toString().orEmpty(),
                    runCatching { errorResponse.statusCode }.getOrDefault(0)
                )
            }
        }
    }

    private fun shouldOpenNewWindow(view: WebView, url: String): Boolean {
        val handler = onOpenNewWindow ?: return false
        // 站点级「强制新窗口打开」覆盖全局 `ui.force_new_window`；按当前页面 host 取配置，
        // 站点配置说的是「我在这个站点的行为」，不是目标地址所在的站点。
        val pageUrl = page.url.ifEmpty { view.url.orEmpty() }
        val forceNewWindow = siteConfigFor(hostOf(pageUrl))?.forceNewWindow ?: configProvider().forceNewWindow
        if (!forceNewWindow) return false
        if (url == view.url.orEmpty()) return false
        return runCatching { handler(url) }.getOrDefault(false)
    }

    /** 站点配置（失败/无来源时按 null = 跟随全局处理，绝不因站点配置让浏览链路抛错）。 */
    private fun siteConfigFor(url: String?): SiteConfig? {
        if (url.isNullOrBlank()) return null
        return runCatching { siteConfigProvider(url) }.getOrNull()
    }

    private fun blockedResponse(): WebResourceResponse {
        val response = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        runCatching {
            response.setStatusCodeAndReasonPhrase(204, "No Content")
            response.responseHeaders = mapOf(
                "Access-Control-Allow-Origin" to "*",
                "Cache-Control" to "no-store"
            )
        }
        return response
    }

    private fun hostOf(url: String): String =
        runCatching { Uri.parse(url).host }.getOrNull().orEmpty()

    private fun headerValue(headers: Map<String, String>, name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

}

/**
 * 优先走公开的 [android.net.http.SslCertificate.saveState]：返回的 Bundle 在
 * `x509-certificate` 键下保存当前握手的原始 DER，不受 hidden-API 限制。旧运行时若
 * 没有该键，再尝试隐藏的 `getX509Certificate()`；两条路都拿不到时返回 null，
 * 由调用方拒绝，绝不猜造一个证书身份。
 */
internal fun extractSslCertificateDer(certificate: android.net.http.SslCertificate): ByteArray? {
    val savedDer = runCatching {
        android.net.http.SslCertificate.saveState(certificate)
            ?.getByteArray("x509-certificate")
    }.getOrNull()
    if (savedDer != null && savedDer.isNotEmpty()) return savedDer
    val x509 = runCatching {
        val getter = runCatching { certificate.javaClass.getMethod("getX509Certificate") }
            .recoverCatching {
                android.net.http.SslCertificate::class.java.getDeclaredMethod("getX509Certificate")
                    .apply { isAccessible = true }
            }
            .getOrNull()
            ?: return null
        getter.invoke(certificate) as? java.security.cert.X509Certificate
    }.getOrNull() ?: return null
    return runCatching { x509.encoded.takeIf { it.isNotEmpty() } }.getOrNull()
}
