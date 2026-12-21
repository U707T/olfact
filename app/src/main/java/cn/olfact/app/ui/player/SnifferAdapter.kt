package cn.olfact.app.ui.player

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import cn.olfact.core.R
import cn.olfact.core.api.MediaItem
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.accentTextColor

/**
 * 「嗅探结果」列表：单列白卡，每行 = 缩略图（图片/视频抽帧，失败时类别占位）+ 标题 + 元信息 +
 * 主机/路径 + 详情按钮；视频缩略图中央有播放角标，点按可打开预览；图片点按可全屏查看；
 * 多选态下左侧出现勾选框、点行切换选中。
 *
 * 条目数据是 [SnifferUi.SnifferEntry]（当前页 / 最近嗅探），由 [SnifferFragment] 负责过滤、
 * 排序和刷新；适配器只负责画。
 */
class SnifferAdapter(
    private val onClick: (SnifferUi.SnifferEntry) -> Unit,
    private val onLongPress: (SnifferUi.SnifferEntry) -> Unit,
    private val onMore: (SnifferUi.SnifferEntry, View) -> Unit,
    /** 点缩略图：打开图片 / 视频 / 音频预览；为 null 时与点行一致。 */
    private val onPreview: ((SnifferUi.SnifferEntry) -> Unit)? = null,
) : RecyclerView.Adapter<SnifferAdapter.VH>() {

    private val items = ArrayList<SnifferUi.SnifferEntry>()
    private val selected = HashSet<String>()

    /** 多选态：为 true 时每行左侧显示勾选框、点行是切换选中。 */
    var selecting: Boolean = false

    /** 整表替换（调用方已按签名去重，这里不再比较）。 */
    fun submit(newItems: List<SnifferUi.SnifferEntry>, selecting: Boolean, selected: Set<String>) {
        this.selecting = selecting
        items.clear()
        items.addAll(newItems)
        this.selected.clear()
        this.selected.addAll(selected)
        notifyDataSetChanged()
    }

    /** 只更新选中态（多选时点选/全选不重建列表）。 */
    fun updateSelection(selecting: Boolean, selected: Set<String>) {
        val selectionChanged = this.selecting != selecting || this.selected != selected
        this.selecting = selecting
        this.selected.clear()
        this.selected.addAll(selected)
        if (selectionChanged) notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val ctx = parent.context
        val row = SnifferRowView(ctx)
        row.layoutParams = RecyclerView.LayoutParams(
            RecyclerView.LayoutParams.MATCH_PARENT,
            RecyclerView.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = ctx.dpF(6f)
            marginStart = ctx.dpF(5f)
            marginEnd = ctx.dpF(5f)
        }
        return VH(row)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val entry = items[position]
        val row = holder.row
        row.bind(
            item = entry.item,
            recent = entry.recent,
            selecting = selecting,
            checked = entry.key in selected,
        )
        row.setOnClickListener { onClick(entry) }
        row.setOnLongClickListener {
            onLongPress(entry)
            true
        }
        row.onMoreClick = { anchor -> onMore(entry, anchor) }
        row.onPreviewClick = {
            if (onPreview != null) onPreview.invoke(entry) else onClick(entry)
        }
    }

    class VH(val row: SnifferRowView) : RecyclerView.ViewHolder(row)
}

/**
 * 单行：左侧（可选）勾选框 + 缩略图 + 文字区 + 右侧「详情」按钮。
 *
 * ```
 * [✓] ┌─────┐ 标题（单行省略）
 *     │ ▶缩 │ 视频 · video/mp4 · 12.4 MB · 03:20 · 加密
 *     │  略 │ cdn.example.com/path/video.mp4
 *     └─────┘                         [详情]
 * ```
 *
 * 缩略图 64×48dp：真实图片/视频帧覆盖整个圆角框，失败或未加载时显示类别占位图标；
 * 左下角叠类型角标（MP4 / M3U8 / JPG…）；视频中央叠播放圆标（可点开预览）。
 */
class SnifferRowView(context: Context) : LinearLayout(context) {

