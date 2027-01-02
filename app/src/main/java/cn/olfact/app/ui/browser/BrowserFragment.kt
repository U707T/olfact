package cn.olfact.app.ui.browser

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.core.widget.doAfterTextChanged
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.HistoryStore
import cn.olfact.app.data.K
import cn.olfact.app.data.RuntimeFlags
import cn.olfact.app.databinding.FragmentBrowserBinding
import cn.olfact.app.link.SearchEngines
import cn.olfact.app.menu.MainMenuSheet
import cn.olfact.app.nav.ChromeAware
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.ai.AiActions
import cn.olfact.app.ui.ai.AiMode
import cn.olfact.app.ui.common.ImeInput
import cn.olfact.app.ui.HomeFragment
import cn.olfact.core.api.BrowserSurface
import cn.olfact.core.api.BrowserSurfaceHost
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.accentTextColor

/**
 * 浏览器主界面：Via 式顶部标题栏 + 网页 + 底栏。
 *
 * 顶栏（安全锁/搜索、页面标题、刷新）固定在网页上方，标题点击进入地址输入、长按复制链接；
 * 在标题上左右滑动可切换相邻标签（Via 地址栏拖拽切标签的手势）；
 * 地址条与它同高叠放，展开时只切换这一条，不挤压 WebView 高度。默认底栏是 Via 五槽
 * `[后退][前进][主页][标签][菜单]`，旧版胶囊/标题布局仍可在设置里切回。
 *
 * 返回优先级：收地址条 → 收页内查找 → 网页后退 → 回首页。
 */
class BrowserFragment : Fragment(R.layout.fragment_browser), ChromeAware {

    private val fileChooser = SingleFlightFileChooser<List<android.net.Uri>>()
    private var filePickerAllowMultiple = false
    private val filePickerLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val chooserContext = context
        val packageName = chooserContext?.packageName
        val ownProvider = packageName?.let { "$it.fileprovider" }
        val callbackData = if (result.resultCode == android.app.Activity.RESULT_OK && chooserContext != null) {
            val data = result.data
            buildList {
                data?.clipData?.let { clip ->
                    repeat(clip.itemCount) { index -> clip.getItemAt(index).uri?.let(::add) }
                }
                data?.data?.let(::add)
            }.distinct()
                .filter { uri ->
                    chooserUriAllowed(
                        scheme = uri.scheme,
                        authority = uri.authority,
                        ownAuthority = ownProvider,
                        readPermissionGranted = chooserContext.checkUriPermission(
                            uri,
                            android.os.Process.myPid(),
                            android.os.Process.myUid(),
                            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                    )
                }
                .let { if (filePickerAllowMultiple) it else it.take(1) }
                .takeIf { it.isNotEmpty() }
        } else null
        filePickerAllowMultiple = false
        fileChooser.complete(callbackData)
    }

    override val showsBottomBar: Boolean = true

    /** 底栏高亮在标题胶囊（地址/搜索入口）。 */
    override val barId: String = "search"
    override val barTitle: String? get() = currentTitle()?.takeIf { it.isNotBlank() }

    private var binding: FragmentBrowserBinding? = null
    private var surface: BrowserSurface? = null
    private var surfaceHost: BrowserSurfaceHost? = null
    private var suggest: UrlSuggestPopup? = null
    private var findVisible = false
    private var findWebView: WebView? = null
    private var findRequest = 0
    private var addressVisible = false
    private val handler = Handler(Looper.getMainLooper())
    private val debounce = Runnable { openSuggestions() }

    /**
     * 「返回不重载」关闭时，网页后退完成后需要补一次 reload。
     *
     * `WebView.goBack()` 是异步导航：旧实现紧接着同步调用 `reload()`，实际重载的是
     * **当前页**（后退还没生效），既没实现「返回即重载上一页」，还可能打断后退。
     * 现在只在本次后退的 `onPageFinished` 里补一次 reload，并保证只补一次。
     */
    private var reloadAfterBack = false

    /** 当前绑定的标签 id。切换标签时由 [showTab] 改写，不需要重建 Fragment。 */
    private var boundTabId: Long = -1L

    /** 空白标签页内嵌的主页（新标签页 = 主页）；懒创建，切到空白标签时复用。 */
    private var homeFragment: HomeFragment? = null

    /** 本次 View 是否复用了缓存里的 WebView（复用时不要再 load，页面已经在那儿）。 */
    private var surfaceReused = false

