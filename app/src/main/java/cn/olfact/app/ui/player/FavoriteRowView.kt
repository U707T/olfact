package cn.olfact.app.ui.player

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import cn.olfact.app.data.FavoriteStore.Favorite
import cn.olfact.core.uikit.NightPalette
import cn.olfact.core.uikit.dpF

/**
 * 收藏条目：逐项复刻原版 6.82「我的收藏」的条目绑定。
 *
 * 取证（classes2.dex `ui/setting/CollectionListAdapter.onBindViewHolder/getItemViewType`，
 * 布局 `res/layout/item_history.xml` / `item_history_pic.xml`）：
 * - `getItemViewType`：`getPicUrl()` 非空且以 `http` 开头 → `picType`（`item_history_pic`，
 *   缩略图 70×96dp centerCrop），否则 `noPicType`（`item_history`），并且 onBind 里把
 *   `item_result_img_bg` 直接 `setVisibility(8=GONE)` —— **没有封面时整块缩略图不渲染**；
 *   olfact 的 `Favorite` 没有封面字段，所以这里不画任何占位图（第一轮的 80×110 占位块是自造）。
 * - 标题：`getMTitle()`，16.5sp `#FF222222`(blackText 0x7f06002c)，`maxLines=1`，ellipsize=END，
 *   `layout_marginBottom=5dp`。
 * - 第二行：`getCUrl()`（`length>150` 先 `substring(0,150)`；`二级列表` 类型会拼
 *   「规则标题 | cUrl」），TextView 未设 textSize/textColor → 主题默认 14sp、
 *   `text_color_primary #FF212121`；单行 ellipsize=END；位于标题下方、标签卡左侧、垂直居中。
 * - 右侧类型标签 `item_video_card`：CardView 8dp 圆角，内嵌 TextView（无 textSize →
 *   14sp，padding 3dp/5dp，maxLines=1）：
 *   · `二级列表` → 文案取 `lastClick.split("@@")[0]`，空则「二级详情」，
 *     底 `little_green #F0E6F3E6`、字 `greenAction #FF109D58`；
 *   · 其它但 `videoUrl` 非空 → 「续播视频」，底 `redColor #FFFF8A65`、字 `color/white`；
 *   · `videoUrl` 为空 → `item_video_card` GONE（**没有标签**）。
 *   olfact 收藏来自播放页，只要媒体 URL 非空就保留「续播视频」入口；类型未知也不隐藏。
 * - 整行背景：`item_bg` = `drawable/ripple_white`（ripple 色 `grey_black #FFDFDFDF` + 白色内容），
 *   外面套 8dp 圆角 CardView（`cardElevation=0`）→ 8dp 圆角白卡 + #DFDFDF 按压涟漪。
 * - 点击/长按：`item_ad_bg` 整行 onClick/onLongClick；`item_video_card` 单独 onClick
 *   → `OnItemClickListener.onVideoPlay`（续播），整行 onClick → `onClick`。
 */
