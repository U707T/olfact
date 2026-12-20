package cn.olfact.app.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SearchSuggestionsTest {

    @Test
    fun baiduJsonpIsParsed() {
        val body = """cb({"q":"天气","p":false,"s":["天气","天气预报","天气 上海"]});"""
        assertEquals(listOf("天气", "天气预报", "天气 上海"), SearchSuggestions.parseBaidu(body))
    }

    @Test
    fun bareBaiduJsonIsParsed() {
        val body = """{"q":"x","s":["一","二"]}"""
        assertEquals(listOf("一", "二"), SearchSuggestions.parseBaidu(body))
    }

    @Test
    fun bingAndGoogleArrayShapeIsParsed() {
        val body = """["天气",["天气","天气预报","上海天气"]]"""
        assertEquals(listOf("天气", "天气预报", "上海天气"), SearchSuggestions.parseJsonArraySecond(body))
    }

    @Test
    fun malformedBodiesFallBackToEmpty() {
        assertTrue(SearchSuggestions.parseBaidu("not json").isEmpty())
        assertTrue(SearchSuggestions.parseJsonArraySecond("[]").isEmpty())
        assertTrue(SearchSuggestions.parseJsonArraySecond("<html>").isEmpty())
    }

    @Test
    fun offSourceNeverFetches() {
        assertTrue(SearchSuggestions.fetch("off", "天气").isEmpty())
        assertEquals(null, SearchSuggestions.sourceName("off"))
        assertEquals("必应", SearchSuggestions.sourceName("bing"))
    }
}
