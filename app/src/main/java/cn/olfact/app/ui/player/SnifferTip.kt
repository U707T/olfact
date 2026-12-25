package cn.olfact.app.ui.player

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import cn.olfact.app.MainActivity
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.core.api.MediaItem
import cn.olfact.core.api.MediaType
import cn.olfact.core.uikit.dpF
import cn.olfact.player.MediaInfo
import cn.olfact.player.PlayerMath

/**
 * 嗅探提示（P0-3）：嗅觉浏览器发现媒体会立刻给用户反馈，olfact 以前只在后台静默记录。
 *
 * 做法：在当前 Activity 的内容层贴一条可点的浮条（不依赖 Toast 的短时长/不可点），
 * 点击直接打开「嗅探结果」浮层（[SnifferSheet]）——即主菜单第 6 格的那个面板。
 *
 * 节流：同一个 URL 30 秒内只提示一次；任意两次提示之间至少 2 秒，避免一个页面
 * 连着 20 个分片/清晰度把浮条刷爆。开关是 `K.SNIFF_TIP`（设置「嗅探提示」）。
 * 站点级「嗅探提示」关闭时（`SiteConfig.sniffTipEnabled = false`）只影响这条可见提示，
 * 嗅探结果仍由 `SnifferFeed` 记录（调用方先记录再提示）。
 */
object SnifferTip {

    /** 同一 URL 的提示间隔。 */
    private const val THROTTLE_MS = 30_000L

    /** 相邻两次提示的最小间隔（不同 URL 之间）。 */
    private const val MIN_GAP_MS = 2_000L

    /** 浮条自动消失时间。 */
    private const val AUTO_HIDE_MS = 6_000L

    private val handler = Handler(Looper.getMainLooper())
    private val lastShownByUrl = HashMap<String, Long>()
    private var lastAnyTipAt = 0L

    /**
     * [lastShownByUrl] / [lastAnyTipAt] 的互斥锁。
     *
     * 嗅探回调来自 WebView IO 线程、JavaBridge 线程和响应探测回调（`SnifferSink` 的
     * `@Synchronized` 只锁单个标签的 sink 实例，跨标签不互斥），而这两个字段是进程级的。
     * 普通 HashMap 在多标签并发写时可能丢条目、扩容期并发读写还会死循环（AUD-11）。
     */
    private val throttleLock = Any()

    private var currentActivity: Activity? = null
    /**
     * Application Context（[install] 时拿到）：站点级开关要走 `SiteConfigStore`，
     * 而嗅探回调来自 WebView 拦截线程/JavaBridge 线程，没有现成 Context。
     */
    @Volatile
    private var appContext: Context? = null
    private var chip: View? = null
    /** 当前 chip 是否是可拖动的悬浮球；关闭开关时只收悬浮球，不误伤普通底部提示。 */
    private var chipIsBubble = false
    private var watchingForeground = false
    private val hideRunnable = Runnable { hideChip() }

    /** 未查看的嗅探结果条数（主菜单角标可用；本对象只统计不渲染）。 */
    @Volatile
    private var unseenCount = 0
    /** 未查看结果所属的页面地址：切到别的页面后开启浮球，不能把上一页的结果挂到新页面上。 */
    @Volatile
    private var unseenPageUrl: String? = null

    fun unseenCount(): Int = unseenCount

    /** 用户打开过嗅探结果（主菜单/浮条），角标清零。 */
    fun markSeen() {
        unseenCount = 0
        unseenPageUrl = null
    }

    /**
     * 安装：只注册一次 Activity 生命周期回调，拿到「当前 Activity」用于贴浮条。
     * 由 `SnifferRecentStore.install` 在启动时调用一次。
     */
    fun install(context: Context) {
        if (watchingForeground) return
        val app = context.applicationContext as? Application ?: return
        appContext = app
        watchingForeground = true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                currentActivity = activity
            }

            override fun onActivityPaused(activity: Activity) {
                if (currentActivity === activity) currentActivity = null
                // 离开页面时把浮条收掉，避免回到别的页面还挂着上一页的提示。
                hideChip()
            }

