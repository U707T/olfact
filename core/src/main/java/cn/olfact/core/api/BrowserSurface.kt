package cn.olfact.core.api

/**
 * 可挂进 Fragment 的渲染器视图。B2 的 `web` 模块负责实现，B5 的界面只依赖本接口。
 *
 * 合并说明：B1 的 `BrowserHost.kt` 只保留三方法窄接口（签名冻结），
 * 扩展能力单独放在本文件，避免动已冻结契约。
 */
interface BrowserSurface {
    /** 一个可挂进 Fragment 的视图（WebView 容器）。 */
    fun createView(host: BrowserSurfaceHost): android.view.View

    fun loadUrl(url: String)
    fun reload()
    fun stopLoading()
    fun canGoBack(): Boolean
    fun goBack()
    fun canGoForward(): Boolean
    fun goForward()

    /** 切标签时清掉上一个标签的网页历史，避免在 A 标签里后退回到 B 标签。 */
    fun clearHistory() {}
    fun title(): String?
    fun url(): String?
    fun destroy()

    /**
     * 已经创建过的渲染视图（null = 还没创建）。
     *
     * 界面层在 Fragment 的 View 重建时会把这个 View 从旧容器摘下来、再挂到新容器，
     * 从而保住 WebView 里的页面状态（不再重新加载）。
     */
    fun view(): android.view.View? = null

    /**
     * 重新绑定宿主回调；传 null 表示「界面已销毁，别再回调」（缓存的渲染器会经历这一段）。
     *
     * Fragment 的 View 销毁后，旧的 [BrowserSurfaceHost] 引用的是已销毁的 View；不换掉的话，
     * 页面在缓存期间仍会往死 View 上回调（onProgress/onTitle/onError）。默认空实现。
     */
    fun attachHost(host: BrowserSurfaceHost?) {}

    /**
     * 由界面层在真正创建渲染视图之前注入宿主 Context（Activity）。
     *
     * WebView 必须用 Activity Context 创建：挂在 Application Context 上的 WebView 没有
     * Activity/窗口关联，Android AutofillManager 无法把它归到 Activity 上，系统密码管理器
     * 既不弹填充建议，点了填充也没反应。渲染器工厂只拿得到 Application Context，所以由持有
     * Fragment/Activity 的界面层在 [createView] 前调用本方法。已经创建过 WebView 的渲染器
     * 保留原 Context（WebView 的 Context 创建后不可更换）。
     *
     * 默认返回自身：不需要宿主 Context 的渲染器或测试替身无需实现。
     */
    fun withHostContext(context: android.content.Context): BrowserSurface = this

    /**
     * 设置页改了会影响网页渲染的项（无图 / 夜间 / 字号 / JS / UA）之后调用：
     * 重新读取设置并应用到当前 WebView，然后再 [reload]。
     *
     * 默认空实现：兜底渲染器 / 无配置的渲染器不需要。
     */
    fun refreshConfig() {}

    /**
     * 结束这个渲染器正在展示的 HTML5 全屏（`<video>` / Fullscreen API），
     * 返回值表示是否确实收掉了一次展示（WebChromeClient 的 `onCustomViewHidden` 已回调）。
     *
     * 界面在离开这个标签之前调用：网页全屏的覆盖层是 Activity 级的，不能跟着被缓存的
     * 渲染器一起留到别的页面 / 标签上去。默认 false：不支持的渲染器什么都不做。
     */
    fun exitCustomView(): Boolean = false

    /**
     * 在页面里执行一段 JS 并把结果回传（AI 总结抓正文、划词翻译取选区用）。
     *
     * 默认空实现：兜底渲染器可以不支持；实现方返回的是 `evaluateJavascript` 的原始串
     * （JSON 字符串字面量，调用方负责去引号）。
     */
    fun evaluateJavascript(script: String, callback: (String) -> Unit) {
        callback("")
    }

    // 页内查找（UI 层只画工具栏，匹配逻辑留在渲染器里）
    fun findAll(text: String)
    fun findNext(forward: Boolean)
    fun clearFind()
}

/** 每开一个标签页要一份新的 [BrowserSurface]，所以注册的是工厂而不是单例。 */
fun interface BrowserSurfaceFactory {
    fun create(): BrowserSurface
}

/** 渲染器向 UI 回报的状态。 */
interface BrowserSurfaceHost {
    fun onProgress(progress: Int)
    fun onTitle(title: String?)
    fun onUrl(url: String)
    fun onPageStarted(url: String)
    fun onPageFinished(url: String)
    fun onLongPress(url: String?, title: String?)

    /**
     * 网页选区变化（划词翻译浮层用）。空 text 表示选区已清除。
     * 坐标是 WebView viewport 的 CSS px；默认忽略，兜底渲染器可不支持。
     */
    fun onSelectionChanged(text: String, left: Float, top: Float, right: Float, bottom: Float) {}

    /** 主文档加载失败（DNS/超时/HTTP 错误）。默认空实现，兜底渲染器可以不支持。 */
    fun onError(code: Int, description: String, url: String) {}

    /**
     * 带坐标的长按（原版菜单锚在手指位置）。
     * 默认转调 [onLongPress]，不支持坐标的渲染器仍然可用。
     */
    fun onLongPressAt(url: String?, title: String?, x: Float, y: Float) {
        onLongPress(url, title)
    }

    /** 页面请求上传文件时交给宿主的系统选择器；取消时必须回调 null。 */
    fun onChooseFiles(
        mimeTypes: List<String>,
        allowMultiple: Boolean,
        onResult: (List<android.net.Uri>?) -> Unit
    ) {
        onResult(null)
    }

    /** WebView崩溃或当前渲染器关闭时，完成未完成的选择回调。 */
    fun onCancelFileChooser() {}

    /** Accept only the visible surface's HTML5 custom view; false means unsupported/offscreen. */
    fun onShowCustomView(view: android.view.View, onExit: () -> Unit): Boolean = false

    /** Remove this host's presentation; the renderer completes the WebChromeClient callback. */
    fun onHideCustomView() {}
}
