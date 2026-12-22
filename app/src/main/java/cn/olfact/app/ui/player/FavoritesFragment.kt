package cn.olfact.app.ui.player

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.olfact.app.data.FavoriteStore
import cn.olfact.app.data.FavoriteStore.Favorite
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.HomeFragment
import cn.olfact.app.ui.browser.BrowserFragment
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.core.uikit.SheetPageView
import cn.olfact.core.uikit.dpF

/**
 * 我的收藏：复刻原版 6.82 `ui/setting/CollectionListActivity`（`activit_collection`）面板页。
 *
 * 逐条按反编译代码落地（classes2.dex）：
 * - 页头（44dp）：标题 `initView2` 里 `ad_list_title_text.setText("我的收藏")`；
 *   右上 `ad_list_add` 是 66×28dp Button，文案「清空」→ `addBtnListener`
 *   （`lambda$new$8`：PromptDialog「温馨提示」/「确认要清空吗？」/「确认」→
 *   `CollectionListActivity$3` 清空全部收藏并重置分组，**没有成功 toast**）。
 *   布局里的 `menu_icon`（all_home）在代码中**从未引用** → 原版没有排序/多选/其它菜单入口。
 * - 搜索条：36dp / 8dp 圆角 / 四周 5dp / 底色 `gray_rice #FFF5F5F5` / hint「搜索标题、链接」；
 *   TextWatcher（`CollectionListActivity$1`）过滤「标题 contains」或「cUrl contains」。
 * - 分组行：`group_recycler_view` 44dp，「全部 / 网页浏览 / 各分组」。
 *   **本轮不实现**：olfact 的 `FavoriteStore` 没有 `group` 字段，而本轮约束禁止改数据层，
 *   伪造分组等于自造数据；缺失项已记入 docs 第二轮。
 * - 条目：见 [FavoriteRowView]；列表单列（原版 GridLayoutManager(context,1)），
 *   RecyclerView 本身没有背景（白面板透出），也没有空态视图（原版无空态）。
 * - 点击：`CollectionListActivity$2.onClick` —— `二级列表` 类型进影片列表页
 *   （FilmListActivity + params），**其它类型 `WebUtil.goWeb(cUrl)` 后 `finish()`**，
 *   即「打开来源页并关掉面板」；续播标签单独点击 → `onVideoPlay` → 拉起视频。
 * - 长按：`onLongClick` → XPopup `asCenterList`「请选择操作」，顺序
 *   快速搜标题 / 重命名标题 / 重命名分组 / 分享链接 / 复制标题 / 删除该收藏；
 *   能落的 4 项见 [showItemMenu]，不支持项见 docs。
 * - 多选：原版收藏页**没有多选**（多选是书签页 `BookmarkActivity` 的 `select_bg` 底栏），
 *   所以本页保持「长按菜单删除」。
 */
class FavoritesFragment : Fragment() {

    private var page: SheetPageView? = null
    private var list: RecyclerView? = null
    private var adapter: FavoritesAdapter? = null
    private var query = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString(KEY_QUERY)?.let { query = it }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val sheet = SheetPageView(ctx)
        page = sheet
        sheet.header.title = "我的收藏"
        sheet.header.addTextAction("清空") { confirmClearAll() }

