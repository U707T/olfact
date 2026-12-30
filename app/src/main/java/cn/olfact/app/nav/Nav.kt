package cn.olfact.app.nav

import android.view.View
import android.widget.Toast
import androidx.fragment.app.Fragment
import cn.olfact.app.R
import cn.olfact.app.MainActivity
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.ui.HomeFragment
import cn.olfact.app.ui.TabsFragment
import cn.olfact.app.ui.browser.BrowserFragment
import cn.olfact.app.ui.download.DownloadListFragment
import cn.olfact.app.ui.settings.SettingsFragment

/** 页面需要控制底部栏时实现它。 */
interface ChromeAware {
    val showsBottomBar: Boolean get() = false
    val barId: String? get() = null

    /** 底栏标题胶囊显示的文字；null = 由宿主兜底成「主页」。 */
    val barTitle: String? get() = null
}

/**
 * 单 Activity + Fragment 栈。
 *
 * 没有用 Navigation Component：这里只需要「push / pop / 换根」三件事，
 * 引入 nav 会多一个依赖和一套 XML，收益不成正比。
 */
object Nav {

    private var host: MainActivity? = null
    private var containerId: Int = 0

    /** 全局返回兜底：面板/子页没各自注册回调时，系统返回先 pop 一页而不是结束 Activity。 */
    private var backCallback: androidx.activity.OnBackPressedCallback? = null

    /** 回调注册在哪个 Activity 上：注销要走同一个 dispatcher，不能拿新 Activity 去移旧的。 */
    private var backCallbackHost: MainActivity? = null

    /** 覆盖层切换时同步无障碍焦点，避免读屏/键盘操作到被遮住的页面。 */
    private var a11yListener: androidx.fragment.app.FragmentManager.OnBackStackChangedListener? = null

    /** 连点去重：同一类页面 400ms 内只入栈一次，避免双击叠出两份一样的页面。 */
    private var lastPushClass: String? = null
    private var lastPushAt = 0L

