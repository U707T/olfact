package cn.olfact.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 首页布局隐藏集合（原版编辑态 × 的落盘）。
 *
 * 覆盖任务书要求的「隐藏/恢复布局」纯逻辑：固定入口顺序、只清隐藏集合（自定义项保留）、
 * 未知 id 不写盘、重进页面（重新读 SharedPreferences）后状态仍在。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class HomeLayoutStoreTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(HomeLayoutStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        HomeShortcutStore.clearCacheForTests()
        java.io.File(context.filesDir, "home_shortcuts.json").delete()
    }

    @Test
    fun fixedEntriesKeepHighFrequencyOrderAndRemovedMiniProgramIsIgnored() {
        assertEquals(
            listOf("bookmark", "download", "history", "settings"),
            HomeLayoutStore.FIXED_ENTRIES
        )
        assertEquals("没有任何隐藏项时 4 个固定入口全在", HomeLayoutStore.FIXED_ENTRIES, HomeLayoutStore.visibleFixedEntries(context))
        assertFalse("已移除的小程序入口不能再被写入隐藏集", HomeLayoutStore.hide(context, "miniprogram"))
    }

    @Test
    fun hideOneEntryDropsItAndClearRestoresDefaultLayout() {
        assertTrue(HomeLayoutStore.hide(context, HomeLayoutStore.HISTORY))
        assertTrue(HomeLayoutStore.isHidden(context, HomeLayoutStore.HISTORY))
        assertEquals(
            listOf("bookmark", "download", "settings"),
            HomeLayoutStore.visibleFixedEntries(context)
        )
        // 重复隐藏不是错误，但也不重复写盘。
        assertFalse(HomeLayoutStore.hide(context, HomeLayoutStore.HISTORY))

        // 卡片类也能隐藏：诗词 / 统计 / 壁纸分别独立。
        assertTrue(HomeLayoutStore.hide(context, HomeLayoutStore.QUOTE))
        assertTrue(HomeLayoutStore.hide(context, HomeLayoutStore.WALLPAPER))
        assertEquals(
            setOf(HomeLayoutStore.HISTORY, HomeLayoutStore.QUOTE, HomeLayoutStore.WALLPAPER),
            HomeLayoutStore.hidden(context)
        )

        // 恢复默认布局：只清隐藏集合，自定义快捷方式必须保留。
        assertTrue(
            HomeShortcutStore.add(context, "问小白", "https://www.wenxiaobai.com", "color://FF62A6FB")
        )
        assertTrue(HomeLayoutStore.clearHidden(context))
        assertTrue(HomeLayoutStore.hidden(context).isEmpty())
        assertEquals(4, HomeLayoutStore.visibleFixedEntries(context).size)
        assertEquals(
            "清隐藏集合不影响用户自定义快捷方式",
            1,
            HomeShortcutStore.all(context).size
        )
        // 已经清空后再点一次「恢复默认布局」返回 false，由界面提示「当前已是默认布局」。
        assertFalse(HomeLayoutStore.clearHidden(context))
    }

    @Test
    fun unknownOrForeignIdsAreRejectedAndNotPersisted() {
        assertFalse(HomeLayoutStore.hide(context, "not-a-home-item"))
        assertFalse(HomeLayoutStore.hide(context, "shortcut:mp-1"))
        assertTrue(HomeLayoutStore.hidden(context).isEmpty())
    }

    @Test
    fun hiddenStateSurvivesProcessRestartAndFiltersPureList() {
        HomeLayoutStore.hide(context, HomeLayoutStore.HISTORY)
        // 重新构造一个 SharedPreferences 读取路径（模拟下次启动）。
        val reread = context.getSharedPreferences(HomeLayoutStore.PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet("hidden_items", emptySet())
        assertEquals(setOf(HomeLayoutStore.HISTORY), reread?.toSet())
        assertEquals(
            "纯逻辑过滤保持传入顺序",
            listOf("bookmark", "settings"),
            HomeLayoutStore.visible(
                listOf("bookmark", "download", "history", "settings"),
                setOf(HomeLayoutStore.DOWNLOAD, HomeLayoutStore.HISTORY)
            )
        )
        // 非 http 的自定义项解析仍然返回 null（确认 store 没被顺带改坏）。
        assertNull(HomeShortcutStore.all(context).firstOrNull())
    }
}
