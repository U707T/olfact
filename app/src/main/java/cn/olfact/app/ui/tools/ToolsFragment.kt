package cn.olfact.app.ui.tools

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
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
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import cn.olfact.app.R
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.ai.AiActions
import cn.olfact.app.ui.ai.AiMode
import cn.olfact.app.ui.browser.SourceViewActivity
import cn.olfact.app.ui.offline.OfflinePageSaver
import cn.olfact.app.ui.offline.OfflinePagesFragment
import cn.olfact.app.ui.settings.pages.DevFragment
import cn.olfact.app.ui.settings.pages.LogFragment
import cn.olfact.core.adblock.ManualFilterStore
import cn.olfact.core.adblock.UrlTools
import cn.olfact.core.uikit.SheetPageView
import cn.olfact.core.uikit.accentSoftColor
import cn.olfact.core.uikit.accentTextColor
import cn.olfact.core.uikit.dpF

/**
 * 工具箱：复刻原版 6.82 一级菜单第 10 格「工具箱」的面板页形态（[SheetPageView]）。
 *
 * 原版工具箱正文由整页规则（`assets/tools.json`）驱动，规则引擎已裁剪，所以本轮做
 * 「原生工具卡片页」：**入口与功能保持原样**（扫一扫 / 分享当前页二维码 / 查看当前页源码 / 运行日志），
 * 只把设置风格页换成一级菜单统一的面板页——
 * 90dp 遮罩 + 白面板 + 44dp 页头（标题 20sp，无返回箭头、无搜索条、无动作按钮）。
 *
 * 卡片按原版规格：白色卡片 10dp 圆角、左右 15dp、卡片间距 15dp、卡内上下 5dp；
 * 行 46dp（上下 8dp + 30dp 图标）、标题 16sp #222222、行右侧箭头 30dp、行间 7dp。
 *
 * rc37 起补上原版二级菜单（`view_browser_sub_menu_popup`，审计 P1-5）遗留的四项：
 * 保存当前网页 / 离线页面 / 标记广告 / 开发调试。相对顺序按原版二级菜单排列，
 * 现有的「查看当前页源码」插在「标记广告」之后。
 */
class ToolsFragment : Fragment() {

    private var page: SheetPageView? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val sheet = SheetPageView(ctx)
        page = sheet
        sheet.header.title = "工具箱"
        sheet.onBack = { Nav.pop() }