    fun attach(activity: MainActivity, container: Int) {
        // 新 Activity 上先摘掉旧实例的回调（重建 / 测试里连续 setup 多个 Activity 时都要清）。
        val previousHost = backCallbackHost
        val previous = backCallback
        if (previousHost != null && previous != null) {
            // 只失能、不 removeCallback：旧 dispatcher 随旧 Activity 一起消失，而
            // `OnBackPressedDispatcher.removeCallback` 在当前依赖里不可用（CI 编译报 unresolved）。
            previous.isEnabled = false
        }
        backCallback = null
        backCallbackHost = null
        // 连点去重是进程级状态：新 Activity（或下一个测试用例）不该继承上一个的 400ms 窗口。
        lastPushClass = null
        lastPushAt = 0L
        host = activity
        containerId = container
        // 绝大多数一级面板（设置/工具箱/关于/下载详情/设置子页）只有「点遮罩」或页头箭头返回，
        // 没有 OnBackPressedCallback；此前系统返回会落到 Activity 默认路径直接 finish——
        // 用户在设置页一划返回就退出了应用（UI 复核 P0）。
        // 这里注册一个优先级最低的兜底：有返回栈就 pop，栈空才交回系统（首页返回 = 退出）。
        val callback = object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val fm = activity.supportFragmentManager
                if (fm.isStateSaved) return
                if (fm.backStackEntryCount > 0) {
                    pop()
                } else {
                    // 首页/浏览器根页：交给系统（Activity 默认返回 = 退出应用）。
                    isEnabled = false
                    activity.onBackPressedDispatcher.onBackPressed()
                }
            }
        }
        activity.onBackPressedDispatcher.addCallback(activity, callback)
        backCallback = callback
        backCallbackHost = activity
        val fm = activity.supportFragmentManager
        a11yListener?.let { fm.removeOnBackStackChangedListener(it) }
        val listener = androidx.fragment.app.FragmentManager.OnBackStackChangedListener {
            updateOverlayAccessibility(fm)
        }
        fm.addOnBackStackChangedListener(listener)
        a11yListener = listener
    }

    /**
     * 只有最上层页面参与无障碍：`pushOverlay` 用 add，下层页面仍在同一窗口里，
     * 不隐藏的话 TalkBack 会滑到被遮住的首页/浏览器控件并双击触发。
     */
    private fun updateOverlayAccessibility(fm: androidx.fragment.app.FragmentManager) {
        val top = current() ?: return
        fm.fragments.forEach { fragment ->
            val view = fragment.view ?: return@forEach
            view.importantForAccessibility = if (fragment === top) {
                View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            } else {
                View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
        }
    }

    fun detach(activity: MainActivity) {
        // 同上：Activity 正在销毁，失能即可，不依赖 removeCallback。
        backCallback?.isEnabled = false
        backCallback = null
        a11yListener?.let {
            runCatching { activity.supportFragmentManager.removeOnBackStackChangedListener(it) }
        }
        a11yListener = null
        if (backCallbackHost === activity) backCallbackHost = null
        if (host === activity) host = null
    }

    private fun tx() = host!!.supportFragmentManager.beginTransaction()

    /**
     * 连点去重：`toggle/push` 的事务是异步的，`current()` 在下一帧之前仍指向旧页面，
     * 第二次点击会被判成「当前不是目标页」再 push 一层（双击书签/设置会叠两层）。
     */
    private fun shouldSkipPush(fragment: Fragment): Boolean {
        val now = System.currentTimeMillis()
        val cls = fragment.javaClass.name
        val skip = cls == lastPushClass && now - lastPushAt < PUSH_DEDUPE_MS
        lastPushClass = cls
        lastPushAt = now
        return skip
    }

    /** 任何会改变栈顶的操作都要清掉连点窗口，否则「关掉再马上打开同一页」会被静默吞掉。 */
    private fun resetPushDedupe() {
        lastPushClass = null
        lastPushAt = 0L
    }

    /**
     * 推入一页（设置子页 / 下载详情 / 播放页 / 关于 …）。
     *
     * **add 而不是 replace**：以前用 replace，返回时下层页面被重建——列表回到顶部、
     * 排序/筛选状态丢失、面板入场动画重播一次，用户感觉「又打开了一遍」（UI 复核）。
     * add 与 [pushOverlay] 共用同一套返回栈语义，只是转场用左右滑入/滑出。
     *
     * 代价：下层 Fragment 保持 RESUMED（不会走 onPause），所以覆盖层必须是**不透明**的整页；
     * 半透明面板请用 [pushOverlay]。
     */
    fun push(fragment: Fragment) {
        if (shouldSkipPush(fragment)) return
        val fm = host!!.supportFragmentManager
        // 兜底：容器为空时先放首页，保证任何 push 都有可返回的根页面，
        // 不会出现「返回后容器空白」。
        if (fm.findFragmentById(containerId) == null) {
            fm.beginTransaction().replace(containerId, HomeFragment.newInstance()).commitNow()
        }
        tx().setCustomAnimations(
            R.anim.slide_in_right, R.anim.fade_out,
            R.anim.fade_in, R.anim.slide_out_right
        ).add(containerId, fragment).addToBackStack(fragment.javaClass.simpleName).commit()
    }

    /**
     * 以「底部弹出」的动效推入覆盖层（原版多窗口是 TranslateFromBottom 的全屏弹层）。
     * 只影响转场动画，返回栈行为与 [push] 一致。
     */
    fun pushSheet(fragment: Fragment) {
        val fm = host!!.supportFragmentManager
        if (fm.findFragmentById(containerId) == null) {
            fm.beginTransaction().replace(containerId, HomeFragment.newInstance()).commitNow()
        }
        tx().setCustomAnimations(
            R.anim.sheet_in, R.anim.fade_out,
            R.anim.fade_in, R.anim.sheet_out
        ).replace(containerId, fragment).addToBackStack(fragment.javaClass.simpleName).commit()
    }

    /**
     * 以「原版一级菜单页」的方式推入覆盖层：**add 而不是 replace**。
     *
     * 原版从主菜单进入历史/插件/书签这些页面时，页面是一块上圆角面板，
     * 底下那层页面还在（被 40% 黑遮罩压暗，点遮罩返回）。要复刻这个观感，
     * 被覆盖的 Fragment 必须留在视图树里，所以这里用 add；
     * 进入/退出动画由 [cn.olfact.core.uikit.SheetPageView] 自己做（遮罩淡入 + 面板上移），
     * 不在这里叠 Fragment 转场，否则遮罩会跟着整页从底部滑上来。
     *
     * 返回栈行为与 [push] 一致：系统返回键 / 点遮罩都会 pop 掉这一层。
     */
    fun pushOverlay(fragment: Fragment) {
        // 连点保护：首页固定入口（书签/下载/历史/设置）直接走这里；事务异步提交，
        // 400ms 内的第二次点击若不再拦一次，会盖出两层同样的面板（与 push 同口径）。
        if (shouldSkipPush(fragment)) return
        val fm = host!!.supportFragmentManager
        if (fm.findFragmentById(containerId) == null) {
            fm.beginTransaction().replace(containerId, HomeFragment.newInstance()).commitNow()
        }
        // 高级材质显示：只截当前画面的一张小图（1/8），由面板接管显示；
        // 面板不是 SheetPageView 或用户关闭开关时不产生任何位图。
        val blur = cn.olfact.app.data.AppSettings.get(cn.olfact.app.data.K.GAUSSIAN_BLUR) &&
            cn.olfact.core.uikit.SheetBackdrop.prepare(host?.window)
        // 进场由 SheetPageView 自己演（遮罩淡入 + 面板上移）；退场以前是 0 时长硬切，
        // 与多窗口的双向动画不是一套手感。这里给 pop 补一次 180ms 淡出。
        tx().setCustomAnimations(0, 0, R.anim.fade_in, R.anim.fade_out)
            .add(containerId, fragment)
            .addToBackStack(fragment.javaClass.simpleName)
            .commit()
        if (blur) {
            // 立即挂载新面板，确保它在 onAttachedToWindow 时取到刚截好的底图。
            fm.executePendingTransactions()
            if (fragment.view !is cn.olfact.core.uikit.SheetPageView &&
                fragment.view !is cn.olfact.core.uikit.BottomDrawerLayout
            ) {
                cn.olfact.core.uikit.SheetBackdrop.clear()
            }
        }
    }

    /**
     * 点一下进入，再点一下退出。
     *
     * 当前页面已经匹配 [matcher] 就 [pop]（回到上一页），否则 [push]。
     * 默认按类名匹配；带参数的页面（如设置子页）传自定义 matcher。
     *
     * 标签页用 [pushOverlay]：半透明底部抽屉压在页面上，保留底层页面供模糊/透出。
     */
    fun toggle(fragment: Fragment, matcher: (Fragment) -> Boolean = { it.javaClass == fragment.javaClass }) {
        if (current()?.let(matcher) == true) {
            pop()
        } else if (fragment is TabsFragment) {
            // 标签页是压在页面上的半透明抽屉：用 add 保留底层页面（模糊底图才有内容可截）。
            pushOverlay(fragment)
        } else {
            push(fragment)
        }
    }

    /** [toggle] 的覆盖层版本：一级菜单页（历史/插件/书签/收藏/工具…）用它。 */
    fun toggleOverlay(
        fragment: Fragment,
        matcher: (Fragment) -> Boolean = { it.javaClass == fragment.javaClass }
    ) {
        if (current()?.let(matcher) == true) pop() else pushOverlay(fragment)
    }

    /**
     * 换根页面（清空返回栈）。
     *
     * 用 `commitNow` 而不是 `commit`：`replace` 是异步的，中间会有一段「容器里没有
     * Fragment」的窗口，此时 `Nav.current()` 返回 null，底栏会被当成「当前页不需要底栏」
     * 而隐藏、inset 也跟着改——这正是「切标签/返回之后首页 UI 忽隐忽现」的来源。
     */
    fun root(fragment: Fragment) {
        resetPushDedupe()
        val fm = host!!.supportFragmentManager
        if (fm.backStackEntryCount > 0) {
            fm.popBackStackImmediate(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)
        }
        fm.beginTransaction().replace(containerId, fragment).commitNow()
        updateOverlayAccessibility(fm)
    }

    /**
     * 返回。栈里没有上一页时回到首页，而不是「点了没反应」。
     *
     * 典型场景：标签页里选标签 / 新建标签走后 [root]，浏览器不在返回栈里，
     * 系统返回键和页面左上角箭头都必须还能回到首页。
     */
    fun pop() {
        val fm = host?.supportFragmentManager ?: return
        resetPushDedupe()
        // 用 immediate：底栏显隐、inset 都依赖「pop 之后 current() 已经是上一页」，
        // 异步 pop 会让 refreshBottomBar / applyChrome 读到旧页面，出现底栏不更新。
        if (fm.backStackEntryCount > 0) fm.popBackStackImmediate() else openHome()
    }

    /**
     * 如果返回栈里的上一页就是 [clazz]（例如从浏览器进入标签页），pop 回去。
     * @return true 表示已经 pop；调用方不要再 push/root。
     */
    fun popIfPreviousIs(clazz: Class<out Fragment>): Boolean {
        val fm = host?.supportFragmentManager ?: return false
        val previous = fm.backStackEntryCount - 2
        if (previous >= 0 && fm.getBackStackEntryAt(previous).name == clazz.simpleName) {
            pop()
            return true
        }
        return false
    }

    /**
     * 当前可见（最上层）的 Fragment。
     *
     * 一级页用 [pushOverlay] 以 add 方式叠在上一层之上，`findFragmentById` 会返回栈底那个，
     * 所以这里取「容器里最后 add 且仍存活」的实例；replace 路径下与旧行为一致。
     */
    fun current(): Fragment? {
        val fm = host?.supportFragmentManager ?: return null
        return fm.fragments.lastOrNull {
            it.id == containerId && it.isAdded && !it.isRemoving && !it.isDetached
        }
    }

    fun openHome() {
        resetPushDedupe()
        if (current() is HomeFragment) return
        // 首页是栈底页面：能弹回就弹回，保留同一个 HomeFragment 实例；
        // 只有在栈底不是首页（例如外链冷启动兜底失败）时才重建。
        val fm = host?.supportFragmentManager
        if (fm != null && fm.backStackEntryCount > 0) {
            fm.popBackStackImmediate(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)
        }
        if (current() !is HomeFragment) root(HomeFragment.newInstance())
    }

    /**
     * 标签页覆盖层里选中/新建标签时调用。
     *
     * 原版多窗口是一个覆盖层：选中即收起，底下的页面直接显示新标签，
     * 而不是把 Home 和返回栈一起清掉。这里先 pop 掉覆盖层：
     * - 底下是浏览器 → 直接换绑标签（保留滚动与返回栈）；
     * - 底下是首页 → push 一个浏览器（返回键仍能回到首页）；
     * - 其它（设置/下载等）→ 返回 false，由调用方决定怎么打开。
     *
     * @return true 表示已经完成切换；false 表示底下不是可复用的页面。
     */
    fun switchToTab(tabId: Long): Boolean {
        val fm = host?.supportFragmentManager ?: return false
        if (current() !is TabsFragment) return false
        if (fm.backStackEntryCount > 0) fm.popBackStackImmediate()
        val target = BrowserSession.tabs.firstOrNull { it.id == tabId } ?: return false
        return when (val under = current()) {
            is BrowserFragment -> {
                // 空白标签（新标签页）在浏览器内展示内嵌主页：不跳走、不清返回栈。
                under.showTab(tabId)
                true
            }
            is HomeFragment -> {
                push(BrowserFragment.newInstance(tabId))
                true
            }
            else -> {
                push(BrowserFragment.newInstance(tabId))
                true
            }
        }
    }

    fun goHome() = openHome()

    fun openTabs() = toggle(TabsFragment()) { it is TabsFragment }
    fun openDownloads() = toggleOverlay(DownloadListFragment())

    fun openSettings() = toggleOverlay(SettingsFragment())

    fun openTab(tabId: Long) {
        val tab = BrowserSession.tabs.firstOrNull { it.id == tabId } ?: return
        BrowserSession.select(tabId)
        val browser = current() as? BrowserFragment
        // 空白标签（新标签页）在浏览器里展示内嵌主页，保留返回栈与标签语义。
        if (browser != null) browser.showTab(tabId)
        else push(BrowserFragment.newInstance(tabId))
    }

    /**
     * 打开网址。
     *
     * [reuseCurrent] = true 时在当前标签里导航（首页搜索/最近访问），
     * 避免每点一次就新增一个标签；外部链接和书签默认新标签。
     */
    fun openBrowser(url: String?, reuseCurrent: Boolean = false) {
        // 外部入口正在显示标签列表时，先收起列表，避免浏览器返回到一个陈旧覆盖层。
        if (current() is TabsFragment) pop()
        if (url == null) {
            // 不指定地址 = 打开一个新标签页；新标签页就是浏览器里的内嵌主页，
            // 不再跳到独立首页（那会清空返回栈，返回键直接退出应用）。
            val blank = if (reuseCurrent) BrowserSession.openInCurrent(null) else BrowserSession.openBlank()
            val browser = current() as? BrowserFragment
            if (browser != null) browser.showTab(blank.id) else push(BrowserFragment.newInstance(blank.id))
            return
        }
        val browser = current() as? BrowserFragment
        val previous = BrowserSession.current()
        val reusesBlank = previous?.let { it.url.isBlank() && !it.incognito } == true
        if (!reuseCurrent && !reusesBlank && BrowserSession.tabs.size >= BrowserSession.MAX_TABS) {
            toast("标签已达上限（${BrowserSession.MAX_TABS}），最早的后台标签会被关闭")
        }
        if (reuseCurrent && browser != null) {
            browser.navigate(url)
            return
        }
        val tab = when {
            reuseCurrent -> BrowserSession.openInCurrent(url)
            else -> BrowserSession.openOrReuseBlank(url)
        }
        if (browser != null) {
            // 浏览器已显示时新建/切换标签，不再增加一层 BrowserFragment。
            if (reusesBlank) browser.navigate(url)
            else browser.showTab(tab.id, recordHistory = true)
        } else {
            push(BrowserFragment.newInstance(tab.id))
        }
    }

    fun context(): android.content.Context? = host

    fun toast(message: String) {
        val ctx = host ?: return
        Toast.makeText(ctx, message, Toast.LENGTH_SHORT).show()
    }

    /** 连点去重窗口：比一次事务（下一帧）长，比「用户真的想连开两页」短。 */
    private const val PUSH_DEDUPE_MS = 400L
}
