package cn.olfact.app.ui.auditui

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.RecyclerView
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.RuntimeFlags
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.K
import cn.olfact.app.ui.player.SnifferFeed
import cn.olfact.app.ui.player.SnifferFragment
import cn.olfact.app.ui.player.SnifferDetailSheet
import cn.olfact.app.ui.player.SnifferPreviewSheet
import cn.olfact.app.ui.player.SnifferSheet
import cn.olfact.core.api.MediaItem
import cn.olfact.core.api.MediaType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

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

    @Test fun floatingSniffSwitchLivesInsideSnifferPageHeader() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        AppSettings.init(activity)
        AppSettings.set(K.SNIFF_FLOATING, false)
        val container = FrameLayout(activity).apply { id = 0x7f0a0101 }
        activity.setContentView(container)
        activity.supportFragmentManager.beginTransaction()
            .add(container.id, SnifferFragment()).commitNow()
        shadowOf(Looper.getMainLooper()).idle()

        val off = findFirst(container, TextView::class.java) { it.text?.toString() == "悬浮关" }
        assertNotNull("悬浮嗅探功能页右上角应有开关按钮", off)
        assertEquals("开启悬浮嗅探", off!!.contentDescription)
        off.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("点按后应开启悬浮嗅探", AppSettings.get(K.SNIFF_FLOATING))
        val on = findFirst(container, TextView::class.java) { it.text?.toString() == "悬浮开" }
        assertNotNull("开关打开后文案应同步更新", on)
        assertTrue("开启状态应可被无障碍识别为 selected", on!!.isSelected)
        assertEquals("关闭悬浮嗅探", on.contentDescription)
        AppSettings.set(K.SNIFF_FLOATING, false)
    }

    @Test fun masterSniffSwitchInHeaderStopsAndResumesCapture() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        AppSettings.init(activity)
        AppSettings.set(K.SNIFF_ENABLED, true)
        RuntimeFlags.reloadPagesOnResume = false
        val container = FrameLayout(activity).apply { id = 0x7f0a0101 }
        activity.setContentView(container)
        activity.supportFragmentManager.beginTransaction()
            .add(container.id, SnifferFragment()).commitNow()
        shadowOf(Looper.getMainLooper()).idle()

        val on = findFirst(container, TextView::class.java) { it.text?.toString() == "嗅探开" }
        assertNotNull("嗅探页头应紧邻悬浮开关提供总开关", on)
        assertTrue("总开关开启时 selected", on!!.isSelected)
        assertEquals("关闭嗅探总开关", on.contentDescription)
        // 悬浮开关仍在，两者是独立的两个按钮。
        assertNotNull(findFirst(container, TextView::class.java) { it.text?.toString() == "悬浮关" })
        // 360dp 窄屏：标题 + 总开关 + 悬浮开关 + 排序按钮都在页头内，不越界/不被挤成 0 宽。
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
        val sortBtn = findFirst(container, TextView::class.java) { it.text?.toString()?.startsWith("排序：") == true }
        assertNotNull("排序按钮仍在页头", sortBtn)
        assertTrue("总开关不能被挤成 0 宽：${on.measuredWidth}", on.measuredWidth > 0)
        assertTrue("排序按钮不能被挤出页头：right=${sortBtn!!.right}", sortBtn.measuredWidth > 0 && sortBtn.right <= 1080)
        val title = findFirst(container, TextView::class.java) { it.text?.toString() == "嗅探结果" }
        assertTrue("标题不应被挤没：${title?.measuredWidth}", (title?.measuredWidth ?: 0) > 0)

        on.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("点按后应关闭总开关", !AppSettings.get(K.SNIFF_ENABLED))
        val off = findFirst(container, TextView::class.java) { it.text?.toString() == "嗅探关" }
        assertNotNull("关闭后文案同步", off)
        assertTrue("关闭状态不可为 selected", !off!!.isSelected)
        assertEquals("开启嗅探总开关", off.contentDescription)
        assertTrue("无活动渲染器时应标记回浏览器重载", RuntimeFlags.reloadPagesOnResume)
        assertNotNull(
            "关闭后空态应给出直接开启入口",
            findFirst(container, TextView::class.java) { it.text?.toString() == "开启嗅探" }
        )

        // 点空态里的「开启嗅探」直接恢复。
        findFirst(container, TextView::class.java) { it.text?.toString() == "开启嗅探" }!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("点空态动作应重新开启嗅探", AppSettings.get(K.SNIFF_ENABLED))
        assertNotNull(findFirst(container, TextView::class.java) { it.text?.toString() == "嗅探开" })
        RuntimeFlags.reloadPagesOnResume = false
    }

    @Test fun videoRowShowsThumbnailWithPlayOverlayAndOpensPreviewSheet() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        AppSettings.init(activity)
        AppSettings.set(K.SNIFF_ENABLED, true)
        val tab = cn.olfact.app.data.Tab(id = tabId, url = pageUrl, title = "Watch")
        BrowserSession.tabs.add(0, tab)
        BrowserSession.select(tab.id)
        try {
            SnifferFeed.add(
                tabId,
                MediaItem(
                    "https://cdn.example/live/master.m3u8",
                    MediaType.HLS,
                    "Master playlist",
                    pageUrl,
                    extras = mapOf("category" to "video", "ext" to "m3u8", "detectedBy" to "network"),
                ),
            )
            SnifferFeed.add(
                tabId,
                MediaItem(
                    "https://cdn.example/a.jpg",
                    MediaType.OTHER,
                    "cover.jpg",
                    pageUrl,
                    extras = mapOf("category" to "image", "ext" to "jpg", "detectedBy" to "dom"),
                ),
            )
            val container = FrameLayout(activity).apply { id = 0x7f0a0101 }
            activity.setContentView(container)
            activity.supportFragmentManager.beginTransaction()
                .add(container.id, SnifferFragment()).commitNow()
            shadowOf(Looper.getMainLooper()).idle()

            val list = findFirst(container, RecyclerView::class.java)!!
            assertTrue("列表应有两行", list.adapter!!.itemCount == 2)
            val videoRow = (0 until list.childCount).map { list.getChildAt(it) }
                .firstOrNull { view ->
                    findFirst(view, TextView::class.java) { it.text?.toString() == "Master playlist" } != null
                }
            assertNotNull("应渲染视频行", videoRow)
            val playOverlay = videoRow!!.findViewWithTag<View>("sniffer-thumb-play")
            assertNotNull("视频行缩略图应有播放角标", playOverlay)
            assertTrue("视频播放角标应可见", playOverlay!!.visibility == View.VISIBLE)
            assertEquals("视频缩略图应可点开预览", "播放预览", playOverlay.contentDescription)
            val thumb = videoRow.findViewWithTag<View>("sniffer-thumb")!!
            assertNotNull("缩略图容器应可点", thumb)
            thumb.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val preview = ShadowDialog.getLatestDialog()
            assertNotNull("点视频缩略图应打开预览弹层", preview)
            assertTrue("预览弹层应显示", preview!!.isShowing)
            val decor = preview.window!!.decorView
            assertNotNull("预览里应有可点的播放按钮", findFirst(decor, TextView::class.java) { it.text?.toString() == "播放" })
            val status = decor.findViewWithTag<TextView>("sniffer-preview-status")
            assertNotNull("预览应有状态说明", status)
            val statusText = status!!.text?.toString().orEmpty()
            assertTrue(
                // 单测没有真实网络：抽帧失败时状态应降级为「仍可播放/详情」，不能卡在加载中或崩掉。
                "视频预览状态应提示可播放或说明抽帧失败：$statusText",
                statusText.contains("点按画面开始播放") || statusText.contains("暂时获取不到视频画面")
            )
            SnifferPreviewSheet.dismiss()
            SnifferSheet.dismiss()
        } finally {
            SnifferPreviewSheet.dismiss()
            SnifferDetailSheet.dismiss()
            BrowserSession.tabs.remove(tab)
            BrowserSession.resetForTest()
        }
    }

    @Test fun imageThumbClickOpensPreviewAndDetailOffersPreviewAction() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        AppSettings.init(activity)
        val tab = cn.olfact.app.data.Tab(id = tabId, url = pageUrl, title = "Watch")
        BrowserSession.tabs.add(0, tab)
        BrowserSession.select(tab.id)
        try {
            SnifferFeed.add(
                tabId,
                MediaItem(
                    "https://cdn.example/a.jpg",
                    MediaType.OTHER,
                    "cover.jpg",
                    pageUrl,
                    extras = mapOf("category" to "image", "ext" to "jpg", "detectedBy" to "dom"),
                ),
            )
            val container = FrameLayout(activity).apply { id = 0x7f0a0101 }
            activity.setContentView(container)
            activity.supportFragmentManager.beginTransaction()
                .add(container.id, SnifferFragment()).commitNow()
            shadowOf(Looper.getMainLooper()).idle()

            val list = findFirst(container, RecyclerView::class.java)!!
            val row = list.getChildAt(0)
            val playOverlay = row.findViewWithTag<View>("sniffer-thumb-play")
            assertTrue("图片缩略图不应显示视频播放角标", playOverlay == null || playOverlay.visibility != View.VISIBLE)
            val thumb = row.findViewWithTag<View>("sniffer-thumb")!!
            assertEquals("查看图片：cover.jpg", thumb.contentDescription)
            thumb.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val preview = ShadowDialog.getLatestDialog()
            assertNotNull(preview)
            assertTrue(preview!!.isShowing)
            val decor = preview.window!!.decorView
            assertNotNull("图片预览应提供全屏查看", findFirst(decor, TextView::class.java) { it.text?.toString() == "全屏查看" })
            assertNotNull("图片预览应提供详情入口", findFirst(decor, TextView::class.java) { it.text?.toString() == "详情" })

            // 点「详情」：先关预览再打开详情，详情里也应有「预览」按钮。
            findFirst(decor, TextView::class.java) { it.text?.toString() == "详情" }!!.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val detail = ShadowDialog.getLatestDialog()
            assertNotNull("应打开详情弹层", detail)
            assertTrue(detail!!.isShowing)
            assertNotNull(
                "详情弹层应能回到预览",
                findFirst(detail.window!!.decorView, TextView::class.java) { it.text?.toString() == "预览" }
            )
            SnifferDetailSheet.dismiss()
        } finally {
            SnifferPreviewSheet.dismiss()
            SnifferDetailSheet.dismiss()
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
