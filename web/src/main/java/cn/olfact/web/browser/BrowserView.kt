package cn.olfact.web.browser

import android.content.Context
import android.graphics.Bitmap
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import cn.olfact.core.api.DocumentStartScript
import org.json.JSONObject

/**
 * 封装好的 WebView：UA / 缩放 / 无图 / 夜间 / 长按 / 下载 / 脚本注入。
 *
 * 刻意不做任何跨模块耦合——嗅探、拦截、脚本都通过 [BrowserClient] 注入的接口回调，
 * 这里只关心“这一块 WebView 该怎么表现”。
 */
class BrowserView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : WebView(context, attrs, defStyleAttr) {

    var config: BrowserConfig = BrowserConfig()
        private set

    var uaManager: UaManager? = null
        set(value) {
            field = value
            applyUserAgent(url)
        }

    /**
     * 页面内资源钩子（全资源嗅探）上报的落点：由浏览器外壳（[cn.olfact.app.data.SnifferSink]）
     * 安装；收到的是已校验的页面资源，回调在 WebView 的 JavaBridge 线程上执行。
     * 为空时钩子仍会注入（无副作用），但结果直接丢弃。
     */
    @Volatile
    var onPageResources: ((List<PageSnifferBridge.PageResource>) -> Unit)? = null

    /** 当前 WebView 注册的资源钩子桥（未启用/已销毁时为 null）。 */
    @Volatile
    private var snifferBridge: PageSnifferBridge? = null
    @Volatile
    private var snifferInterfaceName: String? = null
    @Volatile
    private var snifferCapability: String? = null
    /** 页面钩子脚本是否已随 document-start 注册成功（失败时由 onPageStarted/onPageFinished 兜底注入）。 */
    @Volatile
    private var snifferRegisteredAtStart = false
    private var snifferConfigEnabled = true

    /** 当前页面钩子脚本（含随机接口名与 capability）。 */
    private fun snifferScript(): String? {
        val name = snifferInterfaceName ?: return null
        val cap = snifferCapability ?: return null
        // 同一 WebView 的接口名/capability 不变：缓存构建结果，避免每次导航（onBeforeNavigate +
        // onPageStarted）重复拼 13KB 脚本与 5 次整串 replace。
        return PageSnifferScript.buildCached(name, cap)
    }

    /** 安装/更新资源钩子的 JavascriptInterface（幂等；关闭嗅探时移除）。 */
    private fun syncSnifferBridge(enabled: Boolean) {
        if (!enabled) {
            snifferBridge = null
            // 只清引用不够：接口还留在 WebView 上，页面钩子仍可继续上报（只是落点被换掉）；
            // 移除接口后旧文档里的钩子调用会静默失败，真正停止上报。
            val name = snifferInterfaceName
            if (name != null) runCatching { removeJavascriptInterface(name) }
            snifferRegisteredAtStart = false
            return
        }
        if (snifferBridge != null) return
        val name = snifferInterfaceName ?: PageSnifferScript.interfaceName().also { snifferInterfaceName = it }
        val cap = snifferCapability ?: java.util.UUID.randomUUID().toString().also { snifferCapability = it }
        val bridge = PageSnifferBridge(cap) { list -> onPageResources?.invoke(list) }
        snifferBridge = bridge
        runCatching { addJavascriptInterface(bridge, name) }
    }

    /** 文档开始/结束时兜底注入页面钩子（document-start 不可用或注册失败时；脚本幂等）。 */
    fun injectSnifferFallback() {
        if (!snifferConfigEnabled || snifferRegisteredAtStart) return
        val js = snifferScript() ?: return
        runCatching { evaluateJavascript(js, null) }
    }

    /**
     * 在**当前文档**立即补注入资源钩子（嗅探总开关从关到开时用）。
     *
     * [injectSnifferFallback] 在 document-start 已注册成功时会跳过（那是给新文档的）；
     * 重新开启嗅探时当前文档早已加载完，必须显式补一次。脚本幂等（`__olfactSnifferInstalled`），
     * 同一文档重复注入不会叠加监听；已存在的页面钩子会继续用同名接口上报到新桥。
     */
    fun injectSnifferIntoCurrentDocument() {
        if (!snifferConfigEnabled) return
        val js = snifferScript() ?: return
        runCatching { evaluateJavascript(js, null) }
    }

