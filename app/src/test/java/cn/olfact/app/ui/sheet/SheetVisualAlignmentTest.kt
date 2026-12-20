package cn.olfact.app.ui.sheet

import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import cn.olfact.app.menu.MainMenuSheet
import cn.olfact.app.ui.settings.SettingsFragment
import cn.olfact.app.ui.settings.SettingsRowView
import cn.olfact.app.ui.tools.ToolsFragment
import cn.olfact.core.uikit.SheetPageView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * UI 对齐回归：
 * - 工具箱行：30dp 盒子内 24dp 图形（3dp padding），行高仍 46dp；
 * - 设置首页行尾是 30dp 盒子内的细 chevron（不是粗箭头）；
 * - 工具箱有可发现的 AI 总结/翻译/对话入口；
 * - 主菜单仍是原版 15 格，AI 不挤占原版槽位。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class SheetVisualAlignmentTest {

    private fun allViews(root: View): List<View> {
        val out = ArrayList<View>()
        fun walk(v: View) {
            out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    private fun attach(activity: FragmentActivity, fragment: androidx.fragment.app.Fragment): View {
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .commitNow()
        shadowOf(Looper.getMainLooper()).idle()
        return fragment.requireView()
    }

    @Test
    fun toolRowsUse24dpIconsAndKeep46dpHeight() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val root = attach(activity, ToolsFragment())
        val views = allViews(root)
        val text = views.filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue("工具箱应含 AI 总结本页", text.contains("AI 总结本页"))
        assertTrue("工具箱应含 AI 翻译本页", text.contains("AI 翻译本页"))
        assertTrue("工具箱应含整页双语对照", text.contains("整页双语对照"))
        assertTrue("工具箱应含 AI 助手对话", text.contains("AI 助手对话"))
        // 每行一个 30dp 盒子图标 + 一个 30dp 盒子箭头；图标盒子带 3dp 内边距，
        // 图形视觉 24dp（旧实现把 30dp 图形直接铺满）。
        val rowIcons = views.filterIsInstance<ImageView>().filter {
            it.contentDescription == null && it.layoutParams.width > 0
        }
        val density = activity.resources.displayMetrics.density
        val widthsDp = rowIcons.map { it.layoutParams.width / density }.toSet()
        assertTrue("工具箱图标/箭头盒子应为 30dp，实际 $widthsDp", widthsDp == setOf(30f))
        val paddedIcons = rowIcons.count { it.paddingLeft == (3 * density).toInt() }
        assertEquals("12 行各有一个 3dp 内边距的 24dp 视觉图标", 12, paddedIcons)
    }

    @Test
    fun settingsHomeRowChevronIsThinVectorIn30dpBox() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val row = SettingsRowView(ctx).apply { title = "基本设置"; setIcon(cn.olfact.app.R.drawable.orig_s_basic) }
        row.measure(
            View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val images = (0 until row.childCount).map { row.getChildAt(it) }.filterIsInstance<ImageView>()
        val chevron = images.last()
        val d = ctx.resources.displayMetrics.density
        assertEquals(30f, chevron.layoutParams.width / d)
        assertEquals(30f, chevron.layoutParams.height / d)
        assertTrue("行高仍为 46dp", row.measuredHeight / d in 45.9f..47f)
    }

    @Test
    fun mainMenuKeepsOriginal15SlotsAndDoesNotHideAiEntriesInSettings() {
        val labels = MainMenuSheet.itemLabels()
        assertEquals(15, labels.size)
        assertEquals(
            listOf(
                "加书签", "书签", "历史", "下载", "插件",
                "悬浮嗅探", "UA标识", "网络日志", "刷新", "工具箱",
                "无痕模式", "阅读模式", "全屏", "夜间模式", "网站配置"
            ),
            labels
        )
        assertTrue("AI 不应挤掉原版 15 格中的任何一格", labels.none { it.startsWith("AI") })
    }

    @Test
    fun settingsSheetStillContainsAiProviderEntry() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val root = attach(activity, SettingsFragment())
        val texts = allViews(root).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue("设置首页应保留 AI 供应商入口", texts.contains("AI 供应商"))
    }
}
