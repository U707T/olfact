package cn.olfact.app.ui.auditui

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.RecyclerView
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.ui.player.SnifferFeed
import cn.olfact.app.ui.player.SnifferFragment
import cn.olfact.app.ui.player.SnifferSheet
import cn.olfact.core.api.MediaItem
import cn.olfact.core.api.MediaType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 「嗅探结果」一级面板页渲染冒烟（Robolectric）：
 * 全资源条目（视频/图片/文档/接口）都能显示；分类计数；搜索过滤；点击非媒体进详情不崩。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class SnifferFragmentRenderTest {
    private val tabId = 777L
    private val pageUrl = "https://site.example/watch"

    @After fun cleanup() {
        SnifferFeed.clearTab(tabId)
        SnifferFeed.clearRecent(notify = false)
    }

    private fun launch(): Pair<FragmentActivity, View> {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val container = FrameLayout(activity).apply { id = 0x7f0a0101 }
        activity.setContentView(container)
        activity.supportFragmentManager.beginTransaction()
            .add(container.id, SnifferFragment()).commitNow()
        shadowOf(Looper.getMainLooper()).idle()
        return activity to container
    }

    private fun texts(root: View): List<String> = buildList {
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is TextView) v.text?.toString()?.takeIf { it.isNotBlank() }?.let { add(it) }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
    }

    @Test fun allResourceKindsRenderAndFilter() {
        val tab = cn.olfact.app.data.Tab(id = tabId, url = pageUrl, title = "Watch")
        BrowserSession.tabs.add(0, tab)
        BrowserSession.select(tab.id) // 其它测试可能留下标签；明确选中本测试的标签
        try {
            SnifferFeed.add(tabId, MediaItem("https://cdn.example/live/master.m3u8", MediaType.HLS, "Master playlist", pageUrl, extras = mapOf("category" to "video", "ext" to "m3u8", "detectedBy" to "network")))
            SnifferFeed.add(tabId, MediaItem("https://cdn.example/a.jpg", MediaType.OTHER, "cover.jpg", pageUrl, extras = mapOf("category" to "image", "ext" to "jpg", "detectedBy" to "dom")))
            SnifferFeed.add(tabId, MediaItem("https://cdn.example/api/list", MediaType.OTHER, null, pageUrl, extras = mapOf("category" to "xhr", "ext" to "json", "detectedBy" to "fetch")))
            SnifferFeed.add(tabId, MediaItem("https://cdn.example/doc.pdf", MediaType.OTHER, "manual.pdf", pageUrl, extras = mapOf("category" to "document", "ext" to "pdf", "detectedBy" to "network")))
            val (activity, root) = launch()
            // CI 上首帧可能尚未完成布局/RecyclerView 预取：主动测量布局并等主线程消息队列空闲后再取文本。
            val decor = activity.window.decorView
            repeat(3) {
                shadowOf(Looper.getMainLooper()).idle()
                decor.measure(
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY)
                )
                decor.layout(0, 0, 1080, 2340)
            }
            shadowOf(Looper.getMainLooper()).idle()
            val all = texts(root)
            assertTrue("标题：$all", all.any { it == "嗅探结果" })
            assertTrue("应有 Master playlist：$all", all.any { it == "Master playlist" })
            assertTrue("应有 cover.jpg：$all", all.any { it == "cover.jpg" })
            assertTrue("应有 pdf：$all", all.any { it == "manual.pdf" })
            assertTrue("应有接口条目：$all", all.any { it.contains("/api/list") })
            val list = findFirst(root, RecyclerView::class.java)
            assertEquals(4, list?.adapter?.itemCount)
            // 分类芯片带计数：图片 1 / 文档 1 / 接口 1
            assertTrue("分类计数：$all", all.any { it.startsWith("图片") && it.contains("1") })
            // 点「图片」分类芯片 → 列表只剩 1 条。
            val chip = findFirst(root, TextView::class.java) { it.text?.toString()?.startsWith("图片") == true }
            chip?.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, list?.adapter?.itemCount)
            // 筛选生效时，选中的分类芯片也必须切换到「图片」（不能只有列表变了、chip 还高亮「全部」）。
            val activeChip = findFirst(root, TextView::class.java) { it.text?.toString()?.startsWith("图片") == true }
            assertTrue("图片 chip 应重新渲染为选中：$activeChip", activeChip?.isSelected == true)
            assertTrue("选中 chip 的 contentDescription 应带已选中：$activeChip", activeChip?.contentDescription?.contains("已选中") == true)
            val allChip = findFirst(root, TextView::class.java) { it.text?.toString()?.startsWith("全部") == true }
            assertTrue("全部 chip 应取消选中：$allChip", allChip?.isSelected == false)
            // 点非媒体条目 → 打开详情弹层（Dialog），不崩。
            val row = list!!.findViewHolderForAdapterPosition(0)!!.itemView
            val detail = findFirst(row, TextView::class.java) { it.text?.toString() == "详情" }
            detail?.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            SnifferSheet.dismiss()
        } finally {
            BrowserSession.tabs.remove(tab)
            BrowserSession.resetForTest()
        }
    }

    private fun <T : View> findFirst(root: View, cls: Class<T>, pred: (T) -> Boolean = { true }): T? {
        if (cls.isInstance(root)) {
            val typed = cls.cast(root)!!
            if (pred(typed)) return typed
        }
        if (root is ViewGroup) for (i in 0 until root.childCount) findFirst(root.getChildAt(i), cls, pred)?.let { return it }
        return null
    }
}
