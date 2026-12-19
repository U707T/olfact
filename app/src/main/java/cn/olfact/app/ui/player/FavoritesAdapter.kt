package cn.olfact.app.ui.player

import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import cn.olfact.app.data.FavoriteStore.Favorite
import cn.olfact.core.uikit.dpF

/**
 * 收藏列表：单列白卡，复刻原版 6.82 `ui/setting/CollectionListAdapter`。
 *
 * 反编译事实（classes2.dex `CollectionListActivity.initData`）：列表用
 * `GridLayoutManager(context, 1)`（单列满宽，等价 LinearLayoutManager），条目是
 * `item_history`（无封面）/`item_history_pic`（有封面）两种 viewType。olfact 没有封面字段，
 * 只有一种形态（缩略图 GONE），所以不需要 viewType。
 *
 * 条目外边距在 adapter 里给（原版 `item_ad_bg`：`marginTop 6dp / marginStart·End 5dp`，8dp 圆角卡）。
 * 行内结构与尺寸、点击/长按语义见 [FavoriteRowView]。
 */
class FavoritesAdapter(
    private val onOpen: (Favorite) -> Unit,
    private val onPlay: (Favorite) -> Unit,
    private val onLongPress: (Favorite) -> Unit
) : RecyclerView.Adapter<FavoritesAdapter.VH>() {

    private val items = mutableListOf<Favorite>()

    fun submit(newItems: List<Favorite>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val ctx = parent.context
        val row = FavoriteRowView(ctx)
        row.layoutParams = RecyclerView.LayoutParams(
            RecyclerView.LayoutParams.MATCH_PARENT,
            RecyclerView.LayoutParams.WRAP_CONTENT
        ).apply {
            // 原版 `item_ad_bg`：上 6dp、左右 5dp（相邻卡之间视觉间距即 6dp，无下边距）。
            topMargin = ctx.dpF(6f)
            marginStart = ctx.dpF(5f)
            marginEnd = ctx.dpF(5f)
        }
        return VH(row)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.row.bind(item)
        // 原版：`item_video_card`（续播标签）单独点击 → onVideoPlay；整行点击 → onClick；
        // 整行长按 → onLongClick（弹「请选择操作」）。
        holder.row.onTagClick = { onPlay(item) }
        holder.row.setOnClickListener { onOpen(item) }
        holder.row.setOnLongClickListener {
            onLongPress(item)
            true
        }
    }

    class VH(val row: FavoriteRowView) : RecyclerView.ViewHolder(row)
}
