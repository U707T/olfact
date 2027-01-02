package cn.olfact.app.menu

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.HorizontalScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import cn.olfact.app.MainActivity
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.K
import cn.olfact.app.data.ModuleBackends
import cn.olfact.app.data.UaSettings
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.ai.AiActions
import cn.olfact.app.ui.ai.AiMode
import cn.olfact.app.ui.bookmark.BookmarksFragment
import cn.olfact.app.ui.bookmark.BookmarkEditDialog
import cn.olfact.app.ui.browser.BrowserFragment
import cn.olfact.app.ui.download.DownloadListFragment
import cn.olfact.app.ui.history.HistoryFragment
import cn.olfact.app.ui.player.SnifferSheet
import cn.olfact.app.ui.settings.SettingsPageFragment
import cn.olfact.app.ui.settings.pages.LogFragment
import cn.olfact.app.ui.settings.pages.ScriptFragment
import cn.olfact.app.ui.settings.pages.UaFragment
import cn.olfact.core.uikit.NineGrid
import cn.olfact.core.uikit.dpF
import cn.olfact.web.browser.UaManager

/**
 * Via 式主菜单：每页 2 行 × 5 列、左右滑动切页 + 圆点指示，底部电源 / 收起 / 模糊开关。
 *
 * 白色大圆角面板、没有拖拽把手；图标为统一重绘的墨笺单色线性图标。
 * 第一页按 Via 高频顺序排（夜间/书签/历史/下载/隐身 + 加书签/电脑模式/AI/翻译/拦截），
 * 第二页保留浏览工具与设置。阅读模式和网站配置都有真实后端，AI 从主菜单直接进入总结。
 * 背景模糊与设置页的「高斯模糊背景」共用同一个键，可在打开菜单时即时切换。
 */
object MainMenuSheet {

    /** Via 主菜单每页 2 行 × 5 列。 */
    private const val MENU_PAGE_SIZE = 10

    /** 当前显示的弹层：再次点「菜单」时先收起，而不是叠一层新的。 */
    private var currentSheet: MenuSheet? = null

    /** 本进程是否已经提示过「无痕不隔离 Cookie」；提示一次即可，不重复打断。 */
    private var incognitoNoticeShown = false

    private data class Item(
        val icon: Int,
        val label: String,
        val tint: Boolean = true,
        val action: (MainActivity) -> Unit
    )

    fun toggle(activity: MainActivity) {
        val sheet = currentSheet
        if (sheet != null && sheet.isShowing) {
            sheet.dismiss()
        } else {
            show(activity)
        }
    }

    /** Activity 销毁时清掉静态引用，避免 Dialog 持有已销毁的 Activity。 */
    fun dismiss() {
        currentSheet?.takeIf { it.isShowing }?.dismiss()
        currentSheet = null
        BlurBackdrop.cancelPending()
    }

