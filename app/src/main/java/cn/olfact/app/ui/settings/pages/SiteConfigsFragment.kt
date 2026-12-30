package cn.olfact.app.ui.settings.pages

import android.content.Context
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.RuntimeFlags
import cn.olfact.app.data.UaSettings
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.core.R
import cn.olfact.core.uikit.AnchoredMenu
import cn.olfact.core.uikit.EmptyView
import cn.olfact.core.uikit.SheetPageView
import cn.olfact.core.uikit.sheetCard
import cn.olfact.web.browser.SiteConfig
import cn.olfact.web.browser.SiteConfigStore
import cn.olfact.web.browser.UaManager
import kotlinx.coroutines.launch

/**
 * 网站配置：复刻原版 6.82 一级菜单「网站配置」的面板页（`activit_ad_lists` 外壳）。
 *
 * 结构：顶部遮罩（点击返回）→ 16dp 圆角白面板 → 44dp 页头（「网站配置」20sp + 右侧
 * 66×28「新增」/「当前站点」）→ 36dp 搜索条（「搜索域名」）→ 白卡域名列表；
 * 空态用 [EmptyView]（「还没有站点配置」+「新增」）。
 *
 * 二级是同一面板页内的编辑态：页头换成「保存 / 删除」，内容按原版站点弹层分组：
 * - 「浏览」：JS / 图片 / 夜间 / UA 预设 / 桌面版 UA / 自定义 UA / 自定义 CSS / 强制加密 DNS；
 * - 「功能与权限」：广告拦截 / 用户脚本 / 嗅探提示 / 下载确认 / 唤起应用 / 获取位置 /
 *   返回不重载 / 强制新窗口。每一项都有真实消费点（见 [SiteConfig] 各字段 KDoc）。
 * 原版里 olfact 仍无后端的项（AdblockPlus Pro、强力拦截、剪贴板拦截、外部跳转策略）
 * 不出现——宁缺勿假，点了也写不进 [SiteConfigStore]；「悬浮嗅探」「护眼模式」已在
 * rc36 接上真实消费点，与其余开关一样按三态编辑。
 *
 * 编辑态有「未保存」保护（AUD-02）：返回键 / 点遮罩 / 「当前站点」切走之前，
 * 只要草稿与进入编辑器时的基准值不同，就先问一句「放弃未保存的修改？」。
 *
 * 数据层零改动：读写仍走 [SiteConfigStore]，`null` = 跟随全局。
 * 入口（主菜单第 15 格 / 设置两处）仍指向本类，`newInstance(host)` 可直接进编辑态。
 */
class SiteConfigsFragment : Fragment() {

    private var page: SheetPageView? = null
    private var listView: RecyclerView? = null
    private var emptyView: EmptyView? = null
    private var editorScroll: ScrollView? = null
    private var editorColumn: LinearLayout? = null
    private var adapter: SiteConfigsSheetAdapter? = null
    private var store: SiteConfigStore? = null

    // 页头动作：列表态显示「新增 / 当前站点」，编辑态显示「保存 / 删除」。
    private var addAction: TextView? = null
    private var currentSiteAction: TextView? = null
    private var saveAction: TextView? = null
    private var deleteAction: TextView? = null

    /** 已配置站点（来自 store.all 流，随编辑实时刷新）。 */
    private var sites: List<SiteConfig> = emptyList()

    private var query = ""

    /** 非空 = 编辑态；空 = 列表态。 */
    private var editingHost: String? = null
    private var draft: SiteConfig? = null

    /** 进入编辑器时的基准值：草稿与它不一致就说明有未保存的修改。 */
    private var baseline: SiteConfig? = null

    /** 未保存确认已经弹着：再按返回不再叠第二个对话框。 */
    private var discardDialogShowing = false

    /** 从入口带 host 直接进编辑态时，返回键应直接收起面板，而不是回到列表。 */
    private var openedWithEntryHost = false

