package cn.olfact.app.menu

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import cn.olfact.app.MainActivity
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.K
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

/**
 * 主菜单：5 列 × 3 行 + 底部三个动作，图标为统一重绘的墨笺单色线性图标。
 *
 * 对照原版 `view_browser_menu_popup.xml`：
 * - 白色圆角面板（`bg_round_top_big`），**没有拖拽把手**；原版弹层也没有标题；
 * - 行 1 加书签 / 书签 / 历史 / 下载 / 插件；
 * - 行 2 悬浮嗅探 / UA 标识 / 网络日志 / 刷新 / 工具箱；
 * - 行 3 无痕模式 / 阅读模式 / 全屏 / 夜间模式 / 网站配置；
 * - 底部 退出软件 / 收起 / 设置，图标高 32dp、权重 1:2:1。
 *
 * 与原版的功能取舍：rc28 起「阅读模式」与「网站配置」都有真实后端（阅读模式由 W1 组用
 * Readability 抽正文，网站配置读写 web 的 SiteConfigStore），15 格语义与 6.82 一致；
 * AI 助手仍从设置页、划词菜单等真实入口进入。
 */
object MainMenuSheet {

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

        // 严格对齐原版 view_browser_menu_popup.xml 的 5×3 十五格，顺序也一致。
        val items = buildMenuItems()
        val grid = NineGrid(activity)
        grid.setItems(items.map { NineGrid.Item(it.icon, it.label, it.tint) }) { index ->
            sheet.dismiss()
            items[index].action(activity)
        }
        sheet.add(grid)

        // 原版底部：退出软件 / 取消 / 设置；图标视觉仍是 32dp，热区抬到 44dp、权重 1:2:1（AUD-06）。
        val footer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, activity.dpF(10f), 0, activity.dpF(15f))
        }
        listOf(
            Item(R.drawable.mj_ic_power, "退出软件") { activity ->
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
            },
            Item(R.drawable.mj_ic_collapse, "收起菜单") { sheet.dismiss() },
            Item(R.drawable.mj_ic_settings, "打开设置") {
                sheet.dismiss()
                Nav.openSettings()
            }
        ).forEachIndexed { index, item ->
            footer.addView(ImageView(activity).apply {
                setImageResource(item.icon)
                contentDescription = item.label
                isFocusable = true
                imageTintList = ContextCompat.getColorStateList(activity, R.color.text_primary)
                // 32dp 图形 + 6dp 内边距 = 44dp 可点高度。
                setPadding(activity.dpF(6f), activity.dpF(6f), activity.dpF(6f), activity.dpF(6f))
                background = ContextCompat.getDrawable(activity, cn.olfact.core.R.drawable.uikit_ripple_row)
                setOnClickListener { item.action(activity) }
            }, LinearLayout.LayoutParams(0, activity.dpF(44f), if (index == 1) 2f else 1f))
        }
        sheet.add(footer)
        sheet.show()
    }

    /** 主菜单 15 格（原版顺序，不因 AI 入口改变）。 */
    private fun buildMenuItems(): List<Item> =
        buildList {
            add(Item(R.drawable.mj_ic_bookmark_add, "加书签") { addBookmark(it) })
            add(Item(R.drawable.mj_ic_bookmark, "书签") { Nav.toggleOverlay(BookmarksFragment()) })
            add(Item(R.drawable.mj_ic_history, "历史") { Nav.toggleOverlay(HistoryFragment()) })
            add(Item(R.drawable.mj_ic_download, "下载") { Nav.toggleOverlay(DownloadListFragment()) })
            add(Item(R.drawable.mj_ic_plugin, "插件") { Nav.toggleOverlay(ScriptFragment()) })

            add(Item(R.drawable.mj_ic_sniff, "悬浮嗅探") { SnifferSheet.show(it) })
            // 第 7 格：Via 式简洁「UA 切换」面板页（预设 / 自定义 / 按站点）。
            add(Item(R.drawable.mj_ic_ua, "UA标识") {
                Nav.toggleOverlay(UaFragment()) { f -> f is UaFragment }
            })
            // 第 8 格：原版是「网络日志」（网页请求），不是应用运行日志。
            add(Item(R.drawable.mj_ic_network_log, "网络日志") {
                Nav.toggleOverlay(cn.olfact.app.ui.browser.NetworkLogFragment())
            })
            add(Item(R.drawable.mj_ic_refresh, "刷新") { reload() })
            add(Item(R.drawable.mj_ic_toolbox, "工具箱") { Nav.toggleOverlay(cn.olfact.app.ui.tools.ToolsFragment()) })

            add(Item(R.drawable.mj_ic_incognito, "无痕模式") { openIncognito(it) })
            // 第 12 格：原版「阅读模式」。rc28 由 W1 组补了真正的阅读后端（Readability 抽正文，
            // 可调字号/背景、支持朗读），这里接读当前页；AI 助手仍可从设置/划词菜单进入。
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
            add(Item(R.drawable.mj_ic_night, "夜间模式") { toggleNight(it) })
            // 第 15 格：原版是「网站配置」（按域名的 JS/图片/夜间/UA/DoH），由 A 组的
            // SiteConfigsFragment 提供，读写 web 模块的 SiteConfigStore。
            // 原版点「网站配置」直接弹出当前域名面板；这里把当前 host 传进去进编辑态，
            // 没有页面/非 http(s) 时才落回站点列表。
            add(Item(R.drawable.mj_ic_site, "网站配置") {
                val host = runCatching {
                    BrowserSession.current()?.url
                        ?.takeIf { it.startsWith("http", ignoreCase = true) }
                        ?.let { java.net.URI(it).host }
                }.getOrNull()
                Nav.toggleOverlay(cn.olfact.app.ui.settings.pages.SiteConfigsFragment.newInstance(host))
            })
        }

    /** 测试/诊断：当前九宫格真正展示的 15 个入口文案（顺序与原版一致）。 */
    internal fun itemLabels(): List<String> = buildMenuItems().map { it.label }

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
            val radius = context.dpF(24f).toFloat()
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