    private val check = ImageView(context).apply {
        setImageResource(R.drawable.uikit_check)
        isClickable = false
        isFocusable = false
        visibility = View.GONE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** 缩略图容器（圆角、裁切）。 */
    private val thumbBox = FrameLayout(context).apply {
        clipToOutline = true
        tag = "sniffer-thumb"
    }
    private val thumbImage = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        setBackgroundColor(Color.TRANSPARENT)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        tag = "sniffer-thumb-image"
    }
    private val thumbPlaceholder = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        tag = "sniffer-thumb-placeholder"
    }
    private val playOverlay = ImageView(context).apply {
        setImageResource(cn.olfact.app.R.drawable.ic_play)
        imageTintList = ColorStateList.valueOf(Color.WHITE)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(context.dpF(7f), context.dpF(7f), context.dpF(7f), context.dpF(7f))
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#99000000"))
        }
        contentDescription = "播放预览"
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        tag = "sniffer-thumb-play"
    }
    private val badge = TextView(context).apply {
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
        setTypeface(typeface, Typeface.BOLD)
        includeFontPadding = false
        maxLines = 1
        setPadding(context.dpF(4f), context.dpF(1f), context.dpF(4f), context.dpF(1f))
        background = GradientDrawable().apply {
            cornerRadius = context.dpF(4f).toFloat()
            setColor(Color.parseColor("#CC000000"))
        }
        setTextColor(Color.WHITE)
    }

    private val titleView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(ContextCompat.getColor(context, R.color.uikit_sheet_title))
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private val metaView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        setTextColor(ContextCompat.getColor(context, R.color.uikit_text_secondary))
        includeFontPadding = false
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }

    private val urlView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setTextColor(ContextCompat.getColor(context, R.color.uikit_sheet_hint))
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.MIDDLE
    }

    private val moreButton = TextView(context).apply {
        text = "详情"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(context.accentTextColor())
        gravity = Gravity.CENTER
        includeFontPadding = false
        minWidth = context.dpF(44f)
        minHeight = context.dpF(32f)
        setPadding(context.dpF(8f), context.dpF(4f), context.dpF(4f), context.dpF(4f))
        isClickable = true
        isFocusable = true
        background = ContextCompat.getDrawable(context, R.drawable.uikit_ripple_row)
    }

    /** 点「详情」：由适配器绑定到具体条目；参数是按钮本身，供弹层定位。 */
    var onMoreClick: ((View) -> Unit)? = null

    /** 点缩略图：打开图片/视频/音频预览（由适配器绑定到具体条目）。 */
    var onPreviewClick: (() -> Unit)? = null

    /** 当前绑定的缩略图 URL，用于丢弃复用后迟到的异步结果。 */
    private var thumbKey: String? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dpF(64f)
        setPadding(context.dpF(9f), context.dpF(9f), context.dpF(6f), context.dpF(9f))
        // 必须用「有内容层」的 RippleDrawable 作圆角白卡底。
        // 之前背景是只有 mask 的 uikit_ripple_row（无内容层）+ clipToOutline=true：
        // 真机上 RippleDrawable.getOutline 取不到内容层 → 轮廓为空 → 整行被裁成透明，
        // 列表计数正常、View 树也有文字，但一个像素都画不出来（Robolectric 不裁轮廓，单测漏过）。
        background = cardBackground(context)
        clipToOutline = true
        isClickable = true
        isFocusable = true

        addView(check, LayoutParams(context.dpF(22f), context.dpF(22f)).apply {
            marginEnd = context.dpF(7f)
        })
        thumbBox.addView(thumbImage, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        thumbBox.addView(thumbPlaceholder, FrameLayout.LayoutParams(
            context.dpF(24f), context.dpF(24f)
        ).apply { gravity = Gravity.CENTER })
        thumbBox.addView(playOverlay, FrameLayout.LayoutParams(
            context.dpF(26f), context.dpF(26f)
        ).apply { gravity = Gravity.CENTER })
        thumbBox.addView(badge, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.START or Gravity.BOTTOM
            leftMargin = context.dpF(3f)
            bottomMargin = context.dpF(3f)
        })
        thumbBox.isClickable = true
        thumbBox.isFocusable = true
        thumbBox.foreground = ContextCompat.getDrawable(context, R.drawable.uikit_ripple_row)
        thumbBox.setOnClickListener { onPreviewClick?.invoke() }
        addView(thumbBox, LayoutParams(context.dpF(64f), context.dpF(48f)).apply {
            marginEnd = context.dpF(10f)
        })
        val texts = LinearLayout(context).apply {
            orientation = VERTICAL
        }
        texts.addView(titleView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        texts.addView(metaView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dpF(2f)
        })
        texts.addView(urlView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dpF(2f)
        })
        addView(texts, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(moreButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = context.dpF(4f)
        })
        moreButton.setOnClickListener { onMoreClick?.invoke(moreButton) }
    }

    /** 8dp 圆角白卡底（日/夜取 uikit_sheet_surface）+ 按压波纹，outline 来自内容层。 */
    private fun cardBackground(context: Context): RippleDrawable {
        val radius = context.dpF(8f).toFloat()
        val content = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(ContextCompat.getColor(context, R.color.uikit_sheet_surface))
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(Color.WHITE)
        }
        val ripple = if (isNightContext(context)) Color.parseColor("#33FFFFFF") else Color.parseColor("#1A000000")
        return RippleDrawable(ColorStateList.valueOf(ripple), content, mask)
    }

    private fun isNightContext(context: Context): Boolean =
        (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    fun bind(item: MediaItem, recent: Boolean, selecting: Boolean, checked: Boolean) {
        check.visibility = if (selecting) View.VISIBLE else View.GONE
        check.isSelected = checked
        moreButton.visibility = if (selecting) View.GONE else View.VISIBLE
        isSelected = checked

        val category = SnifferUi.categoryOf(item)
        val previewKind = SnifferUi.previewKind(item)
        bindThumbnail(item, category, previewKind)
        badge.text = SnifferUi.badgeText(item)

        titleView.text = SnifferUi.displayTitle(item)
        titleView.setTextColor(
            if (selecting && checked) context.accentTextColor()
            else ContextCompat.getColor(context, R.color.uikit_sheet_title)
        )

        val meta = ArrayList<String>(SnifferUi.metaParts(item))
        if (recent) meta += "最近"
        metaView.text = meta.joinToString(" · ")
        metaView.visibility = if (meta.isEmpty()) View.GONE else View.VISIBLE

        urlView.text = SnifferUi.hostPath(item.url)
        urlView.visibility = if (urlView.text.isNullOrEmpty()) View.GONE else View.VISIBLE

        contentDescription = buildString {
            append(SnifferUi.displayTitle(item))
            append("，").append(category.label)
            if (previewKind == SnifferUi.PreviewKind.VIDEO) append("，可点缩略图预览")
            if (previewKind == SnifferUi.PreviewKind.IMAGE) append("，可点缩略图查看")
            if (selecting) append(if (checked) "，已选中" else "，未选中")
        }
    }

    /**
     * 绑定缩略图：占位类别图标 + 类型角标始终立即显示；真实图片/视频帧异步到达后覆盖占位。
     * 用 [thumbKey] 标记本次绑定，行被复用到别的条目时丢弃迟到的旧结果。
     */
    private fun bindThumbnail(item: MediaItem, category: SnifferUi.CategoryFilter, previewKind: SnifferUi.PreviewKind) {
        val key = "${item.url}|${item.type.name}"
        thumbKey = key
        val placeholderBg = GradientDrawable().apply {
            cornerRadius = context.dpF(8f).toFloat()
            setColor(placeholderColor(category))
        }
        thumbBox.background = placeholderBg
        thumbImage.setImageDrawable(null)
        thumbImage.visibility = View.GONE
        thumbPlaceholder.visibility = View.VISIBLE
        thumbPlaceholder.setImageResource(placeholderIcon(category))
        thumbPlaceholder.imageTintList = ColorStateList.valueOf(placeholderTint(category))
        playOverlay.visibility = if (previewKind == SnifferUi.PreviewKind.VIDEO) View.VISIBLE else View.GONE
        thumbBox.contentDescription = when (previewKind) {
            SnifferUi.PreviewKind.VIDEO -> "预览视频：${SnifferUi.displayTitle(item)}"
            SnifferUi.PreviewKind.IMAGE -> "查看图片：${SnifferUi.displayTitle(item)}"
            SnifferUi.PreviewKind.AUDIO -> "音频：${SnifferUi.displayTitle(item)}"
            SnifferUi.PreviewKind.NONE -> null
        }
        thumbBox.visibility = View.VISIBLE
        if (!SnifferUi.hasThumbnail(item)) return
        val targetPx = context.dpF(64f).coerceAtLeast(128)
        SnifferThumbnailLoader.load(context, item, targetPx) { bitmap ->
            if (thumbKey != key) return@load
            if (bitmap != null) applyThumbBitmap(bitmap, previewKind)
        }
    }

    private fun applyThumbBitmap(bitmap: Bitmap, previewKind: SnifferUi.PreviewKind) {
        thumbImage.setImageBitmap(bitmap)
        thumbImage.visibility = View.VISIBLE
        thumbPlaceholder.visibility = View.GONE
        playOverlay.visibility = if (previewKind == SnifferUi.PreviewKind.VIDEO) View.VISIBLE else View.GONE
    }

    /** 类别占位底色：类别色与卡片底色混合（日间 16%，夜间 30%）。 */
    private fun placeholderColor(category: SnifferUi.CategoryFilter): Int {
        val bg = if (isNight()) Color.parseColor("#FF1C1C1E") else Color.parseColor("#FFF2F4F7")
        return mix(bg, categoryColor(category), if (isNight()) 0.30f else 0.16f)
    }

    private fun placeholderTint(category: SnifferUi.CategoryFilter): Int =
        if (isNight()) lighten(categoryColor(category)) else darken(categoryColor(category))

    /** 占位图标：沿用墨笺线性图标集；音频用音符式地球图标兜底（无专用图标时不伪造播放状态）。 */
    private fun placeholderIcon(category: SnifferUi.CategoryFilter): Int = when (category) {
        SnifferUi.CategoryFilter.VIDEO -> cn.olfact.app.R.drawable.mj_ic_play
        SnifferUi.CategoryFilter.AUDIO -> cn.olfact.app.R.drawable.mj_ic_globe
        SnifferUi.CategoryFilter.IMAGE -> cn.olfact.app.R.drawable.mj_ic_image_down
        SnifferUi.CategoryFilter.DOCUMENT -> cn.olfact.app.R.drawable.mj_ic_file
        SnifferUi.CategoryFilter.SCRIPT -> cn.olfact.app.R.drawable.mj_ic_code
        SnifferUi.CategoryFilter.XHR -> cn.olfact.app.R.drawable.mj_ic_link
        else -> cn.olfact.app.R.drawable.mj_ic_globe
    }

    private fun isNight(): Boolean =
        (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    private fun categoryColor(category: SnifferUi.CategoryFilter): Int = when (category) {
        SnifferUi.CategoryFilter.VIDEO -> 0xFF109D58.toInt()
        SnifferUi.CategoryFilter.AUDIO -> 0xFFC77D0A.toInt()
        SnifferUi.CategoryFilter.IMAGE -> 0xFF2F7FD8.toInt()
        SnifferUi.CategoryFilter.DOCUMENT -> 0xFF705BD8.toInt()
        SnifferUi.CategoryFilter.SCRIPT -> 0xFFB84A9E.toInt()
        SnifferUi.CategoryFilter.XHR -> 0xFF0C9BA8.toInt()
        else -> 0xFF6E6E6E.toInt()
    }

    private fun mix(base: Int, overlay: Int, fraction: Float): Int = Color.rgb(
        (Color.red(base) * (1f - fraction) + Color.red(overlay) * fraction).toInt(),
        (Color.green(base) * (1f - fraction) + Color.green(overlay) * fraction).toInt(),
        (Color.blue(base) * (1f - fraction) + Color.blue(overlay) * fraction).toInt(),
    )

    private fun darken(color: Int): Int = Color.rgb(
        (Color.red(color) * 0.72f).toInt(),
        (Color.green(color) * 0.72f).toInt(),
        (Color.blue(color) * 0.72f).toInt(),
    )

    private fun lighten(color: Int): Int = Color.rgb(
        (Color.red(color) + (255 - Color.red(color)) * 0.35f).toInt(),
        (Color.green(color) + (255 - Color.green(color)) * 0.35f).toInt(),
        (Color.blue(color) + (255 - Color.blue(color)) * 0.35f).toInt(),
    )
}