        // 原版工具箱是整页列表：页头之外只有卡片，没有搜索条/动作按钮。
        val scroll = ScrollView(ctx).apply {
            isFillViewport = true
            setBackgroundColor(
                ContextCompat.getColor(ctx, cn.olfact.core.R.color.uikit_sheet_list_bg)
            )
        }
        val column = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(
            column,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        sheet.body.addView(
            scroll,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        column.addView(
            groupLabel(ctx, "网页工具"),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = ctx.dpF(8f) }
        )
        column.addView(
            buildCard(ctx),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = ctx.dpF(6f)
                bottomMargin = ctx.dpF(16f)
                marginStart = ctx.dpF(15f)
                marginEnd = ctx.dpF(15f)
            }
        )
        column.addView(
            groupLabel(ctx, "AI 工具"),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        column.addView(
            buildAiCard(ctx),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = ctx.dpF(15f)
                marginEnd = ctx.dpF(15f)
                bottomMargin = ctx.dpF(20f)
            }
        )
        return sheet
    }

    /** 原版卡片：白底 10dp 圆角、卡内上下 5dp；行间 7dp。 */
    private fun buildCard(ctx: Context): LinearLayout {
        val card = buildCardShell(ctx)
        // 入口与工具页原有功能一一对应：扫一扫 / 分享二维码 / 原版二级菜单四项 / 查看源码 / 运行日志。
        // 顺序对齐原版 view_browser_sub_menu_popup：保存网页 → 离线页面 → 标记广告 → 查看源码 → 开发调试。
        val rows = listOf(
            ToolRow(R.drawable.mj_ic_scan, "扫一扫") {
                runCatching { startActivity(Intent(requireContext(), ScanActivity::class.java)) }
                    .onFailure { Nav.toast("相机不可用：${it.message}") }
            },
            ToolRow(R.drawable.mj_ic_qr, "分享当前页二维码") {
                val url = BrowserSession.current()?.url
                if (url.isNullOrBlank()) {
                    Nav.toast("当前没有打开的网页")
                } else {
                    Nav.push(QrShareFragment.newInstance(url))
                }
            },
            // 原版二级菜单「保存网页」（审计 P1-5）：抓 outerHTML 存成 HTML 快照，不做 MHTML。
            ToolRow(R.drawable.mj_ic_save_page, "保存当前网页") {
                OfflinePageSaver.saveCurrentPage()
            },
            // 原版二级菜单「离线页面」：一级面板页，列表 / 打开 / 删除 / 分享。
            ToolRow(R.drawable.mj_ic_offline, "离线页面") {
                Nav.pushOverlay(OfflinePagesFragment())
            },
            // 原版二级菜单「标记广告」：把当前页 URL 写进手动拦截规则；元素级用长按「拦截网页元素」。
            ToolRow(R.drawable.mj_ic_adblock, "标记广告") {
                markCurrentPageAsAd()
            },
            // 原版二级菜单（view_browser_sub_menu_popup）的「查看源码」针对当前页；
            // olfact 此前只有「长按页面里某个链接」才能进源码页，页面没有链接时无入口（审计 P1-8）。
            ToolRow(R.drawable.mj_ic_code, "查看当前页源码") {
                val tab = BrowserSession.current()
                val url = tab?.url.orEmpty()
                if (url.isBlank() || !url.startsWith("http")) {
                    Nav.toast("当前没有打开的网页")
                } else {
                    runCatching {
                        startActivity(
                            SourceViewActivity.newIntent(
                                requireContext(),
                                url,
                                tab?.title?.takeIf { it.isNotBlank() }
                            )
                        )
                    }.onFailure { Nav.toast("无法打开源码页：${it.message ?: "未知错误"}") }
                }
            },
            // 原版二级菜单「开发调试」：复用现有开发者选项页（日志级别 / 网页请求日志 / 运行日志）。
            ToolRow(R.drawable.mj_ic_dev, "开发调试") { Nav.push(DevFragment.newInstance()) },
            ToolRow(R.drawable.mj_ic_log, "运行日志") { Nav.push(LogFragment()) }
        )
        rows.forEachIndexed { index, row ->
            card.addView(
                buildRow(ctx, row),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    ctx.dpF(52f)
                ).apply { if (index > 0) topMargin = ctx.dpF(7f) }
            )
        }
        return card
    }

    /**
     * 「标记广告」：把当前页 URL 加入 `ManualFilterStore` 手动拦截规则。
     *
     * 与长按菜单「拦截过滤网址」同一个 store，所以加了之后在「设置 → 广告拦截 → 手动过滤」
     * 里能看到、能删。元素级拦截（原版点选广告元素）不在这里做：提示用户用长按
     * 「拦截网页元素」，避免两个入口语义混淆。
     */
    private fun markCurrentPageAsAd() {
        val url = BrowserSession.current()?.url.orEmpty()
        val rule = ManualFilterStore.normalize(url)
        if (rule == null || !(rule.startsWith("http://") || rule.startsWith("https://"))) {
            Nav.toast("当前没有打开的网页")
            return
        }
        val ctx = requireContext().applicationContext
        val store = runCatching { ManualFilterStore.forContext(ctx) }.getOrNull()
        if (store == null) {
            Nav.toast("无法写入拦截规则")
            return
        }
        if (store.rules().contains(rule)) {
            Nav.toast("已标记")
            return
        }
        val added = runCatching { store.add(rule) }.getOrDefault(false)
        if (!added) {
            Nav.toast("已标记")
            return
        }
        // 记一条运行日志，方便用户/我们在「运行日志」里核对规则确实落盘了。
        runCatching {
            cn.olfact.app.data.AppLog.i("tools", "标记广告：${UrlTools.hostOf(rule)} → $rule")
        }
        Nav.toast("已标记为广告并加入拦截规则；精确拦截元素请长按「拦截网页元素」")
    }

    private fun buildCardShell(ctx: Context): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, ctx.dpF(6f), 0, ctx.dpF(6f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = ctx.dpF(18f).toFloat()
                setColor(ContextCompat.getColor(ctx, R.color.card))
                setStroke(ctx.dpF(1f).coerceAtLeast(1), ContextCompat.getColor(ctx, R.color.divider))
            }
        }
    }

    /** AI 工具卡片：总结/翻译入口此前只藏在长按菜单里，放进工具箱便于发现。 */
    private fun buildAiCard(ctx: Context): LinearLayout {
        val card = buildCardShell(ctx)
        val rows = listOf(
            ToolRow(R.drawable.mj_ic_ai, "AI 总结本页") {
                (activity as? androidx.activity.ComponentActivity)?.let { AiActions.openAssistant(it, AiMode.SUMMARY) }
            },
            ToolRow(R.drawable.mj_ic_translate, "AI 翻译本页") {
                (activity as? androidx.activity.ComponentActivity)?.let { AiActions.openAssistant(it, AiMode.TRANSLATE_PAGE) }
            },
            // 整页双语对照：逐段翻译后直接把译文插回页面（留在原页，不进入会话）。
            // 与「AI 翻译本页」并列，不替代它；入口本身不隐藏，开关关闭时由动作给出提示。
            ToolRow(R.drawable.mj_ic_bilingual, "整页双语对照") {
                (activity as? androidx.activity.ComponentActivity)?.let { AiActions.openBilingual(it) }
            },
            ToolRow(R.drawable.mj_ic_chat, "AI 助手对话") {
                (activity as? androidx.activity.ComponentActivity)?.let { AiActions.openAssistant(it, AiMode.CHAT) }
            }
        )
        rows.forEachIndexed { index, row ->
            card.addView(
                buildRow(ctx, row),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    ctx.dpF(52f)
                ).apply { if (index > 0) topMargin = ctx.dpF(7f) }
            )
        }
        return card
    }

    /** 暖纸墨色工具行：52dp 高、36dp 柔色图标底、16dp 标题、20dp 细箭头。 */
    private fun buildRow(ctx: Context, row: ToolRow): LinearLayout {
        val view = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpF(14f), ctx.dpF(8f), ctx.dpF(12f), ctx.dpF(8f))
            // 行内按压反馈：限制在卡片圆角内，不额外画底色。
            background = RippleDrawable(
                ColorStateList.valueOf(Color.parseColor("#1F000000")),
                null,
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = ctx.dpF(14f).toFloat()
                    // 夜间用主题卡片色，避免深色页面上出现刺眼的白条。
                    setColor(ContextCompat.getColor(ctx, R.color.card))
                }
            )
            isClickable = true
            isFocusable = true
            setOnClickListener { row.onClick() }
        }
        view.addView(
            ImageView(ctx).apply {
                setImageResource(row.iconRes)
                imageTintList = ColorStateList.valueOf(ctx.accentTextColor())
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(ctx.accentSoftColor())
                }
                setPadding(ctx.dpF(8f), ctx.dpF(8f), ctx.dpF(8f), ctx.dpF(8f))
            },
            LinearLayout.LayoutParams(ctx.dpF(36f), ctx.dpF(36f))
        )
        view.addView(
            TextView(ctx).apply {
                text = row.title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
                gravity = Gravity.CENTER_VERTICAL
            },
            LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply { marginStart = ctx.dpF(14f) }
        )
        view.addView(
            ImageView(ctx).apply {
                setImageResource(cn.olfact.core.R.drawable.uikit_ic_chevron_right)
                imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.text_secondary))
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(ctx.dpF(6f), ctx.dpF(6f), ctx.dpF(6f), ctx.dpF(6f))
            },
            LinearLayout.LayoutParams(ctx.dpF(32f), ctx.dpF(32f))
        )
        return view
    }

    /** 分组小标题：留白多一些，和卡片一起形成清晰的阅读节奏。 */
    private fun groupLabel(ctx: Context, text: String): TextView = TextView(ctx).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
        setPadding(ctx.dpF(22f), ctx.dpF(12f), ctx.dpF(22f), ctx.dpF(4f))
        letterSpacing = 0.06f
    }

    private data class ToolRow(val iconRes: Int, val title: String, val onClick: () -> Unit)

    override fun onDestroyView() {
        page = null
        super.onDestroyView()
    }
}
