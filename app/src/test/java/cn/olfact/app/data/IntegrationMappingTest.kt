package cn.olfact.app.data

import cn.olfact.core.api.UserScript
import cn.olfact.core.script.ScriptStore
import cn.olfact.core.script.ScriptMenuStore
import cn.olfact.core.script.RunAt
import cn.olfact.download.DownloadEngine
import cn.olfact.download.DownloadRecord
import cn.olfact.download.DownloadSpec
import cn.olfact.download.DownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/**
 * 合并集成层的映射单测：`ModuleBackends` 里两处「模型对不上」的转换，
 * 出错会让界面显示错状态或脚本丢失，属于回归重点。
 */
class IntegrationMappingTest {

    // ---------------------------------------------------- 下载记录 → 面板任务

    @Test
    fun `下载记录映射到面板任务`() {
        val record = DownloadRecord(
            id = "r1",
            spec = DownloadSpec(
                url = "https://example.com/a.mp4",
                fileName = "a.mp4",
                pageUrl = "https://example.com/watch",
                referer = "https://example.com/watch"
            ),
            engine = DownloadEngine.CHUNKED,
            status = DownloadStatus.RUNNING,
            bytesDownloaded = 5_000_000,
            totalBytes = 10_000_000,
            filePath = "/storage/emulated/0/Download/olfact/a.mp4"
        )

        val task = record.toTask()
        assertEquals("r1", task.id)
        assertEquals("a.mp4", task.name)
        assertEquals("https://example.com/watch", task.pageUrl)
        assertEquals(50, task.progress)
        assertEquals(5_000_000, task.doneBytes)
        assertEquals(10_000_000, task.totalBytes)
        assertEquals("/storage/emulated/0/Download/olfact/a.mp4", task.savePath)
        assertEquals(cn.olfact.core.api.DownloadState.RUNNING, task.state)
    }

    @Test
    fun `未知大小与终端状态`() {
        val done = DownloadRecord(
            id = "r2",
            spec = DownloadSpec(url = "https://example.com/b.m3u8", fileName = "b.m3u8"),
            engine = DownloadEngine.M3U8,
            status = DownloadStatus.COMPLETED,
            bytesDownloaded = 123,
            totalBytes = -1L,
            filePath = null
        ).toTask()

        assertEquals(cn.olfact.core.api.DownloadState.DONE, done.state)
        assertEquals(0, done.progress)          // 大小未知时不显示假进度
        assertEquals(0L, done.totalBytes)       // -1 不能漏给界面
        assertTrue(done.finishedAt > 0L)        // 终端状态要有完成时间
        assertEquals("", done.savePath)
        assertNull(done.error)
    }

    // ------------------------------------------------------ 脚本面板 ↔ B4 仓库

