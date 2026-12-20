package cn.olfact.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import cn.olfact.core.home.HomeShortcut
import cn.olfact.core.home.HomeShortcutType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 首页自定义快捷方式的备份恢复：导出 → 清数据 → 导回逐条回来；
 * 恢复是「按 id 合并」而不是覆盖，且同 URL 不会在首页重复出现。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HomeShortcutBackupTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearStore()
    }

    private fun storeFile(): File = File(context.filesDir, "home_shortcuts.json")

    /** 模拟「清除数据」：删掉文件并清掉进程内缓存。 */
    private fun clearStore() {
        storeFile().delete()
        HomeShortcutStore.clearCacheForTests()
    }

    @Test
    fun `导出后清数据再导回逐条恢复`() {
        HomeShortcutStore.add(context, "主页", "https://home.example.com", "star")
        HomeShortcutStore.add(context, "诗词", "苏轼", "", HomeShortcutType.POETRY)
        val exported = HomeShortcutStore.all(context)
        assertEquals(2, exported.size)

        clearStore()
        assertTrue(HomeShortcutStore.all(context).isEmpty())

        val report = HomeShortcutStore.importAll(context, exported)
        assertEquals(2, report.added)
        assertEquals(0, report.updated)
        assertEquals(0, report.skipped)
        assertEquals(exported, HomeShortcutStore.all(context))
        // 落盘也要跟得上：换一个缓存代（重新读文件）仍是同样数据。
        HomeShortcutStore.clearCacheForTests()
        assertEquals(exported, HomeShortcutStore.all(context))
    }

    @Test
    fun `按 id 合并同 id 更新缺失保留`() {
        HomeShortcutStore.add(context, "旧名字", "https://a.example.com", "star")
        val existing = HomeShortcutStore.all(context).single()
        assertEquals("custom-1", existing.id)

        val report = HomeShortcutStore.importAll(
            context,
            listOf(
                HomeShortcut("custom-1", "新名字", "https://a.example.com", "star", HomeShortcutType.DEFAULT),
                HomeShortcut("custom-2", "新增", "https://b.example.com", "", HomeShortcutType.DEFAULT)
            )
        )
        assertEquals(1, report.added)
        assertEquals(1, report.updated)
        assertEquals(0, report.skipped)

        val all = HomeShortcutStore.all(context)
        assertEquals(2, all.size)
        assertEquals("新名字", all.first { it.id == "custom-1" }.name)
        assertEquals("新增", all.first { it.id == "custom-2" }.name)
    }

    @Test
    fun `本机独有的快捷方式恢复后仍在`() {
        HomeShortcutStore.add(context, "本机", "https://local.example.com", "")
        HomeShortcutStore.importAll(
            context,
            listOf(HomeShortcut("custom-9", "备份", "https://backup.example.com", "", HomeShortcutType.DEFAULT))
        )
        val names = HomeShortcutStore.all(context).map { it.name }.toSet()
        assertEquals(setOf("本机", "备份"), names)
    }

    @Test
    fun `同 URL 不同 id 不重复添加`() {
        HomeShortcutStore.add(context, "本机", "https://a.example.com", "")
        val report = HomeShortcutStore.importAll(
            context,
            listOf(HomeShortcut("custom-9", "换机同名", "https://a.example.com", "", HomeShortcutType.DEFAULT))
        )
        assertEquals(0, report.changed)
        assertEquals(1, report.skipped)
        assertEquals(1, HomeShortcutStore.all(context).size)
    }

    @Test
    fun `缺 id 的记录各自生成唯一 id 而不是互相覆盖`() {
        val report = HomeShortcutStore.importAll(
            context,
            listOf(
                HomeShortcut("", "一", "https://one.example.com", "", HomeShortcutType.DEFAULT),
                HomeShortcut("", "二", "https://two.example.com", "", HomeShortcutType.DEFAULT)
            )
        )
        assertEquals(2, report.added)
        val all = HomeShortcutStore.all(context)
        assertEquals(2, all.size)
        assertNotEquals(all[0].id, all[1].id)
        assertEquals(setOf("https://one.example.com", "https://two.example.com"), all.map { it.url }.toSet())
    }

    @Test
    fun `非法记录被跳过而不是写坏首页`() {
        val report = HomeShortcutStore.importAll(
            context,
            listOf(
                HomeShortcut("bad-1", "非法", "javascript:alert(1)", "", HomeShortcutType.DEFAULT),
                HomeShortcut("bad-2", "", "https://ok.example.com", "javascript:alert(2)", HomeShortcutType.DEFAULT)
            )
        )
        assertEquals(1, report.added)
        assertEquals(1, report.skipped)
        val saved = HomeShortcutStore.all(context).single()
        assertEquals("https://ok.example.com", saved.url)
        assertEquals("", saved.icon)
    }
}
