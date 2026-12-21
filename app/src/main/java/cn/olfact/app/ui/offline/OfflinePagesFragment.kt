package cn.olfact.app.ui.offline

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import cn.olfact.app.R
import cn.olfact.app.data.OfflinePage
import cn.olfact.app.data.OfflinePageStore
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.core.adblock.UrlTools
import cn.olfact.core.uikit.SheetPageView
import cn.olfact.core.uikit.dpF
import cn.olfact.core.uikit.accentTextColor

/**
 * 离线页面（原版二级菜单第 5 格「离线页面」，审计 P1-5）。
 *
 * 一级面板页，外壳复用 [SheetPageView]（与历史/书签/工具同一种面板）。
 * 每行显示标题、host、保存时间与 HTML 大小；点按用 [OfflinePageActivity] 打开快照，
 * 长按可分享原网址或删除（删除有确认框）。页头与空态都提供「保存当前网页」入口。
 *
 * 数据在 [OfflinePageStore]：`filesDir/offline/<id>.html` + `index.json`，上限 100 条。
 * 页脚必须写清「只存 HTML 快照、不打包图片」——这是本实现的能力边界，不能装作完整离线。
 */
class OfflinePagesFragment : Fragment() {

    private var page: SheetPageView? = null
    private var listHost: LinearLayout? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val sheet = SheetPageView(ctx).apply {
            header.title = "离线页面"
            header.addTextAction("保存") { saveCurrentPage() }
            onBack = { Nav.pop() }
        }
        page = sheet
        sheet.body.setPadding(0, ctx.dpF(8f), 0, ctx.dpF(8f))