    /** 释放资源钩子（渲染进程回收/销毁时调用，避免旧桥继续收到迟到上报）。 */
    fun releaseSnifferBridge() {
        val name = snifferInterfaceName
        snifferBridge = null
        snifferRegisteredAtStart = false
        if (name != null) runCatching { removeJavascriptInterface(name) }
    }

    var onLongPress: ((LongPressTarget, Float, Float) -> Unit)? = null
    /**
     * 页面选区变化（划词翻译浮层用）：text + 选区 viewport 坐标。
     * text 为空表示选区已清除，宿主应隐藏浮层。
     */
    var onSelectionChanged: ((String, Float, Float, Float, Float) -> Unit)? = null
    var onDownload: ((DownloadRequest) -> Unit)? = null

    /**
     * 最近一次长按命中的原始结果。
     *
     * [`onLongPress`] 只带地址、丢掉了「命中的是图片还是链接」这个信息；长按菜单（app 侧）
     * 需要按内核命中类型决定给图片 7 项还是链接菜单，所以把这份结果留在渲染器上，
     * 由长按回调链路上的消费方按地址核对后读取（见 `LongPressSheet`，审计 P1-7）。
     * 主框架导航时清空，避免把上一页的命中结果当成这一页的。
     */
    @Volatile
    var lastLongPressTarget: LongPressTarget? = null
        private set

    /**
     * 站点级配置来源（`SiteConfigStore.configFor`）。按当前页 host 覆盖全局配置里的
     * JS / 无图 / 夜间 / 桌面 UA / 自定义 UA。
     *
     * 放在渲染器上而不是 `BrowserConfig` 里：这些项随 host 变化，而 [applyConfig] 拿到的
     * 是「全局基线」，二者生命周期不同。
     */
    var siteConfigProvider: ((String?) -> SiteConfig?)? = null
        set(value) {
            field = value
            applyEffectiveConfig(url)
        }

    /**
     * 边缘右滑返回（原版「返回手势」）。返回 true 表示这次触摸被手势消费。
     * 只有从屏幕左边缘起手的横向拖动才算，避免误抢网页里的横向滑动组件。
     */
    var onEdgeSwipeBack: (() -> Boolean)? = null

    private var edgeSwipeArmed = false
    private var edgeDownX = 0f
    private var edgeDownY = 0f