    private val tab get() = BrowserSession.tabs.firstOrNull { it.id == boundTabId }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = FragmentBrowserBinding.bind(view)
        binding = b
        attachAiEntry(b)
        attachSelectionTranslate(b)
        // 只在第一次创建时用参数里的标签；`showTab()` 之后 View 可能被销毁重建
        // （进设置/标签页），此时必须保住当前绑定的标签，否则会退回创建时的那个。
        // 进程被杀后重建则靠 savedInstanceState 里的值。
        val restored = savedInstanceState?.getLong(KEY_BOUND_TAB, -1L) ?: -1L
        val initial = if (restored > 0L) restored else boundTabId
        boundTabId = resolveBoundTabId(initial, requireArguments().getLong(ARG_TAB))
        if (tab == null) boundTabId = BrowserSession.ensureTab().id
        BrowserSession.select(boundTabId)
        SurfaceCache.retainTabs(BrowserSession.tabs.mapTo(mutableSetOf()) { it.id })
        // 这两个状态是 Fragment 字段，View 重建后布局默认是 GONE，状态也必须一起重置；
        // 否则「地址条开着时离开页面」再回来，第一次按返回会被一个已经隐藏的条吃掉。
        addressVisible = false
        findVisible = false
        reloadAfterBack = false
        buildTopBar(b)
        buildAddressBar(b)
        val blankAtStart = tab?.url.isNullOrBlank()
        if (!blankAtStart) {
            buildSurface(b)
        }
        buildFindBar(b)
        updateTopBar()
        val bind = if (blankAtStart) null else decideSurfaceBind(tab?.url, surface?.url(), surfaceReused)
        // 复用缓存时以 WebView 实际落定的地址为准；仅在没有新导航目标时回写，不能覆盖新目标。
        if (bind != null && !bind.load && bind.url.isNotBlank()) tab?.url = bind.url

        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    // pushOverlay 用 add 叠层：下层 BrowserFragment 仍 RESUMED，这个回调仍是
                    // 唯一候选。顶层不是自己时返回键必须先收起那一层（工具箱/设置/UA/网络日志…），
                    // 否则会先把背后的网页后退一页（审计 2026-12-22 P2）。
                    val top = Nav.current()
                    if (top != null && top !== this@BrowserFragment) {
                        Nav.pop()
                        return
                    }
                    handleBack()
                }
            }
        )

        val url = tab?.url.orEmpty()
        // 首次进入（书签/外链/恢复标签）要记历史；只有 showTab() 换绑标签时不再重复记。
        // 复用缓存的 WebView 时页面已经加载好，再 load 一次等于白重载。
        if (blankAtStart) {
            showHomeHost(b)
        } else if (bind != null) {
            b.homeHost.visibility = View.GONE
            b.surfaceContainer.visibility = View.VISIBLE
            if (bind.load) {
                load(bind.url)
            } else if (bind.url.isNotBlank()) {
                b.urlBar.setText(bind.url)
                refreshDohBadge(bind.url)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 标签页里可能刚把这个标签关掉；退回浏览器时切到当前标签，而不是停在一个空壳页。
        if (tab == null) {
            showTab(BrowserSession.ensureTab().id)
        }
        if (tab?.url.isNullOrBlank()) {
            // 新标签页就是主页：在标签内嵌主页，不跳走、不清返回栈。
            binding?.let { showHomeHost(it) }
            syncBottomBar()
            return
        }
        // 空白标签在后台拿到了地址（外部入口/恢复）：之前没建渲染器，这里补建并加载。
        if (surface == null) {
            binding?.let { b ->
                showWebHost(b)
                buildSurface(b)
                load(tab?.url.orEmpty())
            }
        }
        surfaceHost?.let { surface?.attachHost(it) }
        updateTopBar()
        // 后台页仍可能重定向或 pushState（host 为 null 时 WebBrowserSurface 已追赶到 tab.url）；
        // 回到前台把地址条/DoH 徽标补到同一份实际地址，地址条编辑中则只同步标签不抢文本。
        tab?.url?.takeIf { it.isNotBlank() }?.let(::acceptPageUrl)
        syncBottomBar()
        // 回前台时标签地址/空白状态可能已变化（后台重定向、标签被关后重建），补一次入口可见性。
        syncAiEntryVisibility()
        // DoH 开关/规则可能在设置页或长按菜单里改过：回前台重算当前页图标。
        refreshDohBadge()
        // 设置页改了夜间网页/无图/字号/UA/JS：回到浏览器时重新应用配置并刷新当前页。
        applyPendingPageConfig()
        // 设置页可能刚改过搜索引擎列表（增删改/排序/默认）：地址条开着时立刻重建引擎切换条，
        // 否则用户返回后看到的还是旧列表。地址条没开时，下次展开会重新读取。
        if (addressVisible) updateEngineBar()
    }

    /** 返回栈监听和 onResume 共用一次刷新；渲染器尚未就绪时留给 onResume。 */
    internal fun applyPendingPageConfig() {
        if (!isResumed || binding == null || surface == null || Nav.current() !== this) return
        // 覆盖式设置页不会暂停浏览器，返回时也要收起已被关闭的入口。
        if (!AppSettings.get(K.AI_SELECTION)) hideSelectionTranslate()
        if (!AppSettings.get(K.CONTINUE_PLAY)) hideResumeHint()
        // AI 设置是覆盖层：下层浏览器不会走 onResume，返回到这里时补一次入口显隐。
        syncAiEntryVisibility()
        if (!RuntimeFlags.reloadPagesOnResume) return
        RuntimeFlags.reloadPagesOnResume = false
        SurfaceCache.destroyCurrent()
        surface?.refreshConfig()
        if (!tab?.url.isNullOrBlank()) surface?.reload()
    }

    override fun onPause() {
        super.onPause()
        // Launching the system file picker pauses this Activity; keep its pending callback alive.
        fileChooser.onActivityPause()
        surface?.attachHost(null)
        handler.removeCallbacks(debounce)
        suggest?.dismiss()
    }

    /**
     * 换绑到一个已存在的标签（多窗口覆盖层选中标签时调用）。
     *
     * 只换 WebView 的内容，不重建 Fragment，因此 Home / 返回栈 / 滚动位置都能保住。
     */
    fun showTab(id: Long, recordHistory: Boolean = false) {
        val target = BrowserSession.tabs.firstOrNull { it.id == id } ?: return
        if (id != boundTabId) {
            hideResumeHint()
            hideSelectionTranslate()
        }
        if (id == boundTabId) {
            BrowserSession.select(id)
            binding?.let { b ->
                if (target.url.isBlank()) {
                    showHomeHost(b)
                } else {
                    showWebHost(b)
                    if (surface == null) {
                        // 之前是空白标签（内嵌主页），现在有了地址：补建渲染器并加载。
                        buildSurface(b)
                        load(target.url, recordHistory)
                    }
                }
            }
            syncBottomBar()
            updateTopBar()
            syncAiEntryVisibility()
            return
        }
        if (findVisible) hideFind()
        hideAddressBar(clearText = false)
        hideError()
        val b = binding
        // 先保留目标，再释放旧前台。反过来时缓存已满 3 项，offer(旧页) 会先把目标
        //（最久未使用的那项）淘汰，紧接着 buildSurface 只能重新加载它，丢掉页面状态。
        val preclaimed = if (b != null) SurfaceCache.take(id) else null
        releaseSurface()
        boundTabId = id
        BrowserSession.select(id)
        SurfaceCache.retainTabs(BrowserSession.tabs.mapTo(mutableSetOf()) { it.id })
        if (b == null) {
            preclaimed?.let { SurfaceCache.offer(id, it) }
            syncAiEntryVisibility()
            return
        }
        if (target.url.isBlank()) {
            // 空白标签 = 标签内的主页：旧页面已释放进缓存，这里只切宿主容器。
            preclaimed?.let { SurfaceCache.offer(id, it) }
            showHomeHost(b)
            syncBottomBar()
            updateTopBar()
            syncAiEntryVisibility()
            return
        }
        showWebHost(b)
        buildSurface(b, preclaimed)
        val bind = decideSurfaceBind(target.url, surface?.url(), surfaceReused)
        if (bind.load) {
            load(bind.url, recordHistory)
        } else {
            // Surface 已在该地址，不重载；把实际地址写回标签，后续地址栏、书签、会话都读这一份。
            target.url = bind.url
            b.urlBar.setText(bind.url)
            refreshDohBadge(bind.url)
            syncBottomBar()
            updateTopBar()
        }
        // 所有换绑出口都按新标签的地址/错误/覆盖条状态重算入口可见性：
        // 缓存命中走非加载分支时不触发 onPageStarted，必须在这里补同步（否则从空白/错误页
        // 换到有 URL 的缓存页后按钮仍停在 GONE）。
        syncAiEntryVisibility()
    }

    /** 切到「空白标签 = 主页」：展示内嵌主页，隐藏网页容器。 */
    private fun showHomeHost(b: FragmentBrowserBinding) {
        val fm = childFragmentManager
        var home = homeFragment
        if (home == null || home.isRemoving) {
            home = (fm.findFragmentByTag(HOME_TAG) as? HomeFragment)
                ?: HomeFragment.newInstance(nested = true)
            homeFragment = home
            if (!home.isAdded) {
                fm.beginTransaction().replace(R.id.homeHost, home, HOME_TAG).commitAllowingStateLoss()
                runCatching { fm.executePendingTransactions() }
            }
        }
        b.homeHost.visibility = View.VISIBLE
        b.surfaceContainer.visibility = View.GONE
        b.loading.visibility = View.GONE
        b.urlBar.setProgress(0)
        b.urlBar.setText("")
        updateTopBar()
        syncAiEntryVisibility()
        syncBottomBar()
    }

    /** 切到网页：显示网页容器，隐藏内嵌主页。 */
    private fun showWebHost(b: FragmentBrowserBinding) {
        b.homeHost.visibility = View.GONE
        b.surfaceContainer.visibility = View.VISIBLE
    }

    // ---------------- Via 式顶部栏 ----------------

    /**
     * 顶栏：左侧站点信息/搜索，中间页面标题，右侧刷新。
     *
     * 点标题进入地址输入，长按标题弹出链接操作（复制链接、分享、二维码、粘贴前往）；
     * 左侧安全锁/地球点按也打开同一菜单，保证“顶部复制网址”不依赖某个隐藏手势。
     */
    private fun buildTopBar(b: FragmentBrowserBinding) {
        b.topBarLeft.setOnClickListener { anchor ->
            if (tab?.url.isNullOrBlank()) {
                focusEditingHome()
            } else {
                (activity as? cn.olfact.app.MainActivity)?.let {
                    MainMenuSheet.showLinkActions(it, anchor)
                }
            }
        }
        b.topBarTitle.setOnClickListener {
            // 滑动切标签的抬手也会走到这里：消费掉这次点击，避免同时弹出地址条。
            if (topBarSwipeSuppressClick) {
                topBarSwipeSuppressClick = false
                return@setOnClickListener
            }
            if (tab?.url.isNullOrBlank()) focusEditingHome() else showAddressBar(selectAll = true)
        }
        b.topBarTitle.setOnLongClickListener { anchor ->
            if (!tab?.url.isNullOrBlank()) {
                (activity as? cn.olfact.app.MainActivity)?.let {
                    MainMenuSheet.showLinkActions(it, anchor)
                }
            }
            true
        }
        b.topBarRefresh.setOnClickListener {
            if (tab?.url.isNullOrBlank()) focusEditingHome() else reload()
        }
        attachTopBarSwipe(b)
    }

    // ---------------- Via 式顶栏左右滑动切标签 ----------------

    private var topBarSwipeTracking = false
    private var topBarSwipeStartX = 0f
    private var topBarSwipeStartY = 0f
    private var topBarSwipeSuppressClick = false

    /**
     * 标题区域承载左右拖拽切标签：与 Via 地址栏拖拽一致，抬手时位移达到 84dp 且横向占优才切换。
     * 不拦截点击/长按（OnTouchListener 返回 false，交回 TextView 自己的手势），
     * 仅在滑动成功后的这一次抬手抑制地址条弹出。
     */
    private fun attachTopBarSwipe(b: FragmentBrowserBinding) {
        val threshold = TopBarTabSwipe.DISTANCE_DP * resources.displayMetrics.density
        b.topBarTitle.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    topBarSwipeTracking = true
                    topBarSwipeStartX = event.x
                    topBarSwipeStartY = event.y
                    topBarSwipeSuppressClick = false
                }
                MotionEvent.ACTION_UP -> {
                    if (topBarSwipeTracking) {
                        topBarSwipeTracking = false
                        val dx = event.x - topBarSwipeStartX
                        val dy = event.y - topBarSwipeStartY
                        if (switchTabBySwipe(dx, dy, threshold)) {
                            topBarSwipeSuppressClick = true
                            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                    }
                }
                MotionEvent.ACTION_CANCEL -> topBarSwipeTracking = false
            }
            false
        }
    }

    /** 把顶栏手势换算成相邻标签；只有真正切换了才返回 true。 */
    private fun switchTabBySwipe(dx: Float, dy: Float, thresholdPx: Float): Boolean {
        val tabs = BrowserSession.tabs
        val currentIndex = tabs.indexOfFirst { it.id == boundTabId }
        val target = TopBarTabSwipe.targetIndex(
            currentIndex = currentIndex,
            tabCount = tabs.size,
            dx = dx,
            dy = dy,
            thresholdPx = thresholdPx
        ) ?: return false
        val targetId = tabs[target].id
        BrowserSession.select(targetId)
        syncToCurrentTab()
        return true
    }

    /** 标题/图标随当前页变化；空白标签的内嵌主页显示「主页」和搜索入口。 */
    private fun updateTopBar() {
        val b = binding ?: return
        val blank = tab?.url.isNullOrBlank()
        if (blank) {
            b.topBarTitle.text = "主页"
            b.topBarLeft.setImageResource(R.drawable.ic_search)
            b.topBarLeft.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(requireContext(), R.color.text_primary))
            b.topBarLeft.contentDescription = "搜索"
            b.topBarRefresh.visibility = View.GONE
            return
        }
        val title = currentTitle()?.takeIf { it.isNotBlank() }
            ?: hostOf(tab?.url).ifBlank { "网页" }
        b.topBarTitle.text = title
        b.topBarRefresh.visibility = View.VISIBLE
        b.topBarLeft.contentDescription = "站点信息与链接操作"
        val engine = OlfactServices.doh as? cn.olfact.app.data.DohAdapter
        val secure = engine?.pageUsesDoh(hostOf(tab?.url)) == true
        b.topBarLeft.setImageResource(if (secure) R.drawable.ic_shield else R.drawable.mj_ic_globe)
        b.topBarLeft.imageTintList = ColorStateList.valueOf(
            if (secure) requireContext().accentTextColor()
            else ContextCompat.getColor(requireContext(), R.color.text_secondary)
        )
    }

    /** 空白标签里的主页是内嵌 Fragment：顶栏搜索入口与主页自己的搜索框接同一条路径。 */
    private fun focusEditingHome() {
        val home = homeFragment
        if (home != null) home.focusSearch() else handler.post { homeFragment?.focusSearch() }
    }

    /** 标签会话被抽屉改动（关闭/清空/恢复）后，让底层浏览器回到当前标签。 */
    fun syncToCurrentTab() {
        val current = BrowserSession.current() ?: return
        if (tab == null || current.id != boundTabId) showTab(current.id)
    }

    // ---------------- 地址条覆盖层 ----------------

    /**
     * 原版没有 AI；AI 入口此前只藏在「长按网页 → 菜单底部」，用户找不到。
     * 这里在浏览器右下角放一个 44dp 的圆形轻量悬浮按钮（AI 气泡图标），不占布局高度、
     * 不改变原版 chrome 的任何槽位。
     *
     * 深色网页上透明的 ripple 底 + 深色图标几乎看不见，所以改用不透明的卡片色圆形实底、
     * 1dp 细描边和轻阴影；按压仍用 RippleDrawable 并限制在圆形内。
     * 点按/长按都弹出 [cn.olfact.core.uikit.AnchoredMenu] 快捷菜单（总结 / 翻译 / 翻译选中 /
     * 对话 / AI 设置）；地址条、查找条、空白页和错误页由 [syncAiEntryVisibility] 隐藏。
     */
    private fun attachAiEntry(b: FragmentBrowserBinding) {
        val ctx = requireContext()
        val size = ctx.dpF(44f)
        val margin = ctx.dpF(12f)
        val fill = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ContextCompat.getColor(ctx, R.color.card))
            setStroke(ctx.dpF(1f).coerceAtLeast(1), ContextCompat.getColor(ctx, R.color.divider))
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(android.graphics.Color.WHITE)
        }
        val button = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_ai)
            imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(ctx, R.color.text_primary)
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(ctx.dpF(10f), ctx.dpF(10f), ctx.dpF(10f), ctx.dpF(10f))
            background = RippleDrawable(ColorStateList.valueOf(0x33000000), fill, mask)
            elevation = ctx.dpF(2f).toFloat()
            contentDescription = "AI 工具：总结、翻译、对话"
            isClickable = true
            isFocusable = true
            tag = AI_ENTRY_TAG
            setOnClickListener { showAiQuickActions(it) }
            setOnLongClickListener {
                showAiQuickActions(it)
                true
            }
        }
        val params = FrameLayout.LayoutParams(size, size).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            marginEnd = margin
            bottomMargin = ctx.dpF(16f)
        }
        b.surfaceContainer.addView(button, params)
    }

    /** 划词翻译浮层：网页选区变化时在选区上方显示「译」。 */
    private var selectionButton: TextView? = null
    private var selectionText: String = ""

    private fun attachSelectionTranslate(b: FragmentBrowserBinding) {
        val ctx = requireContext()
        val button = TextView(ctx).apply {
            text = "译"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(android.graphics.Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ContextCompat.getColor(ctx, R.color.pastel_green))
            }
            elevation = ctx.dpF(4f).toFloat()
            contentDescription = "翻译选中文字"
            isClickable = true
            isFocusable = true
            visibility = View.GONE
            setOnClickListener {
                val text = selectionText
                hideSelectionTranslate()
                if (text.isNotBlank() && AppSettings.get(K.AI_SELECTION)) {
                    (activity as? androidx.activity.ComponentActivity)?.let { host ->
                        cn.olfact.app.ui.ai.AiActions.openAssistant(
                            host,
                            cn.olfact.app.ui.ai.AiMode.TRANSLATE_SELECTION,
                            text
                        )
                    }
                }
            }
        }
        b.surfaceContainer.addView(button, FrameLayout.LayoutParams(ctx.dpF(40f), ctx.dpF(40f)))
        selectionButton = button
    }

    private fun showSelectionTranslate(text: String, left: Float, top: Float, right: Float, bottom: Float) {
        val button = selectionButton ?: return
        if (text.isBlank() || !AppSettings.get(K.AI_SELECTION)) {
            hideSelectionTranslate()
            return
        }
        val container = binding?.surfaceContainer ?: return
        if (container.width <= 0 || container.height <= 0) return
        val scale = runCatching {
            (ElementPicker.currentWebView() as? cn.olfact.web.browser.BrowserView)?.scale ?: 1f
        }.getOrDefault(1f)
        val size = button.layoutParams.width
        val gap = dp(8)
        val point = SelectionOverlayPosition.place(
            left, top, right, bottom, scale,
            container.width, container.height, size, gap
        )
        selectionText = text
        button.x = point.x.toFloat()
        button.y = point.y.toFloat()
        button.bringToFront()
        button.visibility = View.VISIBLE
    }

    private fun hideSelectionTranslate() {
        selectionText = ""
        selectionButton?.visibility = View.GONE
    }

    /** 地址条 / 查找条 / 空白页时隐藏 AI 悬浮按钮，避免压在输入区上。 */
    private fun syncAiEntryVisibility() {
        val b = binding ?: return
        val button = b.surfaceContainer.findViewWithTag<View>(AI_ENTRY_TAG) ?: return
        val hide = addressVisible || findVisible || tab?.url.isNullOrBlank() ||
            errorView != null || !AppSettings.get(K.AI_FAB_VISIBLE)
        button.visibility = if (hide) View.GONE else View.VISIBLE
    }

    /** AI 悬浮按钮：点按/长按都弹出「AI 总结本页 / AI 翻译本页 / 整页双语对照 / 翻译选中 / AI 助手对话」。 */
    private fun showAiQuickActions(anchor: View) {
        val activity = requireActivity() as ComponentActivity
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        if (AppSettings.get(K.AI_SUMMARY)) {
            labels += "AI 总结本页"; actions += { AiActions.openAssistant(activity, AiMode.SUMMARY) }
        }
        if (AppSettings.get(K.AI_TRANSLATE)) {
            labels += "AI 翻译本页"; actions += { AiActions.openAssistant(activity, AiMode.TRANSLATE_PAGE) }
            // 整页双语对照是「逐段翻译后插回页面」的另一条链路（不进入会话），
            // 和上面「AI 翻译本页」并列，不互相替代；同一个「整页翻译」开关控制。
            labels += "整页双语对照"; actions += { AiActions.openBilingual(activity) }
        }
        if (AppSettings.get(K.AI_SELECTION)) {
            labels += "翻译选中文字"; actions += { AiActions.openAssistant(activity, AiMode.TRANSLATE_SELECTION) }
        }
        labels += "AI 助手对话"; actions += { AiActions.openAssistant(activity, AiMode.CHAT) }
        labels += "AI 设置"; actions += { Nav.push(cn.olfact.app.ui.settings.pages.AiFragment()) }
        cn.olfact.core.uikit.AnchoredMenu.show(anchor, labels) { index ->
            actions.getOrNull(index)?.invoke()
        }
    }

    private fun buildAddressBar(b: FragmentBrowserBinding) {
        b.urlBar.editable = true
        // 地址栏不是登录表单：明确排除出自动填充，避免密码管理器把账号密码建议/自动填充到网址栏。
        // UrlBar 组件自身也会把编辑框标成 IMPORTANT_FOR_AUTOFILL_NO（首页搜索框同样受益）。
        androidx.core.view.ViewCompat.setImportantForAutofill(
            b.urlBar,
            View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        )
        b.urlBar.setHint(getString(R.string.search_hint))
        b.urlBar.setSecure(false)
        b.urlBar.setActionIcon(R.drawable.ic_search)
        b.urlBar.setActionDescription("搜索建议")
        // 原版 view_pop_web_input.xml：30dp 浅灰圆角输入框（首页搜索框仍用默认样式）。
        b.urlBar.useBrowserInputStyle(
            ContextCompat.getColor(requireContext(), R.color.browser_address_field)
        )
        refreshDohBadge()
        b.urlBar.onTextChanged = { text ->
            handler.removeCallbacks(debounce)
            if (addressVisible && text.isNotBlank() && b.urlBar.editor.hasFocus()) {
                handler.postDelayed(debounce, 200)
            } else {
                suggest?.dismiss()
            }
        }
        b.urlBar.onEditorFocusChanged = { focused ->
            if (!focused) {
                handler.removeCallbacks(debounce)
                suggest?.dismiss()
            }
        }
        b.urlBar.onSubmit = ::commit
        b.urlBar.onActionClick = { openSuggestions() }
        b.addressClose.setOnClickListener { hideAddressBar() }
    }

    // ---------------- 地址栏 DNS 状态（A2） ----------------

    /**
     * 按当前页 host 刷新地址栏左侧的 DoH/系统 DNS 图标：
     * 之前只按全局 `isProxying` 设一次，同一时刻所有站点看起来都一样。
     */
    fun refreshDohBadge() {
        refreshDohBadge(tab?.url)
    }

    private fun refreshDohBadge(url: String?) {
        val b = binding ?: return
        val engine = OlfactServices.doh as? cn.olfact.app.data.DohAdapter
        if (engine == null) {
            b.urlBar.setSecure(false, "系统 DNS")
            return
        }
        val host = hostOf(url)
        b.urlBar.setSecure(engine.pageUsesDoh(host), engine.addressBarSummary(host))
    }

    /** 从页面 URL 取 host；非 http(s) 或无 host 时返回空串（按系统 DNS 显示）。 */
    private fun hostOf(url: String?): String {
        val raw = url?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        return runCatching { java.net.URI(raw).host }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: runCatching { android.net.Uri.parse(raw).host }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: ""
    }

    private fun showAddressBar(selectAll: Boolean = false) {
        val b = binding ?: return
        if (findVisible) hideFind()
        if (!addressVisible) {
            b.urlBar.setText(tab?.url.orEmpty())
            addressVisible = true
            b.topBar.visibility = View.GONE
            b.addressBar.visibility = View.VISIBLE
            // 「底部地址栏沉浸」：地址条展开时收起底栏，让输入区独占屏幕底部。
            if (AppSettings.get(K.ADDRESS_IMMERSIVE)) {
                (activity as? cn.olfact.app.MainActivity)?.setChrome(false, null)
            }
            // 「搜索引擎切换条」：地址条上方给一排引擎 chip，输入前先选引擎。
            updateEngineBar()
            syncAiEntryVisibility()
        }
        b.urlBar.focusEditor()
        if (selectAll) b.urlBar.editor.selectAll()
    }

    private fun hideAddressBar(clearText: Boolean = true) {
        val b = binding ?: return
        if (!addressVisible) return
        addressVisible = false
        handler.removeCallbacks(debounce)
        suggest?.dismiss()
        b.urlBar.clearFocusCompat()
        b.addressBar.visibility = View.GONE
        b.topBar.visibility = View.VISIBLE
        syncAiEntryVisibility()
        engineBar?.visibility = View.GONE
        // 恢复被「地址栏沉浸」收起的底栏。
        if (AppSettings.get(K.ADDRESS_IMMERSIVE)) {
            (activity as? cn.olfact.app.MainActivity)?.setChrome(true, barId)
        }
        if (clearText) b.urlBar.setText(tab?.url.orEmpty())
    }

    // ---------------- 搜索引擎切换条（SEARCH_SWITCH_BAR） ----------------

    private var engineBar: View? = null

    /**
     * 地址条上方的引擎切换条：原版外观手势截图里的「搜索引擎切换条」。
     *
     * 只在地址条展开、且开关打开时出现；点某个引擎就把它设成默认引擎，
     * 之后输入框里非网址的输入走这个引擎，不用回设置页改。
     */
    private fun updateEngineBar() {
        val b = binding ?: return
        if (!AppSettings.get(K.SEARCH_SWITCH_BAR)) {
            engineBar?.visibility = View.GONE
            return
        }
        val container = b.surfaceContainer
        val row = (engineBar as? LinearLayout) ?: LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.card))
            elevation = dp(6).toFloat()
            engineBar = this
            // 先构造 LayoutParams 再 addView：addView 之后读 layoutParams 一定已经不是 null，
            // 但这里是 apply 块，旧写法读到的仍是 null，gravity=Bottom 从未生效。
            val lp = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.BOTTOM }
            container.addView(this, lp)
        }
        row.removeAllViews()
        // 动态列表：设置 → 搜索引擎管理里增删改/排序后，这里跟着变（默认引擎失效时回退第一条）。
        val engines = SearchEngines.all.filter { it.template.isNotBlank() }
        val current = SearchEngines.defaultId()
        engines.forEach { engine ->
            row.addView(TextView(requireContext()).apply {
                text = engine.name
                gravity = Gravity.CENTER
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
                isFocusable = true
                setPadding(dp(14), dp(8), dp(14), dp(8))
            setTextColor(
                if (engine.id == current) requireContext().accentTextColor()
                else ContextCompat.getColor(requireContext(), R.color.text_secondary)
            )
                if (engine.id == current) setTypeface(typeface, android.graphics.Typeface.BOLD)
                setOnClickListener {
                    AppSettings.set(K.SEARCH_ENGINE, engine.id)
                    updateEngineBar()
                    val b2 = binding ?: return@setOnClickListener
                    b2.urlBar.focusEditor()
                    val text = b2.urlBar.text().trim()
                    if (text.isNotBlank() && !cn.olfact.app.link.LinkExtractor.looksLikeUrl(text)) {
                        commit(text)
                    }
                }
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        }
        val lp = (row.layoutParams as? android.widget.FrameLayout.LayoutParams)
            ?: android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        // 地址条已经移到顶部：引擎条贴在它下方、网页内容上沿，而不是原来的底栏上方。
        lp.gravity = Gravity.TOP
        lp.topMargin = 0
        row.layoutParams = lp
        row.visibility = View.VISIBLE
    }

    /**
     * 返回优先级：收地址条 → 收页内查找 → 网页后退 → 回首页。
     */
    private fun handleBack() {
        when {
            (activity as? cn.olfact.app.MainActivity)?.exitBrowserFullscreen() == true -> Unit
            addressVisible -> hideAddressBar()
            findVisible -> hideFind()
            surface?.canGoBack() == true -> {
                // 「返回不重载」：默认用 WebView 历史快照（不重新发请求）。关掉它时，
                // 等后退落定后在 onPageFinished 里重载上一页（见 reloadAfterBack）。
                // 站点级「返回不重载」覆盖全局 `ui.back_no_reload`（当前页所在站点）。
                val siteBackNoReload = runCatching {
                    val pageUrl = surface?.url().orEmpty()
                    val host = android.net.Uri.parse(pageUrl).host
                    if (host.isNullOrBlank()) {
                        null
                    } else {
                        cn.olfact.web.browser.SiteConfigStore.get(requireContext().applicationContext)
                            .configFor(host)
                            .backNoReload
                    }
                }.getOrNull()
                reloadAfterBack = !(siteBackNoReload ?: AppSettings.get(K.BACK_NO_RELOAD))
                surface?.goBack()
            }
            else -> Nav.pop()
        }
        syncBottomBar()
    }

    /**
     * [preclaimed] 是 showTab 在释放旧前台之前从 SurfaceCache 取出的目标。
     * 不传时（首次创建 View / 回前台重建）按当前 boundTabId 直接 take，不涉及 offer。
     */
    private fun buildSurface(b: FragmentBrowserBinding, preclaimed: BrowserSurface? = null) {
        // 先从缓存里找这个标签的 WebView：找到就直接挂回新容器，页面不重载。
        val cached = preclaimed ?: SurfaceCache.take(boundTabId)
        surfaceReused = cached != null
        val s = cached ?: run {
            OlfactServices.browserSurfaceFactory?.create()
                ?: OlfactServices.browserSurface
                ?: DefaultBrowserSurface(requireContext())
        }
        // WebView 必须用 Activity Context 创建：Application Context 上的 WebView 没有
        // Activity/窗口关联，AutofillManager 关联不到 Activity，系统密码管理器不会弹填充建议、
        // 点了填充也没反应。工厂只拿得到 Application Context，所以在首次 createView 前注入
        // 宿主 Activity（Fragment 的 context 就是 Activity）。缓存中的 surface 保留其原 Activity。
        s.withHostContext(requireContext())
        surface = s
        // 边缘手势返回走宿主的 handleBack()：它负责「返回不重载」的站点级/全局判定，
        // 直接 goBack() 会把本应落定后 reload 的页面留在旧快照上（审计 2026-12-25）。
        (s as? WebBrowserSurface)?.onBackRequested = {
            if (surface === s && Nav.current() === this@BrowserFragment) handleBack()
        }
        val host = object : BrowserSurfaceHost {
            override fun onProgress(progress: Int) {
                b.loading.visibility = if (progress in 1..99) View.VISIBLE else View.GONE
                b.urlBar.setProgress(progress)
            }

            override fun onTitle(title: String?) {
                tab?.title = title.orEmpty()
                // 用户正在输入地址时不要抢文本（页面标题变化很频繁）
                if (!addressVisible) b.urlBar.setText(s.url())
                updateTopBar()
                syncBottomBar()
            }

            override fun onUrl(url: String) = acceptPageUrl(url)

            override fun onPageStarted(url: String) {
                if (findVisible) hideFind()
                hideSelectionTranslate()
                // 新导航开始：上一条「继续播放」提示属于上一个页面，先收掉。
                hideResumeHint()
                // 页面跳走时点选模式必须退出，否则 JS 桥会挂在一个已卸载的文档上。
                ElementPicker.cancel()
                // 先把本次导航地址写回标签，再算站点级护眼覆盖：applyEyeCare 读的是
                // BrowserSession.current().url，放在 acceptPageUrl 之前仍是上一页的站点配置（H1-c）。
                acceptPageUrl(url)
                (activity as? cn.olfact.app.MainActivity)?.applyEyeCare()
                hideError()
                syncAiEntryVisibility()
            }

            override fun onPageFinished(url: String) {
                tab?.title = s.title().orEmpty()
                acceptPageUrl(url)
                updateTopBar()
                syncBottomBar()
                // 部分站点会在加载后把键盘焦点自动放到了页面第一个链接（GitHub 的
                // 「Skip to content」蓝条）。只在焦点停在普通链接上时归还给文档，
                // 输入框/可编辑区域的自动焦点不动，避免影响登录页和搜索页。
                s.evaluateJavascript(
                    "(function(){var e=document.activeElement;if(e&&e.tagName==='A'){e.blur();}})()",
                    {}
                )
                // 「历史继续播放提示」：打开的页面如果是上次没看完的媒体地址，给一条可点的续播提示。
                maybeShowResumeHint(url)
                // 「返回不重载」关闭：等后退真正落定后再重载上一页（而不是在 goBack() 后同步 reload 当前页）。
                if (reloadAfterBack) {
                    reloadAfterBack = false
                    s.reload()
                }
            }

            override fun onError(code: Int, description: String, url: String) {
                reloadAfterBack = false
                showError(code, description, url)
            }

            override fun onChooseFiles(
                mimeTypes: List<String>,
                allowMultiple: Boolean,
                onResult: (List<android.net.Uri>?) -> Unit
            ) {
                if (!fileChooser.begin(onResult)) return
                filePickerAllowMultiple = allowMultiple
                val accepted = browserAcceptMimeTypes(mimeTypes)
                val intent = android.content.Intent(android.content.Intent.ACTION_GET_CONTENT).apply {
                    addCategory(android.content.Intent.CATEGORY_OPENABLE)
                    type = accepted.singleOrNull() ?: "*/*"
                    if (accepted.size > 1) putExtra(android.content.Intent.EXTRA_MIME_TYPES, accepted.toTypedArray())
                    putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, allowMultiple)
                    addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                try {
                    filePickerLauncher.launch(android.content.Intent.createChooser(intent, "选择文件"))
                } catch (_: Exception) {
                    filePickerAllowMultiple = false
                    fileChooser.complete(null)
                    Nav.toast("无法打开文件选择器")
                }
            }

            override fun onCancelFileChooser() {
                fileChooser.cancelPending()
            }

            override fun onShowCustomView(view: View, onExit: () -> Unit): Boolean {
                // Cached/paused renderers and stale hosts must never present on a different tab.
                if (surface !== s || binding !== b || !isResumed || Nav.current() !== this@BrowserFragment) return false
                val activity = activity as? cn.olfact.app.MainActivity ?: return false
                hideAddressBar()
                if (findVisible) hideFind()
                return activity.showBrowserFullscreen(s, view, onExit)
            }

            override fun onHideCustomView() {
                (activity as? cn.olfact.app.MainActivity)?.hideBrowserFullscreen(s)
            }

            override fun onLongPress(url: String?, title: String?) {
                LongPressSheet.show(requireContext(), url, title) { showFind() }
            }

            override fun onLongPressAt(url: String?, title: String?, x: Float, y: Float) {
                LongPressSheet.showAt(requireContext(), url, title, b.surfaceContainer, x, y) { showFind() }
            }

            override fun onSelectionChanged(text: String, left: Float, top: Float, right: Float, bottom: Float) {
                showSelectionTranslate(text, left, top, right, bottom)
            }
        }
        // 复用时先换宿主：旧 host 闭包引用的是已销毁的 binding。
        surfaceHost = host
        s.attachHost(host)
        val surfaceView = s.view() ?: s.createView(host)
        s.refreshConfig()
        // 插到最底层：地址条 / 页内查找 / 空白页都是它的上层覆盖条，
        // 直接 addView（追加到末尾）会让 WebView 盖住它们。
        b.surfaceContainer.addView(
            surfaceView,
            0,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
    }

    /** 主框架每次拿到实际地址（启动/落定/同页历史更新）都同步标签、地址条与 DNS 徽标。 */
    private fun acceptPageUrl(url: String) {
        if (url.isNotBlank()) {
            tab?.let { it.url = applyVisitedUrl(it.url, url) }
        }
        val b = binding ?: return
        if (url.isNotBlank()) {
            addressTextAfterUrlEvent(b.urlBar.text(), addressVisible, url)?.let { b.urlBar.setText(it) }
        }
        refreshDohBadge(url.ifBlank { tab?.url })
        updateTopBar()
        // 同页 pushState / 重定向可能只走这里（不触发 onPageStarted）：地址变非空后入口要跟着出现。
        syncAiEntryVisibility()
    }

    private var errorView: View? = null

    /** 主文档加载失败：给错误码 + 重试 + 复制网址，不再白屏。 */
    private fun showError(code: Int, description: String, url: String) {
        val b = binding ?: return
        hideError()
        if (findVisible) hideFind()
        b.loading.visibility = View.GONE
        b.urlBar.setProgress(0)
        val ctx = requireContext()
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.card))
            setPadding(ctx.dpF(28f), ctx.dpF(24f), ctx.dpF(28f), ctx.dpF(24f))
        }
        box.addView(TextView(ctx).apply {
            text = "网页加载失败"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            gravity = Gravity.CENTER
        })
        box.addView(TextView(ctx).apply {
            text = buildString {
                append(friendlyLoadError(code, description))
                if (code != 0) append("（错误码 ").append(code).append("）")
            }
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            gravity = Gravity.CENTER
            setPadding(0, ctx.dpF(10f), 0, ctx.dpF(22f))
        })

        val actions = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        actions.addView(TextView(ctx).apply {
            text = "重试"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(android.graphics.Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(ctx.dpF(20f), ctx.dpF(9f), ctx.dpF(20f), ctx.dpF(9f))
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_button_primary)
            setOnClickListener { hideError(); surface?.reload() }
        })
        actions.addView(TextView(ctx).apply {
            text = "复制网址"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(ctx.accentTextColor())
            gravity = Gravity.CENTER
            setPadding(ctx.dpF(20f), ctx.dpF(9f), ctx.dpF(20f), ctx.dpF(9f))
            setOnClickListener {
                val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("url", url))
                Nav.toast("网址已复制")
            }
        })
        box.addView(actions)

        // 放在 WebView 之上、覆盖条之下：错误页不应挡住地址栏/页内查找。
        b.surfaceContainer.addView(
            box,
            1,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        errorView = box
        box.announceForAccessibility("网页加载失败")
        syncAiEntryVisibility()
    }

    private fun hideError() {
        errorView?.let { (it.parent as? ViewGroup)?.removeView(it) }
        errorView = null
        syncAiEntryVisibility()
    }

    /**
     * 把内核的英文错误翻成一句人话。
     *
     * 以前直接摊 `net::ERR_CONNECTION_TIMED_OUT（错误码 -1）`：用户既不知道是断网、域名错
     * 还是页面进程被杀，只能盲点重试（UI 复核）。原始串仍保留在后面的括号里便于排查。
     */
    private fun friendlyLoadError(code: Int, description: String): String {
        val raw = description.lowercase()
        return when {
            code == -1 || raw.contains("render process") ->
                "页面进程被系统回收了，点「重试」即可恢复"

            raw.contains("err_name_not_resolved") || raw.contains("err_name_resolution_failed") ->
                "找不到这个网址，检查是否输错了"

            raw.contains("err_internet_disconnected") || raw.contains("err_network_changed") ->
                "设备当前没有网络"

            raw.contains("err_connection_timed_out") || raw.contains("err_timed_out") ->
                "连接服务器超时，检查网络后重试"

            raw.contains("err_connection_refused") ->
                "服务器拒绝了连接"

            raw.contains("err_connection_closed") || raw.contains("err_connection_reset") ->
                "连接被中断，稍后重试"

            raw.contains("err_cert") || raw.contains("ssl") || raw.contains("err_ssl") ->
                "这个网站的证书有问题，已停止加载"

            raw.contains("err_blocked_by_client") ->
                "请求被本机设置或广告拦截规则拦下了"

            raw.contains("err_aborted") ->
                "加载被取消了"

            description.isBlank() -> "网络不可用或页面无法访问"
            else -> description
        }
    }

    // ---------------- 继续播放提示（CONTINUE_PLAY） ----------------

    private var resumeBanner: View? = null

    /**
     * 历史继续播放提示（原版基本设置「历史继续播放提示」）。
     *
     * 打开的是媒体地址且播放器里存过断点时，在页面顶部给一条「上次播放到 X，点击继续播放」，
     * 点一下直接进播放页（播放页自己会按断点续播）。普通网页不打扰。
     */
    private fun maybeShowResumeHint(url: String) {
        hideResumeHint()
        if (!AppSettings.get(K.CONTINUE_PLAY) || tab?.incognito == true) return
        if (url.isBlank() || !url.startsWith("http")) return
        if (cn.olfact.web.browser.MediaTypes.of(url) == null) return
        // 与播放页一致：直链自身是来源页，断点键还要计入实际 Referer。
        val request = cn.olfact.app.ui.player.mediaDownloadContext(
            sniffedPageUrl = null,
            currentPageUrl = url,
            headers = cn.olfact.app.ui.player.SnifferFeed.headersFor(url),
            mimeType = null
        )
        val resumeSource = cn.olfact.player.PlaybackSource(
            url = url,
            pageUrl = request.pageUrl,
            referer = request.referer
        )
        val position = runCatching {
            cn.olfact.player.PlayerPrefs(requireContext()).positionOf(resumeSource.resumeKey)
        }.getOrDefault(0L)
        if (position <= 0L) return
        val b = binding ?: return
        val hint = TextView(requireContext()).apply {
            text = "上次播放到 ${formatPosition(position)}，点击继续播放"
            gravity = Gravity.CENTER_VERTICAL
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(requireContext().accentTextColor())
            setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.card))
            setPadding(dp(14), dp(10), dp(14), dp(10))
            isFocusable = true
            isClickable = true
            setOnClickListener {
                hideResumeHint()
                Nav.push(
                    cn.olfact.app.ui.player.PlayerFragment.newInstance(
                        url = url,
                        title = tab?.title?.takeIf { it.isNotBlank() } ?: url,
                        pageUrl = url,
                        autoPlay = true
                    )
                )
            }
        }
        b.surfaceContainer.addView(hint, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP
            topMargin = dp(8)
            marginStart = dp(10)
            marginEnd = dp(10)
        })
        resumeBanner = hint
    }

    private fun hideResumeHint() {
        resumeBanner?.let { (it.parent as? ViewGroup)?.removeView(it) }
        resumeBanner = null
    }

    private fun formatPosition(positionMs: Long): String {
        val totalSeconds = (positionMs / 1000L).coerceAtLeast(0L)
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return if (minutes >= 60) {
            "${minutes / 60} 小时 ${minutes % 60} 分"
        } else {
            "${minutes}:${seconds.toString().padStart(2, '0')}"
        }
    }

    private fun buildFindBar(b: FragmentBrowserBinding) {
        // 页内查找框同样排除出自动填充：这里只查找网页文本，不应出现密码/账号建议。
        androidx.core.view.ViewCompat.setImportantForAutofill(
            b.findBar,
            View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        )
        b.findClose.setOnClickListener { hideFind() }
        b.findInput.doAfterTextChanged { text ->
            if (findVisible) searchInPage(b, text.toString())
        }
        b.findInput.setOnEditorActionListener { _, actionId, event ->
            val submit = actionId == EditorInfo.IME_ACTION_SEARCH ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (submit) hideFindKeyboard(b)
            submit
        }
        updateFindStatus(b, "", false)
        b.findPrev.setOnClickListener { surface?.findNext(false) }
        b.findNext.setOnClickListener { surface?.findNext(true) }
    }

    private fun openSuggestions() {
        val b = binding ?: return
        val text = b.urlBar.text()
        if (!addressVisible || !b.urlBar.editor.hasFocus() || text.isBlank()) {
            suggest?.dismiss()
            return
        }
        if (suggest == null) {
            // 地址条固定在顶部，候选一律向下展开，键盘弹出时也不会被顶到屏幕外。
            suggest = UrlSuggestPopup(requireActivity(), b.urlBar, above = false).apply {
                onOpen = { url ->
                    navigate(url)
                }
                onOpenAll = { list ->
                    // 其余候选进后台标签，不能改 currentId，否则地址栏还是 A、
                    // 会话已经指向最后一个后台标签，切标签/加书签都会错位。
                    list.drop(1).forEach { BrowserSession.openDerived(boundTabId, it.url, selectNew = false) }
                    list.firstOrNull()?.let {
                        navigate(it.url)
                    }
                    syncBottomBar()
                    Nav.toast("已打开 ${list.size} 个标签页")
                }
                onSearch = { text -> navigate(SearchEngines.searchUrlFor(text, suggestEngineId())) }
            }
        }
        suggest?.show(text)
    }

    /** 输入框提交：是链接就直接开，否则搜索。 */
    private fun commit(text: String) {
        if (text.isBlank()) return
        navigate(SearchEngines.urlFor(text))
    }

    /**
     * 「搜索建议来源」映射到引擎 id：off 时不指定，交给设置里当前默认引擎
     * （地址栏里的「搜索」动作仍然可用，只是不再额外走在线建议来源）。
     * 来源引擎被删掉时返回 null，由默认引擎兜底，避免拼出指向已删引擎的搜索行。
     */
    private fun suggestEngineId(): String? =
        SearchEngines.suggestionEngineId(AppSettings.get(K.SUGGEST_SOURCE))

    fun navigate(url: String) {
        hideAddressBar(clearText = false)
        if (findVisible) hideFind()
        load(url)
    }

    fun load(url: String, recordHistory: Boolean = true) {
        reloadAfterBack = false
        hideError()
        binding?.let { b ->
            showWebHost(b)
            // 从空白标签（内嵌主页）直接导航：之前没有渲染器，先补建一个。
            if (surface == null) buildSurface(b)
        }
        tab?.let {
            if (it.url != url) it.title = ""
            it.url = url
        }
        surface?.loadUrl(url)
        // 不在开始加载时抢先写一条无标题记录：失败的导航也会被当成历史，而且页面刚完成
        // 时还会用标题覆盖一次。实际的 http(s) 页面完成后再由渲染层记录（无痕仍不记）。
        binding?.urlBar?.setText(url)
        refreshDohBadge(url)
        syncBottomBar()
        updateTopBar()
        // 从空白页/错误页开始加载新 URL 后即可显示入口；真正失败时会由 showError 再隐藏。
        syncAiEntryVisibility()
    }

    fun reload() {
        reloadAfterBack = false
        if (tab?.url.isNullOrBlank()) homeFragment?.refresh() else surface?.reload()
        syncBottomBar()
    }

    /**
     * 底栏「主页」：退出当前网页，在该标签内切回内嵌主页（标签数量不变）。
     *
     * 与「新建标签」区分：这里不新增标签，也不把旧页面留在 SurfaceCache，否则下一次在
     * 同一标签打开网址时会命中缓存、直接闪回刚退出的网页。主页已在显示时等同回首页顶部。
     */
    fun exitToHomePage() {
        val b = binding ?: return
        val t = tab ?: return
        if (t.url.isBlank()) {
            homeFragment?.scrollToTop()
            return
        }
        if (addressVisible) hideAddressBar(clearText = false)
        if (findVisible) hideFind()
        hideError()
        hideResumeHint()
        // 主页不会复用这个页面，不能让它先挤掉另一个离屏标签再被立即删除。
        releaseSurface(cache = false)
        SurfaceCache.dropTab(boundTabId)
        t.url = ""
        t.title = ""
        showHomeHost(b)
        (activity as? cn.olfact.app.MainActivity)?.applyEyeCare()
    }

    /** 只有带刷新图标的旧布局允许在无前进历史时重载。 */
    fun refreshOrForward(allowRefresh: Boolean) {
        val canForward = canGoForward()
        if (!canForward) {
            if (allowRefresh) reload()
            return
        }
        reloadAfterBack = false
        surface?.goForward()
        syncBottomBar()
    }

    /** 底栏变体「前进后退」里的后退格。 */
    fun goBack() = handleBack()

    fun canGoForward(): Boolean = surface?.canGoForward() == true

    /**
     * 打开地址输入，底栏标题胶囊和页面入口共用。
     *
     * 空白标签页内嵌主页时没有网页地址条，焦点交给内嵌主页的搜索框；
     * 有网页时展开浏览器底部地址条。
     */
    fun openAddressInput() {
        if (tab?.url.isNullOrBlank()) {
            val home = homeFragment
            if (home != null) {
                home.focusSearch()
            } else {
                // 内嵌主页可能还没创建（刚新建的标签页）：下一帧再聚焦。
                handler.post { homeFragment?.focusSearch() }
            }
        } else {
            showAddressBar(selectAll = true)
        }
    }

    /**
     * 长按后退（Via 默认 `keyback=2`）：网页滚到顶部。
     *
     * 直接执行滚动脚本；页面没有可滚动区域或脚本被禁用时静默失败，不弹提示。
     */
    fun scrollToTop() {
        if (tab?.url.isNullOrBlank()) {
            homeFragment?.scrollToTop()
            return
        }
        surface?.evaluateJavascript(
            "(function(){window.scrollTo({top:0,behavior:'smooth'});" +
                "if(document.scrollingElement)document.scrollingElement.scrollTop=0;})()"
        ) {}
    }

    /** 长按前进（Via 默认 `keyforward=3`）：网页滚到底部。 */
    fun scrollToBottom() {
        if (tab?.url.isNullOrBlank()) {
            homeFragment?.scrollToBottom()
            return
        }
        surface?.evaluateJavascript(
            "(function(){var e=document.scrollingElement||document.documentElement;" +
                "window.scrollTo({top:e.scrollHeight,behavior:'smooth'});})()"
        ) {}
    }

    /** 底栏胶囊要显示的标题（当前标签页）：标题为空时退回网址，别显示成「主页」。 */
    fun currentTitle(): String? =
        tab?.title?.takeIf { it.isNotBlank() }
            ?: surface?.title()?.takeIf { it.isNotBlank() }
            ?: tab?.url?.takeIf { it.isNotBlank() }

    private fun syncBottomBar() {
        (activity as? cn.olfact.app.MainActivity)?.refreshBottomBar()
    }

    private fun dp(v: Int) = requireContext().dpF(v.toFloat())

    // ---------------- 页内查找 ----------------

    private fun showFind() {
        val b = binding ?: return
        if (tab?.url.isNullOrBlank() || errorView != null) {
            Nav.toast("当前没有可查找的网页")
            return
        }
        hideAddressBar(clearText = false)
        findVisible = true
        b.findBar.visibility = View.VISIBLE
        syncAiEntryVisibility()
        // 长按浮层刚收起时 window 还没有把焦点还给 Activity；连续补发几次，只在输入框仍持有焦点时。
        ImeInput.focusAndShow(b.findInput)
    }

    private fun hideFind() {
        val b = binding ?: return
        findVisible = false
        clearFindListener()
        surface?.clearFind()
        hideFindKeyboard(b)
        b.findInput.clearFocus()
        b.findBar.visibility = View.GONE
        syncAiEntryVisibility()
        b.findInput.setText("")
        updateFindStatus(b, "", false)
    }

    private fun searchInPage(b: FragmentBrowserBinding, query: String) {
        clearFindListener()
        val s = surface ?: return
        if (query.isBlank()) {
            s.clearFind()
            updateFindStatus(b, "", false)
            return
        }
        // The in-app surfaces both expose a WebView; leave navigation available for a non-WebView fallback.
        val web = s.view() as? WebView
        updateFindStatus(b, if (web == null) "" else "查找中", web == null)
        val request = findRequest
        if (web != null) {
            findWebView = web
            web.setFindListener { active, count, done ->
                if (done && request == findRequest && findVisible && findWebView === web && binding === b) {
                    val status = if (count == 0) "无匹配" else "${active + 1}/$count"
                    updateFindStatus(b, status, count > 0)
                }
            }
        }
        s.findAll(query)
    }

    private fun updateFindStatus(b: FragmentBrowserBinding, text: String, canMove: Boolean) {
        b.findCount.text = text
        for (button in listOf(b.findPrev, b.findNext)) {
            button.isEnabled = canMove
            button.alpha = if (canMove) 1f else 0.38f
        }
    }

    private fun clearFindListener() {
        findRequest++
        findWebView?.takeIf { it === surface?.view() }?.setFindListener(null)
        findWebView = null
    }

    private fun hideFindKeyboard(b: FragmentBrowserBinding) {
        val imm = requireContext().getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(b.findInput.windowToken, 0)
    }

    override fun onDestroyView() {
        handler.removeCallbacks(debounce)
        suggest?.dismiss()
        suggest = null
        releaseSurface()
        hideResumeHint()
        // 引擎切换条挂在 surfaceContainer 上：View 销毁后必须丢掉引用，否则下次重建会写进死 View。
        engineBar = null
        selectionButton = null
        selectionText = ""
        binding = null
        errorView = null
        // 与 onViewCreated 的重置配对：View 没了，视觉状态也不该留着。
        addressVisible = false
        findVisible = false
        reloadAfterBack = false
        super.onDestroyView()
    }

    private fun releaseSurface(cache: Boolean = true) {
        fileChooser.cancelPending()
        clearFindListener()
        // 元素点选挂在旧文档上：不取消的话旧标签的点击仍被 preventDefault 吞掉，
        // 静态的 activeBridgeView 还会一直指向离屏（甚至已被 SurfaceCache 淘汰）的 WebView。
        cn.olfact.app.ui.browser.ElementPicker.cancel()
        val s = surface ?: return
        if (findVisible) s.clearFind()
        // 离开这个页面/标签前先收掉网页全屏：覆盖层挂在 Activity 上，不跟着渲染器进缓存，
        // 否则「切标签 / 进设置」时视频会盖在新页面上。
        s.exitCustomView()
        surface = null
        surfaceHost = null
        (s as? WebBrowserSurface)?.onBackRequested = null
        s.attachHost(null)
        val view = s.view()
        (view?.parent as? ViewGroup)?.removeView(view)
        if (cache && tab != null) SurfaceCache.offer(boundTabId, s) else s.destroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // 进程被杀/配置变更重建时，仍要回到用户当时看的那个标签。
        outState.putLong(KEY_BOUND_TAB, boundTabId)
    }

    companion object {
        internal const val AI_ENTRY_TAG = "olfact.ai.entry"
        private const val ARG_TAB = "tab_id"
        private const val KEY_BOUND_TAB = "bound_tab"
        private const val HOME_TAG = "browser.home"

        fun newInstance(tabId: Long) = BrowserFragment().apply {
            arguments = Bundle().apply {
                putLong(ARG_TAB, tabId)
            }
        }
    }
}