            override fun onActivityDestroyed(activity: Activity) {
                if (currentActivity === activity) currentActivity = null
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        })
    }

    /** 只对可播放媒体提示（全资源嗅探后图片/脚本/接口不应刷屏）。 */
    private fun isPlayable(item: MediaItem): Boolean = when (item.type) {
        MediaType.HLS, MediaType.DASH, MediaType.MP4, MediaType.AUDIO -> true
        MediaType.OTHER -> false
    }

    /**
     * 嗅探命中时调用（WebView 拦截线程，内部切主线程）。
     *
     * @return 是否真的排了一次可见提示（测试/日志可断言）。
     */
    fun onMediaDetected(item: MediaItem): Boolean {
        // 总开关关闭后，迟到的回调（响应探测/页面桥线程）也不再弹提示。
        if (!AppSettings.get(K.SNIFF_ENABLED)) return false
        // 全局「嗅探提示」与站点级开关取交集（站点只能关）；不弹浮条时结果照样进
        // 「最近嗅探」/嗅探面板——调用方先记录再提示。
        if (!siteAllowsTip(item.pageUrl)) return false
        if (item.url.isBlank()) return false
        if (!isPlayable(item)) return false
        if (!shouldShow(item.url, SystemClock.uptimeMillis())) return false
        handler.post { showChip(item) }
        return true
    }

    /**
     * 该站是否允许弹嗅探提示：站点配置优先于全局（null = 跟随全局）。
     * 没有页面地址（拿不到 host）或站点配置尚未加载时按全局处理，绝不因读配置失败而不提示。
     */
    private fun siteAllowsTip(pageUrl: String?): Boolean {
        val global = AppSettings.get(K.SNIFF_TIP)
        val url = pageUrl?.takeIf { it.isNotBlank() } ?: return global
        val context = appContext ?: return global
        return runCatching {
            cn.olfact.web.browser.SiteConfig.shouldShowSniffTip(
                site = cn.olfact.web.browser.SiteConfigStore.get(context).configFor(url),
                globalEnabled = global
            )
        }.getOrDefault(global)
    }

    /** 节流判断：状态读写都在 [throttleLock] 内完成，可在任意线程调用（AUD-11）。 */
    private fun shouldShow(url: String, now: Long): Boolean {
        synchronized(throttleLock) {
            val last = lastShownByUrl[url]
            if (last != null && now - last < THROTTLE_MS) return false
            if (lastAnyTipAt > 0L && now - lastAnyTipAt < MIN_GAP_MS) return false
            lastShownByUrl[url] = now
            lastAnyTipAt = now
            // 限制 map 大小：只留最近的 64 个 URL，避免长时间浏览后无界增长。
            if (lastShownByUrl.size > MAX_TRACKED_URLS) {
                val iterator = lastShownByUrl.entries.iterator()
                while (lastShownByUrl.size > MAX_TRACKED_URLS && iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                }
            }
            return true
        }
    }

    private fun showChip(item: MediaItem) {
        // 命中到主线程执行之间可能刚好关了总开关：不再弹提示，也不累计未查看角标。
        if (!AppSettings.get(K.SNIFF_ENABLED)) return
        val activity = currentActivity ?: return
        if (activity.isFinishing) return
        if (activity.isDestroyed) return
        unseenCount++
        unseenPageUrl = item.pageUrl
        // 浮条点击走 SnifferSheet.show → Nav.toggleOverlay，只认绑定 MainActivity 的 Nav。
        // 挂在图片查看/播放等独立 Activity 上点了没有任何反应：只累计未查看数，不贴浮条。
        if (activity !is MainActivity) return
        if (floatingAllowed(item.pageUrl)) {
            showBubble(activity)
            return
        }
        hideChip()
        val view = buildChip(activity, item) ?: return
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        content.addView(view)
        chip = view
        chipIsBubble = false
        handler.removeCallbacks(hideRunnable)
        handler.postDelayed(hideRunnable, AUTO_HIDE_MS)
    }

    /** 站点/全局是否允许悬浮嗅探浮球。 */
    private fun floatingAllowed(pageUrl: String?): Boolean {
        if (!AppSettings.get(K.SNIFF_ENABLED)) return false
        val global = AppSettings.get(K.SNIFF_FLOATING)
        val context = appContext ?: return global
        val url = pageUrl?.takeIf { it.isNotBlank() } ?: return global
        return runCatching {
            cn.olfact.web.browser.SiteConfig.shouldShowFloatingSniff(
                site = cn.olfact.web.browser.SiteConfigStore.get(context).configFor(url),
                globalEnabled = global
            )
        }.getOrDefault(global)
    }

    private fun showBubble(activity: Activity) {
        val existing = chip
        if (existing is TextView && existing.isAttachedToWindow && chipIsBubble) {
            existing.text = "嗅 $unseenCount"
            existing.bringToFront()
            return
        }
        hideChip()
        val ctx = activity
        val bubble = TextView(ctx).apply {
            text = "嗅 $unseenCount"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E6000000"))
                setStroke(ctx.dpF(1f).coerceAtLeast(1), Color.parseColor("#66FFFFFF"))
            }
            elevation = ctx.dpF(6f).toFloat()
            isClickable = true
            isFocusable = true
            contentDescription = "悬浮嗅探，$unseenCount 条结果"
            setOnClickListener {
                hideChip()
                markSeen()
                runCatching { SnifferSheet.show(activity) }
            }
            setOnTouchListener(dragBubbleListener(ctx))
        }
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val size = ctx.dpF(50f)
        content.addView(
            bubble,
            // 用 margin 定位而不是 translation：translation 可以把球推出父容器被裁掉，
            // 且拿不到「父容器尺寸」做边界（AUD-09）。
            FrameLayout.LayoutParams(size, size).apply {
                gravity = Gravity.TOP or Gravity.START
            }
        )
        chip = bubble
        chipIsBubble = true
        bubble.post { placeBubble(content, bubble, savedBubblePosition()) }
    }

    /**
     * 悬浮球拖动：位置按父容器夹紧，松手写回比例位置；下次嗅探在原位置出现。
     *
     * 以前直接累加 `translationX/Y`，拖到边缘会被 `android.R.id.content` 裁掉再也找不回来（AUD-09）。
     */
    private fun dragBubbleListener(ctx: Context): View.OnTouchListener {
        var downRawX = 0f
        var downRawY = 0f
        var startLeft = 0
        var startTop = 0
        return View.OnTouchListener { view, event ->
            val parent = view.parent as? View ?: return@OnTouchListener false
            val lp = view.layoutParams as? FrameLayout.LayoutParams ?: return@OnTouchListener false
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startLeft = lp.leftMargin
                    startTop = lp.topMargin
                    true
                }

                android.view.MotionEvent.ACTION_MOVE -> {
                    val maxLeft = (parent.width - view.width).coerceAtLeast(0)
                    val maxTop = (parent.height - view.height).coerceAtLeast(0)
                    lp.leftMargin = (startLeft + (event.rawX - downRawX).toInt()).coerceIn(0, maxLeft)
                    lp.topMargin = (startTop + (event.rawY - downRawY).toInt()).coerceIn(0, maxTop)
                    view.layoutParams = lp
                    true
                }

                android.view.MotionEvent.ACTION_UP -> {
                    val moved = kotlin.math.abs(event.rawX - downRawX) + kotlin.math.abs(event.rawY - downRawY)
                    saveBubblePosition(parent, view)
                    if (moved < ctx.dpF(8f)) view.performClick()
                    true
                }

                android.view.MotionEvent.ACTION_CANCEL -> {
                    saveBubblePosition(parent, view)
                    true
                }

                else -> true
            }
        }
    }

    /** 按父容器的当前尺寸把球放到比例位置；尺寸变化（横竖屏/分屏）也不会跑到屏幕外。 */
    private fun placeBubble(parent: View, bubble: View, position: Pair<Float, Float>) {
        val lp = bubble.layoutParams as? FrameLayout.LayoutParams ?: return
        val maxLeft = (parent.width - bubble.width).coerceAtLeast(0)
        val maxTop = (parent.height - bubble.height).coerceAtLeast(0)
        lp.leftMargin = (position.first.coerceIn(0f, 1f) * maxLeft).toInt()
        lp.topMargin = (position.second.coerceIn(0f, 1f) * maxTop).toInt()
        bubble.layoutParams = lp
    }

    /** 记住球的相对位置（0..1）；默认贴在右缘居中，与原版一致。 */
    private fun saveBubblePosition(parent: View, bubble: View) {
        val prefs = appContext?.getSharedPreferences(BUBBLE_PREFS, Context.MODE_PRIVATE) ?: return
        val lp = bubble.layoutParams as? FrameLayout.LayoutParams ?: return
        val maxLeft = (parent.width - bubble.width).coerceAtLeast(1)
        val maxTop = (parent.height - bubble.height).coerceAtLeast(1)
        prefs.edit()
            .putFloat(BUBBLE_X, (lp.leftMargin.toFloat() / maxLeft).coerceIn(0f, 1f))
            .putFloat(BUBBLE_Y, (lp.topMargin.toFloat() / maxTop).coerceIn(0f, 1f))
            .apply()
    }

    private fun savedBubblePosition(): Pair<Float, Float> {
        val prefs = appContext?.getSharedPreferences(BUBBLE_PREFS, Context.MODE_PRIVATE) ?: return 1f to 0.5f
        if (!prefs.contains(BUBBLE_X) || !prefs.contains(BUBBLE_Y)) return 1f to 0.5f
        return prefs.getFloat(BUBBLE_X, 1f) to prefs.getFloat(BUBBLE_Y, 0.5f)
    }

    /**
     * 全局「悬浮嗅探浮球」开关变化后立即反映到当前页面：
     * 关闭时只移除悬浮球（保留普通底部提示）；开启时若已有未查看结果则立刻显示浮球。
     *
     * @param showIfUnseen 开启时是否补显示当前页尚未查看的浮球（嗅探总开关关闭时传 false）。
     */
    fun onFloatingSettingChanged(showIfUnseen: Boolean = true) {
        handler.post {
            val activity = currentActivity ?: return@post
            // 与 showChip 同口径：独立 Activity 不贴浮球（点了没有可用的 Nav 宿主）。
            if (activity !is MainActivity) return@post
            if (!AppSettings.get(K.SNIFF_ENABLED) || !AppSettings.get(K.SNIFF_FLOATING)) {
                if (chipIsBubble) hideChip()
                return@post
            }
            if (!showIfUnseen || activity.isFinishing || activity.isDestroyed || unseenCount <= 0) return@post
            val pageUrl = cn.olfact.app.data.BrowserSession.current()?.url
            // 只把浮球挂回结果所属的页面；切到别的页后不把上一页的「嗅 N」带过去。
            if (pageUrl != null && pageUrl == unseenPageUrl && floatingAllowed(pageUrl)) {
                hideChip()
                showBubble(activity)
            }
        }
    }

    /**
     * 嗅探总开关变化：关闭时立即收掉浮条/浮球并清掉未查看角标（重开后不会把旧结果重新弹出来）；
     * 开启时恢复为正常提示，不需要额外显示。
     */
    fun onSniffEnabledChanged() {
        if (!AppSettings.get(K.SNIFF_ENABLED)) {
            hideChip()
            unseenCount = 0
            unseenPageUrl = null
        }
    }

    private fun buildChip(activity: Activity, item: MediaItem): View? {
        val ctx = activity
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dpF(16f), ctx.dpF(10f), ctx.dpF(16f), ctx.dpF(10f))
            background = GradientDrawable().apply {
                cornerRadius = ctx.dpF(12f).toFloat()
                setColor(Color.parseColor("#E6000000"))
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                hideChip()
                markSeen()
                runCatching { SnifferSheet.show(activity) }
            }
        }
        card.addView(TextView(ctx).apply {
            text = "发现可播放资源 · " + describe(item)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        card.addView(TextView(ctx).apply {
            text = "点击查看全部嗅探结果"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor("#B3FFFFFF"))
            setPadding(0, ctx.dpF(2f), 0, 0)
        })
        return card.apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                bottomMargin = ctx.dpF(96f)
                marginStart = ctx.dpF(16f)
                marginEnd = ctx.dpF(16f)
            }
        }
    }

    /** 「HLS · 03:20 · 12.4 MB」；拿不到的字段不占位。 */
    private fun describe(item: MediaItem): String {
        val parts = ArrayList<String>(3)
        parts += when (item.type) {
            MediaType.HLS -> "HLS"
            MediaType.DASH -> "DASH"
            MediaType.MP4 -> "MP4"
            MediaType.AUDIO -> "音频"
            MediaType.OTHER -> "媒体"
        }
        item.durationMs?.takeIf { it > 0L }?.let { parts += PlayerMath.formatDuration(it) }
        MediaInfo.formatSize(item.contentLength ?: 0L)?.let { parts += it }
        return parts.joinToString(" · ")
    }

    private fun hideChip() {
        handler.removeCallbacks(hideRunnable)
        val view = chip ?: return
        chip = null
        chipIsBubble = false
        runCatching { (view.parent as? ViewGroup)?.removeView(view) }
    }

    private const val MAX_TRACKED_URLS = 64

    /** 悬浮球位置（相对父容器的 0..1 比例），跨页面 / 冷启动沿用。 */
    private const val BUBBLE_PREFS = "sniffer_tip"
    private const val BUBBLE_X = "bubble_x"
    private const val BUBBLE_Y = "bubble_y"
}
