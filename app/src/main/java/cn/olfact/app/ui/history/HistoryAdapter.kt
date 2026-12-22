package cn.olfact.app.ui.history

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import cn.olfact.app.data.HistoryEntry
import cn.olfact.core.uikit.NightPalette

/**
 * 历史列表：日期分组 + 白卡条目，逐项还原原版 `HistoryListAdapter`（classes2.dex,
 * `Lcom/example/hikerview/ui/setting/HistoryListAdapter`）的 `onCreateViewHolder` /
 * `onBindViewHolder`。
 *
 * 原版条目 = `item_history`（80×110 缩略图形态，`getItemViewType` 的 `noPicType`）：
 * ```
 * CardView（8dp 圆角 / 白底 / 上 6dp、左右 5dp 外边距）
 * └ RelativeLayout item_bg（bg=ripple_white；点击/长按目标；选中时换成 #DFDFDF）
 *   ├ CardView item_result_img_bg（80×110，仅 picUrl 以 http 开头时 VISIBLE）
 *   │ └ ImageView item_reult_img（centerCrop，占位 #F5F5F5）
 *   └ RelativeLayout title_bg（padding 5dp，toEndOf 缩略图）
 *     ├ TextView item_ad_title（16.5sp #222222，单行，marginBottom 5dp）
 *     ├ CardView item_video_card（below 标题、alignParentEnd；videoUrl 非空时显示）
 *     │ └ TextView item_video「续播视频」（#FF8A65 底 + 白字，点击续播）
 *     ├ TextView item_ad_url（below 标题、centerVertical、toStartOf 角标；域名字符串）
 *     ├ TextView item_status（GONE，原版未使用）
 *     └ TextView item_history（GONE；type=="视频链接" 时显示「足迹：xxx」）
 * ```
 *
 * 原版条目**没有**时间列也没有勾选圈：时间只在日期分组头（`item_history_time`，12sp
 * #838383），多选态靠整行底色 #DFDFDF 表达。
 */
