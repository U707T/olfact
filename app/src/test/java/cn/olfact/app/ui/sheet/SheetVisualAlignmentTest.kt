package cn.olfact.app.ui.sheet

import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import cn.olfact.app.menu.MainMenuSheet
import cn.olfact.app.ui.settings.SettingsFragment
import cn.olfact.app.ui.settings.SettingsRowView
import cn.olfact.app.ui.tools.ToolsFragment
import cn.olfact.core.uikit.SheetPageView
import cn.olfact.web.browser.UaManager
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
 * - 工具箱行：36dp 柔色圆底内 20dp 线性图形、箭头 32dp 盒子，行高 52dp；
 * - 设置首页图标 36dp 柔色圆底、行尾 28dp 细 chevron；
 * - 工具箱有可发现的 AI 总结/翻译/对话入口；
 * - 主菜单改为 Via 式两页（每页 10 格），保留原有入口并补上 AI。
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
    fun toolRowsUseUnifiedLineIconsAndCompact52dpHeight() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val root = attach(activity, ToolsFragment())
        val views = allViews(root)
        val text = views.filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue("工具箱应含 AI 总结本页", text.contains("AI 总结本页"))
        assertTrue("工具箱应含 AI 翻译本页", text.contains("AI 翻译本页"))
        assertTrue("工具箱应含整页双语对照", text.contains("整页双语对照"))
        assertTrue("工具箱应含 AI 助手对话", text.contains("AI 助手对话"))
        // 每行一个 36dp 图标盒（8dp 内边距，视觉 20dp）+ 一个 32dp 箭头盒（6dp 内边距）。
        val rowIcons = views.filterIsInstance<ImageView>().filter {
            it.contentDescription == null && it.layoutParams.width > 0
        }
        val density = activity.resources.displayMetrics.density
        val widthsDp = rowIcons.map { it.layoutParams.width / density }.toSet()
        assertTrue("工具箱图标/箭头盒子应为 36/32dp，实际 $widthsDp", widthsDp == setOf(36f, 32f))
        val paddedIcons = rowIcons.count { it.paddingLeft == (8 * density).toInt() }
        assertEquals("12 行各有一个 8dp 内边距的线性图标", 12, paddedIcons)
        val rows = views.filterIsInstance<android.widget.LinearLayout>().filter {
            it.childCount == 3 && it.getChildAt(0) is ImageView
        }
        assertEquals("12 行工具入口", 12, rows.size)
        assertTrue("工具行高应为 52dp", rows.all { it.layoutParams.height == (52 * density).toInt() })
    }

    @Test
    fun settingsHomeRowChevronIsThinVectorIn28dpBox() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val row = SettingsRowView(ctx).apply { title = "基本设置"; setIcon(cn.olfact.app.R.drawable.mj_ic_basic) }
        row.measure(
            View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val images = (0 until row.childCount).map { row.getChildAt(it) }.filterIsInstance<ImageView>()
        val chevron = images.last()
        val d = ctx.resources.displayMetrics.density
        assertEquals(28f, chevron.layoutParams.width / d)
        assertEquals(28f, chevron.layoutParams.height / d)
        assertTrue("设置首页行高为 52dp", row.measuredHeight / d in 51.9f..53f)
    }

    @Test
    fun mainMenuUsesViaTwoRowPagesAndKeepsExistingEntries() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        AppSettings.init(ctx)
        AppSettings.set(K.WEB_UA_PRESET, UaManager.PRESET_SYSTEM)
        AppSettings.set(K.DESKTOP_MODE, false)
        AppSettings.set(K.AD_ENABLED, true)
        val labels = MainMenuSheet.itemLabels()
        assertEquals(20, labels.size)
        assertEquals(
            listOf(
                "夜间模式", "书签", "历史", "下载", "隐身",
                "加书签", "电脑模式", "AI", "翻译", "关闭拦截",
                "悬浮嗅探", "UA标识", "网络日志", "刷新", "工具箱",
                "阅读模式", "全屏", "网站配置", "插件", "设置"
            ),
            labels
        )
        assertEquals("主菜单应为两页，每页 2 行 × 5 列", 2, labels.chunked(10).size)
        assertTrue("AI 应作为独立入口出现在第一页", labels.take(10).contains("AI"))
    }

    @Test
    fun settingsSheetStillContainsAiProviderEntry() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val root = attach(activity, SettingsFragment())
        val texts = allViews(root).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue("设置首页应保留 AI 供应商入口", texts.contains("AI 供应商"))
    }
}
