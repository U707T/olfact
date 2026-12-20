package cn.olfact.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 网页小程序 Store：filesDir JSON 落盘、增删改查、上限 50、脏数据容错。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class MiniProgramStoreTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "mini_programs.json").delete()
        MiniProgramStore.clearCacheForTests()
    }

    @Test
    fun addWritesJsonToFilesDirAndSurvivesCacheReset() {
        val added = MiniProgramStore.add(context, "  DeepSeek  ", "chat.deepseek.com")
        assertNotNull(added)
        assertEquals("DeepSeek", added!!.name)
        assertEquals("https://chat.deepseek.com", added.url)
        assertEquals("颜色取色板第 0 个", MiniProgramStore.PALETTE[0], added.iconColor)

        assertTrue(File(context.filesDir, "mini_programs.json").isFile)
        MiniProgramStore.clearCacheForTests()
        val reread = MiniProgramStore.all(context)
        assertEquals(1, reread.size)
        assertEquals(added, reread.single())
    }

    @Test
    fun updateRemoveAndColorPreservedOnEdit() {
        val first = MiniProgramStore.add(context, "A", "https://a.example")!!
        val second = MiniProgramStore.add(context, "B", "https://b.example")!!
        assertTrue(MiniProgramStore.update(context, first.id, "A2", "a2.example", first.iconColor))

        MiniProgramStore.clearCacheForTests()
        val list = MiniProgramStore.all(context)
        assertEquals(2, list.size)
        assertEquals("A2", list[0].name)
        assertEquals("https://a2.example", list[0].url)
        assertEquals("编辑保留原色", first.iconColor, list[0].iconColor)
        assertEquals(second.iconColor, list[1].iconColor)

        assertTrue(MiniProgramStore.remove(context, first.id))
        assertFalse("重复删除返回 false", MiniProgramStore.remove(context, first.id))
        MiniProgramStore.clearCacheForTests()
        assertEquals(listOf(second.id), MiniProgramStore.all(context).map { it.id })
    }

    @Test
    fun urlsAreNormalizedAndDangerousSchemesRejected() {
        assertEquals("https://example.com/path", MiniProgramStore.normalizeUrl("example.com/path"))
        assertEquals("http://example.com", MiniProgramStore.normalizeUrl("http://example.com"))
        assertEquals("https://example.com/a?q=1", MiniProgramStore.normalizeUrl(" https://example.com/a?q=1 "))
        assertNull("无点的搜索词不是网址", MiniProgramStore.normalizeUrl("deepseek"))
        assertNull("空格不是网址", MiniProgramStore.normalizeUrl("a b.com"))
        assertNull("脚本协议拒绝", MiniProgramStore.normalizeUrl("javascript:alert(1)"))
        assertNull("data 协议拒绝", MiniProgramStore.normalizeUrl("data:text/html,hi"))
        assertNull("空网址", MiniProgramStore.normalizeUrl("   "))
        assertNull("非法名称", MiniProgramStore.sanitizeName("  \n "))
        assertEquals("换行压成空格", "a b", MiniProgramStore.sanitizeName("a\nb"))
    }

    @Test
    fun limitIsFiftyAndOverflowReturnsNull() {
        repeat(MiniProgramStore.MAX) { index ->
            assertNotNull(
                "第 ${index + 1} 条应能添加",
                MiniProgramStore.add(context, "站点$index", "site$index.example")
            )
        }
        assertNull(
            "达到上限后再添加返回 null",
            MiniProgramStore.add(context, "overflow", "overflow.example")
        )
        assertEquals(MiniProgramStore.MAX, MiniProgramStore.count(context))
    }

    @Test
    fun decodeSkipsBrokenRecordsInsteadOfDroppingWholeList() {
        val json = """
            [
              {"id":"a","name":"可用","url":"https://a.example","iconColor":"#62A6FB"},
              {"id":"b","name":"坏网址","url":"javascript:alert(1)"},
              {"id":"","name":"缺 id","url":"b.example"},
              {"id":"dup","name":"重复 id 一","url":"c.example"},
              {"id":"dup","name":"重复 id 二","url":"d.example"}
            ]
        """.trimIndent()
        val list = MiniProgramStore.decode(json)
        assertEquals("坏网址被跳过，其余保留", 4, list.size)
        assertEquals(listOf("a", "mp-restored-2", "dup"), list.take(3).map { it.id })
        assertEquals("重复 id 换新 id 保留", 4, list.map { it.id }.toSet().size)
        assertTrue(MiniProgramStore.decode("not json").isEmpty())
        assertTrue(MiniProgramStore.decode("").isEmpty())
    }

    @Test
    fun encodeRoundTrips() {
        val items = listOf(
            MiniProgram("mp-1", "一", "https://one.example", "#2FC99D"),
            MiniProgram("mp-2", "二", "https://two.example", "")
        )
        // 空颜色表示「未指定」，解码阶段不固化色值 → encode/decode 完全可逆。
        assertEquals(items, MiniProgramStore.decode(MiniProgramStore.encode(items)))
    }
}
