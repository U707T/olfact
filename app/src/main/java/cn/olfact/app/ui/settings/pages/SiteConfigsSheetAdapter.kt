package cn.olfact.app.ui.settings.pages

import android.content.Context
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import cn.olfact.core.R
import cn.olfact.core.uikit.applySheetCardMargins
import cn.olfact.core.uikit.sheetCard
import cn.olfact.web.browser.SiteConfig
import cn.olfact.web.browser.UaManager

/**
 * 网站配置列表：白卡条目（原版 `activit_ad_lists` 的列表态）。
 *
 * 每条 = 域名（16.5sp #333333 单行）+ 已覆盖项摘要（13sp #888888）+ 右侧 32dp「更多」。
 * 卡片按共享外壳：8dp 圆角、左右 5dp、上 6dp 外边距、卡内 5dp；点卡片进编辑，
 * 点「更多」是编辑 / 删除。
 */
class SiteConfigsSheetAdapter(
    private val onOpen: (SiteConfig) -> Unit,
    private val onMore: (View, SiteConfig) -> Unit
) : RecyclerView.Adapter<SiteConfigsSheetAdapter.RowVH>() {

    private val items = mutableListOf<SiteConfig>()

    fun submit(list: List<SiteConfig>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowVH {
        val ctx = parent.context
        val card = sheetCard(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(5), ctx.dp(5), ctx.dp(2), ctx.dp(5))
            layoutParams = RecyclerView.LayoutParams(
                RecyclerView.LayoutParams.MATCH_PARENT,
                RecyclerView.LayoutParams.WRAP_CONTENT
            )
        }
        card.applySheetCardMargins(ctx)

        val column = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val title = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
            setTextColor(ContextCompat.getColor(ctx, R.color.uikit_sheet_title))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        val summary = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(ctx, R.color.uikit_sheet_hint))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            setPadding(0, ctx.dp(3), 0, 0)
        }
        column.addView(
            title,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        column.addView(
            summary,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        card.addView(column, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val more = ImageView(ctx).apply {
            setImageResource(R.drawable.uikit_ic_more)
            scaleType = ImageView.ScaleType.FIT_CENTER
            // 视觉图标仍是 18dp，热区 40dp（UI 复核：32dp 的「更多」在站立使用时常点偏）。
            setPadding(ctx.dp(11), ctx.dp(11), ctx.dp(11), ctx.dp(11))
            contentDescription = "更多"
            isClickable = true
            isFocusable = true
            background = ContextCompat.getDrawable(ctx, R.drawable.uikit_ripple_row)
        }
        card.addView(more, LinearLayout.LayoutParams(ctx.dp(40), ctx.dp(40)))
        return RowVH(card, title, summary, more)
    }

    override fun onBindViewHolder(holder: RowVH, position: Int) {
        val item = items[position]
        holder.title.text = item.host
        holder.summary.text = describe(item)
        holder.card.setOnClickListener { onOpen(item) }
        holder.more.setOnClickListener { onMore(holder.more, item) }
    }

    inner class RowVH(
        val card: LinearLayout,
        val title: TextView,
        val summary: TextView,
        val more: ImageView
    ) : RecyclerView.ViewHolder(card)

    /** 只列「已覆盖」的项；全为跟随全局时给一句兜底文案。 */
    private fun describe(config: SiteConfig): String {
        val parts = ArrayList<String>(17)
        when (config.javaScriptEnabled) {
            true -> parts.add("启用 JS")
            false -> parts.add("禁用 JS")
            null -> Unit
        }
        when (config.imagesEnabled) {
            true -> parts.add("显示图片")
            false -> parts.add("无图")
            null -> Unit
        }
        when (config.nightMode) {
            true -> parts.add("夜间")
            false -> parts.add("日间")
            null -> Unit
        }
        when (config.desktopMode) {
            true -> parts.add("桌面 UA")
            false -> parts.add("移动 UA")
            null -> Unit
        }
        if (!config.customUa.isNullOrBlank()) parts.add("自定义 UA")
        // 站点 UA 预设：只设了预设（没设自定义 UA / 桌面 UA）时以前不显示，看起来像没保存。
        val uaPreset = config.uaPreset
        if (!uaPreset.isNullOrBlank()) parts.add("UA 预设：${UaManager.presetLabel(uaPreset)}")
        when (config.dohEnabled) {
            true -> parts.add("加密 DNS")
            false -> parts.add("不走 DoH")
            null -> Unit
        }
        when (config.adBlockEnabled) {
            true -> parts.add("强制广告拦截")
            false -> parts.add("免广告拦截")
            null -> Unit
        }
        when (config.userscriptEnabled) {
            true -> parts.add("启用用户脚本")
            false -> parts.add("禁用户脚本")
            null -> Unit
        }
        when (config.sniffTipEnabled) {
            true -> parts.add("强制嗅探提示")
            false -> parts.add("无嗅探提示")
            null -> Unit
        }
        when (config.floatingSniffEnabled) {
            true -> parts.add("显示悬浮嗅探")
            false -> parts.add("不显示悬浮嗅探")
            null -> Unit
        }
        when (config.webConfirmDownload) {
            true -> parts.add("下载必确认")
            false -> parts.add("下载免确认")
            null -> Unit
        }
        when (config.openApp) {
            true -> parts.add("允许唤起应用")
            false -> parts.add("禁止唤起应用")
            null -> Unit
        }
        when (config.allowLocation) {
            true -> parts.add("允许定位")
            false -> parts.add("禁止定位")
            null -> Unit
        }
        when (config.eyeCareEnabled) {
            true -> parts.add("强制护眼")
            false -> parts.add("无护眼")
            null -> Unit
        }
        when (config.backNoReload) {
            true -> parts.add("返回不重载")
            false -> parts.add("返回重载")
            null -> Unit
        }
        when (config.forceNewWindow) {
            true -> parts.add("强制新窗口")
            false -> parts.add("不强制新窗口")
            null -> Unit
        }
        // rc43 新增的站点自定义 CSS：漏了它，只设了 CSS 的站点会显示「全部跟随全局」，
        // 看起来像没保存。
        // 跨模块公开属性不能智能转换：先取局部变量再判空/取长度。
        val customCss = config.customCss
        if (!customCss.isNullOrBlank()) {
            parts.add("自定义 CSS（${customCss.length} 字符）")
        }
        return if (parts.isEmpty()) "全部跟随全局" else parts.joinToString(" · ")
    }
}

private fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