class HistoryAdapter(
    private val onOpen: (HistoryEntry) -> Unit,
    private val onToggleSelect: (HistoryEntry) -> Unit,
    private val onLongPress: (HistoryEntry) -> Unit,
    /** 原版 `item_video_card` 点击：`OnItemClickListener.onVideoPlay`。数据层缺 videoUrl，暂不会被点到。 */
    private val onVideoPlay: (HistoryEntry) -> Unit = {}
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    sealed interface Item {
        data class Header(val text: String) : Item
        data class Entry(val value: HistoryEntry, val selected: Boolean) : Item
    }

    private val items = mutableListOf<Item>()

    /** 多选态：点击行是「切换选中」而不是「打开」；长按被吞掉（原版 onLongClick 首行 early return）。 */
    var selecting: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            notifyDataSetChanged()
        }

    /**
     * 一次提交列表与多选态，只触发一次整表刷新。
     *
     * 旧实现先设置 [selecting]（内部 notifyDataSetChanged）再 [submit]（再 notify 一次），
     * 每次进入/退出多选都会把可见行重绑两遍。
     */
    fun submit(newItems: List<Item>, selecting: Boolean = this.selecting) {
        this.selecting = selecting
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun getItemViewType(position: Int): Int =
        if (items[position] is Item.Header) TYPE_HEADER else TYPE_ROW

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val ctx = parent.context
        return if (viewType == TYPE_HEADER) {
            HeaderVH(buildHeader(ctx))
        } else {
            RowVH(buildRow(ctx), ctx)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is Item.Header -> (holder as HeaderVH).text.text = item.text
            is Item.Entry -> (holder as RowVH).bind(item.value, item.selected)
        }
    }

    // ------------------------------------------------------------------ 日期分组头

    /** 原版 `item_history_time`：12sp / #FF838383 / maxLines=1 / 上 5dp、左 7dp、右 5dp。 */
    private fun buildHeader(ctx: Context): TextView = TextView(ctx).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(NightPalette.pick(ctx, COLOR_HEADER, COLOR_HEADER_NIGHT))
        maxLines = 1
        layoutParams = RecyclerView.LayoutParams(
            RecyclerView.LayoutParams.MATCH_PARENT,
            RecyclerView.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = ctx.dp(5)
            marginStart = ctx.dp(7)
            marginEnd = ctx.dp(5)
        }
    }

    inner class HeaderVH(val text: TextView) : RecyclerView.ViewHolder(text)

    // ------------------------------------------------------------------ 条目

    inner class RowVH(
        private val card: FrameLayout,
        private val ctx: Context
    ) : RecyclerView.ViewHolder(card) {

        private val itemBg = card.getChildAt(0) as RelativeLayout
        private val content = itemBg.getChildAt(1) as RelativeLayout
        private val thumb = itemBg.getChildAt(0) as FrameLayout
        private val image = thumb.getChildAt(0) as ImageView
        private val title = content.getChildAt(0) as TextView
        private val videoCard = content.getChildAt(1) as FrameLayout
        private val url = content.getChildAt(2) as TextView
        private val footprint = content.getChildAt(4) as TextView

        /** 原版 ripple_white：ripple #DFDFDF + 白底（卡片本身已是白底）。夜间用主题卡片色。 */
        private val normalBg: RippleDrawable = RippleDrawable(
            ColorStateList.valueOf(NightPalette.pick(ctx, COLOR_ROW_SELECTED, COLOR_RIPPLE_NIGHT)),
            cardShape(ctx, NightPalette.pick(ctx, COLOR_WHITE, COLOR_CARD_NIGHT)),
            cardShape(ctx, COLOR_WHITE)
        )

        /** 原版 ripple_disabled_grey：ripple #DFDFDF + #DFDFDF 底（选中行整行变灰）。夜间换成深色选中底。 */
        private val selectedBg: RippleDrawable = RippleDrawable(
            ColorStateList.valueOf(NightPalette.pick(ctx, COLOR_ROW_SELECTED, COLOR_RIPPLE_NIGHT)),
            cardShape(ctx, NightPalette.pick(ctx, COLOR_ROW_SELECTED, COLOR_SELECTED_NIGHT)),
            cardShape(ctx, COLOR_WHITE)
        )

        fun bind(entry: HistoryEntry, selected: Boolean) {
            // 标题：原版 params=="true" 时用 TextViewUtils.setSpanText 加「‘‘置顶’’  」前缀并上色。
            val plainTitle = entry.title.ifBlank { entry.url }
            title.text = if (isPinned(entry)) pinnedTitle(plainTitle) else plainTitle

            // 地址：原版 HistoryListAdapter.clearUrl → UrlDetector.clearTag → StringUtil.getDom
            // 后去掉 www.，条目显示的是「域名」而不是完整 URL。
            url.text = displayUrl(entry.url)

            // 缩略图：原版仅 picUrl 非空且以 http 开头时把容器设 VISIBLE 并 Glide 加载，
            // 否则 GONE。olfact 的 HistoryEntry 没有 picUrl 字段，占位布局保留、恒 GONE。
            val picUrl = picUrlOf(entry)
            val hasPic = !picUrl.isNullOrEmpty() && picUrl.startsWith("http")
            thumb.visibility = if (hasPic) View.VISIBLE else View.GONE
            if (hasPic) {
                // 没有图片加载器（olfact 未引入 Glide）：保留 #F5F5F5 占位，不造假图。
                image.setBackgroundColor(NightPalette.pick(ctx, COLOR_THUMB_PLACEHOLDER, COLOR_CARD_NIGHT))
                image.setImageDrawable(null)
            } else {
                image.setImageDrawable(null)
            }
            syncContentAnchor(hasPic)

            // 续播角标：原版 videoUrl 非空 → item_video_card VISIBLE，文字「续播视频」，
            // 点击走 onVideoPlay（历史页对视频历史直接续播）。数据层缺 videoUrl。
            val videoUrl = videoUrlOf(entry)
            val hasVideo = !videoUrl.isNullOrEmpty()
            videoCard.visibility = if (hasVideo) View.VISIBLE else View.GONE
            videoCard.setOnClickListener { if (hasVideo) onVideoPlay(entry) }

            // 足迹行：原版 type=="视频链接" && url.startsWith("视频链接") 时显示
            // 「足迹：<最近点击标题>」或「足迹：无」。数据层缺 type / lastClick。
            val footprintText = footprintOf(entry)
            footprint.visibility = if (footprintText != null) View.VISIBLE else View.GONE
            footprint.text = footprintText.orEmpty()

            // 选中态：原版 item_ad_bg 背景在 ripple_disabled_grey / ripple_white 间切换。
            itemBg.background = if (selected) selectedBg else normalBg

            itemBg.setOnClickListener {
                if (selecting) onToggleSelect(entry) else onOpen(entry)
            }
            itemBg.setOnLongClickListener {
                // 原版：多选态长按直接 return；普通态弹「请选择操作」。
                if (!selecting) onLongPress(entry)
                true
            }
        }

        /**
         * 缩略图 VISIBLE 时内容区 toEndOf 缩略图，GONE 时回到贴父容器起始（原版
         * RelativeLayout 对 GONE 锚点的处理）。显式增删规则，避免不同 ROM 的
         * RelativeLayout 对 GONE 链解析不一致。
         */
        private fun syncContentAnchor(hasThumb: Boolean) {
            val lp = content.layoutParams as RelativeLayout.LayoutParams
            lp.removeRule(RelativeLayout.START_OF)
            lp.removeRule(RelativeLayout.ALIGN_PARENT_START)
            if (hasThumb) {
                lp.addRule(RelativeLayout.START_OF, thumb.id)
            } else {
                lp.addRule(RelativeLayout.ALIGN_PARENT_START)
            }
            content.layoutParams = lp
        }
    }

    /**
     * 原版 `item_history` 的完整控件树。缩略图 / 续播角标 / 足迹行的显隐分支都在
     * [RowVH.bind] 里按原版条件切换。
     */
    private fun buildRow(ctx: Context): FrameLayout {
        // 外层 CardView：8dp 圆角白卡，上 6dp、左右 5dp 外边距（原版 item_history 根节点）。
        val card = FrameLayout(ctx).apply {
            background = ContextCompat.getDrawable(ctx, cn.olfact.core.R.drawable.uikit_bg_sheet_card)
            clipToOutline = true
            layoutParams = RecyclerView.LayoutParams(
                RecyclerView.LayoutParams.MATCH_PARENT,
                RecyclerView.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = ctx.dp(6)
                marginStart = ctx.dp(5)
                marginEnd = ctx.dp(5)
            }
        }

        val titleId = View.generateViewId()
        val videoCardId = View.generateViewId()
        val urlId = View.generateViewId()
        val statusId = View.generateViewId()

        // item_bg：点击 / 长按目标，背景在 bind 里切换。
        val itemBg = RelativeLayout(ctx)
        card.addView(
            itemBg,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )

        // 缩略图容器 item_result_img_bg：80×110、8dp 圆角、上 10dp / 下 8dp / 左 10dp / 右 5dp。
        val thumb = FrameLayout(ctx).apply {
            id = View.generateViewId()
            background = cardShape(ctx, NightPalette.pick(ctx, COLOR_THUMB_PLACEHOLDER, COLOR_CARD_NIGHT))
            clipToOutline = true
            visibility = View.GONE
        }
        val image = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(NightPalette.pick(ctx, COLOR_THUMB_PLACEHOLDER, COLOR_CARD_NIGHT))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        thumb.addView(
            image,
            FrameLayout.LayoutParams(ctx.dp(80), ctx.dp(110))
        )
        itemBg.addView(
            thumb,
            RelativeLayout.LayoutParams(ctx.dp(80), ctx.dp(110)).apply {
                topMargin = ctx.dp(10)
                bottomMargin = ctx.dp(8)
                marginStart = ctx.dp(10)
                marginEnd = ctx.dp(5)
            }
        )

        // 内容区 title_bg：padding 5dp，缩略图可见时 toEndOf 缩略图。
        val content = RelativeLayout(ctx).apply {
            setPadding(ctx.dp(5), ctx.dp(5), ctx.dp(5), ctx.dp(5))
        }
        itemBg.addView(
            content,
            RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.MATCH_PARENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT
            ).apply { addRule(RelativeLayout.ALIGN_PARENT_START) }
        )

        // item_ad_title：16.5sp #222222 / 单行省略 / marginBottom 5dp。
        val title = TextView(ctx).apply {
            id = titleId
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
            setTextColor(NightPalette.pick(ctx, COLOR_TITLE, COLOR_TITLE_NIGHT))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        content.addView(
            title,
            RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.MATCH_PARENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                addRule(RelativeLayout.ALIGN_PARENT_TOP)
                bottomMargin = ctx.dp(5)
            }
        )

        // item_video_card + item_video：8dp 圆角卡片内 #FF8A65 底、白字「续播视频」。
        val videoCard = FrameLayout(ctx).apply {
            id = videoCardId
            background = cardShape(ctx, COLOR_VIDEO_BADGE)
            clipToOutline = true
            visibility = View.GONE
        }
        val videoText = TextView(ctx).apply {
            text = "续播视频"
            setTextColor(COLOR_WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(ctx.dp(5), ctx.dp(3), ctx.dp(5), ctx.dp(3))
            setBackgroundColor(COLOR_VIDEO_BADGE)
        }
        videoCard.addView(
            videoText,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )
        content.addView(
            videoCard,
            RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                addRule(RelativeLayout.BELOW, titleId)
                addRule(RelativeLayout.ALIGN_PARENT_END)
            }
        )

        // item_ad_url：below 标题 / centerVertical / toStartOf 角标；单行省略，显示域名。
        val url = TextView(ctx).apply {
            id = urlId
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(NightPalette.pick(ctx, COLOR_URL, COLOR_URL_NIGHT))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        content.addView(
            url,
            RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.MATCH_PARENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                addRule(RelativeLayout.BELOW, titleId)
                addRule(RelativeLayout.CENTER_VERTICAL)
                addRule(RelativeLayout.START_OF, videoCardId)
                // 原版靠标题 marginBottom=5dp 留出标题/网址的 5dp 间距；RelativeLayout
                // 的 BELOW 不累加锚点 margin，这里在网址上等值补 topMargin，保证 5dp 观感。
                topMargin = ctx.dp(5)
            }
        )

        // item_status：原版声明但未使用，保持 GONE 以贴近布局树。
        val status = TextView(ctx).apply {
            id = statusId
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        content.addView(
            status,
            RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.MATCH_PARENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                addRule(RelativeLayout.BELOW, urlId)
                addRule(RelativeLayout.CENTER_VERTICAL)
            }
        )

        // item_history（足迹）：below status / centerVertical，默认 GONE。
        val footprint = TextView(ctx).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        content.addView(
            footprint,
            RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.MATCH_PARENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                addRule(RelativeLayout.BELOW, statusId)
                addRule(RelativeLayout.CENTER_VERTICAL)
            }
        )

        return card
    }

    // ------------------------------------------------------------------ 数据层缺口
    // 以下四个取值点是原版 ViewHistory 字段在 olfact 的落点。HistoryEntry 目前只有
    // title/url/visitedAt，所以这里返回空值（对应布局恒 GONE / 分支恒 false）；
    // 补字段后只改这四行即可点亮缩略图、续播角标、足迹行和置顶前缀。

    /** 缺 `ViewHistory.picUrl`。 */
    private fun picUrlOf(entry: HistoryEntry): String? = null

    /** 缺 `ViewHistory.videoUrl`（续播地址；`lastClick` 也缺）。 */
    private fun videoUrlOf(entry: HistoryEntry): String? = null

    /** 缺 `ViewHistory.type`（"视频链接"）与 `lastClick`；返回 null 表示不显示足迹行。 */
    private fun footprintOf(entry: HistoryEntry): String? = null

    /** 缺 `ViewHistory.params`（置顶标记 `"true"`）。 */
    private fun isPinned(entry: HistoryEntry): Boolean = false

    // ------------------------------------------------------------------ 文本格式化

    /** 原版 `TextViewUtils.setSpanText(title, "‘‘置顶’’&nbsp;&nbsp;" + title)`：引号前缀上色。 */
    private fun pinnedTitle(title: String): CharSequence {
        val prefix = "‘‘置顶’’  "
        return SpannableString(prefix + title).apply {
            setSpan(
                ForegroundColorSpan(COLOR_PIN),
                0,
                prefix.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
    }

    /**
     * 原版 `HistoryListAdapter.clearUrl`：
     * 1. 按 `";"` 切分取第一段（URL 后可能带 `;` 拼接的元数据）；
     * 2. `UrlDetector.clearTag` 清掉 `x5Play://` 前缀与 `#xxx#` 标记；
     * 3. `StringUtil.getDom` 取域名（无 scheme 时按 `//` / `/` 切）；
     * 4. 去掉 `www.` 前缀。
     */
    private fun displayUrl(raw: String): String {
        if (raw.isBlank()) return raw
        val first = raw.split(';').firstOrNull().orEmpty()
        if (first.isBlank()) return raw
        val cleaned = clearTag(first)
        val host = hostOf(cleaned)
        return host.removePrefix("www.").ifBlank { cleaned }
    }

    private fun clearTag(url: String): String {
        var result = url.removePrefix("x5Play://")
        TAG_MARKERS.forEach { marker -> result = result.replace(marker, "") }
        return result
    }

    /** `StringUtil.getDom0`：优先取 URI host，取不到再按 scheme / `//` / `/` 兜底。 */
    private fun hostOf(url: String): String {
        val host = runCatching { java.net.URI(url).host }.getOrNull()
        if (!host.isNullOrBlank()) return host
        return url
            .removePrefix("thunder://")
            .removePrefix("magnet:")
            .removePrefix("ftp://")
            .removePrefix("ed2k:")
            .removePrefix("file://")
            .removePrefix("http://")
            .removePrefix("https://")
            .split('/', '?', '#')
            .firstOrNull()
            .orEmpty()
    }

    private fun cardShape(ctx: Context, color: Int, radiusDp: Int = 8): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = ctx.dp(radiusDp).toFloat()
        setColor(color)
    }

    private fun Context.dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_ROW = 1

        private val COLOR_TITLE = Color.parseColor("#FF222222")
        /** 原版 item_ad_url 未声明字号/颜色（继承主题）；沿用第一轮的近似取值。 */
        private val COLOR_URL = Color.parseColor("#FF888888")
        private val COLOR_HEADER = Color.parseColor("#FF838383")
        private val COLOR_ROW_SELECTED = Color.parseColor("#FFDFDFDF")
        private val COLOR_THUMB_PLACEHOLDER = Color.parseColor("#FFF5F5F5")
        private val COLOR_VIDEO_BADGE = Color.parseColor("#FFFF8A65")
        private val COLOR_WHITE = Color.parseColor("#FFFFFFFF")
        private val COLOR_CARD_NIGHT = Color.parseColor("#FF1C1C1E")
        private val COLOR_TITLE_NIGHT = Color.parseColor("#FFEDEDED")
        private val COLOR_URL_NIGHT = Color.parseColor("#FFA0A0A0")
        private val COLOR_HEADER_NIGHT = Color.parseColor("#FF8A8A8A")
        private val COLOR_RIPPLE_NIGHT = Color.parseColor("#33FFFFFF")
        private val COLOR_SELECTED_NIGHT = Color.parseColor("#FF2A2A2C")
        /** 置顶前缀上色（原版 TextViewUtils.setSpanText 的颜色未解，取原版 action 绿）。 */
        private val COLOR_PIN = Color.parseColor("#FF109D58")

        /** `UrlDetector.clearTag` 中会被移除的 #xxx# 标记（classes2.dex, UrlDetector.clearTag）。 */
        private val TAG_MARKERS = listOf(
            "#ignoreVideo=true#", "#isVideo=true#", "#ignoreImg=true#", "#immersiveTheme#",
            "#noRecordHistory#", "#noHistory#", "#noLoading#", "#isMusic=true#",
            "#ignoreMusic=true#", "#autoPage#", "#autoReader#", "#pre#", "#noPre#",
            "#fullTheme#", "#readTheme#", "#gameTheme#", "#noRefresh#", "#background#",
            "#autoCache#", "#cacheOnly#", "#originalSize#", "#memoryPage#",
            "#checkMetadata=false#"
        )
    }
}