    fun show(activity: MainActivity) {
        // 高级材质显示（高斯模糊）：先把「菜单弹起前」的画面截下来糊一层，
        // 弹层本身仍是白卡；关掉时退回原来的纯色遮罩，不额外耗性能。
        val blurEnabled = AppSettings.get(K.GAUSSIAN_BLUR)
        val sheet = MenuSheet(activity, blurEnabled)
        currentSheet = sheet
        sheet.setOnDismissListener {
            if (currentSheet === sheet) currentSheet = null
        }
        if (blurEnabled) {
            // 真机走 PixelCopy 异步路径，主线程不阻塞；不支持时同步截一张小图兜底。
            val token = BlurBackdrop.expect(isLive = { sheet.isShowing && currentSheet === sheet })
            val started = BlurBackdrop.captureAsync(activity, token) { drawable ->
                if (sheet.isShowing) sheet.setBackdrop(drawable)
            }
            if (!started) {
                BlurBackdrop.cancelPending()
                sheet.setBackdrop(BlurBackdrop.backdropFor(activity))
            }
        }

        // Via 当前主菜单：每页 2 行 × 5 列、左右滑动切页，圆点指示当前页。
        val items = buildMenuItems()
        val pages = items.chunked(MENU_PAGE_SIZE)
        var pageWidth = activity.resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val pager = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val pageRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        pages.forEachIndexed { pageIndex, pageItems ->
            val grid = NineGrid(activity)
            val offset = pageIndex * MENU_PAGE_SIZE
            grid.setItems(pageItems.map { NineGrid.Item(it.icon, it.label, it.tint) }) { index ->
                sheet.dismiss()
                items[offset + index].action(activity)
            }
            pageRow.addView(
                grid,
                LinearLayout.LayoutParams(pageWidth, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
        }
        pager.addView(pageRow)
        sheet.add(pager)

        val dots = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, activity.dpF(2f), 0, activity.dpF(4f))
        }
        var currentPage = 0
        pager.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val width = right - left
            if (width > 0 && width != pageWidth) {
                pageWidth = width
                for (i in 0 until pageRow.childCount) {
                    val child = pageRow.getChildAt(i)
                    child.layoutParams = child.layoutParams.apply { this.width = pageWidth }
                }
                pager.post { pager.scrollTo(currentPage * pageWidth, 0) }
            }
        }
        fun renderDots(selected: Int) {
            dots.removeAllViews()
            pages.indices.forEach { index ->
                dots.addView(View(activity).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(
                            if (index == selected) ContextCompat.getColor(activity, R.color.text_primary)
                            else ContextCompat.getColor(activity, R.color.text_hint)
                        )
                    }
                    isFocusable = true
                    contentDescription = "主菜单第 ${index + 1} 页"
                    setOnClickListener {
                        pager.smoothScrollTo(index * pageWidth, 0)
                        currentPage = index
                        renderDots(index)
                    }
                }, LinearLayout.LayoutParams(activity.dpF(6f), activity.dpF(6f)).apply {
                    marginStart = activity.dpF(4f)
                    marginEnd = activity.dpF(4f)
                })
            }
        }
        if (pages.size > 1) {
            renderDots(0)
            pager.setOnScrollChangeListener { _, scrollX, _, _, _ ->
                if (pageWidth > 0) {
                    val page = ((scrollX + pageWidth / 2) / pageWidth).coerceIn(0, pages.lastIndex)
                    if (page != currentPage) {
                        currentPage = page
                        renderDots(page)
                    }
                }
            }
            sheet.add(dots)
        }

        // Via 底部只留图标动作：电源在右、收起在最右（实测约 69% / 86% 宽度处）。
        // olfact 多一个背景模糊即时开关：rc49 把原来的「模糊/不模糊」文字按钮换成
        // 墨笺线性水滴图标（mj_ic_blur），与 Via 的纯图标底栏一致；点击语义、同一个设置键
        // 「高斯模糊背景」都不变，contentDescription 仍明确播报当前状态。
        val footer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, activity.dpF(4f), 0, activity.dpF(10f))
        }
        fun iconAction(
            icon: Int,
            label: String,
            weight: Float,
            tint: Int = R.color.text_primary,
            tag: String? = null,
            /** 图形可绘区边长 = 44dp 热区 - 2×padding；默认 24dp 与上方九宫格图标同大。 */
            iconPaddingDp: Float = 10f,
            onClick: () -> Unit
        ) {
            footer.addView(ImageView(activity).apply {
                setImageResource(icon)
                contentDescription = label
                isFocusable = true
                imageTintList = ContextCompat.getColorStateList(activity, tint)
                if (tag != null) this.tag = tag
                // 电源/模糊 24dp 图形 + 10dp 内边距 = 44dp 可点高度，与九宫格 24dp 图标对齐；
                // 收起箭头只占 24dp 视口的一半宽，保留 32dp 可绘区，避免缩小后过细。
                val pad = activity.dpF(iconPaddingDp)
                setPadding(pad, pad, pad, pad)
                background = ContextCompat.getDrawable(activity, cn.olfact.core.R.drawable.uikit_ripple_row)
                setOnClickListener { onClick() }
            }, LinearLayout.LayoutParams(0, activity.dpF(44f), weight))
        }
        val blurOn = AppSettings.get(K.GAUSSIAN_BLUR)
        iconAction(
            R.drawable.mj_ic_blur,
            if (blurOn) "关闭背景模糊" else "开启背景模糊",
            1f,
            tint = if (blurOn) R.color.text_primary else R.color.text_hint,
            tag = BLUR_FOOTER_TAG
        ) {
            val next = !AppSettings.get(K.GAUSSIAN_BLUR)
            AppSettings.set(K.GAUSSIAN_BLUR, next)
            sheet.dismiss()
            show(activity)
            Nav.toast(if (next) "已开启背景模糊" else "已关闭背景模糊")
        }
        // 空白占位把电源/收起推到右侧：对齐 Via 底部「... [电源] [收起]」的位置。
        footer.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1.8f))
        iconAction(R.drawable.mj_ic_power, "退出软件", 1f) {
            // 电源图标就在拇指位置，单击即退太容易误触；开着「退出清除数据」时
            // 这次退出还会清掉历史与登录态，必须二次确认（UI 复核）。
            cn.olfact.app.ui.common.Dialogs.confirm(
                activity,
                "退出软件",
                if (AppSettings.get(K.PRIVACY_CLEAR_ON_EXIT)) {
                    "已开启「返回键退出时清除数据」：这次退出会清除历史、Cookie、标签会话与最近嗅探，所有网站将退出登录。"
                } else {
                    "确定退出嗅觉浏览器？"
                },
                danger = true,
                positiveLabel = "退出"
            ) {
                activity.finishAffinity()
            }
        }
        iconAction(R.drawable.mj_ic_collapse, "收起菜单", 1f, iconPaddingDp = 6f) { sheet.dismiss() }
        sheet.add(footer)
        sheet.show()
    }

    /**
     * Via 式两行分页菜单（每页 10 格）。这里保留 olfact 已有功能，并按 Via 第一页的
     * 高频顺序排：夜间/书签/历史/下载/隐身 + 添加/电脑模式/AI/翻译/拦截。
     * 第二页放浏览工具；设置从底部图标移到第二页，底部保留电源、收起和模糊快捷开关。
     */
    private fun buildMenuItems(): List<Item> =
        buildList {
            // 第一页：与 Via 7.6.1 首页菜单顺序对应的常用动作。
            add(Item(R.drawable.mj_ic_night, "夜间模式") { toggleNight(it) })
            add(Item(R.drawable.mj_ic_bookmark, "书签") { Nav.toggleOverlay(BookmarksFragment()) })
            add(Item(R.drawable.mj_ic_history, "历史") { Nav.toggleOverlay(HistoryFragment()) })
            add(Item(R.drawable.mj_ic_download, "下载") { Nav.toggleOverlay(DownloadListFragment()) })
            add(Item(R.drawable.mj_ic_incognito, "隐身") { openIncognito(it) })
            add(Item(R.drawable.mj_ic_bookmark_add, "加书签") { addBookmark(it) })
            add(Item(
                R.drawable.mj_ic_ua,
                if (desktopModeOn()) "手机模式" else "电脑模式"
            ) { toggleDesktopMode() })
            add(Item(R.drawable.ic_ai, "AI") { openAi(it) })
            add(Item(R.drawable.mj_ic_translate, "翻译") {
                AiActions.openAssistant(it, AiMode.TRANSLATE_PAGE)
            })
            add(Item(
                R.drawable.mj_ic_adblock_check,
                if (AppSettings.get(K.AD_ENABLED)) "关闭拦截" else "开启拦截"
            ) { toggleAdBlock() })

            // 第二页：浏览工具与设置。
            add(Item(R.drawable.mj_ic_sniff, "悬浮嗅探") { SnifferSheet.show(it) })
            // Via 式简洁「UA 切换」面板页（预设 / 自定义 / 按站点）。
            add(Item(R.drawable.mj_ic_globe, "UA标识") {
                Nav.toggleOverlay(UaFragment()) { f -> f is UaFragment }
            })
            // 原版是「网络日志」（网页请求），不是应用运行日志。
            add(Item(R.drawable.mj_ic_network_log, "网络日志") {
                Nav.toggleOverlay(cn.olfact.app.ui.browser.NetworkLogFragment())
            })
            add(Item(R.drawable.mj_ic_refresh, "刷新") { reload() })
            add(Item(R.drawable.mj_ic_toolbox, "工具箱") { Nav.toggleOverlay(cn.olfact.app.ui.tools.ToolsFragment()) })
            // 原版「阅读模式」：Readability 抽正文，可调字号/背景、支持朗读。
            add(Item(R.drawable.mj_ic_reader, "阅读模式") {
                val tab = BrowserSession.current()
                val url = tab?.url?.takeIf { it.isNotBlank() }
                if (url == null) {
                    Nav.toast("当前没有可进入阅读模式的页面")
                } else {
                    cn.olfact.app.ui.reader.ReaderActivity.openFromCurrentPage(it, url, tab.title)
                }
            })
            add(Item(R.drawable.mj_ic_fullscreen, "全屏") { toggleFullscreen(it) })
            // 「网站配置」（按域名的 JS/图片/夜间/UA/DoH），点当前域名直接进入编辑态。
            add(Item(R.drawable.mj_ic_site, "网站配置") {
                val host = runCatching {
                    BrowserSession.current()?.url
                        ?.takeIf { it.startsWith("http", ignoreCase = true) }
                        ?.let { java.net.URI(it).host }
                }.getOrNull()
                Nav.toggleOverlay(cn.olfact.app.ui.settings.pages.SiteConfigsFragment.newInstance(host))
            })
            add(Item(R.drawable.mj_ic_plugin, "插件") { Nav.toggleOverlay(ScriptFragment()) })
            add(Item(R.drawable.mj_ic_settings, "设置") { Nav.openSettings() })
        }

    /** 测试/诊断：当前主菜单两页真正展示的入口文案（按页序铺平）。 */
    internal fun itemLabels(): List<String> = buildMenuItems().map { it.label }

    /** 测试用：底部「背景模糊」图标按钮的 tag（文案随开关状态变化，tag 稳定）。 */
    internal const val BLUR_FOOTER_TAG = "main_menu_footer_blur"

    /**
     * 原版主菜单面板：白底、上圆角、贴底；**不画拖拽把手**（原版没有）。
     * `Sheet` 是共享 uikit 组件（带把手），这里用同款 Dialog 样式单独画一层。
     */
    private class MenuSheet(context: MainActivity, blur: Boolean) :
        android.app.Dialog(context, cn.olfact.core.R.style.UikitSheetDialog) {

        private val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        private var backdropView: ImageView? = null

        init {
            val radius = context.dpF(28f).toFloat()
            // 白色圆角面板：原版 view_browser_menu_popup.xml 的 bg_round_top_big。
            val panel = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(ContextCompat.getColor(context, R.color.card))
                    cornerRadii = floatArrayOf(
                        radius, radius, radius, radius,
                        0f, 0f, 0f, 0f
                    )
                }
            }
            panel.addView(
                body,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            if (blur) {
                // 模糊背景要铺满整屏才能在弹层上方看到「材质」效果，因此这一路径下窗口是全屏的；
                // 面板仍贴底，与不模糊时视觉位置一致。
                val frame = android.widget.FrameLayout(context)
                backdropView = android.widget.ImageView(context).apply {
                    scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                    contentDescription = null
                }
                // 主菜单是独立 Dialog 窗口，取不到底层 Activity 的视图，继续用静态位图兜底。
                val backdrop = backdropView!!
                frame.addView(backdrop, android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT
                ))
                frame.addView(android.view.View(context).apply {
                    setBackgroundColor(0x73000000)
                    // 模糊背景铺满全屏后「点外部关闭」不会被系统判成 outside-touch，
                    // 所以在遮罩层自己接一下：点空白处收起菜单（与原版一致）。
                    setOnClickListener { dismiss() }
                }, android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT
                ))
                frame.addView(panel, android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
                ).apply { gravity = Gravity.BOTTOM })
                setContentView(frame)
            } else {
                setContentView(panel)
            }
            window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                if (blur) {
                    setLayout(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT
                    )
                } else {
                    setLayout(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.WRAP_CONTENT
                    )
                }
                setGravity(Gravity.BOTTOM)
                addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                // 模糊图本身已经压暗了一层，再叠 0.45 会黑成一片。
                setDimAmount(if (blur) 0f else 0.45f)
            }
            setCanceledOnTouchOutside(true)
        }

        /** 模糊图到位后显示；传 null（截图失败）保持纯色遮罩。 */
        fun setBackdrop(drawable: android.graphics.drawable.BitmapDrawable?) {
            val view = backdropView ?: return
            if (drawable == null) return
            view.setImageDrawable(drawable)
        }

        fun add(view: View) {
            body.addView(
                view,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
    }

    private fun addBookmark(activity: MainActivity) {
        val tab = BrowserSession.current()
        val url = tab?.url?.ifBlank { null } ?: run { Nav.toast("当前没有可收藏的页面"); return }
        // 原版主菜单「加书签」打开 BookmarkActivity.addBookmark → BookmarkEditPopup：
        // 标题/网址/图标/文件夹都可核对，且只有确认后才写库；勾选「添加到主页」则另加主页快捷方式。
        // 已在书签里的网址由弹窗保存时按 URL 复用更新，不再在这里直接 toast 后中断。
        BookmarkEditDialog.add(
            context = activity,
            initialTitle = tab.title.ifBlank { url },
            initialUrl = url,
            initialFolder = BookmarkEditDialog.currentFolder(activity)
        )
    }

    private fun reload() {
        when (val f = Nav.current()) {
            is BrowserFragment -> f.reload()
            is cn.olfact.app.ui.HomeFragment -> f.refresh()
            is cn.olfact.app.ui.TabsFragment -> f.refresh()
        }
    }

    /**
     * 无痕入口（原版主菜单第 11 格）。
     *
     * 无痕标签只做到「不写历史 / URL 不落盘」：Android WebView 的 CookieManager 是进程级
     * 单例，没有独立 profile 的 API，因此 Cookie 与普通标签共用。旧实现会在进出无痕时全局
     * 清 Cookie 再按主框架 host 回填，导致普通会话静默掉登录，rc36 已移除（审计 P0-1）。
     * 首次进入前明确告知，避免用户误以为「无痕 = 独立登录态、退出即清理」。
     */
    private fun openIncognito(activity: MainActivity) {
        if (incognitoNoticeShown) {
            openIncognitoTab()
            return
        }
        incognitoNoticeShown = true
        cn.olfact.app.ui.common.Dialogs.confirm(
            activity,
            "无痕模式",
            "无痕标签只不记录浏览历史和网址，Cookie 与普通标签共用（Android WebView 没有独立的 " +
                "Cookie 容器）。退出无痕不会自动清除登录态；需要清除时请到「设置 → 隐私与安全 → 清除 Cookie」。",
            positiveLabel = "继续"
        ) {
            openIncognitoTab()
        }
    }

    private fun openIncognitoTab() {
        // 标题留空：标签列表会显示「无痕 · 主页」，避免出现「无痕 · 无痕标签页」这种重复。
        val tab = BrowserSession.open(null, "", incognito = true)
        Nav.openTab(tab.id)
        Nav.toast("已新建无痕标签（不记历史，Cookie 与普通标签共用）")
    }

    private fun toggleFullscreen(activity: MainActivity) = activity.toggleFullscreen()

    private fun toggleNight(activity: MainActivity) {
        val next = !AppSettings.get(K.NIGHT_MODE).let { it == 1 }
        AppSettings.set(K.NIGHT_MODE, if (next) 1 else 2)
        AppCompatDelegate.setDefaultNightMode(
            if (next) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        )
    }

    private fun desktopModeOn(): Boolean =
        UaSettings.currentPreset() in listOf(UaManager.PRESET_WINDOWS, UaManager.PRESET_MAC)

    /** Via 菜单的「电脑模式」快捷开关：与 UA 预设页共用同一份设置。 */
    private fun toggleDesktopMode() {
        val next = !desktopModeOn()
        UaSettings.select(if (next) UaManager.PRESET_WINDOWS else UaManager.PRESET_SYSTEM)
        (Nav.current() as? BrowserFragment)?.applyPendingPageConfig()
        Nav.toast(if (next) "已切换电脑模式" else "已切回手机模式")
    }

    /** Via 菜单的「关闭拦截」：对应现有全局广告拦截开关，关掉后立即刷新当前页。 */
    private fun toggleAdBlock() {
        val next = !AppSettings.get(K.AD_ENABLED)
        AppSettings.set(K.AD_ENABLED, next)
        ModuleBackends.adBlockManager?.setEnabled(next)
        (Nav.current() as? BrowserFragment)?.reload()
        Nav.toast(if (next) "已开启广告拦截" else "已关闭广告拦截")
    }

    /**
     * Via 菜单的「AI」入口。网页总结开启时直接进入总结；关闭后仍能进入 AI 助手对话，
     * 避免菜单上出现一个点进去只报错的入口。
     */
    private fun openAi(activity: MainActivity) {
        AiActions.openAssistant(
            activity,
            if (AppSettings.get(K.AI_SUMMARY)) AiMode.SUMMARY else AiMode.CHAT
        )
    }

    // ---------------- 底栏长按（对齐原版 initBottomBar 的 longClick） ----------------

    /**
     * 长按标题胶囊：原版是锚在胶囊下方的白色浮层，五项
     * 「回到主页 / 复制链接 / 分享链接 / 二维码分享 / 粘贴前往」。
     *
     * A2 增加「本站启用加密 DNS / 本站直连」：文案按当前规则动态变化，点一次即可逆地
     * 增删本站规则并持久化；当前分流模式下改不了（例如 SMART 下国外域名默认走 DoH）时提示原因。
     */
    fun showLinkActions(activity: MainActivity, anchor: View) {
        val url = BrowserSession.current()?.url.orEmpty()
        val host = hostOf(url)
        val doh = cn.olfact.core.api.OlfactServices.doh as? cn.olfact.app.data.DohAdapter
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions += "回到主页" to { Nav.goHome() }
        if (url.isNotBlank()) {
            actions += "复制链接" to {
                val cm = activity.getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("url", url))
                Nav.toast("链接已复制")
            }
            actions += "分享链接" to {
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_TEXT, url)
                }
                runCatching { activity.startActivity(android.content.Intent.createChooser(send, "分享链接")) }
                    .onFailure { Nav.toast("没有可用的分享应用") }
            }
            actions += "二维码分享" to { Nav.push(cn.olfact.app.ui.tools.QrShareFragment.newInstance(url)) }
        }
        // 划词翻译：选中文字后点「翻译选中文字」，交给 AI 组的统一入口。
        if (AppSettings.get(K.AI_SELECTION)) {
            actions += "翻译选中文字" to { AiActions.openAssistant(activity, AiMode.TRANSLATE_SELECTION) }
        }
        val toggleLabel = host.takeIf { it.isNotBlank() }?.let { doh?.hostToggleLabel(it) }
        if (toggleLabel != null) {
            actions += toggleLabel to {
                val result = doh?.toggleHostDoh(host)
                if (result != null) {
                    Nav.toast(result)
                } else {
                    Nav.toast("当前分流模式下无法单独切换本站；可在「加密 DNS」面板改用「仅排除域名」再试")
                }
                (Nav.current() as? BrowserFragment)?.refreshDohBadge()
            }
        }
        actions += "粘贴前往" to { pasteAndGo(activity) }
        cn.olfact.core.uikit.AnchoredMenu.show(anchor, actions.map { it.first }) { index ->
            actions.getOrNull(index)?.second?.invoke()
        }
    }

    private fun hostOf(url: String): String {
        val raw = url.trim()
        if (raw.isEmpty()) return ""
        return runCatching { java.net.URI(raw).host }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: runCatching { android.net.Uri.parse(raw).host }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: ""
    }

    /** 长按标签数：原版是「新建窗口 / 清除其它窗口 / 清除全部窗口」。 */
    fun showTabActions(activity: MainActivity, anchor: View) {
        val labels = listOf("新建窗口", "清除其它窗口", "清除全部窗口")
        cn.olfact.core.uikit.AnchoredMenu.show(anchor, labels) { index ->
            when (labels[index]) {
                "新建窗口" -> {
                    val tab = BrowserSession.openBlank(reuseBlank = false)
                    Nav.openTab(tab.id)
                }
                "清除其它窗口" -> {
                    val current = BrowserSession.currentId
                    if (current == null) {
                        Nav.toast("没有可保留的标签页")
                    } else {
                        BrowserSession.closeOthers(current)
                        activity.refreshBottomBar()
                        Nav.toast("已清除其它标签页")
                    }
                }
                else -> cn.olfact.app.ui.common.Dialogs.confirm(
                    activity, "清除全部窗口", "将关闭所有标签页，保留一个空白页。",
                    danger = true, positiveLabel = "清除"
                ) {
                    BrowserSession.closeAll()
                    Nav.goHome()
                }
            }
        }
    }

    private fun pasteAndGo(activity: MainActivity) {
        val cm = activity.getSystemService(android.content.ClipboardManager::class.java)
        val text = cm?.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(activity)?.toString()?.trim().orEmpty()
        if (text.isBlank()) {
            Nav.toast("剪贴板是空的")
            return
        }
        Nav.openBrowser(cn.olfact.app.link.SearchEngines.urlFor(text))
    }
}