    private val scriptHandles = ArrayList<ScriptHandler>()
    private var nightModeApplied = false
    private var lastUrl: String? = null
    /**
     * 上一次真正写进 `settings` 的「全局基线 + 站点覆盖」。主框架导航后拿新地址重算的配置
     * 与它比较，决定是否需要一次文档级重载（见 [onMainFrameStarted]）。
     */
    private var appliedEffective: BrowserConfig? = null
    /** 已为哪次导航排队了「站点配置重载」；一次导航只允许重载一次，防止死循环。 */
    private var pendingRestartUrl: String? = null
    /** 当前文档是否注入过站点自定义 CSS；为 false 时不再发无意义的 remove 脚本（默认走这里）。 */
    private var customCssApplied = false
    /** 算法暗色是 WebView 特性（进程内不变）：缓存查询结果，避免每次导航/配置应用都跨进程查一次。 */
    private val algorithmicDarkeningSupported: Boolean by lazy {
        runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING) }.getOrDefault(false)
    }
    private val applyPendingRestart: Runnable = Runnable {
        val target = pendingRestartUrl ?: return@Runnable
        pendingRestartUrl = null
        // 排队期间用户可能已经跳去别的页面：只在仍停在这次导航上时重载。
        // 某些内核/测试环境在 onPageStarted 阶段还读不到 getUrl()，用 lastUrl 兜底。
        if ((url ?: lastUrl) == target) reload()
    }
    private val tapTracker = WebTapTracker(ViewConfiguration.get(context).scaledTouchSlop.toFloat())
    private var imeRetry = 0
    private val imeAfterTap: Runnable = Runnable {
        if (!isAttachedToWindow() || !isShown() || !hasFocus()) return@Runnable
        if (hasWindowFocus() && onCheckIsTextEditor()) {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            if (imm?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT) == true) {
                imeRetry = 0
                return@Runnable
            }
        }
        if (imeRetry < IME_RETRY_DELAYS_MS.size) {
            postDelayed(imeAfterTap, IME_RETRY_DELAYS_MS[imeRetry++])
        }
    }

    /** 最近一次 ACTION_DOWN 的 View 坐标：长按菜单用它定位。 */
    private var lastTouchX = 0f
    private var lastTouchY = 0f

    init {
        addJavascriptInterface(object {
            @JavascriptInterface
            fun show(text: String?, left: Float, top: Float, right: Float, bottom: Float) {
                post { onSelectionChanged?.invoke(text.orEmpty(), left, top, right, bottom) }
            }

            @JavascriptInterface
            fun clear() {
                post { onSelectionChanged?.invoke("", 0f, 0f, 0f, 0f) }
            }
        }, "OlfactSelection")
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            javaScriptCanOpenWindowsAutomatically = true
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
            // 页面 target=_blank / window.open 要能开新标签（原版行为）。
            // supportMultipleWindows=false 时内核不会回调 WebChromeClient.onCreateWindow，
            // 新窗口请求会被塞回当前 WebView（丢失原页面）；配合上面的
            // javaScriptCanOpenWindowsAutomatically=true 后，所有新窗口请求都会走
            // BrowserChromeClient.onCreateWindow，由它按「是否有用户手势」过滤广告弹窗（审计 P1-2）。
            setSupportMultipleWindows(true)
            // 表单数据/密码保存由内核保存（系统密码管理器走 Autofill，不依赖它；保留内核旧行为兜底）。
            @Suppress("DEPRECATION")
            saveFormData = true
        }
        isVerticalScrollBarEnabled = true
        isHorizontalScrollBarEnabled = false
        isLongClickable = true
        // 明确声明「本 View 参与系统自动填充」：Android 8.0+ 部分 OEM ROM 的 WebView 默认值
        // 并不是 YES，会让 AutofillManager 跳过整个 WebView（密码管理器不弹建议、填充无效）。
        // 不能设置 importantForAutofill=NO，也不能给祖先设 NO_EXCLUDE_DESCENDANTS。
        // 用 ViewCompat 走兼容实现（minSdk 24）。
        androidx.core.view.ViewCompat.setImportantForAutofill(
            this,
            android.view.View.IMPORTANT_FOR_AUTOFILL_YES
        )
        // Chromium 只有拿到 Android View 级焦点时才把 WebContents 视为可输入。
        // 浏览器页是 Fragment 里后来挂上的子 View，点网页并不会像 EditText 那样自动聚焦，
        // 所以原生地址栏输入正常、网页输入框却可能拿不到输入法。触摸时补上这个焦点。
        isFocusable = true
        isFocusableInTouchMode = true
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        setOnLongClickListener {
            val target = LongPressTarget.from(hitTestResult)
            // 命中类型（图片/链接）只在这里拿得到：回调链只传地址，留一份给长按菜单判定图片。
            lastLongPressTarget = target
            if (target == null || target.kind == LongPressTarget.Kind.TEXT || target.kind == LongPressTarget.Kind.OTHER) {
                false
            } else {
                onLongPress?.invoke(target, lastTouchX, lastTouchY)
                true
            }
        }
        setDownloadListener { url, userAgent, contentDisposition, mimeType, contentLength ->
            onDownload?.invoke(
                DownloadRequest(
                    url = url,
                    userAgent = userAgent,
                    contentDisposition = contentDisposition,
                    mimeType = mimeType,
                    contentLength = contentLength,
                    // 页面地址 = 当前正在看的页面，不是下载地址本身：
                    // 下载器要拿它当 Referer，填成下载地址会让防盗链站点直接 403。
                    pageUrl = this@BrowserView.url ?: lastUrl ?: url
                )
            )
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (handleEdgeSwipe(event)) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.x
                lastTouchY = event.y
                removeCallbacks(imeAfterTap)
                tapTracker.down(event.x, event.y)
                // WebView 的 onTouchEvent 不走 View 的默认触摸聚焦逻辑。先拿到原生焦点，
                // Chromium 的 onFocusChanged 才会把页面所需输入状态置为前台可编辑。
                if (!hasFocus()) requestFocusFromTouch()
            }
            MotionEvent.ACTION_MOVE -> tapTracker.move(event.x, event.y)
            MotionEvent.ACTION_POINTER_DOWN -> {
                tapTracker.pointerDown()
                removeCallbacks(imeAfterTap)
            }
            MotionEvent.ACTION_UP -> {
                if (tapTracker.up(event.x, event.y)) {
                    imeRetry = 0
                    // 等 Blink 处理完这次点击/焦点变化，再向系统确认一次。
                    // 尤其处理 autofocus 的登录页：输入框早已是 DOM 焦点，点它不会再次触发 focus。
                    postDelayed(imeAfterTap, IME_FIRST_CHECK_DELAY_MS)
                } else {
                    removeCallbacks(imeAfterTap)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                tapTracker.cancel()
                removeCallbacks(imeAfterTap)
            }
        }
        return super.onTouchEvent(event)
    }

    /**
     * 左边缘横向拖动 = 返回。
     *
     * 手势在 WebView 自己的 onTouchEvent 里判定：WebView 会吃掉触摸事件，在 Activity 层
     * 装 OnTouchListener 拿不到网页区域的滑动；而加一层透明覆盖视图又会挡住贴边链接的点击。
     */
    private fun handleEdgeSwipe(event: MotionEvent): Boolean {
        val handler = onEdgeSwipeBack ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                edgeSwipeArmed = event.x <= edgeSwipeWidth()
                edgeDownX = event.x
                edgeDownY = event.y
            }
            MotionEvent.ACTION_MOVE -> {
                if (!edgeSwipeArmed) return false
                val dx = event.x - edgeDownX
                val dy = kotlin.math.abs(event.y - edgeDownY)
                if (dx > SWIPE_BACK_TRIGGER_DP * resources.displayMetrics.density && dx > dy * 1.5f) {
                    edgeSwipeArmed = false
                    return runCatching { handler() }.getOrDefault(false)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> edgeSwipeArmed = false
        }
        return false
    }

    private fun edgeSwipeWidth(): Float = EDGE_SWIPE_WIDTH_DP * resources.displayMetrics.density

    fun applyConfig(newConfig: BrowserConfig) {
        config = newConfig
        snifferConfigEnabled = newConfig.snifferEnabled
        syncSnifferBridge(newConfig.snifferEnabled)
        if (!newConfig.snifferEnabled) snifferRegisteredAtStart = false
        applyEffectiveConfig(url)
    }

    /**
     * 当前页实际生效的配置 = 全局基线 + 站点覆盖。
     *
     * 公开出来是给界面层判断用的（例如「本站关了 JS」时不注入脚本），
     * 不修改 [config] 本身。
     */
    fun effectiveConfig(url: String?): BrowserConfig {
        val provider = siteConfigProvider ?: return config
        val site = runCatching { provider(url) }.getOrNull() ?: return config
        return runCatching { site.mergeInto(config) }.getOrDefault(config)
    }

    /**
     * 应用「全局基线 + 站点覆盖」。
     *
     * 调用点分两类：加载前（[loadUrl]、[applyConfig]、[reload]）和主框架导航开始
     * （[onMainFrameStarted]）。每次都记下本次生效的完整配置，供下一次导航判断差异。
     */
    private fun applyEffectiveConfig(currentUrl: String?) {
        applyEffective(currentUrl, effectiveConfig(currentUrl))
    }

    /** 应用一份已经算好的「全局基线 + 站点覆盖」配置（每次导航只算一次）。 */
    private fun applyEffective(currentUrl: String?, effective: BrowserConfig) {
        appliedEffective = effective
        settings.apply {
            javaScriptEnabled = effective.javaScriptEnabled
            blockNetworkImage = !effective.imagesEnabled
            textZoom = effective.textZoom.coerceIn(50, 200)
            // 双指捏合缩放始终可用（原版也有）；「双击缩放」单独用一个 CSS 开关控制，
            // 因为 WebView 没有只关双击、保留捏合的 API。
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
        }
        // 强制页面缩放只能通过 WebView.setInitialScale 在加载前生效；100 = 跟随页面 viewport。
        // 必须每次都调用：从其它比例改回 100 时若跳过，WebView 会保留上一次的初始缩放，
        // 刷新也不会恢复。0 = 内核默认（跟随页面 viewport），越界值同样按 0 处理。
        val initialScale =
            if (effective.pageZoom in 25..400 && effective.pageZoom != 100) effective.pageZoom else 0
        runCatching { setInitialScale(initialScale) }
        // 第三方 Cookie 是 WebView 级开关；无痕模式默认也禁。
        runCatching {
            android.webkit.CookieManager.getInstance()
                .setAcceptThirdPartyCookies(this, !effective.blockThirdPartyCookies && !effective.incognito)
        }
        applyUserAgentFor(currentUrl, effective)
        applyNightMode(effective.nightMode)
        // 站点自定义 CSS 可当场应用（不需要文档级重载）：换站点或改配置时同步更新。
        applyCustomCss(effective.customCss)
    }

    /**
     * 主框架文档开始时（[BrowserClient.onPageStarted]）按新地址重算并应用站点覆盖。
     *
     * 点链接、JS 跳转、重定向、前进/后退都不经过 [BrowserView.loadUrl]，所以此前只有地址栏
     * 输入 / 新标签打开才会应用站点配置——「从搜索结果点进 example.com」时目标站的
     * JS / 无图 / UA 全都不生效（审计 P1-1）。这里补上真正的应用点：
     *
     * 1. 先按新地址算出配置并写进 `settings`（当场生效的项：字号等）；
     * 2. JS / 无图 / UA 这几个**只能在文档开始前**生效的项如果变了，补一次文档级重载，
     *    让新文档真正带着新配置重新加载；
     * 3. 只重载一次：重载后的 `onPageStarted` 再比较时配置已经一致，不会再排队。
     *    [pendingRestartUrl] 另做一层兜底，即使比较逻辑被并发导航打乱也不会自激。
     */
    fun onMainFrameStarted(navigationUrl: String?) {
        if (navigationUrl.isNullOrBlank()) return
        lastUrl = navigationUrl
        lastLongPressTarget = null
        if (pendingRestartUrl == navigationUrl) {
            // 这条回调就是上一次排队重载带回来的：配置已经应用过，消费标记即可。
            pendingRestartUrl = null
            return
        }
        val previous = appliedEffective
        val next = effectiveConfig(navigationUrl)
        val restart = previous != null && siteConfigRequiresDocumentRestart(previous, next)
        // 复用刚算好的 next：旧实现在这里与 applyUserAgent 内又各算一次，单次导航 3 次站点配置合成。
        applyEffective(navigationUrl, next)
        if (!restart) return
        pendingRestartUrl = navigationUrl
        // onPageStarted 里同步 reload 可能被内核忽略：排到下一轮消息再重载。
        android.os.Handler(android.os.Looper.getMainLooper()).post(applyPendingRestart)
    }

    fun applyUserAgent(url: String?) {
        applyUserAgentFor(url, effectiveConfig(url))
    }

    private fun applyUserAgentFor(url: String?, effective: BrowserConfig) {
        val manager = uaManager ?: return
        val host = hostOf(url)
        // 站点自定义 UA > 站点 UA 预设（由 UaManager 的 siteConfigs 处理）> 全局预设 > 旧 uaMode 回落。
        settings.userAgentString = manager.uaFor(
            host,
            effective.uaMode,
            effective.customUa,
            effective.uaPreset
        )
    }

    /** 当前生效 UA（供设置页/测试核对，避免只改 settings 却不知道最终值）。 */
    fun effectiveUserAgent(url: String? = this.url): String? =
        runCatching { effectiveConfig(url).let { cfg -> uaManager?.uaFor(hostOf(url), cfg.uaMode, cfg.customUa, cfg.uaPreset) } }.getOrNull()
            ?: runCatching { settings.userAgentString }.getOrNull()

    /** 隐私脚本是否已由 WebView 的 document-start 能力注册（注册成功后页面内不再重复注入）。 */
    private var privacyRegisteredAtStart = false

    /**
     * WebRTC 关闭与 DNT 的页面内脚本。
     *
     * - document-start 能注册时，由 [applyDocumentStartScripts] 与用户脚本一起注册（最可靠，
     *   页面脚本运行前就生效）；
     * - 不支持 document-start 的内核或动态换页时，由 [reapplyPageSettings] / 外部在
     *   onPageStarted、onPageFinished 再补注入一次（脚本幂等，见 [WebRtcGuard]）。
     */
    fun privacyScripts(): List<String> {
        val effective = effectiveConfig(url)
        return WebRtcGuard.documentStartScripts(effective.webrtcEnabled, effective.doNotTrack)
    }

    /**
     * 在页面主文档开始/结束时补注入隐私脚本（document-start 不可用或设置变更后的兜底）。
     * document-start 已成功注册时跳过：那是最可靠的时机，重复 evaluate 只会白耗。
     */
    fun injectPrivacyFallback(force: Boolean = false) {
        if (!force && privacyRegisteredAtStart) return
        val scripts = privacyScripts()
        if (scripts.isEmpty()) return
        evaluateJavascript(scripts.joinToString("\n"), null)
    }

    /**
     * 划词浮层的选区监听。document-start 不一定可用，onPageFinished 再补一次；
     * 幂等标记避免重复绑定。选区坐标是 viewport CSS px，宿主按 [getScale] 换算。
     */
    fun injectSelectionWatcher() {
        evaluateJavascript(SELECTION_WATCHER_JS, null)
    }

    fun setImagesEnabled(enabled: Boolean, reload: Boolean = true) {
        config = config.copy(imagesEnabled = enabled)
        applyEffectiveConfig(url)
        if (reload) reload()
    }

    fun setNightMode(enabled: Boolean) {
        config = config.copy(nightMode = enabled)
        applyNightMode(enabled)
    }

    /** 只应用夜间渲染，不改基线配置（站点级覆盖用）。 */
    private fun applyNightMode(enabled: Boolean) {
        nightModeApplied = enabled
        if (algorithmicDarkeningSupported) {
            runCatching { WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, enabled) }
            if (!enabled) removeNightCss()
        } else {
            injectNightCss(enabled)
        }
    }

    /** 页面加载完成后补齐需要 DOM 才能生效的设置。 */
    fun reapplyPageSettings() {
        val effective = effectiveConfig(url)
        if (nightModeApplied && !algorithmicDarkeningSupported) {
            injectNightCss(true)
        }
        settings.textZoom = effective.textZoom.coerceIn(50, 200)
        applyDoubleTapZoom(effective.doubleTapZoom)
        // 新文档加载完成后（重）注入自定义 CSS：导航/重载后旧 <style> 已随文档销毁，必须补回。
        applyCustomCss(effective.customCss)
        // WebRTC 关闭 / DNT：document-start 注册失败或页面在早期就创建了连接时，页面加载完成后再兜底一次。
        injectPrivacyFallback()
    }

    /**
     * 「双击缩放」开关：关掉时给页面注入 `touch-action:manipulation`
     * （禁用双击放大，但保留双指捏合），开启时移除这条样式。
     */
    private fun applyDoubleTapZoom(enabled: Boolean) {
        if (enabled) {
            evaluateJavascript(
                "(function(){var s=document.getElementById('olfact-zoom');if(s)s.remove();})();",
                null
            )
        } else {
            injectStyle("olfact-zoom", "html{touch-action:manipulation}")
        }
    }

    /**
     * 取当前页源码（原版「查看源码」）：返回未经格式化的 `outerHTML`。
     *
     * 不在这里做高亮/折行——`SourceViewActivity` 负责展示，WebView 线程只负责取值。
     */
    fun pageSource(callback: (String) -> Unit) {
        evaluateJavascript(SOURCE_JS) { raw ->
            callback(runCatching { org.json.JSONTokener(raw.orEmpty()).nextValue() as? String }
                .getOrNull()
                ?: "")
        }
    }

    /**
     * 文档开始前注入脚本；重复调用会先撤销旧的，避免叠 N 份。
     *
     * 每条脚本按自己的 [DocumentStartScript.allowedOriginRules] 注册：有 `@match`/`@include`
     * 规则的只允许注入到当前页面 origin，避免跨源 iframe 里也执行；规则为空（脚本语义就是
     * 全站）才退回 `"*"`。规则非法时 runCatching 会跳过该条，不影响其它脚本。
     */
    fun applyDocumentStartScripts(scripts: List<DocumentStartScript>) {
        scriptHandles.forEach { handle -> runCatching { handle.remove() } }
        scriptHandles.clear()
        // 隐私脚本（WebRTC 关闭 / DNT）先于用户脚本注册：即使用户脚本列表为空、
        // 或脚本总开关关闭，隐私防护仍然生效。
        val privacy = privacyScripts()
        privacyRegisteredAtStart = false
        snifferRegisteredAtStart = false
        val sniffer = if (snifferConfigEnabled) snifferScript() else null
        val all = privacy.map { DocumentStartScript(js = it, allowedOriginRules = setOf("*")) } + scripts +
            (sniffer?.let { listOf(DocumentStartScript(js = it, allowedOriginRules = setOf("*"))) } ?: emptyList())
        if (all.isEmpty()) return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        // 隐私脚本必须**全部**成功注册才算已覆盖：只成功一条就置 true 时，其余条目注册失败后
        // 兜底注入会因 privacyRegisteredAtStart 被跳过，失败的隐私保护整页都不生效。
        var privacyRegistered = 0
        all.forEachIndexed { index, script ->
            runCatching {
                val origins = script.allowedOriginRules.ifEmpty { setOf("*") }
                scriptHandles += WebViewCompat.addDocumentStartJavaScript(this, script.js, origins)
            }.onSuccess {
                // 按注册顺序判断前 privacy.size 条是否成功，避免脚本内容相同导致误判。
                if (index < privacy.size) privacyRegistered++
                if (sniffer != null && index == privacy.size + scripts.size) snifferRegisteredAtStart = true
            }
        }
        privacyRegisteredAtStart = privacyRegistered == privacy.size
    }

    fun injectCss(css: String) = injectStyle("olfact-cosmetic", css)

    /**
     * 站点级自定义 CSS：注入/更新唯一的 `<style id="olfact-custom-css">`，空值移除。
     *
     * 固定 id + 复用已有节点保证同一文档内不会重复叠加；空值时显式移除，
     * 避免用户清空站点 CSS 并刷新前还留着旧样式。
     */
    private fun applyCustomCss(css: String?) {
        if (css.isNullOrBlank()) {
            // 默认没有任何站点自定义 CSS：旧实现每次 apply 都 evaluate 一条 remove 脚本，
            // 每次导航都白做一次 JS 桥调用。只有此前真的注入过 CSS 才需要清理。
            if (!customCssApplied) return
            customCssApplied = false
            runCatching {
                evaluateJavascript(
                    "(function(){var s=document.getElementById('$STYLE_CUSTOM_CSS');if(s)s.remove();})();",
                    null
                )
            }
        } else {
            customCssApplied = true
            runCatching { injectStyle(STYLE_CUSTOM_CSS, css) }
        }
    }

    private fun injectStyle(id: String, css: String) {
        if (css.isBlank()) return
        val quoted = JSONObject.quote(css)
        val quotedId = JSONObject.quote(id)
        evaluateJavascript(
            "(function(){var id=$quotedId;var s=document.getElementById(id);" +
                "if(!s){s=document.createElement('style');s.id=id;(document.head||document.documentElement).appendChild(s);}" +
                "s.textContent=$quoted;})();",
            null
        )
    }

    override fun loadUrl(url: String) {
        lastUrl = url
        lastLongPressTarget = null
        applyEffectiveConfig(url)
        super.loadUrl(url)
    }

    override fun loadUrl(url: String, additionalHttpHeaders: MutableMap<String, String>) {
        lastUrl = url
        lastLongPressTarget = null
        applyEffectiveConfig(url)
        super.loadUrl(url, additionalHttpHeaders)
    }

    /**
     * 刷新前先按当前地址应用一次站点覆盖。
     *
     * 手动「刷新」、设置页改完配置返回后的自动刷新都会走这里；此前 reload 直接交给内核，
     * 站点配置（尤其是刚在「网站配置」里保存的）不会重新应用，看起来像保存没生效（审计 P1-1）。
     */
    override fun reload() {
        applyEffectiveConfig(url ?: lastUrl)
        super.reload()
    }

    override fun destroy() {
        removeCallbacks(imeAfterTap)
        tapTracker.cancel()
        scriptHandles.forEach { handle -> runCatching { handle.remove() } }
        scriptHandles.clear()
        runCatching { stopLoading() }
        runCatching { loadUrl("about:blank") }
        removeAllViews()
        super.destroy()
    }

    private fun injectNightCss(enabled: Boolean) {
        if (enabled) {
            injectStyle(
                "olfact-night",
                "html{filter:invert(1) hue-rotate(180deg)!important;background:#111!important}" +
                    "img,video,picture,canvas,svg,iframe{filter:invert(1) hue-rotate(180deg)!important}"
            )
        } else {
            evaluateJavascript(
                "(function(){var s=document.getElementById('olfact-night');if(s)s.remove();})();",
                null
            )
        }
    }

    private fun removeNightCss() {
        evaluateJavascript(
            "(function(){var s=document.getElementById('olfact-night');if(s)s.remove();})();",
            null
        )
    }

    private fun hostOf(url: String?): String? =
        url?.let { runCatching { android.net.Uri.parse(it).host }.getOrNull() }

    fun favicon(): Bitmap? = runCatching { favicon }.getOrNull()

    private companion object {
        const val STYLE_CUSTOM_CSS = "olfact-custom-css"
        const val IME_FIRST_CHECK_DELAY_MS = 64L
        val IME_RETRY_DELAYS_MS = longArrayOf(110L, 200L)
        const val EDGE_SWIPE_WIDTH_DP = 24f
        const val SWIPE_BACK_TRIGGER_DP = 72f
        const val SOURCE_JS =
            "(function(){try{return document.documentElement?document.documentElement.outerHTML:'';}" +
                "catch(e){return '';}})()"
        const val SELECTION_WATCHER_JS = """
            (function(){
              if (window.__olfactSelectionWatcher) return;
              window.__olfactSelectionWatcher = true;
              var timer = null;
              function clear(){ try { window.OlfactSelection.clear(); } catch(e){} }
              function report(){
                try {
                  var sel = window.getSelection ? window.getSelection() : null;
                  var text = sel ? String(sel) : '';
                  if (!text || !text.trim() || text.length > 500) { clear(); return; }
                  var range = sel.getRangeAt(0);
                  var rect = range.getBoundingClientRect();
                  if (rect.width <= 0 && rect.height <= 0) { clear(); return; }
                  window.OlfactSelection.show(text, rect.left, rect.top, rect.right, rect.bottom);
                } catch(e){ clear(); }
              }
              document.addEventListener('selectionchange', function(){
                if (timer) clearTimeout(timer);
                timer = setTimeout(report, 220);
              }, true);
              document.addEventListener('scroll', clear, true);
              window.addEventListener('resize', clear);
            })();
        """
    }
}

/**
 * 站点覆盖发生变化时，是否必须重载文档才能生效。
 *
 * 只有「文档开始前」才能设置的项算：
 * - `javaScriptEnabled`：文档里的脚本已经开始执行，关掉设置不会回收已运行的脚本；
 * - `imagesEnabled`（`blockNetworkImage`）：图片请求已经发出去，关掉不会取消已加载的图；
 * - UA（`uaMode` / `customUa` / `uaPreset`）：UA 已经写进主文档请求头。
 *
 * 夜间模式、字号这类可以当场应用（算法暗色 / CSS / textZoom）的项不算，避免无谓重载。
 * 纯逻辑：单测直接覆盖（真机 `onMainFrameStarted` 用它决定是否补一次重载）。
 */
internal fun siteConfigRequiresDocumentRestart(previous: BrowserConfig, next: BrowserConfig): Boolean =
    previous.javaScriptEnabled != next.javaScriptEnabled ||
        previous.imagesEnabled != next.imagesEnabled ||
        previous.uaMode != next.uaMode ||
        previous.customUa != next.customUa ||
        previous.uaPreset != next.uaPreset
