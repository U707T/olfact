package cn.olfact.app.ui.browser

import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.fragment.app.Fragment
import androidx.test.core.app.ApplicationProvider
import cn.olfact.app.MainActivity
import cn.olfact.app.R
import cn.olfact.app.data.ActiveSurface
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.K
import cn.olfact.app.data.RuntimeFlags
import cn.olfact.app.nav.Nav
import cn.olfact.core.api.BrowserSurface
import cn.olfact.core.api.BrowserSurfaceFactory
import cn.olfact.core.api.BrowserSurfaceHost
import cn.olfact.core.api.OlfactServices
import cn.olfact.player.PlaybackSource
import cn.olfact.player.PlayerPrefs
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserFragmentLifecycleTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private var original: BrowserSurfaceFactory? = null
    private lateinit var surface: Page
    private val url = "https://example.com/lifecycle.mp4"

    private class Page(context: Context) : BrowserSurface by DefaultBrowserSurface(context) {
        lateinit var host: BrowserSurfaceHost
        lateinit var deliver: (String) -> Unit
        var address = ""
        var reloads = 0
        private val page = View(context)
        override fun createView(host: BrowserSurfaceHost): View {
            this.host = host
            return page
        }
        override fun loadUrl(url: String) { address = url }
        override fun url() = address
        override fun reload() { reloads++ }
        override fun evaluateJavascript(script: String, callback: (String) -> Unit) { deliver = callback }
    }

    @Before fun setup() {
        AppSettings.init(context)
        AppSettings.reset()
        BrowserSession.resetForTest()
        SurfaceCache.destroyCurrent()
        RuntimeFlags.reloadPagesOnResume = false
        original = OlfactServices.browserSurfaceFactory
        OlfactServices.browserSurfaceFactory = BrowserSurfaceFactory { Page(context).also { surface = it } }
    }

    @After fun cleanup() {
        OlfactServices.browserSurfaceFactory = original
        ActiveSurface.current?.let { ActiveSurface.clear(it) }
        SurfaceCache.destroyCurrent()
        RuntimeFlags.reloadPagesOnResume = false
        BrowserSession.resetForTest()
        AppSettings.reset()
    }

    @Test fun sourceCaptureSurvivesPauseAndUsesOnlySmallExtras() {
        val page = Page(context).apply { address = url }
        ActiveSurface.attach(page)
        val intent = SourceViewActivity.newIntent(context, url, "a".repeat(600_000))
        ActiveSurface.clear(page)
        val source = Robolectric.buildActivity(SourceViewActivity::class.java, intent).setup().get()
        page.deliver("\"<html>dynamic</html>\"")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(intent.extras!!.keySet().all { intent.getStringExtra(it).orEmpty().length <= 512 })
        val root = source.findViewById<ViewGroup>(android.R.id.content)
        assertTrue(root.descendants.filterIsInstance<TextView>().any { it.text.contains("<html>dynamic</html>") })
    }

    @Test fun overlayReturnAppliesSettingsOnceAndRemovesDisabledActions() {
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val fm = main.supportFragmentManager
        shadowOf(Looper.getMainLooper()).idle()
        Nav.openTab(BrowserSession.open(url, "视频").id)
        fm.executePendingTransactions()
        shadowOf(Looper.getMainLooper()).idle()
        val browser = Nav.current() as BrowserFragment
        val container = browser.requireView().findViewById<ViewGroup>(R.id.surfaceContainer)
        container.layout(0, 0, 800, 1000)
        val button = container.children.first { it.contentDescription == "翻译选中文字" }
        fun select() = surface.host.onSelectionChanged("测试", 10f, 20f, 60f, 40f)
        select()
        assertEquals(View.VISIBLE, button.visibility)
        val key = PlaybackSource(url, pageUrl = url, referer = url).resumeKey
        val prefs = PlayerPrefs(context)
        prefs.savePosition(key, 75_000L)
        try {
            surface.host.onPageFinished(url)
            fun banner() = container.children.filterIsInstance<TextView>().any { it.text.contains("1:15") }
            assertTrue(banner())
            Nav.push(Fragment())
            fm.executePendingTransactions()
            AppSettings.set(K.AI_SELECTION, false)
            AppSettings.set(K.CONTINUE_PLAY, false)
            RuntimeFlags.reloadPagesOnResume = true
            browser.applyPendingPageConfig()
            assertTrue(RuntimeFlags.reloadPagesOnResume)
            fm.popBackStackImmediate()
            assertEquals(View.GONE, button.visibility)
            assertFalse(banner())
            select()
            assertEquals(View.GONE, button.visibility)
            browser.applyPendingPageConfig()
            assertEquals(1, surface.reloads)
        } finally {
            prefs.clearPosition(key)
        }
    }
}
