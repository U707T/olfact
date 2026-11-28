package cn.olfact.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 标签会话落盘策略：空白页不能覆盖上次会话。
 *
 * 默认 `ui.restore_tabs = manual`，上次会话文件是「手动恢复」的唯一来源。
 * 回归：多开一个空白标签再退到后台，`save()` 会写空数组把会话抹掉。
 */
class TabSnapshotPolicyTest {

    private fun tab(id: Long, url: String = "", incognito: Boolean = false) =
        Tab(id, url, incognito = incognito)

    @Test
    fun `never mode always clears the stored session`() {
        val tabs = listOf(tab(1, "https://a.example"))
        assertEquals(emptyList<Tab>(), tabSnapshotForSave("never", tabs, closedSinceLaunch = false))
    }

    @Test
    fun `only blank tabs keep the previous snapshot`() {
        val tabs = listOf(tab(1), tab(2))
        assertNull(tabSnapshotForSave("manual", tabs, closedSinceLaunch = false))
        assertNull(tabSnapshotForSave("always", tabs, closedSinceLaunch = false))
    }

    @Test
    fun `closing tabs allows an empty snapshot`() {
        assertNull(tabSnapshotForSave("manual", listOf(tab(1)), closedSinceLaunch = false))
        assertEquals(emptyList<Tab>(), tabSnapshotForSave("manual", listOf(tab(1)), closedSinceLaunch = true))
    }

    @Test
    fun `incognito tabs are never persisted`() {
        val tabs = listOf(tab(1), tab(2, "https://a.example"), tab(3, "https://private.example", incognito = true))
        val saved = tabSnapshotForSave("manual", tabs, closedSinceLaunch = false)
        assertEquals(listOf(1L, 2L), saved?.map { it.id })
    }

    @Test
    fun `incognito-only browsing does not wipe the saved session`() {
        val tabs = listOf(tab(1, "https://private.example", incognito = true), tab(2))
        assertNull(tabSnapshotForSave("manual", tabs, closedSinceLaunch = false))
    }

    @Test
    fun `real pages in normal tabs are persisted even after closing a tab`() {
        val tabs = listOf(tab(1, "https://a.example"), tab(2))
        val saved = tabSnapshotForSave("manual", tabs, closedSinceLaunch = true)
        assertEquals(listOf(1L, 2L), saved?.map { it.id })
    }
}
