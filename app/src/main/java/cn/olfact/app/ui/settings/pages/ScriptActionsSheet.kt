package cn.olfact.app.ui.settings.pages

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.olfact.core.uikit.NightPalette
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 条目长按「请选择操作」，逐项复刻原版 6.82 的 `CustomRecyclerViewPopup`。
 *
 * 取证（`JSListActivity$2.onLongClick` + 布局）：
 * - 外壳 `pop_xiu_tan_result`：白底、**顶部 16dp 圆角**（`bg_round`），标题 20sp `#FF000000`、
 *   padding 15dp、单行尾部省略；下方列表背景 `shape_top_border`（白底 + 顶部 0.8dp `#FFEEEEEE` 细线），
 *   padding 10dp、marginBottom 10dp。
 * - 调用参数：`withTitle("请选择操作")`、`height(0.6f)`（= 屏幕高 60%）、`with(items, 2, listener)`（**2 列**）；
 *   XPopup `borderRadius(dpToPx(16))`，遮罩 0.45（与项目其它底部弹层一致）。
 * - chip `item_rect_radius`：40dp 高、四边 5dp 外边距、8dp 圆角、白卡 + `ripple_grey`
 *   （`#FFF5F5F5` 底 + `#FFDFDFDF` 波纹）、文字 `#FF222222` 居中单行、左右 3dp。
 *
 * 视觉等价说明：原版 chip 是「CardView 白底 + 内层灰色 ripple」两层；本实现的灰色圆角层铺满整张卡，
 * 与 CardView 的 8dp 圆角裁剪结果一致，故合并为一层，没有引入 `androidx.cardview`。
 */
class ScriptActionsSheet(context: Context) : Dialog(context) {

    /**
     * 一条操作：文案 + 是否可执行 + 动作。动作在弹层 `dismiss()` 之后执行（原版也是先关弹层再处理）。
     * [enabled] = false 的项按原版菜单项保留位置但置灰，点一下说明为什么不能做（不静默失效）。
     */
    class Item(val label: String, val enabled: Boolean = true, val onClick: () -> Unit)

    private val density = context.resources.displayMetrics.density

    private val titleView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        setTextColor(
            NightPalette.pick(
                context,
                Color.BLACK,
                ContextCompat.getColor(context, cn.olfact.core.R.color.uikit_sheet_title)
            )
        )
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        setPadding(px(15), px(15), px(15), px(15))
    }

    private val chips = ChipAdapter()

    private val list = RecyclerView(context).apply {
        layoutManager = GridLayoutManager(context, 2)
        setBackgroundColor(
            NightPalette.pick(
                context,
                Color.WHITE,
                ContextCompat.getColor(context, cn.olfact.core.R.color.uikit_sheet_surface)
            )
        )
        setPadding(px(10), px(10), px(10), px(10))
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        adapter = chips
    }

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = sheetBackground()
        }
        root.addView(
            titleView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        // shape_top_border：白底 + 顶部 0.8dp #FFEEEEEE 分隔线（这里画成一条 hairline）。
        root.addView(
            View(context).apply {
                setBackgroundColor(
                    ContextCompat.getColor(context, cn.olfact.core.R.color.uikit_divider)
                )
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                max(1, (density * 0.8f).roundToInt())
            )
        )
        root.addView(
            list,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply { bottomMargin = px(10) }
        )
        setContentView(
            root,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.45f)
        }
        setCanceledOnTouchOutside(true)
    }

    /** 打开弹层：标题固定「请选择操作」，高度 = 屏幕高 60%，底部对齐。 */
    fun showWith(title: String, items: List<Item>) {
        titleView.text = title
        chips.submit(items)
        show()
        val height = (context.resources.displayMetrics.heightPixels * 0.6f).roundToInt()
        window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, height)
        window?.setGravity(Gravity.BOTTOM)
    }

    private fun px(dp: Int): Int = (dp * density).toInt()

    private fun sheetBackground(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        // 只圆顶部两角（bg_round：topLeft/topRight 16dp）。
        cornerRadii = floatArrayOf(
            px(16).toFloat(), px(16).toFloat(),
            px(16).toFloat(), px(16).toFloat(),
            0f, 0f,
            0f, 0f
        )
        setColor(
            NightPalette.pick(
                context,
                Color.WHITE,
                ContextCompat.getColor(context, cn.olfact.core.R.color.uikit_sheet_surface)
            )
        )
    }

    private fun chipBackground(): RippleDrawable {
        val night = NightPalette.isNight(context)
        val base = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = px(8).toFloat()
            setColor(
                if (night) ContextCompat.getColor(context, cn.olfact.core.R.color.uikit_sheet_search)
                else Color.parseColor("#FFF5F5F5")
            )
        }
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = px(8).toFloat()
            setColor(Color.WHITE)
        }
        return RippleDrawable(
            ColorStateList.valueOf(
                if (night) Color.parseColor("#33FFFFFF") else Color.parseColor("#FFDFDFDF")
            ),
            base,
            mask
        )
    }

    private inner class ChipAdapter : RecyclerView.Adapter<ChipAdapter.Holder>() {

        private val items = mutableListOf<Item>()

        fun submit(list: List<Item>) {
            items.clear()
            items.addAll(list)
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val cell = RelativeLayout(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT
                )
            }
            val chip = TextView(parent.context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(
                    NightPalette.pick(
                        parent.context,
                        Color.parseColor("#FF222222"),
                        ContextCompat.getColor(parent.context, cn.olfact.core.R.color.uikit_sheet_title)
                    )
                )
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(px(3), 0, px(3), 0)
                background = chipBackground()
                isClickable = true
                isFocusable = true
            }
            cell.addView(
                chip,
                RelativeLayout.LayoutParams(
                    RelativeLayout.LayoutParams.MATCH_PARENT,
                    px(40)
                ).apply { setMargins(px(5), px(5), px(5), px(5)) }
            )
            return Holder(cell, chip)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            holder.chip.text = item.label
            holder.chip.contentDescription = item.label
            val enabledColor = NightPalette.pick(
                holder.chip.context,
                Color.parseColor("#FF222222"),
                ContextCompat.getColor(holder.chip.context, cn.olfact.core.R.color.uikit_sheet_title)
            )
            val disabledColor = NightPalette.pick(
                holder.chip.context,
                Color.parseColor("#FF999999"),
                ContextCompat.getColor(holder.chip.context, cn.olfact.core.R.color.uikit_text_hint)
            )
            holder.chip.setTextColor(if (item.enabled) enabledColor else disabledColor)
            holder.chip.alpha = if (item.enabled) 1f else 0.55f
            holder.chip.setOnClickListener {
                dismiss()
                item.onClick()
            }
        }

        inner class Holder(
            val cell: RelativeLayout,
            val chip: TextView
        ) : RecyclerView.ViewHolder(cell)
    }
}