    @Test
    fun `脚本能在面板模型与仓库之间往返`() {
        val dir = Files.createTempDirectory("olfact-scripts").toFile()
        try {
            val adapter = ScriptAdapter(ScriptStore(dir))
            adapter.save(
                UserScript(
                    id = "s1",
                    name = "去广告",
                    version = "1.2",
                    matches = listOf("https://example.com/*"),
                    enabled = true,
                    code = "console.log('hi')"
                )
            )

            val loaded = adapter.all().single()
            assertEquals("s1", loaded.id)
            assertEquals("去广告", loaded.name)
            assertEquals("1.2", loaded.version)
            assertEquals(listOf("https://example.com/*"), loaded.matches)
            assertEquals("", loaded.code)          // 列表只带元数据：正文按 id 取
            assertEquals("console.log('hi')", adapter.code("s1"))
            assertTrue(loaded.enabled)
            assertFalse("新建 API 对象默认由仓库按 document-end 保存", loaded.runAtStart)

            val menus = ScriptMenuStore.shared
            menus.register("s1", loaded.name, "设置", "https://example.com/")
            assertEquals(1, menus.listFor("s1").size)
            adapter.setEnabled("s1", false)
            assertTrue(menus.listFor("s1").isEmpty())
            assertEquals(false, adapter.all().single().enabled)

            adapter.remove("s1")
            assertTrue(adapter.all().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `编辑脚本不会丢脚本体`() {
        val dir = Files.createTempDirectory("olfact-scripts-edit").toFile()
        try {
            val store = ScriptStore(dir)
            val adapter = ScriptAdapter(store)
            adapter.save(UserScript(id = "s2", name = "旧名字", code = "v1()"))
            adapter.save(UserScript(id = "s2", name = "新名字", code = "v2()"))

            val only = adapter.all().single()
            assertEquals("新名字", only.name)
            assertEquals("v2()", adapter.code("s2"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `保存没有正文的面板对象不会清空已有脚本`() {
        val dir = Files.createTempDirectory("olfact-scripts-undo").toFile()
        try {
            val adapter = ScriptAdapter(ScriptStore(dir))
            adapter.save(UserScript(id = "s3", name = "去广告", code = "v1()"))

            // 删除撤销 / 列表行直接保存时拿到的是不带 code 的对象（code = ""）
            adapter.save(adapter.all().single().copy(name = "去广告·改"))

            assertEquals("去广告·改", adapter.all().single().name)
            assertEquals("v1()", adapter.code("s3"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `编辑仅 include 匹配的脚本不扩大站点权限或丢失元数据`() {
        val dir = Files.createTempDirectory("olfact-script-metadata").toFile()
        try {
            val store = ScriptStore(dir)
            val original = cn.olfact.core.script.UserScript(
                id = "include-only", name = "Original", namespace = "custom-namespace",
                includes = listOf("https://allowed.example/*"),
                excludes = listOf("https://allowed.example/private/*"),
                grants = listOf("GM_getValue"),
                runAt = cn.olfact.core.script.RunAt.DOCUMENT_IDLE,
                updateUrl = "https://scripts.example/update.user.js"
            )
            store.save(original, "console.log('installed');")
            val adapter = ScriptAdapter(store)
            adapter.save(adapter.all().single().copy(name = "Edited"))
            val edited = requireNotNull(store.find(original.id))
            assertEquals("Edited", edited.name)
            assertEquals(original.namespace, edited.namespace)
            assertEquals(original.grants, edited.grants)
            assertEquals(original.includes, edited.includes)
            assertEquals(original.excludes, edited.excludes)
            assertEquals(original.runAt, edited.runAt)
            assertEquals(original.updateUrl, edited.updateUrl)
            assertTrue(edited.matches("https://allowed.example/page"))
            assertEquals(false, edited.matches("https://other.example/page"))
            assertEquals(false, edited.matches("https://allowed.example/private/page"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `粘贴无 run-at 的完整脚本按 document-end 执行而显式声明优先`() {
        val dir = Files.createTempDirectory("olfact-scripts-runat").toFile()
        try {
            val store = ScriptStore(dir)
            val adapter = ScriptAdapter(store)
            val header = """
                // ==UserScript==
                // @name         Pasted
                // @match        https://example.com/*
                // ==/UserScript==
                console.log('pasted');
            """.trimIndent()
            adapter.save(
                UserScript(
                    id = "pasted-default",
                    name = "未命名脚本",
                    matches = listOf("*://*/*"),
                    code = header
                )
            )
            assertEquals(RunAt.DOCUMENT_END, store.find("pasted-default")!!.runAt)
            assertFalse(adapter.all().first { it.id == "pasted-default" }.runAtStart)

            adapter.save(
                UserScript(
                    id = "pasted-start",
                    name = "未命名脚本",
                    matches = listOf("*://*/*"),
                    code = header.replace("@match        https://example.com/*", "@match        https://example.com/*\n// @run-at       document-start")
                )
            )
            assertEquals(RunAt.DOCUMENT_START, store.find("pasted-start")!!.runAt)
            assertTrue(adapter.all().first { it.id == "pasted-start" }.runAtStart)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `编辑快照只改可见字段仍保留未展示的 core 元数据`() {
        val dir = Files.createTempDirectory("olfact-scripts-snapshot-edit").toFile()
        try {
            val store = ScriptStore(dir)
            val original = cn.olfact.core.script.UserScript(
                id = "snapshot-edit",
                name = "Original",
                namespace = "ns",
                includes = listOf("https://allowed.example/*"),
                excludes = listOf("https://allowed.example/private/*"),
                grants = listOf("GM_getValue"),
                runAt = RunAt.DOCUMENT_IDLE,
                noFrames = true,
                updateUrl = "https://scripts.example/update.user.js"
            )
            store.save(original, "console.log('installed');")
            val adapter = ScriptAdapter(store)
            adapter.save(adapter.all().single().copy(name = "Renamed"))
            val edited = store.find(original.id)!!
            assertEquals("Renamed", edited.name)
            assertEquals(original.namespace, edited.namespace)
            assertEquals(original.includes, edited.includes)
            assertEquals(original.excludes, edited.excludes)
            assertEquals(original.grants, edited.grants)
            assertEquals(RunAt.DOCUMENT_IDLE, edited.runAt)
            assertTrue(edited.noFrames)
            assertEquals(original.updateUrl, edited.updateUrl)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `删除撤销通过无损快照恢复完整 core 元数据和正文`() {
        val dir = Files.createTempDirectory("olfact-scripts-snapshot-undo").toFile()
        try {
            val store = ScriptStore(dir)
            val adapter = ScriptAdapter(store)
            val original = cn.olfact.core.script.UserScript(
                id = "snapshot-undo",
                name = "Undo Me",
                namespace = "ns",
                version = "3.2",
                description = "description",
                author = "author",
                icon = "https://icon.example/a.png",
                matches = listOf("https://a.example/*"),
                includes = listOf("https://b.example/*"),
                excludes = listOf("https://b.example/private/*"),
                grants = listOf("GM_getValue", "GM_setValue"),
                runAt = RunAt.DOCUMENT_IDLE,
                noFrames = true,
                enabled = false,
                sourceUrl = "https://scripts.example/install.user.js",
                updateUrl = "https://scripts.example/update.user.js",
                downloadUrl = "https://scripts.example/download.user.js",
                installedAt = 123_456L,
                updatedAt = 234_567L,
                sizeBytes = 42
            )
            store.restoreOne(original, "console.log('body');")
            val saved = store.find(original.id)!!
            val body = adapter.code(original.id)!!
            val listed = adapter.all().single()
            assertTrue(listed.coreSnapshot.isNotBlank())

            adapter.remove(original.id)
            assertNull(store.find(original.id))
            assertNull(adapter.code(original.id))

            adapter.restore(listed.copy(code = body))
            assertEquals("快照应保留所有未展示字段与时间", saved, store.find(original.id))
            assertEquals("console.log('body');", adapter.code(original.id))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `旧版无快照对象编辑保存仍保留未展示的 core 元数据`() {
        val dir = Files.createTempDirectory("olfact-scripts-old-snapshot-edit").toFile()
        try {
            val store = ScriptStore(dir)
            val original = cn.olfact.core.script.UserScript(
                id = "legacy-edit",
                name = "Legacy",
                namespace = "legacy-ns",
                includes = listOf("https://legacy.example/*"),
                excludes = listOf("https://legacy.example/private/*"),
                grants = listOf("GM_setValue"),
                runAt = RunAt.DOCUMENT_IDLE,
                noFrames = true,
                updateUrl = "https://legacy.example/update.user.js"
            )
            store.save(original, "legacyBody()")
            val adapter = ScriptAdapter(store)

            // 旧版本保存的 API 对象没有 coreSnapshot，只能依赖仓库里已有的 core 元数据。
            adapter.save(adapter.all().single().copy(coreSnapshot = "", name = "Legacy Renamed"))

            val after = store.find(original.id)!!
            assertEquals("Legacy Renamed", after.name)
            assertEquals(original.namespace, after.namespace)
            assertEquals(original.includes, after.includes)
            assertEquals(original.excludes, after.excludes)
            assertEquals(original.grants, after.grants)
            assertEquals(RunAt.DOCUMENT_IDLE, after.runAt)
            assertTrue(after.noFrames)
            assertEquals(original.updateUrl, after.updateUrl)
            assertEquals("legacyBody()", adapter.code(original.id))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `旧版无快照撤销可恢复可见字段且坏快照不放宽匹配`() {
        val dir = Files.createTempDirectory("olfact-scripts-old-snapshot-undo").toFile()
        try {
            val store = ScriptStore(dir)
            val adapter = ScriptAdapter(store)
            val original = cn.olfact.core.script.UserScript(
                id = "legacy-undo",
                name = "Legacy Undo",
                version = "2.5",
                matches = listOf("https://legacy.example/*"),
                runAt = RunAt.DOCUMENT_START,
                enabled = false
            )
            store.restoreOne(original, "legacy body();")
            val listed = adapter.all().single()
            val body = adapter.code(original.id)!!
            assertTrue(listed.runAtStart)
            // 模拟升级前界面持有的对象：没有 coreSnapshot，正文是单独传回的。
            val old = listed.copy(coreSnapshot = "", code = body)

            adapter.remove(original.id)
            adapter.restore(old)
            val restored = store.find(original.id)!!
            assertEquals(original.name, restored.name)
            assertEquals(original.version, restored.version)
            assertEquals(original.matches, restored.matches)
            assertEquals(RunAt.DOCUMENT_START, restored.runAt)
            assertEquals(original.enabled, restored.enabled)
            assertEquals("legacy body();", adapter.code(original.id))

            // 损坏的快照走同一降级路径；空 matches 不能被补成 *://*/*。
            adapter.remove(original.id)
            adapter.restore(old.copy(coreSnapshot = "{broken", matches = emptyList(), runAtStart = false))
            val degraded = store.find(original.id)!!
            assertEquals("旧数据的空 matches 原样保留", emptyList<String>(), degraded.matches)
            assertEquals(RunAt.DOCUMENT_END, degraded.runAt)
            assertEquals("legacy body();", adapter.code(original.id))
        } finally {
            dir.deleteRecursively()
        }
    }
}
