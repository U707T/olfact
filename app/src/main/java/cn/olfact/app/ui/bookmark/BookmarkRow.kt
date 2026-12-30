package cn.olfact.app.ui.bookmark

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import cn.olfact.app.R
import cn.olfact.app.data.Bookmark
import cn.olfact.core.uikit.NightPalette
import kotlin.math.roundToInt

/**
 * 书签 / 文件夹条目：逐项复刻原版 6.82 `item_bookmark`（平铺行，不是卡片）。
 *
 * 结构（值均来自原版布局，见 docs/audit/2026-12-19-primary-pages/bookmark-favorite.md §1.3）：
 * ```
 * 行（白底 + ripple，选中 #DFDFDF）
 * ├ 32dp 正圆图标容器（#F5F5F5，左 15 / 右 10 / 上下 10）
 * ├ 文字列（图标右侧，右留 15，上下 10）
 * │  ├ 标题 16.5sp #333333 单行
 * │  └ 网址 12sp #A4A4A4 单行（文件夹行显示「N个书签」）
 * └ 分隔线 0.8dp #EEEEEE（从图标右缘起、右留 15，贴行底）
 * ```
 *
 * 图标（E1 `BookmarkAdapter.onBindViewHolder`）：
 * - 文件夹 → `ic_bookmark_folder`（olfact 用 `R.drawable.ic_folder`）；
 * - 书签 → 原版取 `scheme://host/favicon.ico`，取不到回退 `ic_bookmark_url`。
 *   本项目没有图片加载库，统一用着色 `ic_bookmark` 作回退图标。
 *
 * 行高：图标 32+上下 10 = 52dp，文字列自然高约 58dp；不设固定高，只给 52dp 下限。
 */
class BookmarkRow @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : RelativeLayout(context, attrs) {

    private val iconBox = FrameLayout(context).apply {
        // 浅色沿用原版 #F5F5F5；夜间用主题卡片色，避免深色列表上出现亮白圆底。
        val bg = if (isNightMode(context)) ContextCompat.getColor(context, cn.olfact.core.R.color.uikit_sheet_search)
        else Color.parseColor("#FFF5F5F5")
        background = roundedBg(bg, 16f)
    }

    private val icon = ImageView(context).apply {
        setImageResource(R.drawable.mj_ic_bookmark)
        imageTintList = ColorStateList.valueOf(Color.parseColor("#FF9A9A9A"))
        scaleType = ImageView.ScaleType.FIT_CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private val titleView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
        setTextColor(ContextCompat.getColor(context, cn.olfact.core.R.color.uikit_sheet_title))
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }

    private val descView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(Color.parseColor("#FFA4A4A4"))
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }

    private val border = View(context).apply {
        setBackgroundColor(ContextCompat.getColor(context, cn.olfact.core.R.color.uikit_divider))
    }

    /** 未选中：白底 + 原版 ripple_white（内容白、按压 #DFDFDF）。夜间用深色卡片底。 */
    private val normalBg: Drawable = RippleDrawable(
        ColorStateList.valueOf(
            NightPalette.pick(context, Color.parseColor("#33DFDFDF"), Color.parseColor("#33FFFFFF"))
        ),
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(
                NightPalette.pick(
                    context,
                    Color.parseColor("#FFFFFFFF"),
                    ContextCompat.getColor(context, cn.olfact.core.R.color.uikit_card)
                )
            )
        },
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(Color.parseColor("#FFFFFFFF"))
        }
    )

    /** 多选选中：原版 ripple_disabled_grey 的实心内容色 #DFDFDF。夜间用深色选中底。 */
    private val selectedBg: Drawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(NightPalette.pick(context, Color.parseColor("#FFDFDFDF"), Color.parseColor("#FF2A2A2C")))
    }

    init {
        minimumHeight = context.dp(52)
        setBackground(normalBg)

        val iconBoxId = View.generateViewId()
        iconBox.id = iconBoxId
        iconBox.addView(
            icon,
            FrameLayout.LayoutParams(context.dp(20), context.dp(20)).apply {
                gravity = Gravity.CENTER
            }
        )
        addView(
            iconBox,
            LayoutParams(context.dp(32), context.dp(32)).apply {
                marginStart = context.dp(15)
                marginEnd = context.dp(10)
                topMargin = context.dp(10)
                bottomMargin = context.dp(10)
                addRule(CENTER_VERTICAL)
            }
        )

        val textColumn = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        textColumn.addView(
            titleView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        textColumn.addView(
            descView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        addView(
            textColumn,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                addRule(END_OF, iconBoxId)
                addRule(CENTER_VERTICAL)
                topMargin = context.dp(10)
                bottomMargin = context.dp(10)
                marginEnd = context.dp(15)
            }
        )

        addView(
            border,
            LayoutParams(
                LayoutParams.MATCH_PARENT,
                (0.8f * resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
            ).apply {
                addRule(ALIGN_PARENT_BOTTOM)
                // 分隔线起点 = 图标右边缘（15 + 32 + 10 = 57dp），右留 15dp。
                marginStart = context.dp(57)
                marginEnd = context.dp(15)
            }
        )
    }

    /** 书签行：标题 + 网址 + favicon 回退图标。 */
    fun bindEntry(bookmark: Bookmark, selected: Boolean) {
        icon.setImageResource(R.drawable.mj_ic_bookmark)
        icon.imageTintList = ColorStateList.valueOf(Color.parseColor("#FF9A9A9A"))
        titleView.text = bookmark.title.ifBlank { bookmark.url }
        descView.text = bookmark.url
        setSelectedState(selected)
    }

    /**
     * 文件夹行：`ic_bookmark_folder` + 「N个书签」（E1 `BookmarkAdapter` 的
     * `getChildSize() + "个书签"`）。
     */
    fun bindFolder(name: String, count: Int, selected: Boolean = false) {
        icon.setImageResource(R.drawable.ic_folder)
        icon.imageTintList = null
        titleView.text = name
        descView.text = "${count}个书签"
        setSelectedState(selected)
    }

    /** 兼容旧调用点。 */
    fun bind(bookmark: Bookmark, selected: Boolean) = bindEntry(bookmark, selected)

    fun setSelectedState(selected: Boolean) {
        background = if (selected) selectedBg else normalBg
    }

    private fun roundedBg(color: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * resources.displayMetrics.density
            setColor(color)
        }

    private fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}

private fun isNightMode(context: Context): Boolean = (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
