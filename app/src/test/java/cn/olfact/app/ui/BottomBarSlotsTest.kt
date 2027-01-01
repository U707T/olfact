package cn.olfact.app.ui

import cn.olfact.app.R
import cn.olfact.core.uikit.BottomBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 底栏槽位表（默认对齐 Via 7.6.1 五槽：后退/前进/主页/标签/菜单）。
 *
 * 这些断言锁的是「顺序 / 图标语义 / 首尾间距 / 等宽权重」，也就是复制粘贴时代最容易漂移的东西。
 */
class BottomBarSlotsTest {

    private fun ids(variant: String) = BottomBarSlots.of(variant).map { it.id }

    @Test
    fun `默认变体是 Via 五槽 后退 前进 主页 标签 菜单`() {
        assertEquals(listOf("back", "refresh", "home", "tabs", "menu"), ids("default"))
        // 未知变体（设置里写了脏值）退回默认，不能崩也不能少一格
        assertEquals(ids("default"), ids("whatever"))
    }

    @Test
    fun `via 别名与默认完全一致`() {
        assertEquals(ids("default"), ids("via"))
        assertEquals(ids("default"), ids("icon"))
    }

    @Test
    fun `Via 五槽全部等宽且没有标题胶囊`() {
        val items = BottomBarSlots.of("via")
        assertTrue(items.all { it.weight > 0f })
        assertTrue(items.none { it.kind == BottomBar.Kind.PILL })
        assertEquals(R.drawable.orig_b_back, items[0].icon)
        assertEquals(R.drawable.orig_b_forward, items[1].icon)
        assertEquals(R.drawable.orig_b_home, items[2].icon)
        assertEquals(BottomBar.Kind.COUNT, items[3].kind)
        assertEquals(R.drawable.orig_b_menu, items[4].icon)
    }

    @Test
    fun `Via 五槽长按描述与动作一致`() {
        val items = BottomBarSlots.of("via").associateBy { it.id }
        assertEquals("后退，长按回到页面顶部", items.getValue("back").description)
        assertTrue(items.getValue("refresh").description.contains("长按回到页面底部"))
        assertEquals("主页，退出当前网页；已在主页时回到顶部", items.getValue("home").description)
        assertEquals("标签页，长按新建标签", items.getValue("tabs").description)
        assertEquals("菜单，长按关闭当前标签", items.getValue("menu").description)
    }

    @Test
    fun `前进后退变体第一格是后退，第二格恒为前进箭头`() {
        val items = BottomBarSlots.of("back")
        assertEquals(listOf("back", "refresh", "search", "tabs", "menu"), items.map { it.id })
        assertEquals(R.drawable.orig_b_back, items[0].icon)
        assertEquals(R.drawable.orig_b_forward, items[1].icon)
        assertEquals("前进或刷新", items[1].description)
        assertTrue(BottomBarSlots.isForwardVariant("back"))
        assertTrue(BottomBarSlots.isForwardVariant("via"))
        assertFalse(BottomBarSlots.isForwardVariant("pill"))
    }

    @Test
    fun `旧版三种排列保留为可选外观`() {
        assertEquals(listOf("home", "refresh", "search", "tabs", "menu"), ids("pill"))
        assertEquals(listOf("tabs", "refresh", "search", "home", "menu"), ids("tabs_left"))
        // 旧排列不是 Via 五槽，长按走 6.82 的旧表
        assertFalse(BottomBarSlots.isViaVariant("pill"))
        assertFalse(BottomBarSlots.isViaVariant("back"))
        assertFalse(BottomBarSlots.isViaVariant("tabs_left"))
        assertTrue(BottomBarSlots.isViaVariant("default"))
    }

    @Test
    fun `第一个槽位吃左边距 10dp，最后一个吃右边距 10dp`() {
        listOf("default", "via", "icon", "back", "pill", "tabs_left").forEach { variant ->
            val items = BottomBarSlots.of(variant)
            assertEquals("$variant 第一格左边距", 10f, items.first().marginStart, 0.01f)
            assertEquals("$variant 最后一格右边距", 10f, items.last().marginEnd, 0.01f)
        }
    }

    @Test
    fun `旧版胶囊与标签数的类型固定`() {
        val items = BottomBarSlots.of("pill")
        assertEquals(BottomBar.Kind.PILL, items.first { it.id == "search" }.kind)
        assertEquals(BottomBar.Kind.COUNT, items.first { it.id == "tabs" }.kind)
        assertEquals("主页", items.first { it.id == "search" }.label)
    }
}
