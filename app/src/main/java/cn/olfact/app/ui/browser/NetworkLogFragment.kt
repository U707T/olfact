package cn.olfact.app.ui.browser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.app.nav.Nav
import cn.olfact.app.ui.common.Dialogs
import cn.olfact.core.uikit.EmptyView
import cn.olfact.core.uikit.SheetPageView
import cn.olfact.core.uikit.dpF
import cn.olfact.web.browser.NetworkLogEntry
import cn.olfact.web.browser.WebRequestLog

/**
 * 网络日志：复刻原版 6.82 主菜单第 8 格（`menuUrls`）的面板页形态。
 *
 * 结构：90dp 遮罩（点击返回）→ 白面板 → 44dp 页头（标题 20sp + 右侧 66×28「清空」）
 * → 36dp 搜索条（8dp 圆角）→ #EEF2F5 列表容器 + 白卡条目 + [EmptyView] 空态。
 *
 * 数据层零改动：仍读 [WebRequestLog]（`BrowserClient.shouldInterceptRequest` 采样最近
 * 300 条）。旧的全屏 [NetworkLogActivity] 保留给其它入口，本类与它共用同一份快照。
 */
class NetworkLogFragment : Fragment() {

    private var page: SheetPageView? = null
    private var empty: EmptyView? = null
    private var adapter: NetworkLogListAdapter? = null
    private var query = ""

    private val renderHandler = Handler(Looper.getMainLooper())
    private val renderRunnable = Runnable { render() }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val sheet = SheetPageView(ctx)
        page = sheet
        sheet.header.title = "网络日志"
        sheet.header.addTextAction("清空") { confirmClear() }
        sheet.onBack = { Nav.pop() }

        val search = sheet.searchBelow("搜索日志", 36, 8)
        search.onQueryChanged = { text ->
            query = text
            // 搜索框逐字回调：200ms 合并一次重绘（与运行日志页同一套做法）。
            renderHandler.removeCallbacks(renderRunnable)
            renderHandler.postDelayed(renderRunnable, 200)
        }

        val content = FrameLayout(ctx)
        val rv = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
            itemAnimator = null
            // 原版列表容器底色 card_bg #EEF2F5，白卡浮在上面。
            setBackgroundColor(
                ContextCompat.getColor(ctx, cn.olfact.core.R.color.uikit_sheet_list_bg)
            )
            setPadding(0, 0, 0, ctx.dpF(24f))
        }
        val ev = EmptyView(ctx)
        content.addView(
            rv,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        content.addView(
            ev,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        sheet.body.addView(
            content,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        empty = ev

        val a = NetworkLogListAdapter(
            onCopyUrl = { copyUrl(it) },
            onCopyDetail = { copyDetail(it) }
        )
        adapter = a
        rv.adapter = a
        return sheet
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        render()
    }

    override fun onResume() {
        super.onResume()
        // 从设置页打开「网页日志」后回来 / 浏览器又发了新请求：重新取快照。
        render()
    }

    // ------------------------------------------------------------------ 渲染

    private fun render() {
        val a = adapter ?: return
        val ev = empty ?: return
        val enabled = AppSettings.get(K.WEB_LOG)
        // 倒序：排查时最关心「刚刚发生了什么」（沿用旧 NetworkLogActivity 的顺序）。
        val all = WebRequestLog.snapshot().asReversed()

        if (!enabled) {
            a.submit(emptyList())
            showEmpty(
                ev,
                "「网页日志」未开启。开启后只在本机环形缓冲记录最近 300 条请求，不写文件。",
                "立即开启"
            ) {
                // 原版点「网络日志」即可看到记录；这里直接开启并重绘，不再把用户引到
                // 一个实际不存在的「更多设置 → 网页日志」路径（审计 P1-4）。
                AppSettings.set(K.WEB_LOG, true)
                Nav.toast("网页日志已开启")
                render()
            }
            return
        }

        val items = if (query.isBlank()) all else all.filter { matches(it, query) }
        if (items.isEmpty()) {
            a.submit(emptyList())
            if (query.isBlank()) {
                showEmpty(ev, "还没有请求记录：刷新一个网页后再回来看", "刷新") { render() }
            } else {
                showEmpty(ev, "没有匹配「$query」的请求", "清除搜索") {
                    query = ""
                    page?.search?.input?.setText("")
                    render()
                }
            }
            return
        }

        ev.visibility = View.GONE
        a.submit(items)
    }

    private fun showEmpty(ev: EmptyView, text: String, action: String, onClick: () -> Unit) {
        ev.visibility = View.VISIBLE
        ev.setIcon(R.drawable.ic_list)
        ev.text = text
        ev.setAction(action) { onClick() }
    }

    /** 原版 `pop_logs` 的搜索是 URL 过滤；这里扩到方法/类型/状态，排查更顺手。 */
    private fun matches(entry: NetworkLogEntry, q: String): Boolean {
        fun hit(value: String?) = value?.contains(q, ignoreCase = true) == true
        return hit(entry.url) || hit(entry.host) || hit(entry.path) ||
            hit(entry.method) || hit(entry.kind.label) || hit(entry.statusLabel)
    }

    // ------------------------------------------------------------------ 动作

    private fun confirmClear() {
        val count = WebRequestLog.size()
        if (count == 0) {
            Nav.toast("还没有请求记录")
            return
        }
        Dialogs.confirm(
            requireContext(),
            "清空日志",
            "是否清空日志？共 $count 条，不可恢复",
            danger = true,
            positiveLabel = "清空"
        ) {
            WebRequestLog.clear()
            render()
            Nav.toast("已清空网络日志")
        }
    }

    private fun copyUrl(entry: NetworkLogEntry) {
        val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("url", entry.url))
        Nav.toast("已复制请求地址")
    }

    /** 长按复制完整一行（含状态/拦截处理耗时），排查时直接贴给日志或 issue。 */
    private fun copyDetail(entry: NetworkLogEntry) {
        val text = buildString {
            append(entry.method).append(' ').append(entry.url).append('\n')
            append("类型：").append(entry.kind.label)
            append(" · 状态：").append(entry.statusLabel.ifBlank { "未知" })
            append(" · 拦截处理：").append(entry.elapsedMs).append("ms")
            if (entry.blocked) append(" · 已被广告拦截")
        }
        val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("network_entry", text))
        Nav.toast("已复制这条请求")
    }

    override fun onDestroyView() {
        renderHandler.removeCallbacks(renderRunnable)
        adapter = null
        empty = null
        page = null
        super.onDestroyView()
    }
}
