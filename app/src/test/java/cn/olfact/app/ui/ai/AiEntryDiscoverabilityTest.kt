package cn.olfact.app.ui.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import cn.olfact.app.MainActivity
import cn.olfact.app.R
import cn.olfact.app.data.ActiveSurface
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.K
import cn.olfact.app.ui.browser.BrowserFragment
import cn.olfact.app.ui.browser.SurfaceCache
import cn.olfact.core.api.BrowserSurface
import cn.olfact.core.api.BrowserSurfaceFactory
import cn.olfact.core.api.BrowserSurfaceHost
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.uikit.UrlBar
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * AI 入口回归：此前「AI 翻译本页」默认关闭，且 AI 按钮只在长按网页菜单底部，
 * 用户找不到。现在：
 * - 浏览器右下角有 AI 按钮（实底圆形，深色网页上也看得见），点按弹出 总结/翻译/对话/设置；
 * - AI_TRANSLATE 默认开启；
 * - 工具箱里也有 AI 总结/翻译/对话；
 * - 从空白页/错误页换绑到有 URL 的缓存页后，按钮可见性跟着同步；
 * - 抓正文期间离开页面/换标签/页面跳转时丢弃旧快照；没抓到正文/选区时留在原页提示。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class AiEntryDiscoverabilityTest {

    private var originalFactory: BrowserSurfaceFactory? = null

    private val appContext: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        AppSettings.init(ApplicationProvider.getApplicationContext())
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

    private fun allTexts(root: View): List<String> {
        val out = ArrayList<String>()
        fun walk(v: View) {
            if (v is TextView) out += v.text.toString()
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    private fun newMain(): MainActivity {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idleMain()
        activity.supportFragmentManager.executePendingTransactions()
        idleMain()
        return activity
    }

    private fun openBrowserTab(main: MainActivity, url: String, title: String = "页面"): BrowserFragment {
        val tab = if (url.isBlank()) BrowserSession.open(null, title) else BrowserSession.open(url, title)
        cn.olfact.app.nav.Nav.openTab(tab.id)
        idleMain()
        main.supportFragmentManager.executePendingTransactions()
        idleMain()
        return cn.olfact.app.nav.Nav.current() as BrowserFragment
    }

    /** Robolectric 下用可控的轻量渲染器替代真实 WebView（SurfaceCache/换绑行为一致）。 */
    private class FakeSurface(context: Context) : BrowserSurface {
        private val content = View(context)
        var currentUrl: String = ""
        var destroyed = false
        var lastScript: String? = null
        var scriptResult: String = ""

        override fun createView(host: BrowserSurfaceHost): View = content
        override fun view(): View = content
        override fun loadUrl(url: String) {
            currentUrl = url
        }

        override fun reload() {}
        override fun stopLoading() {}
        override fun canGoBack(): Boolean = false
        override fun goBack() {}
        override fun canGoForward(): Boolean = false
        override fun goForward() {}
        override fun title(): String? = null
        override fun url(): String? = currentUrl
        override fun destroy() {
            destroyed = true
        }

        override fun findAll(text: String) {}
        override fun findNext(forward: Boolean) {}
        override fun clearFind() {}
        override fun evaluateJavascript(script: String, callback: (String) -> Unit) {
            lastScript = script
            callback(scriptResult)
        }
    }

    @Test
    fun aiTranslateAndSummaryAreOnByDefault() {
        assertTrue("网页总结默认开启", AppSettings.get(K.AI_SUMMARY))
        assertTrue("整页翻译必须默认开启，否则入口会消失", AppSettings.get(K.AI_TRANSLATE))
        assertTrue("划词翻译默认开启", AppSettings.get(K.AI_SELECTION))
    }

    @Test
    fun browserShowsAiFloatingButtonAndClickListsSummaryAndTranslate() {
        val main = newMain()
        // 直接进浏览器页（有网页时按钮才显示）。
        val tab = BrowserSession.open("https://example.com/article", "示例文章")
        cn.olfact.app.nav.Nav.openTab(tab.id)
        idleMain()
        main.supportFragmentManager.executePendingTransactions()
        idleMain()
        val browser = cn.olfact.app.nav.Nav.current() as? BrowserFragment
        assertNotNull("应进入浏览器页", browser)
        val button = browser!!.requireView().findViewWithTag<View>(BrowserFragment.AI_ENTRY_TAG)
        assertNotNull("浏览器右下角应有 AI 按钮", button)
        assertEquals("有网页时应可见", View.VISIBLE, button!!.visibility)
        assertFloatingButtonHasSolidFill(button, main)

        button.performClick()
        idleMain()
        // AnchoredMenu 用 PopupWindow；取它的 contentView 文本。
        val content = currentPopupContent()
        assertNotNull("点 AI 按钮应弹出菜单", content)
        val texts = allTexts(content!!)
        assertTrue("菜单应有 AI 总结本页：$texts", texts.contains("AI 总结本页"))
        assertTrue("菜单应有 AI 翻译本页：$texts", texts.contains("AI 翻译本页"))
        // 整页双语对照是单独的入口（逐段注入页面），不能替代上面的「AI 翻译本页」。
        assertTrue("菜单应有整页双语对照：$texts", texts.contains("整页双语对照"))
        assertTrue("菜单应有 AI 助手对话：$texts", texts.contains("AI 助手对话"))
        assertTrue("菜单应有 AI 设置：$texts", texts.contains("AI 设置"))
    }

    /**
     * 悬浮按钮不能再用透明 ripple + 深色图标（深色网页上看不见）：
     * 背景必须是带不透明卡片色圆形实底的 RippleDrawable，并带轻阴影、能接受点击。
     */
    private fun assertFloatingButtonHasSolidFill(button: View, activity: MainActivity) {
        val background = button.background
        assertTrue(
            "AI 按钮应有可按压的实底背景（RippleDrawable）：${background?.javaClass}",
            background is RippleDrawable,
        )
        assertTrue("AI 按钮应有轻阴影", button.elevation > 0f)
        assertTrue("AI 按钮仍可点击", button.isClickable)

        val size = if (button.width > 0) button.width else (44 * activity.resources.displayMetrics.density).toInt()
        button.measure(
            View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY),
        )
        button.layout(0, 0, size, size)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        button.draw(Canvas(bitmap))
        // 圆心水平线靠左、图标 padding 之外的像素：应是完全不透明的卡片色。
        val pixel = bitmap.getPixel(size / 10, size / 2)
        val expected = ContextCompat.getColor(activity, cn.olfact.app.R.color.card)
        assertEquals("AI 按钮圆形实底应为卡片色（不能是透明底）", expected, pixel)
        bitmap.recycle()
    }

    @Test
    fun cachedTabRebindRestoresAiButtonVisibility() {
        val created = ArrayList<FakeSurface>()
        OlfactServices.browserSurfaceFactory = BrowserSurfaceFactory {
            FakeSurface(appContext).also { created += it }
        }
        val main = newMain()
        val page = BrowserSession.open("https://example.com/cached", "缓存页")
        cn.olfact.app.nav.Nav.openTab(page.id)
        idleMain()
        main.supportFragmentManager.executePendingTransactions()
        idleMain()
        val browser = cn.olfact.app.nav.Nav.current() as? BrowserFragment
        assertNotNull("应进入浏览器页", browser)
        val button = browser!!.requireView().findViewWithTag<View>(BrowserFragment.AI_ENTRY_TAG)!!
        assertEquals("有 URL 的页面应显示 AI 按钮", View.VISIBLE, button.visibility)

        // 打开第二个有 URL 的标签并换绑：同一个 BrowserFragment，旧页进入 SurfaceCache。
        val second = BrowserSession.open("https://example.com/second", "第二页")
        cn.olfact.app.nav.Nav.openTab(second.id)
        idleMain()
        main.supportFragmentManager.executePendingTransactions()
        idleMain()
        assertSame("换绑标签不应重建 Fragment", browser, cn.olfact.app.nav.Nav.current())
        assertEquals("有 URL 的第二页应显示 AI 按钮", View.VISIBLE, button.visibility)

        // 再回缓存页：命中缓存（不 load、不触发 onPageStarted），按钮必须保持显示。
        browser.showTab(page.id)
        idleMain()
        assertEquals("缓存换绑回有 URL 的页后按钮应恢复 VISIBLE", View.VISIBLE, button.visibility)
        assertEquals("回到缓存页不应新建渲染器", 2, created.size)
    }

    @Test
    fun blankNewTabShowsHomeAndUrlTabShowsBrowserWithAiButton() {
        OlfactServices.browserSurfaceFactory = BrowserSurfaceFactory { FakeSurface(appContext) }
        val main = newMain()
        val blank = BrowserSession.open(null, "")
        cn.olfact.app.nav.Nav.openTab(blank.id)
        idleMain()
        main.supportFragmentManager.executePendingTransactions()
        idleMain()
        val browser = cn.olfact.app.nav.Nav.current() as? BrowserFragment
        assertNotNull("空白新标签页应在浏览器内嵌主页，而不是清掉返回栈", browser)
        assertEquals(
            "空白标签应显示内嵌主页容器",
            View.VISIBLE,
            browser!!.requireView().findViewById<View>(cn.olfact.app.R.id.homeHost).visibility
        )
        // 空白标签在后台拿到 URL（例如外部入口/恢复）后打开：进入浏览器并显示 AI 按钮。
        blank.url = "https://example.com/resumed"
        cn.olfact.app.nav.Nav.openTab(blank.id)
        idleMain()
        main.supportFragmentManager.executePendingTransactions()
        idleMain()
        assertEquals(
            "有 URL 后应切回网页容器",
            View.GONE,
            browser.requireView().findViewById<View>(cn.olfact.app.R.id.homeHost).visibility
        )
        val button = browser.requireView().findViewWithTag<View>(BrowserFragment.AI_ENTRY_TAG)!!
        assertEquals("有 URL 的页面应显示 AI 按钮", View.VISIBLE, button.visibility)
    }

    @Test
    fun aiFloatingButtonHonorsVisibilitySettingImmediatelyOnReturn() {
        OlfactServices.browserSurfaceFactory = BrowserSurfaceFactory { FakeSurface(appContext) }
        val main = newMain()
        val browser = openBrowserTab(main, "https://example.com/ai-button")
        val button = browser.requireView().findViewWithTag<View>(BrowserFragment.AI_ENTRY_TAG)!!
        assertEquals(View.VISIBLE, button.visibility)

        AppSettings.set(K.AI_FAB_VISIBLE, false)
        browser.applyPendingPageConfig()
        idleMain()
        assertEquals("关闭开关后 AI 按钮应立即隐藏", View.GONE, button.visibility)

        AppSettings.set(K.AI_FAB_VISIBLE, true)
        browser.applyPendingPageConfig()
        idleMain()
        assertEquals("重新开启后 AI 按钮应恢复", View.VISIBLE, button.visibility)
    }

    @Test
    fun homeSlotExitsCurrentPageWithoutAddingTabs() {
        OlfactServices.browserSurfaceFactory = BrowserSurfaceFactory { FakeSurface(appContext) }
        val main = newMain()
        val browser = openBrowserTab(main, "https://example.com/home-slot", "示例")
        val tab = BrowserSession.current()!!
        val beforeCount = BrowserSession.tabs.size

        browser.exitToHomePage()
        idleMain()
        main.supportFragmentManager.executePendingTransactions()
        idleMain()

        assertEquals("主页键不应新增标签", beforeCount, BrowserSession.tabs.size)
        assertEquals("主页键应保留原标签但清空网页地址", "", tab.url)
        assertEquals("当前标签不变", tab.id, BrowserSession.current()?.id)
        assertEquals(
            "退出网页后应显示标签内嵌主页",
            View.VISIBLE,
            browser.requireView().findViewById<View>(R.id.homeHost).visibility
        )
        assertEquals(
            "顶部标题应回到主页",
            "主页",
            browser.requireView().findViewById<TextView>(R.id.topBarTitle).text.toString()
        )
    }

    @Test
    fun topBarTitleOpensAddressAndLongPressOffersCopyLink() {
        OlfactServices.browserSurfaceFactory = BrowserSurfaceFactory { FakeSurface(appContext) }
        val main = newMain()
        val url = "https://example.com/top-bar"
        val browser = openBrowserTab(main, url, "顶部栏示例")
        val root = browser.requireView()
        val title = root.findViewById<TextView>(R.id.topBarTitle)
        val topBar = root.findViewById<View>(R.id.topBar)
        val addressBar = root.findViewById<View>(R.id.addressBar)

        assertEquals("顶部应显示页面标题", "顶部栏示例", title.text.toString())
        assertEquals(View.VISIBLE, topBar.visibility)
        assertEquals(View.GONE, addressBar.visibility)

        assertTrue("标题应支持长按", title.performLongClick())
        idleMain()
        val popupTexts = allTexts(currentPopupContent()!!)
        assertTrue("顶部长按菜单应提供复制链接：$popupTexts", popupTexts.contains("复制链接"))
        cn.olfact.core.uikit.AnchoredMenu.dismiss()
        idleMain()

        title.performClick()
        idleMain()
        assertEquals("点标题应切到地址输入", View.GONE, topBar.visibility)
        assertEquals(View.VISIBLE, addressBar.visibility)
        assertEquals(url, root.findViewById<UrlBar>(R.id.urlBar).text())
    }

    @Test
    fun captureIsDiscardedWhenUserLeavesPageOrPageChanges() {
        val created = ArrayList<FakeSurface>()
        OlfactServices.browserSurfaceFactory = BrowserSurfaceFactory {
            FakeSurface(appContext).also { created += it }
        }
        val main = newMain()
        val tab = BrowserSession.open("https://example.com/article", "文章")
        cn.olfact.app.nav.Nav.openTab(tab.id)
        idleMain()
        main.supportFragmentManager.executePendingTransactions()
        idleMain()
        val surface = created.last()
        ActiveSurface.attach(surface)
        val entryUrl = tab.url

        assertTrue(
            "仍是原渲染器、原标签页与原地址 → 可以进入会话",
            AiActions.entryStillCurrent(main, surface, tab.id, entryUrl),
        )

        // 用户返回/切页：真实 WebBrowserSurface 的 attachHost(null) 会清掉 ActiveSurface。
        ActiveSurface.clear(surface)
        assertFalse(
            "离开原渲染器后抓取结果应丢弃，不 push 会话",
            AiActions.entryStillCurrent(main, surface, tab.id, entryUrl),
        )
        ActiveSurface.attach(surface)

        // 切到别的标签页。
        BrowserSession.open("https://example.com/other", "另一页")
        assertFalse(
            "切标签后应丢弃旧页抓取结果",
            AiActions.entryStillCurrent(main, surface, tab.id, entryUrl),
        )

        // 回到原标签，但入口页面已跳转。
        BrowserSession.select(tab.id)
        tab.url = "https://example.com/changed"
        assertFalse(
            "入口页面已跳转时应丢弃旧页抓取结果",
            AiActions.entryStillCurrent(main, surface, tab.id, entryUrl),
        )

        // 恢复原地址，但当前页面已不是浏览器（Nav.current 变了）。
        tab.url = entryUrl
        cn.olfact.app.nav.Nav.push(cn.olfact.app.ui.tools.ToolsFragment())
        idleMain()
        main.supportFragmentManager.executePendingTransactions()
        idleMain()
        assertFalse(
            "已离开浏览器页时应丢弃抓取结果",
            AiActions.entryStillCurrent(main, surface, tab.id, entryUrl),
        )
        val tools = cn.olfact.app.nav.Nav.current() as cn.olfact.app.ui.tools.ToolsFragment
        assertTrue(AiActions.entryStillCurrent(main, surface, tab.id, entryUrl, tools))
        val depth = main.supportFragmentManager.backStackEntryCount
        AiActions.openAssistant(main, AiMode.CHAT)
        idleMain()
        main.supportFragmentManager.executePendingTransactions()
        assertTrue(cn.olfact.app.nav.Nav.current() is AiAssistantFragment)
        assertTrue(main.supportFragmentManager.popBackStackImmediate())
        assertSame(tools, cn.olfact.app.nav.Nav.current())
        assertEquals(depth, main.supportFragmentManager.backStackEntryCount)
    }

    @Test
    fun disabledSelectionRejectsDirectEntryBeforeConfiguration() {
        val main = newMain()
        AppSettings.set(K.AI_SELECTION, false)
        AiActions.openAssistant(main, AiMode.TRANSLATE_SELECTION, "selected")
        assertEquals("已在设置里关闭「划词翻译」", org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun retryUsesOnlyEarlierAnswersAndPreservesQuestionOrder() {
        val failed = AssistantTurn("相同问题")
        val later = AssistantTurn("相同问题", "第二条回答")
        val next = AssistantTurn("继续")
        val turns = listOf(failed, later, next)
        assertTrue(turns.historyBefore(failed).isEmpty())
        assertEquals(listOf("相同问题", "第二条回答"), turns.historyBefore(next).map { it.content })
        failed.answer = "重试回答"
        assertEquals(listOf("相同问题", "重试回答", "相同问题", "第二条回答"), turns.historyBefore(next).map { it.content })
    }

    @Test
    fun emptyCaptureStaysOnPageButChatStillEnters() {
        assertEquals(AiActions.NO_PAGE_CONTENT_MESSAGE, AiActions.captureBlockMessage(AiMode.SUMMARY, null))
        assertEquals(AiActions.NO_PAGE_CONTENT_MESSAGE, AiActions.captureBlockMessage(AiMode.TRANSLATE_PAGE, "  "))
        assertEquals(null, AiActions.captureBlockMessage(AiMode.SUMMARY, "正文"))
        assertEquals(null, AiActions.captureBlockMessage(AiMode.TRANSLATE_PAGE, "正文"))
        assertEquals("CHAT 没有正文也能进入", null, AiActions.captureBlockMessage(AiMode.CHAT, null))
        assertEquals(AiActions.NO_SELECTION_MESSAGE, AiActions.captureBlockMessage(AiMode.TRANSLATE_SELECTION, null))
        assertEquals(null, AiActions.captureBlockMessage(AiMode.TRANSLATE_SELECTION, "选中的文字"))
    }

    @Test
    fun selectionContextOnlyUsesEntrySnapshotForSelectionMode() {
        // SUMMARY / TRANSLATE_PAGE / CHAT 会话里带入的 preset 是整页正文，不能当「选中的文字」。
        assertEquals(null, selectionContextFor(AiMode.SUMMARY, "整页正文快照", null))
        assertEquals(null, selectionContextFor(AiMode.TRANSLATE_PAGE, "整页正文快照", null))
        assertEquals(null, selectionContextFor(AiMode.CHAT, "整页正文快照", null))
        // 只有划词入口带入的快照/seedText 才是选区。
        assertEquals("选中的文字", selectionContextFor(AiMode.TRANSLATE_SELECTION, "选中的文字", null))
        assertEquals("选中的文字", selectionContextFor(AiMode.TRANSLATE_SELECTION, null, "选中的文字"))
        // 非划词入口若显式传了 seedText，才作为选区；否则视为没有选区。
        assertEquals("显式选区", selectionContextFor(AiMode.SUMMARY, "整页正文快照", "显式选区"))
        assertEquals(null, selectionContextFor(AiMode.SUMMARY, "整页正文快照", "  "))

        assertTrue("划词翻译也需要页面/选区上下文", requiresPageForTask(AiMode.TRANSLATE_SELECTION))
        assertTrue(requiresPageForTask(AiMode.SUMMARY))
        assertTrue(requiresPageForTask(AiMode.TRANSLATE_PAGE))
        assertFalse("CHAT 不要求页面上下文", requiresPageForTask(AiMode.CHAT))
    }

    /** 反射读 AnchoredMenu 的 PopupWindow（它不暴露 getter）；只是测试辅助。 */
    private fun currentPopupContent(): View? = runCatching {
        val field = cn.olfact.core.uikit.AnchoredMenu::class.java.getDeclaredField("current")
        field.isAccessible = true
        val popup = field.get(cn.olfact.core.uikit.AnchoredMenu) as? android.widget.PopupWindow
        popup?.contentView
    }.getOrNull()
}
