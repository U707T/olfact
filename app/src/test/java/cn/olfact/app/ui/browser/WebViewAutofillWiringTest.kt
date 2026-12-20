package cn.olfact.app.ui.browser

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.EditText
import androidx.core.view.ViewCompat
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import cn.olfact.app.MainActivity
import cn.olfact.app.R
import cn.olfact.app.data.ActiveSurface
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.nav.Nav
import cn.olfact.core.api.BrowserSurface
import cn.olfact.core.api.BrowserSurfaceFactory
import cn.olfact.core.api.BrowserSurfaceHost
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.uikit.UrlBar
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 系统密码填充器（Android Autofill）接线回归。
 *
 * 用户反馈「系统级密码填充器无法填充，点填充没反应」。根因：
 * 1. `ModuleBackends` 用 Application Context 造 `WebBrowserSurface` → `BrowserView(WebView)` 没有
 *    Activity/窗口关联，AutofillManager 无法把网页表单关联到 Activity；
 * 2. 未显式声明 WebView 参与自动填充，部分 OEM ROM 会跳过；
 * 3. 地址栏/查找栏没排除自动填充，密码管理器会在网址栏弹账号密码建议。
 *
 * 这些用例锁住：Activity Context 注入（withHostContext）发生在首次 createView 之前、
 * Application Context 不能覆盖 Activity、Fragment 真实创建路径传的是 Activity 而不是
 * applicationContext、WebView/地址栏/查找栏的 importantForAutofill 属性。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WebViewAutofillWiringTest {

    private val appContext: Context get() = ApplicationProvider.getApplicationContext()

    private var originalFactory: BrowserSurfaceFactory? = null

    @Before
    fun setUp() {
        AppSettings.init(appContext)
        AppSettings.reset()
        originalFactory = OlfactServices.browserSurfaceFactory
        SurfaceCache.destroyCurrent()
        BrowserSession.resetForTest()
        ActiveSurface.current?.let { ActiveSurface.clear(it) }
    }

    @After
    fun tearDown() {
        SurfaceCache.destroyCurrent()
        BrowserSession.resetForTest()
        ActiveSurface.current?.let { ActiveSurface.clear(it) }
        OlfactServices.browserSurfaceFactory = originalFactory
        AppSettings.reset()
    }

    // ---------------------------------------------------------------- hostActivityOf

    @Test
    fun `hostActivityOf resolves activity through wrappers and rejects application context`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        assertSame(activity, hostActivityOf(activity))
        assertSame(activity, hostActivityOf(ContextWrapper(activity)))
        assertSame(activity, hostActivityOf(ContextThemeWrapper(activity, android.R.style.Theme_DeviceDefault)))
        assertNull("Application Context 没有 Activity 关联，不能用来创建 WebView", hostActivityOf(appContext))
        assertNull(hostActivityOf(ContextWrapper(appContext)))
    }

    // ------------------------------------------------------ WebBrowserSurface context

    @Test
    fun `web surface created with application context uses injected activity context`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        // 与 ModuleBackends 的工厂一致：工厂只拿得到 Application Context。
        val surface = WebBrowserSurface(appContext)
        assertSame("未注入前只能拿到 Application Context", appContext, surface.hostContextForTest())

        assertSame(surface, surface.withHostContext(activity))
        assertSame("withHostContext 后创建 WebView 必须用 Activity Context", activity, surface.hostContextForTest())

        // 再把 Application Context 传进来不能覆盖已注入的 Activity（防止调用方写错 applicationContext）。
        surface.withHostContext(appContext)
        assertSame(activity, surface.hostContextForTest())
    }

    @Test
    fun `application context never replaces an existing activity on web surface`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val surface = WebBrowserSurface(appContext)
        surface.withHostContext(appContext)
        assertSame(appContext, surface.hostContextForTest())
        surface.withHostContext(activity)
        surface.withHostContext(ContextWrapper(appContext))
        assertSame(activity, surface.hostContextForTest())
    }

    @Test
    fun `default surface resolves activity context and ignores application context`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val fromApp = DefaultBrowserSurface(appContext)
        assertSame(appContext, fromApp.hostContextForTest())
        fromApp.withHostContext(activity)
        assertSame(activity, fromApp.hostContextForTest())
        fromApp.withHostContext(appContext)
        assertSame(activity, fromApp.hostContextForTest())

        val fromActivity = DefaultBrowserSurface(activity)
        assertSame("Fragment 兜底路径传 requireContext() 本身就是 Activity", activity, fromActivity.hostContextForTest())
    }

    // -------------------------------------------------- BrowserFragment real wiring

    /** 记录宿主注入时序的轻量渲染器：不创建真实 WebView，但完整走 BrowserFragment.buildSurface。 */
    private class RecordingSurface(context: Context) : BrowserSurface {
        val content = View(context)
        var hostContext: Context? = null
        var hostContextBeforeCreate: Context? = null
        var createCalls = 0
        var destroyCalls = 0
        var currentUrl = ""
        private var created = false

        override fun withHostContext(context: Context): BrowserSurface {
            hostContext = context
            return this
        }

        override fun createView(host: BrowserSurfaceHost): View {
            createCalls++
            hostContextBeforeCreate = hostContext
            created = true
            return content
        }

        override fun view(): View? = content.takeIf { created }
        override fun loadUrl(url: String) { currentUrl = url }
        override fun reload() {}
        override fun stopLoading() {}
        override fun canGoBack(): Boolean = false
        override fun goBack() {}
        override fun canGoForward(): Boolean = false
        override fun goForward() {}
        override fun title(): String? = null
        override fun url(): String? = currentUrl
        override fun destroy() { destroyCalls++ }
        override fun findAll(text: String) {}
        override fun findNext(forward: Boolean) {}
        override fun clearFind() {}
    }

    private fun idleMain() = shadowOf(Looper.getMainLooper()).idle()

    private fun newMain(): MainActivity {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idleMain()
        activity.supportFragmentManager.executePendingTransactions()
        idleMain()
        return activity
    }

    @Test
    fun `browser fragment injects activity context before first createView`() {
        val created = ArrayList<RecordingSurface>()
        OlfactServices.browserSurfaceFactory = BrowserSurfaceFactory {
            RecordingSurface(appContext).also { created += it }
        }
        val main = newMain()
        val tab = BrowserSession.open("https://login.example.com/", "登录")
        Nav.openTab(tab.id)
        idleMain()
        main.supportFragmentManager.executePendingTransactions()
        idleMain()

        val browser = Nav.current() as? BrowserFragment
        assertNotNull("应进入浏览器页", browser)
        assertTrue("应已创建渲染器", created.isNotEmpty())
        val surface = created.last()
        assertEquals(1, surface.createCalls)
        assertSame("createView 之前必须注入 Activity", main, surface.hostContextBeforeCreate)
        assertSame("Fragment 注入的必须是 Activity 本身", main, surface.hostContext)
        assertTrue("不能把 Application Context 当宿主", surface.hostContext !== appContext)
    }

    @Test
    fun `browser fragment surface autofill attributes allow webview and exclude address and find bars`() {
        OlfactServices.browserSurfaceFactory = BrowserSurfaceFactory { RecordingSurface(appContext) }
        val main = newMain()
        val tab = BrowserSession.open("https://login.example.com/", "登录")
        Nav.openTab(tab.id)
        idleMain()
        main.supportFragmentManager.executePendingTransactions()
        idleMain()
        val browser = Nav.current() as? BrowserFragment
        assertNotNull(browser)
        val root = browser!!.requireView()

        // 网页容器：必须允许自动填充（不能是 NO / NO_EXCLUDE_DESCENDANTS）。
        val container = root.findViewById<View>(R.id.surfaceContainer)
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_YES, ViewCompat.getImportantForAutofill(container))

        // 地址栏：排除自动填充（否则密码管理器把账号密码建议/自动填充到网址栏）。
        val urlBar = root.findViewById<UrlBar>(R.id.urlBar)
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, ViewCompat.getImportantForAutofill(urlBar))
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, ViewCompat.getImportantForAutofill(urlBar.editor))

        // 页内查找：只查找文本，同样排除。
        val findInput = root.findViewById<EditText>(R.id.findInput)
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO, ViewCompat.getImportantForAutofill(findInput))
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, ViewCompat.getImportantForAutofill(root.findViewById<View>(R.id.findBar)))
    }

    // ------------------------------------------------------------- UrlBar component

    @Test
    fun `url bar editor is excluded from autofill in both home and browser usages`() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val bar = UrlBar(activity)
        // 关键在编辑框本身：首页搜索框 / 浏览器地址栏都不应被密码管理器当作登录表单填充。
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, ViewCompat.getImportantForAutofill(bar.editor))
    }

    // ----------------------------------------------------------- WebView autofill flags

    @Test
    fun `web view declares itself important for autofill and focusable in touch mode`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        // Robolectric 的 WebView 影子不加载 Chromium 内核，但会真实构造 BrowserView（继承 WebView），
        // 因此 View 级 autofill/focus 属性可以在单测里直接断言。
        val view = cn.olfact.web.browser.BrowserView(activity)
        assertEquals(
            "BrowserView 必须声明 IMPORTANT_FOR_AUTOFILL_YES，否则 OEM ROM 的密码管理器会跳过 WebView",
            View.IMPORTANT_FOR_AUTOFILL_YES,
            ViewCompat.getImportantForAutofill(view)
        )
        assertTrue("触摸时聚焦网页输入框要求 focusableInTouchMode", view.isFocusableInTouchMode)
        assertTrue("WebView 需要可聚焦", view.isFocusable)
        @Suppress("DEPRECATION")
        assertTrue("内核表单保存保持开启（旧式密码填充器兜底）", view.settings.saveFormData)
    }
}
