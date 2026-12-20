package cn.olfact.app.ui.player

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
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
import cn.olfact.core.api.MediaItem
import cn.olfact.core.uikit.dpF

/**
 * 「嗅探结果」列表：单列白卡，每行 = 类型角标 + 标题 + 元信息 + 主机/路径 + 详情按钮；
 * 多选态下左侧出现勾选框、点行切换选中。
 *
 * 条目数据是 [SnifferUi.SnifferEntry]（当前页 / 最近嗅探），由 [SnifferFragment] 负责过滤、
 * 排序和刷新；适配器只负责画。
 */
class SnifferAdapter(
    private val onClick: (SnifferUi.SnifferEntry) -> Unit,
    private val onLongPress: (SnifferUi.SnifferEntry) -> Unit,
    private val onMore: (SnifferUi.SnifferEntry, View) -> Unit,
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
    }

    class VH(val row: SnifferRowView) : RecyclerView.ViewHolder(row)
}

/**
 * 单行：左侧（可选）勾选框 + 类型角标 + 文字区 + 右侧「详情」按钮。
 *
 * ```
 * [✓] [MP4] 标题（单行省略）
 *           视频 · video/mp4 · 12.4 MB · 03:20 · 加密
 *           cdn.example.com/path/video.mp4
 *                                 [详情]
 * ```
 */
class SnifferRowView(context: Context) : LinearLayout(context) {

    private val check = ImageView(context).apply {
        setImageResource(R.drawable.uikit_check)
        isClickable = false
        isFocusable = false
        visibility = View.GONE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private val badge = TextView(context).apply {
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        setTypeface(typeface, Typeface.BOLD)
        includeFontPadding = false
        maxLines = 1
        minWidth = context.dpF(40f)
        setPadding(context.dpF(5f), context.dpF(2f), context.dpF(5f), context.dpF(2f))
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
        setTextColor(ContextCompat.getColor(context, R.color.uikit_text_accent))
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
        addView(badge, LayoutParams(context.dpF(42f), context.dpF(36f)).apply {
            marginEnd = context.dpF(9f)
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
        badge.text = SnifferUi.badgeText(item)
        badge.background = GradientDrawable().apply {
            cornerRadius = context.dpF(6f).toFloat()
            setColor(badgeColor(category))
        }
        badge.setTextColor(badgeTextColor(category))

        titleView.text = SnifferUi.displayTitle(item)
        titleView.setTextColor(
            ContextCompat.getColor(
                context,
                if (selecting && checked) R.color.uikit_text_accent else R.color.uikit_sheet_title
            )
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
            if (selecting) append(if (checked) "，已选中" else "，未选中")
        }
    }

    private fun isNight(): Boolean =
        (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    /** 类别角标底色：卡片底色与类别色按比例混合（日间 14% 浅底，夜间 26% 深底）。 */
    private fun badgeColor(category: SnifferUi.CategoryFilter): Int {
        val night = isNight()
        val bg = if (night) Color.parseColor("#FF1C1C1E") else Color.parseColor("#FFFFFFFF")
        return mix(bg, categoryColor(category), if (night) 0.26f else 0.14f)
    }

    private fun badgeTextColor(category: SnifferUi.CategoryFilter): Int =
        if (isNight()) lighten(categoryColor(category)) else darken(categoryColor(category))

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