        val scroll = ScrollView(ctx).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            clipToPadding = false
        }
        val host = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(
            host,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        sheet.body.addView(
            scroll,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        listHost = host
        return sheet
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        render()
    }

    override fun onResume() {
        super.onResume()
        // 从 OfflinePageActivity 返回（可能刚删除了一页）：重读索引。
        render()
    }

    // ------------------------------------------------------------------ 渲染

    private fun render() {
        val host = listHost ?: return
        val ctx = requireContext()
        host.removeAllViews()
        val items = OfflinePageStore.all(ctx)
        if (items.isEmpty()) {
            host.addView(emptyState(ctx))
            return
        }
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = ctx.dpF(10f).toFloat()
                setColor(ContextCompat.getColor(ctx, R.color.settings_card_bg))
            }
            clipToOutline = true
        }
        items.forEachIndexed { index, item ->
            if (index > 0) card.addView(divider(ctx))
            card.addView(
                row(ctx, item),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        host.addView(card, cardLayoutParams(ctx, topDp = 15))
        host.addView(footer(ctx, items.size), cardLayoutParams(ctx, topDp = 16))
    }

    private fun cardLayoutParams(ctx: Context, topDp: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = ctx.dpF(topDp.toFloat())
            marginStart = ctx.dpF(15f)
            marginEnd = ctx.dpF(15f)
        }

    /** 一行：标题 + 「host · 保存时间 · 大小」；点按打开快照，长按更多操作。 */
    private fun row(ctx: Context, item: OfflinePage): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.dpF(62f)
            setPadding(ctx.dpF(15f), ctx.dpF(8f), ctx.dpF(15f), ctx.dpF(8f))
            background = ContextCompat.getDrawable(ctx, cn.olfact.core.R.drawable.uikit_ripple_row)
            isFocusable = true
            isClickable = true
            contentDescription = item.title
        }
        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(ctx).apply {
            text = item.title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_primary))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        val host = UrlTools.hostOf(item.url).ifBlank { item.url }
        texts.addView(TextView(ctx).apply {
            text = "$host · ${OfflinePageStore.formatSavedAt(item.savedAt)} · " +
                OfflinePageStore.formatSize(item.size)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_hint))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, ctx.dpF(3f), 0, 0)
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        row.addView(
            texts,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        row.setOnClickListener { open(item) }
        row.setOnLongClickListener {
            showActions(item)
            true
        }
        return row
    }

    private fun divider(ctx: Context): View = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            (resources.displayMetrics.density * 0.5f).toInt().coerceAtLeast(1)
        ).apply { marginStart = ctx.dpF(15f) }
        setBackgroundColor(ContextCompat.getColor(ctx, R.color.settings_divider))
    }

    private fun emptyState(ctx: Context): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(ctx.dpF(32f), ctx.dpF(56f), ctx.dpF(32f), ctx.dpF(24f))
        addView(TextView(ctx).apply {
            text = "还没有保存的页面"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_primary))
            gravity = Gravity.CENTER
        })
        addView(TextView(ctx).apply {
            text = "在网页里点「保存当前网页」，就会把这一页的 HTML 快照存到这里。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_hint))
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.5f)
            setPadding(0, ctx.dpF(10f), 0, 0)
        })
        addView(saveButton(ctx), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            ctx.dpF(40f)
        ).apply { topMargin = ctx.dpF(22f) })
        addView(TextView(ctx).apply {
            text = "只保存 HTML 快照，不打包图片 / CSS / 字体；页面中的远程资源仍按原地址加载。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_hint))
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.5f)
            setPadding(ctx.dpF(8f), ctx.dpF(18f), ctx.dpF(8f), 0)
        })
    }

    private fun saveButton(ctx: Context): TextView = TextView(ctx).apply {
        text = "保存当前网页"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(ctx.accentTextColor())
        gravity = Gravity.CENTER
        includeFontPadding = false
        setPadding(ctx.dpF(20f), 0, ctx.dpF(20f), 0)
        background = ContextCompat.getDrawable(ctx, cn.olfact.core.R.drawable.uikit_bg_sheet_button)
        isClickable = true
        isFocusable = true
        setOnClickListener { saveCurrentPage() }
    }

    private fun footer(ctx: Context, count: Int): TextView = TextView(ctx).apply {
        text = "共 $count 页 · 只保存 HTML 快照，不打包图片 / CSS；" +
            "最多 ${OfflinePageStore.MAX} 页，超出自动删除最旧的。"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(ContextCompat.getColor(ctx, R.color.settings_text_hint))
        gravity = Gravity.CENTER
        setLineSpacing(0f, 1.5f)
        setPadding(ctx.dpF(8f), 0, ctx.dpF(8f), ctx.dpF(16f))
    }

    // ------------------------------------------------------------------ 动作

    private fun saveCurrentPage() {
        OfflinePageSaver.saveCurrentPage { render() }
    }

    private fun open(item: OfflinePage) {
        runCatching {
            startActivity(OfflinePageActivity.newIntent(requireContext(), item.id))
        }.onFailure { Nav.toast("无法打开离线页面：${it.message ?: "未知错误"}") }
    }

    private fun showActions(item: OfflinePage) {
        val ctx = requireContext()
        Dialogs.choose(ctx, item.title, listOf("打开", "分享网址", "删除"), 0) { index ->
            when (index) {
                0 -> open(item)
                1 -> share(item)
                else -> confirmDelete(item)
            }
        }
    }

    private fun share(item: OfflinePage) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, item.title)
            putExtra(Intent.EXTRA_TEXT, "${item.title}\n${item.url}")
        }
        runCatching {
            startActivity(Intent.createChooser(intent, "分享离线页面"))
        }.onFailure { Nav.toast("没有可用的分享应用") }
    }

    private fun confirmDelete(item: OfflinePage) {
        Dialogs.confirm(
            requireContext(),
            "删除离线页面",
            "删除「${item.title}」？保存的 HTML 快照会被删除，无法恢复。",
            danger = true,
            positiveLabel = "删除"
        ) {
            if (OfflinePageStore.delete(requireContext(), item.id)) {
                render()
                Nav.toast("已删除")
            } else {
                Nav.toast("删除失败")
            }
        }
    }

    override fun onDestroyView() {
        page = null
        listHost = null
        super.onDestroyView()
    }
}
