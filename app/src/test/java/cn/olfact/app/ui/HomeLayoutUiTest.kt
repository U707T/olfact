package cn.olfact.app.ui

import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import cn.olfact.app.R
import cn.olfact.app.data.BookmarkStore
import cn.olfact.app.data.HomeLayoutStore
import cn.olfact.app.data.HomeShortcutStore
import cn.olfact.core.uikit.UrlBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * 首页 UI 结构回归（Robolectric 真实渲染 HomeFragment，不接真机）：
 *
 * - 顶部圆网格 5 列：固定 4 个入口（书签/下载/历史/设置）+ 第 5 格「添加」；
 * - 自定义快捷方式排在统计卡**之后**；
 * - 根首页顶栏有「菜单」动作，浏览器内嵌首页隐藏整条顶栏；
 * - 长按进编辑态：固定项/诗词/统计/壁纸都有 × 角标，× 写隐藏集合、「恢复默认布局」清空；
 * - 搜索框长按 = 原版 03 的 6 项壁纸菜单。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class HomeLayoutUiTest {

    private lateinit var context: Context
    private lateinit var activity: FragmentActivity

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(HomeLayoutStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        HomeShortcutStore.clearCacheForTests()
        BookmarkStore.clearForTests()
        File(context.filesDir, "home_shortcuts.json").delete()
        activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
    }

    private fun renderHome(nested: Boolean = false): HomeFragment {
        val container = FrameLayout(activity).apply { id = 0x2001 }
        activity.setContentView(container)
        val fragment = HomeFragment.newInstance(nested = nested)
        activity.supportFragmentManager.beginTransaction().add(0x2001, fragment).commitNow()
        shadowOf(Looper.getMainLooper()).idle()
        return fragment
    }

    private fun firstRow(): ViewGroup {
        val shortcuts = activity.findViewById<LinearLayout>(R.id.shortcuts)
        assertEquals("固定入口只有一行（5 列圆网格）", 1, shortcuts.childCount)
        return shortcuts.getChildAt(0) as ViewGroup
    }

    private fun rowLabels(row: ViewGroup): List<String?> =
        (0 until row.childCount).map { row.getChildAt(it).contentDescription?.toString() }

    /** 弹窗里第一个文字等于 [text] 的可点击祖先（Dialogs 不是 AlertDialog，按文字点）。 */
    private fun clickText(view: View, text: String): Boolean {
        val target = findText(view, text) ?: return false
        var clickable: View? = target
        while (clickable != null && !clickable.hasOnClickListeners()) {
            clickable = clickable.parent as? View
        }
        clickable?.performClick()
        return clickable != null
    }

    private fun findText(view: View, text: String): TextView? {
        if (view is TextView && view.text.toString() == text) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) findText(view.getChildAt(i), text)?.let { return it }
        }
        return null
    }

    @Test
    fun homeFirstRowHasFourFixedEntriesAndAddCellInFiveColumns() {
        renderHome()
        val row = firstRow()
        // Via 首页快捷方式是 5 列：4 个固定入口 + 第 5 格「添加」占满一行。
        assertEquals(5, row.childCount)
        assertEquals(HomeFragment.FIXED_ENTRY_LABELS, rowLabels(row).take(4))
        assertEquals("第 5 格应为「添加」", "添加", rowLabels(row)[4])
    }

    @Test
    fun returningFromAddedOverlayRefreshesShortcutsWithoutRecreatingHome() {
        val home = renderHome()
        val custom = home.requireView().findViewById<LinearLayout>(R.id.customShortcuts)
        // 「添加」已固定在首行第 5 格：没有自定义项时统计卡下方的自定义区整体不渲染。
        assertEquals(View.GONE, custom.visibility)
        val fm = activity.supportFragmentManager
        fm.beginTransaction().add(home.id, androidx.fragment.app.Fragment()).addToBackStack(null).commit()
        fm.executePendingTransactions()
        HomeShortcutStore.add(context, "新增", "https://example.org", "color://FF62A6FB")
        assertTrue(fm.popBackStackImmediate())
        assertEquals(View.VISIBLE, custom.visibility)
        assertEquals("新增", rowLabels(custom.getChildAt(0) as ViewGroup).first())
    }

    @Test
    fun allHiddenLayoutStillOffersResetOnNextVisit() {
        (HomeLayoutStore.FIXED_ENTRIES + HomeLayoutStore.CARD_ITEMS).forEach {
            HomeLayoutStore.hide(context, it)
        }
        renderHome()
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.editBar).visibility)
        activity.findViewById<View>(R.id.editReset).performClick()
        assertEquals(HomeFragment.FIXED_ENTRY_LABELS + "添加", rowLabels(firstRow()))
        assertEquals(View.GONE, activity.findViewById<View>(R.id.editBar).visibility)
    }

    @Test
    fun customShortcutRendersBelowStatsCardNotInTopGrid() {
        HomeShortcutStore.add(context, "问小白", "https://www.wenxiaobai.com", "color://FF62A6FB")
        renderHome()

        val content = activity.findViewById<LinearLayout>(R.id.homeContent)
        val statsRow = activity.findViewById<View>(R.id.statsRow)
        val custom = activity.findViewById<LinearLayout>(R.id.customShortcuts)
        val statsIndex = content.indexOfChild(statsRow)
        val customIndex = content.indexOfChild(custom)
        assertTrue("自定义快捷方式必须在统计卡之后，实际 $statsIndex / $customIndex", customIndex > statsIndex)
        assertEquals(View.VISIBLE, custom.visibility)

        val row = custom.getChildAt(0) as ViewGroup
        // 自定义区也是 5 列：1 个自定义项 + 4 个等宽占位。
        assertEquals(5, row.childCount)
        assertEquals("问小白", row.getChildAt(0).contentDescription?.toString())
        // 顶部固定网格里不会混进自定义项。
        assertEquals(HomeFragment.FIXED_ENTRY_LABELS + "添加", rowLabels(firstRow()))
    }

    @Test
    fun longPressEntersEditModeShowsBadgesAndHideRestoreWorks() {
        renderHome()
        // 长按第 1 个圆（书签）进编辑态。
        (firstRow().getChildAt(0)).performLongClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(
            "编辑态底部出现「＋」与「恢复默认布局」",
            View.VISIBLE,
            activity.findViewById<View>(R.id.editBar).visibility
        )
        val root = activity.findViewById<View>(R.id.homeContent)
        // 快捷方式编辑态不再叠右上角 × 角标（对齐 Via）；卡片类仍保留角标。
        HomeLayoutStore.FIXED_ENTRIES.forEach { key ->
            assertNull("编辑态不应再有快捷方式角标 $key", root.findViewWithTag<View>(HomeFragment.BADGE_TAG_PREFIX + key))
        }
        HomeLayoutStore.CARD_ITEMS.forEach { key ->
            assertNotNull("卡片编辑态缺少 $key 的 × 角标", root.findViewWithTag<View>(HomeFragment.BADGE_TAG_PREFIX + key))
        }
        // 5 列网格在编辑态仍保留第 5 格「添加」，避免最后一列留洞。
        assertEquals(5, firstRow().childCount)
        assertEquals(listOf("书签", "下载", "历史", "设置", "添加"), rowLabels(firstRow()))

        // 编辑态点固定项本身：写隐藏集合，首页立即少一项。
        firstRow().getChildAt(0).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("点固定入口应写进隐藏集合", HomeLayoutStore.isHidden(context, HomeLayoutStore.BOOKMARK))
        // 5 列网格最后一行不满时用等宽占位，所以 childCount 仍是 5；看标签顺序。
        assertEquals(listOf("下载", "历史", "设置", "添加", null), rowLabels(firstRow()))

        // 隐藏诗词卡：卡片不渲染。
        activity.findViewById<View>(R.id.quoteCard)
            .findViewWithTag<View>(HomeFragment.BADGE_TAG_PREFIX + HomeLayoutStore.QUOTE)!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.GONE, activity.findViewById<View>(R.id.quoteCard).visibility)

        // 「恢复默认布局」只清隐藏集合，4 个入口与卡片全部回来。
        activity.findViewById<View>(R.id.editReset).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(HomeLayoutStore.hidden(context).isEmpty())
        assertEquals(5, firstRow().childCount)
        // 仍在编辑态：4 个固定入口 + 「添加」格全部回来。
        assertEquals(HomeFragment.FIXED_ENTRY_LABELS + "添加", rowLabels(firstRow()))
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.quoteCard).visibility)
    }

    @Test
    fun editModeXOnCustomItemDeletesIt() {
        HomeShortcutStore.add(context, "问小白", "https://www.wenxiaobai.com", "color://FF62A6FB")
        renderHome()
        val custom = activity.findViewById<LinearLayout>(R.id.customShortcuts)
        ((custom.getChildAt(0) as ViewGroup).getChildAt(0)).performLongClick()
        shadowOf(Looper.getMainLooper()).idle()
        val menu = currentPopupContent()
        assertNotNull("长按自定义快捷方式应弹出 Via 式操作菜单", menu)
        listOf("打开", "后台打开", "编辑", "复制链接", "分享", "删除", "编辑布局").forEach {
            assertNotNull("长按菜单缺少「$it」", findText(menu!!, it))
        }
        assertTrue("菜单应能进入编辑布局", clickText(menu!!, "编辑布局"))
        shadowOf(Looper.getMainLooper()).idle()

        val shortcut = HomeShortcutStore.all(context).single()
        val badge = activity.findViewById<View>(R.id.homeContent)
            .findViewWithTag<View>(HomeFragment.BADGE_TAG_PREFIX + "shortcut:" + shortcut.id)
        assertNull("自定义快捷方式编辑态不再叠 × 角标", badge)
        // 编辑态点自定义项本身 → 进编辑弹窗（不是删除）；删除走长按菜单。
        ((custom.getChildAt(0) as ViewGroup).getChildAt(0)).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull("点自定义项应打开编辑弹窗", org.robolectric.shadows.ShadowDialog.getLatestDialog())
    }

    @Test
    fun longPressSearchBoxShowsSixWallpaperMenuItemsInOriginalOrder() {
        val fragment = renderHome()
        val urlBar = activity.findViewById<UrlBar>(R.id.urlBar)
        assertTrue("搜索框长按应被首页接管（不是文本选择菜单）", urlBar.editor.performLongClick())
        shadowOf(Looper.getMainLooper()).idle()

        val content = fragment.searchMenuContentViewForTest() as? ViewGroup
        assertNotNull("长按搜索框应弹出菜单", content)
        val labels = (0 until content!!.childCount)
            .mapNotNull { (content.getChildAt(it) as? TextView)?.text?.toString() }
        assertEquals(
            listOf("本地音视频", "设置壁纸", "在线壁纸", "图标颜色", "壁纸管理", "清除壁纸"),
            labels
        )
        HomeFragment.SEARCH_MENU_ITEMS.indices.forEach { index ->
            assertNotNull(
                "菜单项 $index 缺少测试 tag",
                content.findViewWithTag<View>(HomeFragment.SEARCH_MENU_ITEM_TAG_PREFIX + index)
            )
        }
    }

    @Test
    fun noBadgesOutsideEditMode() {
        renderHome()
        val root = activity.findViewById<View>(R.id.homeContent)
        (HomeLayoutStore.FIXED_ENTRIES + HomeLayoutStore.CARD_ITEMS).forEach { key ->
            assertNull("非编辑态不应有 $key 的角标", root.findViewWithTag<View>(HomeFragment.BADGE_TAG_PREFIX + key))
        }
        assertEquals(View.GONE, activity.findViewById<View>(R.id.editBar).visibility)
    }

    @Test
    fun rootHomeTopBarShowsMenuAction() {
        renderHome()
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.homeTopBar).visibility)
        val menu = activity.findViewById<android.widget.ImageView>(R.id.homeTopMenu)
        assertEquals("顶栏右侧菜单按钮应可读", "菜单", menu.contentDescription)
        assertEquals("菜单按钮 48dp 热区", (48 * context.resources.displayMetrics.density).toInt(), menu.layoutParams.width)
    }

    @Test
    fun nestedHomeHidesTopBarSoBrowserBarIsNotDuplicated() {
        renderHome(nested = true)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.homeTopBar).visibility)
    }

    /** 反射读 AnchoredMenu 的 PopupWindow（它不暴露 getter）；只是测试辅助。 */
    private fun currentPopupContent(): View? = runCatching {
        val field = cn.olfact.core.uikit.AnchoredMenu::class.java.getDeclaredField("current")
        field.isAccessible = true
        val popup = field.get(cn.olfact.core.uikit.AnchoredMenu) as? android.widget.PopupWindow
        popup?.contentView
    }.getOrNull()
}