        // 原版收藏页搜索条：36dp / 8dp 圆角 / 四周 5dp / 底色 gray_rice #F5F5F5
        // （外壳默认 #F2F2F2 是历史页的 gray_rice_deep，本页要覆盖）。
        val search = sheet.searchBelow("搜索标题、链接", heightDp = 36, radiusDp = 8)
        (search.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            lp.marginStart = ctx.dpF(5f)
            lp.marginEnd = ctx.dpF(5f)
            lp.topMargin = ctx.dpF(5f)
            lp.bottomMargin = ctx.dpF(5f)
            search.layoutParams = lp
        }
        search.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = ctx.dpF(8f).toFloat()
            // 夜间换深色搜索底（COLOR_SEARCH_BG 是原版浅色取样）。
            setColor(
                if (isNightMode(ctx)) ContextCompat.getColor(ctx, cn.olfact.core.R.color.uikit_sheet_search)
                else Color.parseColor(COLOR_SEARCH_BG)
            )
        }
        search.onQueryChanged = { text ->
            query = text
            render()
        }
        if (query.isNotEmpty()) {
            search.input.setText(query)
            search.input.setSelection(search.input.text.length)
        }

        val rv = RecyclerView(ctx).apply {
            // 原版 `GridLayoutManager(context, 1)`：单列满宽。
            layoutManager = LinearLayoutManager(ctx)
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            itemAnimator = null
            // 原版 `ad_list_recycler_view` 没有 background：白色面板直接透出。
            setBackgroundColor(Color.TRANSPARENT)
        }
        sheet.body.addView(
            rv,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        list = rv

        val a = FavoritesAdapter(
            onOpen = { favorite -> openFavorite(favorite) },
            onPlay = { favorite -> playFavorite(favorite) },
            onLongPress = { favorite -> showItemMenu(favorite) }
        )
        adapter = a
        rv.adapter = a

        sheet.onBack = { Nav.pop() }
        return sheet
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    isEnabled = false
                    Nav.pop()
                }
            }
        )
        render()
    }

    // ------------------------------------------------------------------ 点击 / 续播

    /**
     * 整行点击：原版 `onClick` 对非「二级列表」收藏执行 `WebUtil.goWeb(cUrl)` 后 `finish()`。
     * `WebUtil.goWeb` 的实现（classes2.dex）是「关掉夹在中间的 Activity（非 WebViewActivity）+
     * `EventBus.post(OnUrlChangeEvent(url))`」——即**让当前浏览页跳转到来源页并收起收藏面板**，
     * 不是新开标签（续播交给标签卡的 onVideoPlay）。
     *
     * olfact 的 `sourcePage` 就是收藏时的来源页；早期收藏可能没记来源页，此时回退为直接播放，
     * 否则点击无反应（原版 cUrl 一定存在，不存在这个分支）。
     */
    private fun openFavorite(favorite: Favorite) {
        val source = favorite.sourcePage
        if (source.isNullOrBlank()) {
            playFavorite(favorite)
            return
        }
        // 原版先关掉中间的非浏览器页面，再让已有浏览页跳转；没有浏览页时才新推一个。
        val fm = parentFragmentManager
        while (fm.backStackEntryCount > 0) {
            val current = Nav.current()
            if (current is BrowserFragment) {
                current.navigate(source)
                return
            }
            if (current is HomeFragment || !fm.popBackStackImmediate()) break
        }
        val current = Nav.current()
        if (current is BrowserFragment) {
            current.navigate(source)
        } else {
            Nav.openBrowser(source, reuseCurrent = true)
        }
    }

    /**
     * 续播标签点击：原版 `onVideoPlay` → `WebUtil.goWebFromHistoryVideo(cUrl, mTitle, videoUrl)`，
     * 在播放页用收藏的 videoUrl 起播。olfact 对应「把整份收藏作为播放列表推进播放页」。
     */
    private fun playFavorite(favorite: Favorite) {
        val queue = cn.olfact.player.PlaybackQueue.of(
            FavoriteStore.items.map { item ->
                cn.olfact.player.PlaybackQueueItem(
                    url = item.url,
                    title = item.title,
                    kindWire = wireNameOf(item.mediaType),
                    mimeType = item.mimeType,
                    pageUrl = item.sourcePage,
                    referer = item.sourcePage,
                )
            },
            currentUrl = favorite.url,
        )
        Nav.push(
            PlayerFragment.newInstance(
                url = favorite.url,
                title = favorite.title,
                pageUrl = favorite.sourcePage,
                mediaType = favorite.mediaType,
                mimeType = favorite.mimeType,
                queue = queue,
            )
        )
    }

    // ------------------------------------------------------------------ 长按菜单

    /**
     * 原版 `CollectionListActivity$2.onLongClick` → `asCenterList("请选择操作", …)`，
     * 选项顺序（反编译数组）：快速搜标题 / 重命名标题 / 重命名分组 / 分享链接 / 复制标题 / 删除该收藏。
     *
     * 本轮落地：重命名标题（`setMTitle`+`save`）、分享链接（原版实际是
     * `ClipboardUtil.copyToClipboardForce(cUrl)`，即复制链接）、复制标题（`copyToClipboard`）、
     * 删除该收藏（`delete()` 后 Toast「已删除」，**无确认框、无撤销**）。
     * 未落地：重命名分组（需要 `FavoriteStore.group` 字段）、快速搜标题
     * （原版拼 `hiker://search?...&s=<标题>` 走进阶规则搜索路由，olfact 没有该路由）。
     */
    private fun showItemMenu(favorite: Favorite) {
        Dialogs.choose(
            requireContext(),
            "请选择操作",
            listOf("重命名标题", "分享链接", "复制标题", "删除该收藏"),
            -1
        ) { index ->
            when (index) {
                0 -> renameTitle(favorite)
                1 -> copyText(favorite.url, "已复制链接")
                2 -> copyText(favorite.title, "已复制标题")
                else -> deleteOne(favorite)
            }
        }
    }

    /**
     * 「重命名标题」：原版 `lambda$onLongClick$0` 用 `asInputConfirm`（标题「重命名标题」、
     * 回填当前标题、校验提示「请输入标题，不能为空」，空值 Toast「不能为空」）→
     * `setMTitle(text)` + `save()` + 刷新列表（无成功 toast）。
     *
     * `FavoriteStore` 没有 update 接口，且本轮禁止改数据层：用「删掉再按原 id/收藏时间放回」
     * （`restore` 保留 id 与 at，排序不变）等价实现改标题。
     */
    private fun renameTitle(favorite: Favorite) {
        Dialogs.inputValidated(
            requireContext(),
            "重命名标题",
            initial = favorite.title,
            hint = "请输入标题，不能为空",
            validate = { if (it.isBlank()) "不能为空" else null }
        ) { text ->
            val ctx = requireContext()
            // 走单次 updateTitle：remove + restore 之间有窗口，进程被杀会丢这条收藏，
            // 期间播放页 saveOrEnrich 还会把旧标题补回去（审计 2026-12-22 P3）。
            if (!FavoriteStore.updateTitle(ctx, favorite.id, text)) {
                Nav.toast("标题不能为空，或者这条收藏已经不存在")
            }
            render()
        }
    }

    /** 「删除该收藏」：原版直接 `delete()` + Toast「已删除」（没有确认框，也没有撤销）。 */
    private fun deleteOne(favorite: Favorite) {
        FavoriteStore.remove(requireContext(), favorite.id)
        render()
        // 与书签/历史一致：删除后可撤销（本来就有 restore，只是没接出来）。
        com.google.android.material.snackbar.Snackbar
            .make(requireView(), "已删除", com.google.android.material.snackbar.Snackbar.LENGTH_LONG)
            .setAction("撤销") {
                FavoriteStore.restore(requireContext(), favorite)
                render()
                Nav.toast("已恢复")
            }
            .show()
    }

    private fun copyText(text: String, hint: String) {
        val manager =
            requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        manager?.setPrimaryClip(ClipData.newPlainText("favorites", text))
        Nav.toast(hint)
    }

    // ------------------------------------------------------------------ 页头「清空」

    /**
     * 原版 `lambda$new$8`：PromptDialog 标题「温馨提示」、正文「确认要清空吗？」、
     * 确认按钮「确认」→ `CollectionListActivity$3`：`LitePal.deleteAll` + 清空三个列表 +
     * 分组重置为「全部 / 网页浏览」并选中第一个；**没有成功 toast**。
     */
    private fun confirmClearAll() {
        Dialogs.confirm(
            requireContext(),
            "温馨提示",
            "确认要清空吗？",
            positiveLabel = "确认"
    ) {
        val ctx = requireContext()
        val removed = FavoriteStore.items.toList()
        FavoriteStore.items.forEach { FavoriteStore.remove(ctx, it.id) }
        render()
        if (removed.isEmpty()) return@confirm
        com.google.android.material.snackbar.Snackbar
            .make(
                requireView(),
                "已清空 ${removed.size} 条收藏",
                com.google.android.material.snackbar.Snackbar.LENGTH_LONG
            )
            .setAction("撤销") {
                removed.sortedBy { it.at }.forEach { FavoriteStore.restore(ctx, it) }
                render()
                Nav.toast("已恢复 ${removed.size} 条")
            }
            .show()
    }
    }

    // ------------------------------------------------------------------ 渲染

    /** 原版 `updateGroupRules` 的搜索过滤：`MTitle contains` 或 `cUrl contains`。 */
    private fun visibleItems(): List<Favorite> {
        val all = FavoriteStore.items
        if (query.isBlank()) return all
        return all.filter {
            it.title.contains(query, ignoreCase = true) ||
                it.url.contains(query, ignoreCase = true) ||
                it.sourcePage?.contains(query, ignoreCase = true) == true
        }
    }

    /** 原版无空态视图：列表为空时就是白面板 + 空白列表，不加空态图标/文案。 */
    private fun render() {
        adapter?.submit(visibleItems())
    }

    override fun onResume() {
        super.onResume()
        // 从播放页/浏览器返回后收藏可能已变化（播放页可补全标题 / 新增收藏）。
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_QUERY, query)
    }

    override fun onDestroyView() {
        list?.adapter = null
        list = null
        adapter = null
        page = null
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

    private companion object {
        const val KEY_QUERY = "favorites_query"

        /** 原版 `color/gray_rice` 0x7f0600d2。 */
        const val COLOR_SEARCH_BG = "#FFF5F5F5"
    }
}

private fun isNightMode(context: Context): Boolean = (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
