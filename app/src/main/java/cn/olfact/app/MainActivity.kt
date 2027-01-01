package cn.olfact.app

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.AppLog
import cn.olfact.app.data.AppPrivacy
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.BookmarkStore
import cn.olfact.app.data.FavoriteStore
import cn.olfact.app.data.HistoryStore
import cn.olfact.app.data.K
import cn.olfact.app.databinding.ActivityMainBinding
import cn.olfact.app.link.LinkExtractor
import cn.olfact.app.link.SearchEngines
import cn.olfact.app.menu.MainMenuSheet
import cn.olfact.app.nav.ChromeAware
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.BottomBarSlots
import cn.olfact.app.ui.HomeFragment
import cn.olfact.app.ui.TabsFragment
import cn.olfact.app.ui.browser.BrowserFragment
import cn.olfact.core.backup.PrivacyCleaner
import cn.olfact.core.uikit.BottomBar
import cn.olfact.core.uikit.SheetPageView

/**
 * 唯一的 Activity：首页 / 浏览 / 设置 / 播放（PiP）都在这里。
 *
 * 它同时是「默认浏览器」的入口：冷启动从 Intent 取 URL，多链接自动拆成多标签。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    /** 站点配置首次读盘完成后的护眼重算回调（AUD-05）：销毁时注销，避免回调到死界面。 */
    private var siteConfigLoadedUnsubscribe: (() -> Unit)? = null

    private val roleLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        toast(if (result.resultCode == RESULT_OK) "已设为默认浏览器" else "未授予默认浏览器角色")
    }

    private val notifyPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        AppLog.i("notify", "通知权限：$granted")
    }

    /** 字体缩放：设置页改完 recreate 后由这里生效（1.0 = 100%）。 */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(cn.olfact.app.ui.common.FontScale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        cn.olfact.app.ui.theme.ThemePalette.apply(this)
        super.onCreate(savedInstanceState)
        // FragmentManager can restore a screen into a fresh process with savedInstanceState != null.
        // Bootstrap the process-local session before any restored BrowserFragment binds its tab.
        if (BrowserSession.tabs.isEmpty()) BrowserSession.restoreIfNeeded(this)
        BrowserSession.ensureTab()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        applyInsets()

        Nav.attach(this, R.id.container)
        setupBottomBar()
        observeChrome()
        // 站点配置是异步读盘的：先起加载，并在读完后再算一次护眼，
        // 否则恢复站点首屏时可能按全局值渲染且没人重算（AUD-05）。
        val siteStore = cn.olfact.web.browser.SiteConfigStore.get(this)
        siteStore.ensureLoaded()
        siteConfigLoadedUnsubscribe = siteStore.whenLoaded {
            if (!isFinishing && !isDestroyed) applyEyeCare()
        }
        applyEyeCare()
        requestNotifyPermissionOnce()
        // 首启协议门禁（E 组）：返回 true 表示「首启并已弹协议」，弹窗浮在首页上、不阻塞初始化，
        // 所以这里只调用一次，不 return。
        runCatching { cn.olfact.app.ui.tools.ProtocolGate.ensure(this) }

        if (savedInstanceState == null) {
            // 先落一个首页作为根页面，再处理外部链接/下载通知。
            // 否则冷启动直接 push 浏览器时，返回栈只有浏览器一项，按返回会把容器清空。
            Nav.openHome()
            supportFragmentManager.executePendingTransactions()
            handleIntent(intent)
            AppLog.i("app", "启动完成，模块：${cn.olfact.core.api.OlfactServices.modules().joinToString { "${it.first}=${it.second}" }}")
        } else {
            // 进程被杀后由外部链接/分享再次拉起：系统给的是**新** intent，恢复的却是旧界面。
            // 之前这里什么都不做，链接被静默丢弃（「设为默认浏览器」后点链接只回到旧页面）。
            // 不能在 onCreate 里直接提交事务（Fragment 状态还在恢复），交给 onPostResume 的队列。
            val handled = savedInstanceState.getString(KEY_HANDLED_INTENT).orEmpty()
            val fromHistory = (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
            if (!fromHistory && intentKey(intent) != handled) pendingIntents.addLast(intent)
        }
    }

    /** 下载通知和桌面搜索小部件靠 extra 区分请求，重建去重时也要计入。 */
    private fun intentKey(intent: Intent?): String {
        intent ?: return ""
        val downloadId = intent.getStringExtra(DOWNLOAD_EXTRA_ID).orEmpty()
        val openFile = intent.getBooleanExtra(DOWNLOAD_EXTRA_OPEN, false)
        val focusSearch = intent.getBooleanExtra(WIDGET_EXTRA_FOCUS_SEARCH, false)
        return "${intent.action}|${intent.data}|${intent.type}|$downloadId|$openFile|$focusSearch"
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // 记住已经处理过的 intent：重建后同一条链接不会再被打开一次。
        outState.putString(KEY_HANDLED_INTENT, intentKey(intent))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // singleTask can receive an intent while FragmentManager is still state-saved.
        if (supportFragmentManager.isStateSaved) pendingIntents.addLast(intent) else handleIntent(intent)
    }

    private val pendingIntents = ArrayDeque<Intent>()

    override fun onPostResume() {
        super.onPostResume()
        while (pendingIntents.isNotEmpty()) handleIntent(pendingIntents.removeFirst())
    }

    override fun onResume() {
        super.onResume()
        // 设置页改「底部栏样式」后回到主界面立即生效，不必重启（含四种槽位变体）。
        val variant = AppSettings.get(K.BOTTOM_STYLE)
        if (currentBottomStyle != null && currentBottomVariant != variant) setupBottomBar()
        applyChromeForCurrent()
    }

    /**
     * 系统内存吃紧时释放离屏标签的 WebView 渲染器（SurfaceCache 最多常驻 3 个后台页）。
     * 被释放的标签仍在 BrowserSession 里，切回时由 BrowserFragment 重新创建渲染器并加载地址；
     * 只释放离屏缓存，当前前台页不动。低端机多标签切来切去时这是最主要的 WebView 内存来源。
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE) {
            runCatching { cn.olfact.app.ui.browser.SurfaceCache.destroyCurrent() }
            AppLog.i("memory", "onTrimMemory($level)：已释放离屏标签渲染器")
        }
    }

    override fun onPause() {
        super.onPause()
        // 设置是入队异步落盘：改完开关立刻划掉应用会丢最后一次改动。退出前尽力刷一次（400ms 上限）。
        if (isFinishing) runCatching { AppSettings.flushBlocking() }
        // 「退出时清除数据」且这次是真的退出：不要先把标签会话写盘、再在 onDestroy 里删。
        val clearOnExit = isFinishing && AppSettings.get(K.PRIVACY_CLEAR_ON_EXIT)
        if (!clearOnExit) BrowserSession.save(this)
        // 历史/书签是 debounce 落盘；退到后台时补一次，降低被杀丢数据的概率。
        if (!clearOnExit) HistoryStore.flush(this)
        BookmarkStore.flush(this)
        FavoriteStore.flush(this)
    }

    override fun onDestroy() {
        // 站点配置读完时的护眼重算不能再回调到已销毁的界面。
        siteConfigLoadedUnsubscribe?.invoke()
        siteConfigLoadedUnsubscribe = null
        // 静态弹层可能持有 Activity，退出前统一收起
        MainMenuSheet.dismiss()
        cn.olfact.app.ui.ai.AiSheet.dismissCurrent()
        cn.olfact.core.uikit.AnchoredMenu.dismiss()
        cn.olfact.app.ui.player.SnifferSheet.dismiss()
        cn.olfact.app.ui.download.AddDownloadSheet.dismiss()
        cn.olfact.app.ui.browser.LongPressSheet.dismiss()

        // 「退出时清除数据」：只在本 Activity 真被销毁（返回键/划掉）时清，
        // 配置变更（旋转、切深色）不能误清。
        // 网页全屏的覆盖层在 Activity 销毁前必须先收：否则自定义视图会挂在一个死窗口上，
        // WebChromeClient 的 custom-view 会话也拿不到 onCustomViewHidden。
        if (::binding.isInitialized && isBrowserFullscreen) exitBrowserFullscreen()
        if (::binding.isInitialized) clearBrowserFullscreen()

        Nav.detach(this)

        if (isFinishing && ::binding.isInitialized && AppSettings.get(K.PRIVACY_CLEAR_ON_EXIT)) {
            // 清理范围补上「标签会话」：否则下次启动会按恢复模式把刚清掉的 URL/标题
            // 以标签形式带回来。同步删 key（commit 回执），不依赖异步 apply。
            val sessionCleared = runCatching { BrowserSession.clearSaved(this) }
                .onFailure { AppLog.w("privacy", "退出清数据：标签会话清理失败：${it.message}") }
            // 关键隐私项（Cookie/WebStorage/历史/播放断点）在主线程同步清完：缓存删除又慢又
            // 可能被系统打断，不能排在它们前面（旧实现清缓存卡住时，后面的 Cookie/历史都没清）。
            val cleared = runCatching {
                PrivacyCleaner(this).clearPrivateData(
                    listOf(
                        PrivacyCleaner.Cleanable {
                            // 历史改走 commit 回执：退出后进程很快被杀也不会读到旧历史。
                            HistoryStore.clearNow(this)
                            HistoryStore.items.size
                        },
                        PrivacyCleaner.Cleanable {
                            cn.olfact.core.api.OlfactServices.playbackHistory?.clearPlaybackHistory() ?: 0
                        },
                        PrivacyCleaner.Cleanable {
                            // 「最近嗅探」也属于浏览痕迹：同步删 key，稍后被杀不会读到旧地址。
                            cn.olfact.app.data.SnifferRecentStore.clearPersisted(this)
                            0
                        },
                    )
                )
            }.onFailure { AppLog.w("privacy", "退出清数据：隐私项清理失败：${it.message}") }
            AppLog.i("privacy", "退出清数据：会话清理=${sessionCleared.isSuccess} 清理=$cleared")
            // WebView 内核缓存清理必须在主线程，且成本很低：这里同步做一次，保证进程被系统
            // 立刻杀掉也不会漏；目录文件删除较重，交给应用级 IO scope。
            runCatching { PrivacyCleaner(this).clearWebViewCache() }
            AppPrivacy.clearCacheAsync(applicationContext)
        }
        super.onDestroy()
        cn.olfact.app.ui.browser.SurfaceCache.destroyCurrent()
    }

    private var fullscreen = false
    private var bottomInset = 0

    /**
     * 网页 HTML5 全屏（`<video>` / Fullscreen API）的宿主。
     *
     * 只允许当前可见渲染器挂载；离屏缓存或别的标签请求时直接拒绝，避免把 A 标签的视频
     * 盖到 B 标签上。退出统一走 [customViewExit]，由渲染器的会话负责回调
     * `onCustomViewHidden` 并收掉覆盖层，保证恰好执行一次。
     */
    private var customViewOwner: cn.olfact.core.api.BrowserSurface? = null
    private var customViewOverlay: android.view.ViewGroup? = null
    private var customViewExit: (() -> Unit)? = null

    fun showBrowserFullscreen(
        owner: cn.olfact.core.api.BrowserSurface,
        view: android.view.View,
        onExit: () -> Unit
    ): Boolean {
        if (!::binding.isInitialized) return false
        if (customViewOverlay != null) return false
        (view.parent as? android.view.ViewGroup)?.removeView(view)
        val overlay = android.widget.FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            keepScreenOn = true
            isClickable = true
        }
        overlay.addView(view, android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT
        ))
        binding.root.addView(overlay, android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT
        ))
        customViewOwner = owner
        customViewOverlay = overlay
        customViewExit = onExit
        // 菜单「全屏」已经藏过系统栏；这里统一按当前 fullscreen 状态重设，退出时同一规则恢复。
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = systemBarsBehaviorForSettings()
            hide(WindowInsetsCompat.Type.systemBars())
        }
        AppLog.i("ui", "网页全屏：进入")
        return true
    }

    /** 返回键 / 返回手势：先退出网页全屏。返回 true 表示这次返回已被消费。 */
    fun exitBrowserFullscreen(): Boolean {
        val exit = customViewExit ?: return false
        exit()
        // 退出请求可能已不属于当前会话而没有真正收尾；兜底摘除，避免下次返回键被重复吞掉。
        if (customViewExit != null) clearBrowserFullscreen()
        return true
    }

    /** 渲染器主动结束（退出按钮、页面导航、切标签、销毁）：只由拥有者摘除覆盖层。 */
    fun hideBrowserFullscreen(owner: cn.olfact.core.api.BrowserSurface) {
        if (customViewOwner !== owner) return
        clearBrowserFullscreen()
    }

    /** 网页全屏的最终收尾：摘掉覆盖层并按菜单「全屏」的当前状态恢复系统栏。 */
    fun clearBrowserFullscreen() {
        val overlay = customViewOverlay
        val hadPresentation = overlay != null || customViewExit != null
        customViewOwner = null
        customViewOverlay = null
        customViewExit = null
        // 没有在展示时直接返回：否则每次 Activity 销毁都会多打一条日志并强制显示系统栏。
        if (!hadPresentation) return
        if (overlay != null && ::binding.isInitialized) {
            (overlay.getChildAt(0)?.parent as? android.view.ViewGroup)?.removeView(overlay.getChildAt(0))
            binding.root.removeView(overlay)
            overlay.removeAllViews()
        }
        if (::binding.isInitialized) {
            if (fullscreen) {
                WindowCompat.getInsetsController(window, window.decorView)
                    .hide(WindowInsetsCompat.Type.systemBars())
            } else {
                WindowCompat.getInsetsController(window, window.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
        }
        AppLog.i("ui", "网页全屏：退出")
    }

    val isBrowserFullscreen: Boolean get() = customViewOverlay != null
    private var currentBottomStyle: BottomBar.Style? = null
    private var currentBottomVariant: String? = null
    private var eyeCareOverlay: android.view.View? = null

    /** 主菜单「全屏」：隐藏/恢复系统栏（上滑可临时唤出）。 */
    fun toggleFullscreen() {
        fullscreen = !fullscreen
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (fullscreen) {
            controller.systemBarsBehavior = systemBarsBehaviorForSettings()
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
        AppLog.i("ui", "全屏：$fullscreen")
    }

    /**
     * 「全屏上滑」开关（FULLSCREEN_SCROLL）：开启时上滑临时唤出系统栏（沉浸式，几秒后自动隐藏），
     * 关闭时退出沉浸、系统栏上滑后常驻——原版外观手势里的同一项。
     */
    private fun systemBarsBehaviorForSettings(): Int =
        if (AppSettings.get(K.FULLSCREEN_SCROLL)) {
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        }

    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
            bottomInset = maxOf(bars.bottom, keyboard.bottom)
            binding.contentColumn.updatePadding(left = bars.left, right = bars.right)
            binding.container.updatePadding(top = bars.top)
            binding.bottomBar.updatePadding(bottom = bottomInset)
            // 底栏隐藏时（设置/列表页）内容区要自己让出导航栏/手势条，否则最后一行被挡住。
            updateContainerBottomInset()
            insets
        }
    }

    private fun updateContainerBottomInset() {
        if (!::binding.isInitialized) return
        val visible = binding.bottomBar.visibility == android.view.View.VISIBLE
        binding.container.updatePadding(bottom = if (visible) 0 else bottomInset)
    }

    private fun setupBottomBar() {
        val variant = AppSettings.get(K.BOTTOM_STYLE)
        val style = if (variant == "icon") BottomBar.Style.ICON_ONLY else BottomBar.Style.PILL
        currentBottomStyle = style
        currentBottomVariant = variant
        // 五槽对齐原版 view_stub_browser_bottom1..4：间距/尺寸照抄，
        // 只按设置切换槽位顺序（原版就是用 4 份 layout 表达 4 种底栏）。
        // 槽位表在 BottomBarSlots：一份定义 + 四种变体的 id 顺序，
        // 不再三段 listOf 复制粘贴（间距/图标只在一处维护）。
        val items = BottomBarSlots.of(variant)
        binding.bottomBar.configure(items, style)
        binding.bottomBar.onSelect = { id ->
            when (id) {
                "home" -> {
                    when (val f = Nav.current()) {
                        // Via 的第三格是「主页」：在网页里点它直接退出当前网页，回到该标签内嵌的
                        // 主页（标签数不变）；已在主页时回到顶部，不重建页面。
                        is BrowserFragment -> f.exitToHomePage()
                        is HomeFragment -> f.scrollToTop()
                        else -> Nav.goHome()
                    }
                }
                "back" -> when (val f = Nav.current()) {
                    is BrowserFragment -> f.goBack()
                    is HomeFragment -> f.scrollToTop()
                    else -> Nav.pop()
                }
                "refresh" -> when (val f = Nav.current()) {
                    is BrowserFragment -> f.refreshOrForward()
                    is HomeFragment -> f.refresh()
                    is TabsFragment -> f.refresh()
                }
                // 原版标题胶囊 = 地址/搜索入口：把焦点交给当前页的输入框，而不是打开标签页
                "search" -> openSearch()
                "tabs" -> Nav.toggle(TabsFragment())
                "menu" -> {
                    // 抽屉是压在页面上的覆盖层：先收起再弹主菜单，
                    // 否则主菜单里的页面会叠在抽屉上，返回时又把抽屉翻出来。
                    if (Nav.current() is TabsFragment) Nav.pop()
                    MainMenuSheet.toggle(this)
                }
            }
        }
        // 长按与原版一致：首页回首页顶部、刷新强制重载、胶囊出当前页链接菜单、
        // 标签数出「新建 / 清除其它 / 清除全部」、菜单长按直开设置。
        // Via 五槽（默认）的长按按 Via 7.6.1 默认偏好表：后退→回页顶、前进→回页底、
        // 新建→地址输入、标签数→新建标签、菜单→关闭当前标签。
        // 其余三种旧排列沿用 6.82 的长按表，避免老用户操作习惯突变。
        binding.bottomBar.onLongSelect = { id, anchor ->
            if (BottomBarSlots.isViaVariant(currentBottomVariant)) {
                when (id) {
                    "back" -> scrollCurrentToTop()
                    "refresh" -> scrollCurrentToBottom()
                    "tabs" -> newTab()
                    "menu" -> closeCurrentTab()
                    "home" -> when (val f = Nav.current()) {
                        is BrowserFragment -> f.scrollToTop()
                        is HomeFragment -> f.scrollToTop()
                        else -> Unit
                    }
                    "search" -> MainMenuSheet.showLinkActions(this, anchor)
                }
            } else {
                when (id) {
                    "home" -> (Nav.current() as? HomeFragment)?.scrollToTop()
                    "back" -> when (val f = Nav.current()) {
                        is BrowserFragment -> f.goBack()
                        is TabsFragment -> Nav.pop()
                        else -> Unit
                    }
                    "refresh" -> when (val f = Nav.current()) {
                        is BrowserFragment -> f.reload()
                        is HomeFragment -> f.refresh()
                        is TabsFragment -> f.refresh()
                    }
                    "search" -> MainMenuSheet.showLinkActions(this, anchor)
                    "tabs" -> MainMenuSheet.showTabActions(this, anchor)
                    "menu" -> Nav.toggleOverlay(cn.olfact.app.ui.settings.SettingsFragment())
                }
            }
        }
        refreshBottomBar()
    }

    /** 新建一个空白标签并切过去（Via 第三格）。已在标签页抽屉里时先收起抽屉。 */
    private fun newTab() {
        if (Nav.current() is TabsFragment) Nav.pop()
        val tab = BrowserSession.openBlank(reuseBlank = false)
        Nav.openTab(tab.id)
        refreshBottomBar()
    }

    /**
     * 关闭当前标签页（Via 菜单长按）。
     *
     * 最后一个标签不真的关空：BrowserSession.close 会补一个空白页，这里直接刷新界面。
     * 在标签页抽屉里长按菜单，则先回到当前页再关。
     */
    private fun closeCurrentTab() {
        if (Nav.current() is TabsFragment) Nav.pop()
        val current = BrowserSession.current()
        if (current == null) {
            toast("没有可关闭的标签页")
            return
        }
        BrowserSession.close(current.id)
        val next = BrowserSession.current()
        when (val f = Nav.current()) {
            is BrowserFragment -> if (next != null) f.showTab(next.id)
            is HomeFragment -> if (next != null && next.url.isNotBlank()) Nav.openTab(next.id)
            else -> if (next != null) Nav.openTab(next.id)
        }
        refreshBottomBar()
    }

    /** 长按后退：当前页滚到顶部（Via `keyback=2`）。 */
    private fun scrollCurrentToTop() {
        when (val f = Nav.current()) {
            is BrowserFragment -> f.scrollToTop()
            is HomeFragment -> f.scrollToTop()
            is TabsFragment -> Unit
            else -> Unit
        }
    }

    /** 长按前进：当前页滚到底部（Via `keyforward=3`）。 */
    private fun scrollCurrentToBottom() {
        when (val f = Nav.current()) {
            is BrowserFragment -> f.scrollToBottom()
            is HomeFragment -> f.scrollToBottom()
            else -> Unit
        }
    }

    /** 底栏标题胶囊的统一入口：首页/浏览器聚焦搜索框，其它页回首页并聚焦。 */
    private fun openSearch() {
        // 标签页是覆盖层：先收起，别为了聚焦搜索框把底下的浏览器重建掉。
        if (Nav.current() is TabsFragment) Nav.pop()
        when (val f = Nav.current()) {
            is HomeFragment -> f.focusSearch()
            is BrowserFragment -> f.focusUrlBar()
            else -> {
                // 设置/下载等页面：回首页再聚焦搜索框。
                // 注意 openHome() 是 POP_BACK_STACK_INCLUSIVE：整个返回栈会被清掉，
                // 回首页后按返回是退出应用（与原版一致），不是回设置页。
                Nav.openHome()
                (Nav.current() as? HomeFragment)?.focusSearch()
            }
        }
    }

    /** 护眼模式：全屏叠一层 10% 暖色，不拦截触摸。 */
    fun applyEyeCare(enabled: Boolean = AppSettings.get(K.EYE_CARE)) {
        if (!::binding.isInitialized) return
        // 站点配置可能刚读盘完成：先确保缓存已就绪，避免把「还没加载」当成「跟随全局」。
        runCatching { cn.olfact.web.browser.SiteConfigStore.get(this).ensureLoaded() }
        // 站点级覆盖：当前页显式开启/关闭优先于全局。没有页面时跟随全局。
        val effective = runCatching {
            val url = BrowserSession.current()?.url?.takeIf { it.startsWith("http", true) } ?: return@runCatching null
            cn.olfact.web.browser.SiteConfigStore.get(this).configFor(url)?.eyeCareEnabled
        }.getOrNull() ?: enabled
        if (effective && eyeCareOverlay == null) {
            val overlay = android.view.View(this).apply {
                setBackgroundColor(0x1AFFB74D)
                isClickable = false
                isFocusable = false
            }
            binding.root.addView(
                overlay,
                android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            eyeCareOverlay = overlay
        } else if (!effective) {
            eyeCareOverlay?.let { binding.root.removeView(it) }
            eyeCareOverlay = null
        }
    }

    /** Android 13+ 通知权限：只主动问一次，拒绝后不再骚扰（可去系统设置里改）。 */
    private fun requestNotifyPermissionOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        val prefs = getSharedPreferences("olfact_ui", MODE_PRIVATE)
        if (prefs.getBoolean("notify_asked", false)) return
        prefs.edit().putBoolean("notify_asked", true).apply()
        notifyPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    /** 设置页改「底部栏样式」后立即重建底栏，不重启 Activity。 */
    fun applyBottomBarStyle() {
        if (!::binding.isInitialized) return
        setupBottomBar()
        applyChromeForCurrent()
    }

    /** 底栏随当前页面更新：胶囊显示页面标题，第四格显示标签数，第二格是刷新/前进。 */
    fun refreshBottomBar() {
        cn.olfact.app.ui.browser.SurfaceCache.retainTabs(BrowserSession.tabs.mapTo(mutableSetOf()) { it.id })
        if (!::binding.isInitialized) return
        val current = Nav.current()
        val browser = current as? BrowserFragment
        val onTabs = current is TabsFragment
        val forwardVariant = BottomBarSlots.isForwardVariant(currentBottomVariant)
        // 「前进后退」变体在浏览器里始终显示前进（无历史时点击会刷新）；在首页则必须是刷新，
        // 后退槽也换成首页图标，否则首页会出现一个死“后退”和一个实际是刷新的“前进”。
        val refreshIcon = when {
            forwardVariant && browser != null -> R.drawable.orig_b_forward
            browser?.canGoForward() == true -> R.drawable.orig_b_forward
            else -> R.drawable.orig_b_refresh
        }
        binding.bottomBar.setIcon("refresh", refreshIcon)
        binding.bottomBar.setDescription(
            "refresh",
            if (refreshIcon == R.drawable.orig_b_forward) "前进，无前进历史时刷新" else "刷新"
        )
        if (forwardVariant) {
            // 抽屉打开时底栏仍可见：后退槽必须显示「关闭抽屉」，否则图标写主页、
            // 实际动作只是收起抽屉，看起来像按钮坏了。
            binding.bottomBar.setIcon(
                "back",
                when {
                    browser != null -> R.drawable.orig_b_back
                    onTabs -> R.drawable.orig_b_back
                    else -> R.drawable.orig_b_home
                }
            )
            binding.bottomBar.setDescription(
                "back",
                when {
                    browser != null -> "后退，长按回到页面顶部"
                    onTabs -> "关闭标签页列表"
                    else -> "回到首页顶部"
                }
            )
        }
        binding.bottomBar.setPillText("search", barTitle())
        binding.bottomBar.setBadge("tabs", BrowserSession.tabs.size)
        // Via 五槽没有标题胶囊：前进槽的描述跟随实际行为（前进/刷新 + 长按到底部）。
        if (BottomBarSlots.isViaVariant(currentBottomVariant)) {
            binding.bottomBar.setDescription(
                "refresh",
                if (browser?.canGoForward() == true) "前进，长按回到页面底部"
                else "刷新，长按回到页面底部"
            )
        }
    }

    private fun barTitle(): String {
        val f = Nav.current()
        return when (f) {
            is HomeFragment -> "主页"
            is BrowserFragment -> f.currentTitle()?.takeIf { it.isNotBlank() } ?: "主页"
            is TabsFragment -> "标签页"
            else -> (f as? ChromeAware)?.barTitle?.takeIf { it.isNotBlank() } ?: "主页"
        }
    }

    private fun observeChrome() {
        supportFragmentManager.registerFragmentLifecycleCallbacks(object : FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentResumed(fm: FragmentManager, f: Fragment) {
                applyChromeForCurrent()
            }
        }, false)
        // pushOverlay 用 add 叠层：返回时下层 Fragment 一直 RESUMED，不会再收到 onResume。
        // 底栏显隐、状态栏图标和 Nav.current() 都依赖「最上层是谁」，必须随返回栈刷新。
        supportFragmentManager.addOnBackStackChangedListener {
            applyChromeForCurrent()
            (Nav.current() as? BrowserFragment)?.applyPendingPageConfig()
        }
    }

    private fun applyChromeForCurrent() {
        if (!::binding.isInitialized) return
        val current = Nav.current()
        // 面板页顶部是 50% 黑遮罩：状态栏图标要换成浅色（原版 08 截图即白字），
        // 返回普通页/设置子页时恢复深色图标。弹层返回不会让下层 Fragment 重新 onResume，
        // 所以这里由返回栈变化监听触发，而不是只靠 onFragmentResumed。
        val onSheet = current?.view is SheetPageView
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = !onSheet
        val chrome = current as? ChromeAware
        setChrome(chrome?.showsBottomBar ?: false, chrome?.barId)
        refreshBottomBar()
    }

    /**
     * 底栏显隐不带动画：原来的下滑动画在「设置页 → 快速返回首页」时会留下
     * withEndAction，把刚显示的底栏又设成 GONE。底栏在 Fragment 切换时立即到位，
     * 与 ViewStub 的原版行为一致，也避免 inset 与可见状态不同步。
     *
     * 事务切换的中间态 `Nav.current()` 可能是 null，此时**不要**把底栏藏掉：
     * 否则首页/浏览器会闪一下「底栏消失」，再被下一帧恢复。
     */
    fun setChrome(visible: Boolean, barId: String?) {
        if (!visible && barId == null && Nav.current() == null) return
        val bar = binding.bottomBar
        bar.animate().cancel()
        bar.translationY = 0f
        bar.visibility = if (visible) android.view.View.VISIBLE else android.view.View.GONE
        if (visible && barId != null) bar.select(barId, notify = false)
        updateContainerBottomInset()
    }

    // ---------------- 默认浏览器 / 外链分发 ----------------

    private fun handleIntent(intent: Intent?): Boolean {
        intent ?: return false
        // 保留原始 extra，让保存状态和重建时使用同一个去重键。
        // 桌面搜索小部件（E 组 SearchWidgetProvider）：开首页并聚焦搜索框。
        if (intent.getBooleanExtra(WIDGET_EXTRA_FOCUS_SEARCH, false)) {
            Nav.openHome()
            (Nav.current() as? HomeFragment)?.focusSearch()
            return true
        }
        // 下载通知：带 EXTRA_ID 直接进详情（PendingIntent 没有 action）
        val downloadId = intent.getStringExtra(DOWNLOAD_EXTRA_ID)
        if (!downloadId.isNullOrBlank()) {
            AppLog.i("intent", "打开下载详情 $downloadId")
            // A4：完成通知的「打开」动作要求文件就绪后自动打开一次。
            val openFile = intent.getBooleanExtra(DOWNLOAD_EXTRA_OPEN, false)
            // 连点通知不应该叠出两层一样的详情页。
            val shown = (Nav.current() as? cn.olfact.app.ui.download.DownloadDetailFragment)?.shownTaskId()
            if (shown != downloadId) {
                Nav.push(cn.olfact.app.ui.download.DownloadDetailFragment.newInstance(downloadId, openFile))
            } else if (openFile) {
                (Nav.current() as? cn.olfact.app.ui.download.DownloadDetailFragment)?.requestOpen()
            }
            return true
        }
        when (intent.action) {
            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return false
                if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.host.isNullOrBlank()) {
                    toast("仅支持打开 http 或 https 网页链接")
                    return false
                }
                val url = uri.toString()
                AppLog.i("intent", "VIEW $url")
                Nav.openBrowser(url)
                return true
            }
            Intent.ACTION_WEB_SEARCH -> {
                val query = intent.getStringExtra(android.app.SearchManager.QUERY)?.takeIf { it.isNotBlank() }
                    ?: return false
                Nav.openBrowser(SearchEngines.searchUrlFor(query))
                return true
            }
            Intent.ACTION_SEND -> {
                val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() ?: return false
                return openText(text)
            }
            Intent.ACTION_PROCESS_TEXT -> {
                val text = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString() ?: return false
                return openText(text)
            }
            else -> return false
        }
    }

    /** 文本提链：一段话里的多个链接 → 首个打开，其余进后台标签。 */
    private fun openText(text: String): Boolean {
        if (text.isBlank()) return false
        val links = LinkExtractor.extract(text)
        AppLog.i("intent", "文本提链命中 ${links.size} 条")
        if (links.isEmpty()) {
            Nav.openBrowser(SearchEngines.urlFor(text))
            return true
        }
        // 其余链接进后台标签，不抢当前页；否则 currentId 会停在最后一个后台标签上。
        links.drop(1).forEach { BrowserSession.open(it.url, selectNew = false) }
        Nav.openBrowser(links.first().url)
        if (links.size > 1) toast("已识别 ${links.size} 个链接，其余 ${links.size - 1} 个在标签页里")
        return true
    }

    fun isDefaultBrowser(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = getSystemService(RoleManager::class.java) ?: return false
            return rm.isRoleHeld(RoleManager.ROLE_BROWSER)
        }
        // Android 9 及以下没有 RoleManager：问系统「VIEW http 默认交给谁」。
        // 之前这里直接 return false，而 requestDefaultBrowser() 又专门为 <Q 打开了
        // 「默认应用」设置页 —— 能改却永远显示「未设置」，用户会以为按钮坏了。
        val probe = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("http://example.com"))
        val resolved = packageManager.resolveActivity(probe, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
        return resolved?.activityInfo?.packageName == packageName
    }

    fun requestDefaultBrowser() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_BROWSER)) {
                if (rm.isRoleHeld(RoleManager.ROLE_BROWSER)) {
                    toast("已经是默认浏览器")
                } else {
                    roleLauncher.launch(rm.createRequestRoleIntent(RoleManager.ROLE_BROWSER))
                }
                return
            }
        }
        // Android 9 及以下：跳系统「默认应用」设置
        runCatching {
            startActivity(Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        }.onFailure { toast("请在系统设置里选择默认浏览器") }
    }

    fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    // ---------------- 底栏上滑手势（BOTTOM_GESTURE） ----------------

    private var gestureTracking = false
    /** 已经触发上滑：本次手势剩余的事件全部吞掉，避免子 View 再收到 UP 触发一次点击。 */
    private var gestureSwallow = false
    private var gestureDownY = 0f
    private var gestureDownX = 0f

    /**
     * 底栏上滑打开多窗口（原版外观手势里的「底部上滑手势」）。
     *
     * 在 [dispatchTouchEvent] 里判定：底栏的图标/胶囊都是可点击子 View，给底栏挂
     * OnTouchListener 会被子 View 先消费掉触摸；在 Activity 分发之前拦截，
     * 才能同时保住「点击」与「上滑」两种手势（只有真正触发上滑时才消费事件）。
     */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (gestureSwallow) {
            if (ev.actionMasked == android.view.MotionEvent.ACTION_UP ||
                ev.actionMasked == android.view.MotionEvent.ACTION_CANCEL
            ) {
                gestureSwallow = false
            }
            return true
        }
        if (handleBottomGesture(ev)) return true
        return super.dispatchTouchEvent(ev)
    }

    private fun handleBottomGesture(ev: android.view.MotionEvent): Boolean {
        if (!::binding.isInitialized) return false
        val bar = binding.bottomBar
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                gestureTracking = bar.visibility == android.view.View.VISIBLE && isInsideBar(bar, ev)
                gestureDownY = ev.y
                gestureDownX = ev.x
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (!gestureTracking) return false
                val up = gestureDownY - ev.y
                val horizontal = kotlin.math.abs(ev.x - gestureDownX)
                val trigger = BOTTOM_GESTURE_TRIGGER_DP * resources.displayMetrics.density
                if (up > trigger && up > horizontal * 1.5f) {
                    gestureTracking = false
                    if (AppSettings.get(K.BOTTOM_GESTURE)) {
                        gestureSwallow = true
                        // 触发前 DOWN 已经分发给底栏里被按住的子 View，它们进入了 pressed 态；
                        // 手工吞掉后续事件时没人补 ACTION_CANCEL，ripple/按下高亮可能残留（AUD-10）。
                        cancelBottomBarTouch(ev)
                        Nav.toggle(TabsFragment())
                        return true
                    }
                }
            }
            android.view.MotionEvent.ACTION_UP,
            android.view.MotionEvent.ACTION_CANCEL -> gestureTracking = false
        }
        return false
    }

    private fun isInsideBar(bar: android.view.View, ev: android.view.MotionEvent): Boolean {
        val location = IntArray(2)
        bar.getLocationInWindow(location)
        // 上下各放宽 8dp：手指按在底栏边缘（尤其手势条上）也要算作「从底栏起手」。
        val slack = 8f * resources.displayMetrics.density
        return ev.y >= location[1] - slack && ev.y <= location[1] + bar.height + slack
    }

    /**
     * 给底栏补发一个合成的 ACTION_CANCEL：让已进入按下态的子 View（图标 / 胶囊）
     * 正常收尾并清掉 ripple，避免隐藏底栏后留下残影。
     */
    private fun cancelBottomBarTouch(source: android.view.MotionEvent) {
        if (!::binding.isInitialized) return
        val cancel = android.view.MotionEvent.obtain(source).apply {
            action = android.view.MotionEvent.ACTION_CANCEL
        }
        runCatching { binding.bottomBar.dispatchTouchEvent(cancel) }
        cancel.recycle()
    }

    private companion object {
        /** 桌面搜索小部件透传的「聚焦搜索框」extra（E 组 SearchWidgetProvider 约定）。 */
        const val WIDGET_EXTRA_FOCUS_SEARCH = "cn.olfact.widget.EXTRA_FOCUS_SEARCH"

        /** 下载通知透传的下载 id / 「完成即打开」extra：直接引用 download 模块常量，避免两处各写一份。 */
        const val DOWNLOAD_EXTRA_ID = cn.olfact.download.notify.DownloadNotifier.EXTRA_DOWNLOAD_ID
        const val DOWNLOAD_EXTRA_OPEN = cn.olfact.download.notify.DownloadNotifier.EXTRA_OPEN

        const val BOTTOM_GESTURE_TRIGGER_DP = 56f

        /** 已经处理过的 intent 身份（见 [intentKey]）：重建后用来区分「同一条」与「新请求」。 */
        const val KEY_HANDLED_INTENT = "handled_intent_key"
    }
}