    private val entryHost: String?
        get() = arguments?.getString(ARG_HOST)?.takeIf { it.isNotBlank() }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val sheet = SheetPageView(ctx)
        page = sheet
        sheet.header.title = "网站配置"
        addAction = sheet.header.addTextAction("新增") { addSite() }
        currentSiteAction = sheet.header.addTextAction("当前站点") {
            val host = currentHost()
            if (host == null) Nav.toast("当前标签页没有网址") else openEditor(host)
        }
        saveAction = sheet.header.addTextAction("保存") { saveDraft() }
        deleteAction = sheet.header.addTextAction("删除") { editingHost?.let { confirmDelete(it) } }

        sheet.searchBelow("搜索域名", 36, 8).onQueryChanged = { text ->
            query = text
            if (editingHost == null) renderList()
        }

        val content = FrameLayout(ctx)
        val rv = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
            itemAnimator = null
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.uikit_sheet_list_bg))
            setPadding(0, 0, 0, ctx.dp(24))
        }
        val ev = EmptyView(ctx)
        val scroll = ScrollView(ctx).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            visibility = View.GONE
        }
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, ctx.dp(24))
        }
        scroll.addView(
            column,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val a = SiteConfigsSheetAdapter(
            onOpen = { openEditor(it.host) },
            onMore = { anchor, config -> showRowMenu(anchor, config) }
        )
        adapter = a
        rv.adapter = a

        content.addView(
            rv,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        content.addView(
            ev,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        content.addView(
            scroll,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        sheet.body.addView(
            content,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        listView = rv
        emptyView = ev
        editorScroll = scroll
        editorColumn = column

        sheet.onBack = { onSheetBack() }
        return sheet
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    requestBack(this)
                }
            }
        )
        // 用 B 组提供的单例：缓存与 loaded 标志在 companion 级，设置页写入后渲染器的
        // configFor(host) 立刻可见，不会出现「设置改了但网页不生效」。
        val instance = SiteConfigStore.get(requireContext().applicationContext)
        store = instance
        instance.ensureLoaded()
        entryHost?.let { host ->
            openedWithEntryHost = true
            editingHost = host
            draft = instance.configFor(host)
            baseline = draft
            // 首次进入时整表可能还没读进内存：读完再按持久化值补齐草稿，
            // 否则界面显示「全部跟随全局」，一保存就把该站点已有配置清空。
            if (!instance.isLoaded()) {
                viewLifecycleOwner.lifecycleScope.launch {
                    instance.load()
                    if (isAdded && editingHost == host && draft != null && draft == baseline) {
                        draft = instance.configFor(host)
                        baseline = draft
                        render()
                    }
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            instance.all.collect { list ->
                sites = list
                // 整表首次读进来之后，编辑器草稿按持久化值补齐（已有草稿不覆盖用户未保存的修改）。
                val host = editingHost
                if (host != null && draft == null) {
                    draft = instance.configFor(host)
                    baseline = draft
                }
                if (isAdded && page != null) render()
            }
        }
        render()
    }

    // ------------------------------------------------------------------ 渲染

    private fun render() {
        val sheet = page ?: return
        val host = editingHost
        val editing = host != null
        addAction?.visibility = if (editing) View.GONE else View.VISIBLE
        saveAction?.visibility = if (editing) View.VISIBLE else View.GONE
        deleteAction?.visibility = if (editing) View.VISIBLE else View.GONE
        currentSiteAction?.visibility =
            if (!editing && currentHost() != null) View.VISIBLE else View.GONE
        sheet.search.visibility = if (editing) View.GONE else View.VISIBLE
        if (editing) renderEditor(host) else renderList()
    }

    private fun renderList() {
        val rv = listView ?: return
        val ev = emptyView ?: return
        editorScroll?.visibility = View.GONE
        val items = visibleSites()
        if (items.isEmpty()) {
            rv.visibility = View.GONE
            ev.visibility = View.VISIBLE
            ev.setIcon(R.drawable.uikit_ic_globe)
            if (query.isBlank()) {
                ev.text = "还没有站点配置"
                ev.setAction("新增") { addSite() }
            } else {
                ev.text = "没有匹配「$query」的域名"
                ev.setAction("清除搜索") { page?.search?.input?.setText("") }
            }
        } else {
            ev.visibility = View.GONE
            rv.visibility = View.VISIBLE
        }
        adapter?.submit(items)
    }

    private fun renderEditor(host: String) {
        val column = editorColumn ?: return
        listView?.visibility = View.GONE
        emptyView?.visibility = View.GONE
        editorScroll?.visibility = View.VISIBLE
        column.removeAllViews()
        val ctx = requireContext()
        val config = draft ?: SiteConfig(host = host)

        val hostCard = sheetCard(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(10), ctx.dp(10), ctx.dp(10), ctx.dp(10))
        }
        hostCard.addView(
            TextView(ctx).apply {
                text = host
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
                setTextColor(ContextCompat.getColor(ctx, R.color.uikit_sheet_title))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
            }
        )
        hostCard.addView(
            TextView(ctx).apply {
                text = "只对该域名生效；没改的项继续跟随全局设置"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(ContextCompat.getColor(ctx, R.color.uikit_sheet_hint))
                maxLines = 2
                includeFontPadding = false
                setPadding(0, ctx.dp(3), 0, 0)
            }
        )
        column.addView(hostCard, cardLp(ctx))

        column.addView(groupHeader(ctx, "浏览"))
        val rows = sheetCard(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, ctx.dp(3), 0, ctx.dp(3))
        }
        rows.addView(editorRow(
            ctx,
            "启用 JavaScript",
            triStateLabel(config.javaScriptEnabled),
            "关闭后该站点的脚本不执行"
        ) {
            chooseTriState("启用 JavaScript", config.javaScriptEnabled) { value ->
                updateDraft(host) { it.copy(javaScriptEnabled = value) }
            }
        })
        rows.addView(editorRow(
            ctx,
            "显示图片",
            triStateLabel(config.imagesEnabled),
            "关闭后该站点走无图模式"
        ) {
            chooseTriState("显示图片", config.imagesEnabled) { value ->
                updateDraft(host) { it.copy(imagesEnabled = value) }
            }
        })
        rows.addView(editorRow(
            ctx,
            "夜间模式",
            triStateLabel(config.nightMode),
            "该站点强制夜间 / 日间"
        ) {
            chooseTriState("夜间模式", config.nightMode) { value ->
                updateDraft(host) { it.copy(nightMode = value) }
            }
        })
        rows.addView(editorRow(
            ctx,
            "UA 预设",
            siteUaPresetLabel(config.uaPreset),
            "站点 UA 预设，优先于全局「UA 切换」；自定义 UA 最优先"
        ) {
            chooseSiteUaPreset(config.uaPreset) { picked ->
                updateDraft(host) { it.copy(uaPreset = picked) }
            }
        })
        rows.addView(editorRow(
            ctx,
            "桌面版 UA",
            triStateLabel(config.desktopMode),
            "该站点伪装桌面浏览器；仅在未设 UA 预设 / 自定义 UA 时生效"
        ) {
            chooseTriState("桌面版 UA", config.desktopMode) { value ->
                updateDraft(host) { it.copy(desktopMode = value) }
            }
        })
        rows.addView(editorRow(
            ctx,
            "自定义 UA",
            config.customUa?.takeIf { it.isNotBlank() } ?: "跟随全局",
            "优先级最高：站点自定义 UA > 站点 UA 预设 > 全局预设 / 桌面版 UA"
        ) {
            Dialogs.input(
                ctx,
                "自定义 UA",
                config.customUa.orEmpty(),
                "留空表示跟随全局"
            ) { raw ->
                updateDraft(host) { it.copy(customUa = raw.trim().ifBlank { null }) }
            }
        })
        rows.addView(editorRow(
            ctx,
            "自定义 CSS",
            customCssLabel(config.customCss),
            "保存后对该站页面注入样式；留空表示不注入"
        ) {
            Dialogs.input(
                ctx,
                "自定义 CSS",
                config.customCss.orEmpty(),
                "例如：.banner{display:none}；留空表示不注入",
                multiline = true
            ) { raw ->
                // CSS 原文保留换行与缩进，只在全空白时视同未设置。
                updateDraft(host) { it.copy(customCss = raw.takeIf { text -> text.isNotBlank() }) }
            }
        })
        rows.addView(editorRow(
            ctx,
            "强制加密 DNS",
            triStateLabel(config.dohEnabled),
            "该站点走 DoH，即使全局关闭"
        ) {
            chooseTriState("强制加密 DNS", config.dohEnabled) { value ->
                updateDraft(host) { it.copy(dohEnabled = value) }
            }
        })
        column.addView(rows, cardLp(ctx))

        column.addView(groupHeader(ctx, "功能与权限"))
        val features = sheetCard(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, ctx.dp(3), 0, ctx.dp(3))
        }
        features.addView(editorRow(
            ctx,
            "广告拦截",
            triStateLabel(config.adBlockEnabled),
            switchSummary(
                config.adBlockEnabled,
                on = "该站强制经过广告拦截（全局总开关关闭时仍不拦）",
                off = "已关闭：该站请求不再被拦截，元素隐藏也会跳过",
                follow = "关闭后此站不拦请求、也不注入元素隐藏；其它站照旧"
            )
        ) {
            chooseTriState("广告拦截", config.adBlockEnabled) { value ->
                updateDraft(host) { it.copy(adBlockEnabled = value) }
            }
        })
        features.addView(editorRow(
            ctx,
            "用户脚本",
            triStateLabel(config.userscriptEnabled),
            switchSummary(
                config.userscriptEnabled,
                on = "该站注入用户脚本（仍受全局「启用 UserScript」约束）",
                off = "已关闭：该站不执行用户脚本，GM_* 桥也会摘掉",
                follow = "关闭后此站不注入脚本 / GM 桥；与全局开关取交集"
            )
        ) {
            chooseTriState("用户脚本", config.userscriptEnabled) { value ->
                updateDraft(host) { it.copy(userscriptEnabled = value) }
            }
        })
        features.addView(editorRow(
            ctx,
            "嗅探提示",
            triStateLabel(config.sniffTipEnabled),
            switchSummary(
                config.sniffTipEnabled,
                on = "该站开启提示（全局「嗅探提示」关闭时仍不弹）",
                off = "已关闭：仍记录嗅探结果，只是不弹提示",
                follow = "关闭后不弹「发现可播放资源」，结果照样记录"
            )
        ) {
            chooseTriState("嗅探提示", config.sniffTipEnabled) { value ->
                updateDraft(host) { it.copy(sniffTipEnabled = value) }
            }
        })
        features.addView(editorRow(
            ctx,
            "悬浮嗅探",
            triStateLabel(config.floatingSniffEnabled),
            switchSummary(
                config.floatingSniffEnabled,
                on = "该站显示悬浮嗅探浮球（仍需全局开启「悬浮嗅探浮球」与「嗅探总开关」）",
                off = "已关闭：该站不显示嗅探浮球",
                follow = "跟随全局「悬浮嗅探浮球」；浮球不显示时仍记录嗅探结果（总开关关闭时两者都停）"
            )
        ) {
            chooseTriState("悬浮嗅探", config.floatingSniffEnabled) { value ->
                updateDraft(host) { it.copy(floatingSniffEnabled = value) }
            }
        })
        features.addView(editorRow(
            ctx,
            "下载确认",
            downloadConfirmLabel(config.webConfirmDownload),
            switchSummary(
                config.webConfirmDownload,
                on = "总是确认：即使全局「下载免确认」也弹确认框",
                off = "免确认：该站下载直接入队（即使全局要求确认）",
                follow = "跟随全局「下载免确认」；确认框内仍可改文件名"
            )
        ) {
            // 这里的「开启」= 强制确认，与其它行的「开启」语义相反，用独立标签。
            chooseTriState("下载确认", config.webConfirmDownload, "总是确认", "免确认") { value ->
                updateDraft(host) { it.copy(webConfirmDownload = value) }
            }
        })
        features.addView(editorRow(
            ctx,
            "允许唤起应用",
            triStateLabel(config.openApp),
            switchSummary(
                config.openApp,
                on = "允许该站拉起 intent:// / 外部应用",
                off = "已禁止：该站只能打开网页链接，不拉起外部应用",
                follow = "覆盖全局「允许网页打开应用」"
            )
        ) {
            chooseTriState("允许唤起应用", config.openApp) { value ->
                updateDraft(host) { it.copy(openApp = value) }
            }
        })
        features.addView(editorRow(
            ctx,
            "允许获取位置",
            triStateLabel(config.allowLocation),
            switchSummary(
                config.allowLocation,
                on = "该站可请求定位（仍需系统已授予定位权限）",
                off = "已禁止：该站定位请求一律拒绝",
                follow = "覆盖全局「允许网页获取位置」；系统权限另需满足"
            )
        ) {
            chooseTriState("允许获取位置", config.allowLocation) { value ->
                updateDraft(host) { it.copy(allowLocation = value) }
            }
        })
        features.addView(editorRow(
            ctx,
            "护眼模式",
            triStateLabel(config.eyeCareEnabled),
            switchSummary(
                config.eyeCareEnabled,
                on = "该站强制叠加护眼遮罩（全局关闭时仍生效）",
                off = "已关闭：该站不叠加护眼遮罩",
                follow = "跟随全局「护眼模式」"
            )
        ) {
            chooseTriState("护眼模式", config.eyeCareEnabled) { value ->
                updateDraft(host) { it.copy(eyeCareEnabled = value) }
            }
        })
        features.addView(editorRow(
            ctx,
            "返回不重载",
            triStateLabel(config.backNoReload),
            switchSummary(
                config.backNoReload,
                on = "该站后退用历史快照，不重新发请求",
                off = "已关闭：该站后退会重新加载上一页",
                follow = "覆盖全局「返回不重载」"
            )
        ) {
            chooseTriState("返回不重载", config.backNoReload) { value ->
                updateDraft(host) { it.copy(backNoReload = value) }
            }
        })
        features.addView(editorRow(
            ctx,
            "强制新窗口",
            triStateLabel(config.forceNewWindow),
            switchSummary(
                config.forceNewWindow,
                on = "该站链接改开新标签，无手势 window.open 也放行",
                off = "该站不强制新窗口（覆盖全局）",
                follow = "覆盖全局「强制新窗口打开」；开启后该站无手势弹窗也放行"
            )
        ) {
            chooseTriState("强制新窗口", config.forceNewWindow) { value ->
                updateDraft(host) { it.copy(forceNewWindow = value) }
            }
        })
        column.addView(features, cardLp(ctx))

        column.addView(
            TextView(ctx).apply {
                text = "「跟随全局」表示不覆盖该项；保存后对刷新或新打开的页面生效。\n" +
                    "UA 优先级：站点自定义 UA > 站点 UA 预设 > 全局「UA 切换」预设 / 桌面版 UA。\n" +
                    "功能与权限行的「开启 / 关闭」都是相对全局的反向覆盖：关闭广告拦截/用户脚本/\n" +
                    "嗅探提示即在该站停用对应能力；用户脚本仍受全局总开关约束。"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(ContextCompat.getColor(ctx, R.color.uikit_sheet_hint))
                setPadding(ctx.dp(10), ctx.dp(10), ctx.dp(10), 0)
                setLineSpacing(0f, 1.2f)
            }
        )
    }

    /** 原版站点弹层的开关行：16sp 文字 + 右侧当前值 + 箭头，行内 10dp / 上下 7dp。 */
    private fun editorRow(
        ctx: Context,
        title: String,
        value: String,
        summary: String?,
        onClick: () -> Unit
    ): LinearLayout {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(10), ctx.dp(7), ctx.dp(10), ctx.dp(7))
            background = ContextCompat.getDrawable(ctx, R.drawable.uikit_ripple_row)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(
            TextView(ctx).apply {
                text = title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(ContextCompat.getColor(ctx, R.color.uikit_sheet_title))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
            }
        )
        if (summary != null) {
            texts.addView(
                TextView(ctx).apply {
                    text = summary
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(ContextCompat.getColor(ctx, R.color.uikit_sheet_hint))
                    maxLines = 2
                    includeFontPadding = false
                    setPadding(0, ctx.dp(2), 0, 0)
                }
            )
        }
        row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(
            TextView(ctx).apply {
                text = value
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(ContextCompat.getColor(ctx, R.color.uikit_sheet_hint))
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                maxLines = 1
                includeFontPadding = false
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = ctx.dp(8) }
        )
        row.addView(
            ImageView(ctx).apply {
                setImageResource(R.drawable.uikit_ic_chevron_right)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(ctx.dp(4), ctx.dp(4), ctx.dp(4), ctx.dp(4))
                contentDescription = null
            },
            LinearLayout.LayoutParams(ctx.dp(16), ctx.dp(16)).apply { marginStart = ctx.dp(2) }
        )
        return row
    }

    /** 卡片外边距按原版：左右 5dp、上 6dp。 */
    private fun cardLp(ctx: Context): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = ctx.dp(6)
            marginStart = ctx.dp(5)
            marginEnd = ctx.dp(5)
        }

    /** 编辑器分组标题（「浏览」/「功能与权限」），对齐原版弹层的分组习惯。 */
    private fun groupHeader(ctx: Context, text: String): TextView =
        TextView(ctx).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(ctx, R.color.uikit_sheet_hint))
            setPadding(ctx.dp(15), ctx.dp(10), ctx.dp(10), 0)
            includeFontPadding = false
        }

    private fun triStateLabel(value: Boolean?): String = when (value) {
        true -> "开启"
        false -> "关闭"
        else -> "跟随全局"
    }

    /** 「下载确认」行的三态文案：开启 = 强制确认、关闭 = 该站免确认。 */
    private fun downloadConfirmLabel(value: Boolean?): String = when (value) {
        true -> "总是确认"
        false -> "免确认"
        else -> "跟随全局"
    }

    /**
     * 站点开关行的说明文案：按当前取值给出「条件提示」——
     * 覆盖后说清覆盖方向，跟随全局时说明关闭它会怎样。
     */
    private fun switchSummary(value: Boolean?, on: String, off: String, follow: String): String =
        when (value) {
            true -> on
            false -> off
            else -> follow
        }

    /**
     * 三态选择：跟随全局 / 开启 / 关闭。
     * [SiteConfig] 的字段是 `Boolean?`，`null` 才有「跟随全局」的语义。
     */
    private fun chooseTriState(title: String, current: Boolean?, onChange: (Boolean?) -> Unit) =
        chooseTriState(title, current, "开启", "关闭", onChange)

    /**
     * 三态选择（自定义正反标签）：个别开关的「开启」语义不是字面量
     * （例如「下载确认」开启 = 总是确认），用这个入口避免文案歧义。
     */
    private fun chooseTriState(
        title: String,
        current: Boolean?,
        positiveLabel: String,
        negativeLabel: String,
        onChange: (Boolean?) -> Unit
    ) {
        val labels = listOf("跟随全局", positiveLabel, negativeLabel)
        val index = when (current) {
            true -> 1
            false -> 2
            else -> 0
        }
        Dialogs.choose(requireContext(), title, labels, index) { picked ->
            onChange(
                when (picked) {
                    1 -> true
                    2 -> false
                    else -> null
                }
            )
        }
    }

    /** 站点 UA 预设行右侧文案：null = 跟随全局；脏值按 UaManager 归一后的标签显示。 */
    private fun siteUaPresetLabel(preset: String?): String =
        preset?.takeIf { it.isNotBlank() }?.let { UaManager.presetLabel(it) } ?: "跟随全局"

    /** 站点自定义 CSS 行右侧文案：未设置时说明不会注入，已设置给出体量概览。 */
    private fun customCssLabel(css: String?): String =
        css?.takeIf { it.isNotBlank() }?.let { "已设置（${it.length} 字符）" } ?: "未设置"

    /**
     * 站点 UA 预设选择：跟随全局 + 除「系统」外的全部预设（系统即跟随全局的移动 UA）。
     * 只改草稿，点页头「保存」后才写入 [SiteConfigStore]。
     */
    private fun chooseSiteUaPreset(current: String?, onPick: (String?) -> Unit) {
        val options = listOf<Pair<String?, String>>(null to "跟随全局") +
            UaSettings.presets
                .filter { it.id != UaManager.PRESET_SYSTEM }
                .map { it.id to it.label }
        val normalized = current?.takeIf { it.isNotBlank() }?.let { UaManager.normalizePreset(it) }
        val checked = options.indexOfFirst { it.first == normalized }
        Dialogs.choose(requireContext(), "UA 预设", options.map { it.second }, checked) { picked ->
            onPick(options.getOrNull(picked)?.first)
        }
    }

    /** 草稿改写：始终基于当前草稿，避免异步弹窗回调覆盖掉其它字段的修改。 */
    private fun updateDraft(host: String, transform: (SiteConfig) -> SiteConfig) {
        val base = draft ?: SiteConfig(host = host)
        draft = transform(base).copy(host = host)
        render()
    }

    // ------------------------------------------------------------------ 数据

    private fun visibleSites(): List<SiteConfig> {
        if (query.isBlank()) return sites
        return sites.filter { it.host.contains(query, ignoreCase = true) }
    }

    private fun showRowMenu(anchor: View, config: SiteConfig) {
        AnchoredMenu.show(anchor, listOf("编辑", "删除")) { index ->
            when (index) {
                0 -> openEditor(config.host)
                else -> confirmDelete(config.host)
            }
        }
    }

    private fun openEditor(host: String) {
        val instance = store ?: return
        val normalized = SiteConfig.normalizeHost(host).ifBlank { host }
        openedWithEntryHost = false
        editingHost = normalized
        draft = instance.configFor(normalized)
        baseline = draft
        render()
        // 首次进入时整表可能还没读进内存：读完再按持久化值刷一遍编辑器，
        // 否则会把「已保存的配置」当成空配置，一保存就把用户的站点设置清掉。
        if (!instance.isLoaded()) {
            viewLifecycleOwner.lifecycleScope.launch {
                instance.load()
                if (isAdded && editingHost == normalized) {
                    draft = instance.configFor(normalized)
                    baseline = draft
                    render()
                }
            }
        }
    }

    /**
     * 草稿是否与进入编辑器时的基准值不同。
     *
     * 比较整份 [SiteConfig]（data class，含 host）：只要用户点过任意三态/UA/自定义 UA，
     * 就与 [baseline] 不等。整表异步加载把 draft 补齐时，baseline 同步更新，
     * 不会把「刚读进来的已保存值」误判成未保存修改。
     */
    private fun isDirty(): Boolean {
        val host = editingHost ?: return false
        return (draft ?: SiteConfig(host = host)) != (baseline ?: SiteConfig(host = host))
    }

    /** 带「未保存」确认的返回：返回键与点面板外遮罩共用这一条路径。 */
    private fun requestBack(callback: OnBackPressedCallback? = null) {
        val editing = editingHost
        if (editing == null || openedWithEntryHost) {
            if (isDirty()) {
                confirmDiscard {
                    callback?.isEnabled = false
                    Nav.pop()
                }
            } else {
                callback?.isEnabled = false
                Nav.pop()
            }
            return
        }
        if (isDirty()) confirmDiscard { exitEditor() } else exitEditor()
    }

    /** 脏草稿的二次确认：默认按钮是「放弃」，取消即留在编辑器里继续改。 */
    private fun confirmDiscard(onDiscard: () -> Unit) {
        if (discardDialogShowing) return
        val host = editingHost ?: return
        discardDialogShowing = true
        Dialogs.confirm(
            requireContext(),
            "放弃未保存的修改？",
            "$host 的改动还没有保存，继续将丢失这些修改。",
            danger = true,
            positiveLabel = "放弃",
            // 取消（留在编辑器）不会走 onConfirm：对话框一关就解除标记，下次返回还能再问。
            onDismiss = { discardDialogShowing = false }
        ) {
            discardDialogShowing = false
            onDiscard()
        }
    }

    private fun exitEditor() {
        editingHost = null
        draft = null
        baseline = null
        openedWithEntryHost = false
        render()
    }

    private fun onSheetBack() {
        requestBack()
    }

    private fun saveDraft() {
        val host = editingHost ?: return
        val instance = store ?: return
        val config = (draft ?: SiteConfig(host = host)).copy(host = host)
        viewLifecycleOwner.lifecycleScope.launch {
            val saved = instance.update(config)
            if (!saved) {
                // 站点配置库读不出来（DataStore 读失败）：不要假装保存成功，也不能把草稿丢掉。
                Nav.toast("保存失败：站点配置暂时读不出来，请稍后重试")
                return@launch
            }
            // 保存站点配置后回浏览器要按新配置重新应用：当前页可能正停在这个站点，
            // JS / 无图 / UA 这类只能在文档开始前生效的项不刷新就不会变（审计 P1-1）。
            RuntimeFlags.reloadPagesOnResume = true
            editingHost = null
            draft = null
            baseline = null
            if (isAdded && page != null) {
                render()
                Nav.toast("已保存 $host 的配置")
            }
        }
    }

    private fun confirmDelete(host: String) {
        Dialogs.confirm(
            requireContext(),
            "删除站点配置",
            "删除后 $host 恢复为跟随全局设置。继续？",
            danger = true,
            positiveLabel = "删除"
        ) {
            val instance = store ?: return@confirm
            viewLifecycleOwner.lifecycleScope.launch {
                if (!instance.remove(host)) {
                    Nav.toast("删除失败：站点配置暂时读不出来，请稍后重试")
                    return@launch
                }
                editingHost = null
                draft = null
                baseline = null
                if (isAdded && page != null) {
                    render()
                    Nav.toast("已删除 $host 的配置")
                }
            }
        }
    }

    private fun addSite() {
        // 域名不合法时就地标红、不关弹窗，避免刚输入的内容丢失。
        Dialogs.inputValidated(
            context = requireContext(),
            title = "添加网站配置",
            hint = "example.com",
            validate = { raw ->
                val host = SiteConfig.normalizeHost(raw)
                if (host.isBlank() || !host.contains('.')) {
                    "请输入有效域名，例如 example.com"
                } else null
            }
        ) { raw ->
            val host = SiteConfig.normalizeHost(raw)
            openEditor(host)
        }
    }

    /** 当前标签页的域名（页头「当前站点」入口）。 */
    private fun currentHost(): String? {
        val url = BrowserSession.current()?.url.orEmpty()
        if (url.isBlank()) return null
        return runCatching { android.net.Uri.parse(url).host }.getOrNull()
            ?.let { SiteConfig.normalizeHost(it) }
            ?.takeIf { it.isNotBlank() }
    }

    override fun onDestroyView() {
        page = null
        listView = null
        emptyView = null
        editorScroll = null
        editorColumn = null
        adapter = null
        addAction = null
        currentSiteAction = null
        saveAction = null
        deleteAction = null
        editingHost = null
        draft = null
        baseline = null
        discardDialogShowing = false
        super.onDestroyView()
    }

    companion object {
        private const val ARG_HOST = "host"

        /** 设置页两处入口：列表态。 */
        @JvmStatic
        fun newInstance(): SiteConfigsFragment = SiteConfigsFragment()

        /**
         * 一级菜单入口：带上当前站点时直接进编辑态（复刻原版「一键配置本站」）；
         * 传 null 就是列表态。
         */
        @JvmStatic
        fun newInstance(host: String?): SiteConfigsFragment = SiteConfigsFragment().apply {
            arguments = Bundle().apply { putString(ARG_HOST, host) }
        }
    }
}

private fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