class FavoriteRowView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    private val titleView: TextView
    private val urlView: TextView
    private val tagView: TextView

    /** 原版 `item_video_card` 的点击（`onVideoPlay`）：续播该媒体。 */
    var onTagClick: (() -> Unit)? = null

    init {
        orientation = VERTICAL
        // item_history `title_bg` padding=5dp
        setPadding(context.dpF(5f), context.dpF(5f), context.dpF(5f), context.dpF(5f))
        background = cardRipple(context)

        titleView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
            setTextColor(NightPalette.pick(context, Color.parseColor(COLOR_TITLE), Color.parseColor(COLOR_TITLE_NIGHT)))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        addView(
            titleView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dpF(5f)
            }
        )

        // 第二行：URL（占满剩余宽度）+ 右侧类型标签。原版 tag 卡是「below 标题、alignParentEnd」，
        // URL 是「below 标题、toStartOf 标签卡、centerVertical」，这里用横向容器等价实现。
        val second = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        urlView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(NightPalette.pick(context, Color.parseColor(COLOR_URL), Color.parseColor(COLOR_URL_NIGHT)))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        tagView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
            setPadding(context.dpF(5f), context.dpF(3f), context.dpF(5f), context.dpF(3f))
            visibility = View.GONE
            isClickable = true
            setOnClickListener { onTagClick?.invoke() }
        }
        second.addView(urlView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        second.addView(tagView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(second, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun bind(favorite: Favorite) {
        titleView.text = favorite.title.ifBlank { favorite.url }

        // 原版：cUrl.length>150 先截断；olfact 的第二行就是「来源页（回落媒体地址）」。
        val url = (favorite.sourcePage?.takeIf { it.isNotBlank() } ?: favorite.url)
        urlView.text = if (url.length > MAX_URL_LENGTH) url.substring(0, MAX_URL_LENGTH) else url

        val tag = tagOf(favorite)
        if (tag == null) {
            tagView.visibility = View.GONE
        } else {
            tagView.visibility = View.VISIBLE
            tagView.text = tag.text
            tagView.setTextColor(tag.textColor)
            tagView.background = roundedBg(tag.backgroundColor)
        }
    }

    private fun roundedBg(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        cornerRadius = context.dpF(8f).toFloat()
    }

    private data class Tag(val text: String, val backgroundColor: Int, val textColor: Int)

    private fun tagOf(favorite: Favorite): Tag? =
        if (isMediaFavorite(favorite)) {
            // 原版「续播视频」：redColor #FFFF8A65 底 + color/white 字
            Tag("续播视频", Color.parseColor(COLOR_TAG_VIDEO_BG), Color.WHITE)
        } else {
            // 原版 videoUrl 为空时 item_video_card 是 GONE：不给标签。
            null
        }

    private companion object {
        /** 原版 `blackText` 0x7f06002c。 */
        const val COLOR_TITLE = "#FF222222"

        /** 原版 `text_color_primary` 0x7f06032b（`item_ad_url` 未设色，取主题默认）。 */
        const val COLOR_URL = "#FF212121"

        /** 原版 `redColor` 0x7f0602fc：续播视频标签底。 */
        const val COLOR_TAG_VIDEO_BG = "#FFFF8A65"

        /** 原版 `grey_black` 0x7f0600de：`ripple_white` 的涟漪色。 */
        const val COLOR_RIPPLE = "#FFDFDFDF"

        /** 夜间：标题/链接/卡片/波纹（与 values-night/uikit_colors.xml 一致）。 */
        const val COLOR_TITLE_NIGHT = "#FFEDEDED"
        const val COLOR_URL_NIGHT = "#FFA0A0A0"
        const val COLOR_CARD_NIGHT = "#FF1C1C1E"
        const val COLOR_RIPPLE_NIGHT = "#33FFFFFF"

        const val MAX_URL_LENGTH = 150

        /**
         * 原版 CardView(item_ad_bg, radius 8dp, elevation 0) + `ripple_white`：
         * 白色 8dp 圆角内容 + #DFDFDF 涟漪（mask 同圆角，等价 CardView 的圆角裁切）。
         */
        fun cardRipple(context: Context): RippleDrawable {
            val night = NightPalette.isNight(context)
            val content = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(if (night) Color.parseColor(COLOR_CARD_NIGHT) else Color.WHITE)
                cornerRadius = context.dpF(8f).toFloat()
            }
            val mask = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(Color.WHITE)
                cornerRadius = context.dpF(8f).toFloat()
            }
            return RippleDrawable(
                ColorStateList.valueOf(
                    Color.parseColor(if (night) COLOR_RIPPLE_NIGHT else COLOR_RIPPLE)
                ),
                content,
                mask
            )
        }

        /**
         * `FavoriteStore` 的写入入口是播放页，有 URL 就是可尝试续播的媒体直链。
         * 嗅探类型未知（mediaType/mimeType 为空或 OTHER）的流媒体不能因此丢掉播放入口。
         */
        fun isMediaFavorite(favorite: Favorite): Boolean = favorite.url.isNotBlank()
    }
}
