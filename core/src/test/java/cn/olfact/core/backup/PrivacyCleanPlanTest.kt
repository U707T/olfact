package cn.olfact.core.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyCleanPlanTest {

    @Test
    fun everyOptionHasStableIdAndLabel() {
        val ids = PrivacyCleanOption.entries.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        PrivacyCleanOption.entries.forEach {
            assertTrue("选项 ${it.name} 的 id 不能为空", it.id.isNotBlank())
            assertTrue("选项 ${it.name} 的文案不能为空", it.label.isNotBlank())
        }
        // 原版（docs/refs/11）的清除数据范围必须全部有对应项，后端动作见 AppPrivacy.clearData。
        assertEquals(
            setOf("cache", "history", "cookies", "storage", "tabs", "playback", "sniff"),
            ids.toSet()
        )
    }

    @Test
    fun defaultSelectionIncludesCacheHistoryCookies() {
        val defaults = PrivacyCleanPlan.defaultSelection()
        assertTrue(PrivacyCleanOption.CACHE in defaults)
        assertTrue(PrivacyCleanOption.HISTORY in defaults)
        assertTrue(PrivacyCleanOption.COOKIES in defaults)
        // 默认不勾「标签会话」：会直接丢掉用户正在用的标签。
        assertTrue(PrivacyCleanOption.TABS !in defaults)
    }

    @Test
    fun encodeDecodeRoundTrip() {
        val selection = linkedSetOf(
            PrivacyCleanOption.SNIFF,
            PrivacyCleanOption.TABS,
            PrivacyCleanOption.CACHE
        )
        val encoded = PrivacyCleanPlan.encode(selection)
        assertEquals("cache,tabs,sniff", encoded)
        assertEquals(selection, PrivacyCleanPlan.decode(encoded))
    }

    @Test
    fun encodeUsesDisplayOrderNotInsertionOrder() {
        val selection = linkedSetOf(PrivacyCleanOption.SNIFF, PrivacyCleanOption.CACHE)
        assertEquals("cache,sniff", PrivacyCleanPlan.encode(selection))
    }

    @Test
    fun decodeUnknownOrEmptyFallsBackToDefault() {
        assertEquals(PrivacyCleanPlan.defaultSelection(), PrivacyCleanPlan.decode(null))
        assertEquals(PrivacyCleanPlan.defaultSelection(), PrivacyCleanPlan.decode(""))
        assertEquals(PrivacyCleanPlan.defaultSelection(), PrivacyCleanPlan.decode("bogus,,"))
        assertEquals(
            setOf(PrivacyCleanOption.CACHE),
            PrivacyCleanPlan.decode("cache,removed-key")
        )
    }

    @Test
    fun summaryText() {
        assertEquals("未选择", PrivacyCleanPlan.summary(emptySet()))
        assertEquals("缓存", PrivacyCleanPlan.summary(setOf(PrivacyCleanOption.CACHE)))
        assertEquals(
            "缓存、历史记录等 3 项",
            PrivacyCleanPlan.summary(
                setOf(
                    PrivacyCleanOption.CACHE,
                    PrivacyCleanOption.HISTORY,
                    PrivacyCleanOption.COOKIES
                )
            )
        )
    }
}
