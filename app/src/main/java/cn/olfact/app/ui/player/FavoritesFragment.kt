package cn.olfact.app.ui.player

import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import cn.olfact.app.R
import cn.olfact.app.data.FavoriteStore
import cn.olfact.app.data.FavoriteStore.Favorite
import cn.olfact.app.databinding.FragmentEntryListBinding
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import com.google.android.material.snackbar.Snackbar

/** 收藏（媒体）：播放页收藏的内容在这里。 */
class FavoritesFragment : Fragment(R.layout.fragment_entry_list) {

    private var binding: FragmentEntryListBinding? = null
    private var adapter: FavoritesAdapter? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = FragmentEntryListBinding.bind(view)
        binding = b
        b.header.title = "收藏"
        b.header.onBack = { Nav.pop() }

        val a = FavoritesAdapter(
            onOpen = {
                // 收藏整体作为播放列表：从收藏进播放页也能「上一个/下一个」连播（P0-4）。
                val queue = cn.olfact.player.PlaybackQueue.of(
                    FavoriteStore.items.map { favorite ->
                        cn.olfact.player.PlaybackQueueItem(
                            url = favorite.url,
                            title = favorite.title,
                            kindWire = wireNameOf(favorite.mediaType),
                            mimeType = favorite.mimeType,
                            pageUrl = favorite.sourcePage,
                        )
                    },
                    currentUrl = it.url,
                )
                Nav.push(
                    PlayerFragment.newInstance(
                        url = it.url,
                        title = it.title,
                        pageUrl = it.sourcePage,
                        mediaType = it.mediaType,
                        mimeType = it.mimeType,
                        queue = queue,
                    )
                )
            },
            onDelete = { confirmDelete(it) }
        )
        adapter = a
        b.list.layoutManager = LinearLayoutManager(requireContext())
        b.list.adapter = a
        b.list.addItemDecoration(cn.olfact.core.uikit.InsetDivider(requireContext()))
        render()
    }

    private fun confirmDelete(favorite: Favorite) {
        val ctx = requireContext()
        Dialogs.confirm(ctx, "取消收藏", favorite.title, danger = true, positiveLabel = "取消收藏") {
            FavoriteStore.remove(ctx, favorite.id)
            render()
            Snackbar.make(requireView(), "已取消收藏", Snackbar.LENGTH_LONG)
                .setAction("撤销") {
                    FavoriteStore.restore(ctx, favorite)
                    render()
                }
                .show()
        }
    }

    private fun render() {
        val b = binding ?: return
        val a = adapter ?: return
        val items = FavoriteStore.items.toList()
        b.empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        if (items.isEmpty()) {
            b.empty.setIcon(R.drawable.ic_star)
            b.empty.text = "还没有收藏的媒体"
            b.empty.setAction("去嗅探") {
                (activity as? cn.olfact.app.MainActivity)?.let {
                    cn.olfact.app.ui.player.SnifferSheet.show(it)
                }
            }
            a.submit(emptyList())
            return
        }
        a.submit(items)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onDestroyView() {
        binding?.list?.adapter = null
        binding = null
        adapter = null
        super.onDestroyView()
    }

    /** 收藏里存的是 MediaType 名（HLS/MP4…），转成 player 模块的 wire 值。 */
    private fun wireNameOf(mediaType: String?): String = when (
        runCatching { cn.olfact.core.api.MediaType.valueOf(mediaType.orEmpty()) }.getOrNull()
    ) {
        cn.olfact.core.api.MediaType.HLS -> cn.olfact.player.MediaKind.HLS.wireName
        cn.olfact.core.api.MediaType.DASH -> cn.olfact.player.MediaKind.DASH.wireName
        cn.olfact.core.api.MediaType.MP4,
        cn.olfact.core.api.MediaType.AUDIO -> cn.olfact.player.MediaKind.PROGRESSIVE.wireName
        else -> cn.olfact.player.MediaKind.UNKNOWN.wireName
    }
}
