package cn.olfact.core.backup

import cn.olfact.core.script.ScriptStore
import cn.olfact.core.testutil.MiniHttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

class BackupPipelineTest {

    private val scriptSource = """
        // ==UserScript==
        // @name         备份测试脚本
        // @namespace    olfact/test
        // @version      1
        // @match        *://*/*
        // ==/UserScript==
        console.log('hello from backup');
    """.trimIndent()

    @Test
    fun `本地备份 清数据 再恢复`() = runBlocking<Unit> {
        val root = Files.createTempDirectory("olfact-backup").toFile()
        val scriptsDir = File(root, "scripts")
        val backupDir = File(root, "out")

        val store = ScriptStore(scriptsDir)
        store.install(scriptSource, "https://example.com/x.user.js")
        val providers = BackupProviders(scripts = ScriptBackupSection(store))

        val pipeline = BackupPipeline(
            workDir = root,
            providers = providers,
            targetProvider = { BackupTarget.Local(backupDir, retention = 2) },
            stateStore = BackupStateStore(File(root, "state.json"))
        )
        val result = pipeline.run("manual")
        assertTrue("备份应成功：${result.error}", result.success)
        val files = backupDir.listFiles()!!.filter { it.name.endsWith(".zip") }
        assertEquals(1, files.size)

        // 模拟"清数据"：整目录删掉
        scriptsDir.deleteRecursively()
        assertEquals(0, ScriptStore(scriptsDir).count())

        // 恢复
        val bytes = files[0].readBytes()
        val freshStore = ScriptStore(scriptsDir)
        val restore = BackupPipeline(
            workDir = root,
            providers = BackupProviders(scripts = ScriptBackupSection(freshStore)),
            targetProvider = { BackupTarget.Local(backupDir) }
        ).importBytes(bytes)

        assertEquals(null, restore.error)
        assertTrue(restore.changed >= 1)
        assertEquals(1, freshStore.count())
        assertTrue(freshStore.body(freshStore.list()[0].id)!!.contains("hello from backup"))
        root.deleteRecursively()
    }

    @Test
    fun `损坏文件导入不会破坏现有数据`() = runBlocking<Unit> {
        val root = Files.createTempDirectory("olfact-backup2").toFile()
        val store = ScriptStore(File(root, "scripts"))
        store.install(scriptSource)
        val pipeline = BackupPipeline(
            workDir = root,
            providers = BackupProviders(scripts = ScriptBackupSection(store)),
            targetProvider = { BackupTarget.Local(File(root, "out")) }
        )
        val result = pipeline.importBytes("not a zip".toByteArray())
        assertTrue(result.error != null)
        assertEquals(1, store.count())
        root.deleteRecursively()
    }

    @Test
    fun `保留策略只留最近 N 份`() = runBlocking<Unit> {
        val root = Files.createTempDirectory("olfact-backup3").toFile()
        val outDir = File(root, "out")
        var now = 1_700_000_000_000L
        val pipeline = BackupPipeline(
            workDir = root,
            providers = BackupProviders(),
            targetProvider = { BackupTarget.Local(outDir, retention = 2) },
            clock = { now += 60_000; now }
        )
        repeat(4) {
            val r = pipeline.run("manual")
            assertTrue(r.success)
        }
        assertEquals(2, outDir.listFiles()!!.count { it.name.endsWith(".zip") })
        root.deleteRecursively()
    }

    @Test
    fun `pre-restore 快照独立命名与保留且不占备份保留位`() = runBlocking<Unit> {
        val root = Files.createTempDirectory("olfact-backup-prerestore").toFile()
        try {
            val state = BackupStateStore(File(root, "state.json"))
            var now = 1_700_000_000_000L
            val pipeline = BackupPipeline(
                workDir = root,
                providers = BackupProviders(),
                targetProvider = { BackupTarget.Local(root, retention = 2) },
                stateStore = state,
                clock = { now += 60_000; now },
            )
            repeat(3) { assertTrue(pipeline.run("manual").success) }
            repeat(4) { assertTrue(pipeline.runPreRestore(root).success) }

            // 普通备份 own retention=2；快照 own retention=2，互不挤占。
            assertEquals(2, root.listFiles()!!.count { BackupPipeline.isBackupFileName(it.name) })
            assertEquals(2, root.listFiles()!!.count { BackupPipeline.isPreRestoreFileName(it.name) })
            val zips = root.listFiles()!!.filter { it.name.endsWith(".zip") }
            assertTrue("目录里的 zip 都应是备份或快照：${zips.map { it.name }}", zips.all { BackupPipeline.isAnyBackupFileName(it.name) })
            assertFalse("快照不能被当成普通备份参与列表/保留", zips.any { BackupPipeline.isPreRestoreFileName(it.name) && BackupPipeline.isBackupFileName(it.name) })
            // 快照不是一次用户/自动备份：不能改写「上次备份」状态（否则恢复后页面显示刚备份成功）。
            assertEquals("manual", state.load().lastTrigger)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `备份与快照文件名的前缀分类`() {
        val at = 1_700_000_000_123L
        val backup = BackupPipeline.fileName(at)
        val snapshot = BackupPipeline.preRestoreFileName(at)
        assertTrue(backup.startsWith(BackupPipeline.FILE_PREFIX))
        assertTrue(snapshot.startsWith(BackupPipeline.PRE_RESTORE_PREFIX))
        assertTrue(BackupPipeline.isBackupFileName(backup))
        assertFalse(BackupPipeline.isBackupFileName(snapshot))
        assertTrue(BackupPipeline.isPreRestoreFileName(snapshot))
        assertTrue(BackupPipeline.isAnyBackupFileName(backup))
        assertTrue(BackupPipeline.isAnyBackupFileName(snapshot))
        assertFalse(BackupPipeline.isAnyBackupFileName("olfact-backup-20200101-120000.zip.tmp"))

        // 归属判定按「前缀 + 时间戳」整名匹配：标识留空时不能把别的设备/标识的备份算成本机的
        // （否则 WebDAV 保留策略会删掉别人的备份，latestRemote 也可能选错包来恢复）。
        val plain = BackupPipeline.fileName(at)
        val phone = BackupPipeline.fileName(at, "phone")
        assertTrue("两种格式都仍是备份名", BackupPipeline.isBackupFileName(phone))
        assertTrue("无标识名属于空标识", BackupPipeline.isBackupFileNameFor(plain, ""))
        assertFalse("带标识名不属于空标识", BackupPipeline.isBackupFileNameFor(phone, ""))
        assertTrue("带标识名属于自身标识", BackupPipeline.isBackupFileNameFor(phone, "phone"))
        assertFalse("无标识名不属于任何标识", BackupPipeline.isBackupFileNameFor(plain, "phone"))
    }

    @Test
    fun `中文备份标识生成的文件名仍被认可`() {
        // 设置页校验与 sanitizeIdentity 都放行 Unicode 字母（isLetterOrDigit），所以 BACKUP_FILENAME
        // 的标识字符类必须同样放宽；否则中文标识的文件名不被认可——WebDAV 备份会被判「写入后未保留」
        // 而失败，本地保留策略也永远清不掉旧包。
        val at = 1_700_000_000_123L
        val name = BackupPipeline.fileName(at, "手机")
        assertEquals("手机", BackupPipeline.sanitizeIdentity("手机"))
        assertTrue(name, BackupPipeline.isBackupFileName(name))
        assertTrue(name, BackupPipeline.isBackupFileNameFor(name, "手机"))
        // 归属判定不能被标识段含糊匹配：空标识不能把中文标识的备份算成自己的。
        assertFalse(name, BackupPipeline.isBackupFileNameFor(name, ""))
        // 非完整名仍然不算备份（保留策略只清理完整 zip）。
        assertFalse(BackupPipeline.isBackupFileName("$name.tmp"))
    }

    @Test
    fun `只清理完整备份文件且同秒不同毫秒不会覆盖`() = runBlocking<Unit> {
        val root = Files.createTempDirectory("olfact-backup-boundary").toFile()
        try {
            val unrelated = File(root, "olfact-backup-not-a-backup.txt").also { it.writeText("keep") }
            val leftover = File(root, "olfact-backup-20200101-120000.zip.tmp").also { it.writeText("keep") }
            var now = 1_700_000_000_000L
            val pipeline = BackupPipeline(root, BackupProviders(), { BackupTarget.Local(root, retention = 2) }, clock = { now++ })
            repeat(2) { assertTrue(pipeline.run("manual").success) }
            assertEquals(2, root.listFiles()!!.count { BackupPipeline.isBackupFileName(it.name) })
            assertTrue(BackupPipeline.isBackupFileName("olfact-backup-20200101-120000.zip"))
            assertTrue(unrelated.isFile)
            assertTrue(leftover.isFile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `显式本地导出跳过已配置目标并更新统一状态`() = runBlocking<Unit> {
        val root = Files.createTempDirectory("olfact-backup-forced-local").toFile()
        try {
            val state = BackupStateStore(File(root, "state.json"))
            val pipeline = BackupPipeline(
                root, BackupProviders(),
                targetProvider = { error("本地导出不应读取远端目标") },
                stateStore = state, clock = { 1_700_000_000_001L }
            )
            val result = pipeline.runLocal(File(root, "local"), "manual-export")
            assertTrue(result.error.orEmpty(), result.success)
            assertTrue(File(result.location).isFile)
            File(result.location).inputStream().use { BackupReader().read(it) }
            assertEquals(result.at, state.load().lastRunAt)
            assertEquals("manual-export", state.load().lastTrigger)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `恢复部分分段写失败返回现场而不是显示全部成功`() = runBlocking<Unit> {
        val root = Files.createTempDirectory("olfact-backup-partial").toFile()
        try {
            val providers = BackupProviders(
                settings = object : SettingsSection {
                    override fun exportSettings() = mapOf("theme" to "s:dark")
                    override suspend fun importSettings(values: Map<String, String>, overwrite: Boolean) = MergeReport("settings", added = 1)
                },
                bookmarks = object : ListSection<BookmarkRecord> {
                    override fun exportItems() = emptyList<BookmarkRecord>()
                    override fun importItems(items: List<BookmarkRecord>, options: MergeOptions): MergeReport =
                        throw java.io.IOException("不可写")
                }
            )
            val pipeline = BackupPipeline(root, providers, { BackupTarget.Local(root) })
            val result = pipeline.importArchive(pipeline.exportBytes().inputStream())
            assertTrue(result.error.orEmpty().contains("恢复书签失败"))
            assertEquals(listOf("settings"), result.merged.map { it.section })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `WebDAV 备份先写 part 再 MOVE 成正式名`() = runBlocking<Unit> {
        val calls = Collections.synchronizedList(mutableListOf<String>())
        val files = ConcurrentHashMap<String, ByteArray>()
        MiniHttpServer { req ->
            val path = req.path.substringBefore('?')
            val destination = req.headers["destination"]
                ?.let { runCatching { java.net.URI(it).path }.getOrNull() }
            calls += "${req.method} $path" + (destination?.let { " -> $it" } ?: "")
            when (req.method.uppercase()) {
                "MKCOL" -> MiniHttpServer.Response(201)
                "PUT" -> {
                    files[path] = req.body
                    MiniHttpServer.Response(201)
                }
                "MOVE" -> {
                    val body = files.remove(path)
                    if (destination == null || body == null) {
                        MiniHttpServer.Response(409)
                    } else {
                        files[destination] = body
                        MiniHttpServer.Response(201)
                    }
                }
                else -> MiniHttpServer.Response(405)
            }
        }.start().use { server ->
            val root = Files.createTempDirectory("olfact-backup-dav").toFile()
            try {
                val client = WebDavClient("${server.baseUrl}/dav")
                val pipeline = BackupPipeline(
                    workDir = root,
                    providers = BackupProviders(),
                    targetProvider = { BackupTarget.WebDav(client, dir = "olfact", retention = 0) },
                    clock = { 1_700_000_000_000L }
                )
                val result = pipeline.run("manual")
                assertTrue("WebDAV 备份应成功：${result.error}", result.success)
                assertTrue(files.keys.any { it.endsWith(".zip") })
                assertFalse("不应把 .part 当成成品", files.keys.any { it.endsWith(".part") })
                assertEquals(
                    listOf("MKCOL", "PUT", "MOVE"),
                    calls.map { it.substringBefore(' ') }
                )
                assertTrue("先写独占临时名", calls[1].endsWith(".part"))
                val finalPath = calls[1].substringAfter(' ').substringBeforeLast(".zip.") + ".zip"
                assertTrue("再 MOVE 成正式名", calls[2].endsWith("-> $finalPath"))
                assertTrue("正式名就是备份名", BackupPipeline.isBackupFileName(finalPath.substringAfterLast('/')))
            } finally {
                root.deleteRecursively()
            }
        }
    }

    @Test
    fun `排程撤销后旧任务不能按手动备份的目标投递`() = runBlocking<Unit> {
        val root = Files.createTempDirectory("olfact-periodic").toFile()
        try {
            val pipeline = BackupPipeline(root, BackupProviders(), { BackupTarget.Local(root) },
                periodicTargetProvider = { error("未确认匿名备份") })
            assertEquals("未确认匿名备份", pipeline.run("periodic").error)
            assertTrue(root.listFiles()!!.isEmpty())
            assertTrue(pipeline.run("manual").success)
        } finally { root.deleteRecursively() }
    }

    @Test
    fun `含横线或数字标识按末尾时间排序且兼容旧秒级备份`() = runBlocking<Unit> {
        for (id in listOf("my-phone", "20241231")) {
            val root = Files.createTempDirectory("olfact-sort").toFile()
            try {
                val old = File(root, "olfact-backup-$id-20230101-120000000.zip").apply {
                    writeText("old"); setLastModified(200000L)
                }
                val recent = File(root, "olfact-backup-$id-20240101-120000.zip").apply {
                    writeText("recent"); setLastModified(100000L)
                }
                val pipeline = BackupPipeline(root, BackupProviders(), { BackupTarget.Local(root, 2) }, identity = { id })
                assertTrue(pipeline.run("manual").success)
                assertTrue(recent.exists())
                assertFalse(old.exists())
            } finally { root.deleteRecursively() }
        }
    }

    @Test
    fun `WebDAV 未列出新包时不删除旧包或遗留临时文件`() = runBlocking<Unit> {
        val old = "olfact-backup-20240101-120000.zip"
        val now = 1_700_000_000_000L
        val leftover = BackupPipeline.fileName(now) + ".part"
        val xml = listOf(old, leftover).joinToString("", "<multistatus xmlns='DAV:'>", "</multistatus>") {
            "<response><href>/dav/olfact/$it</href><propstat><prop/></propstat></response>"
        }
        val touched = Collections.synchronizedList(mutableListOf<String>())
        MiniHttpServer { req ->
            when (req.method) {
                "PROPFIND" -> MiniHttpServer.Response(207, xml.toByteArray())
                else -> { touched += req.path.substringAfterLast('/'); MiniHttpServer.Response(201) }
            }
        }.start().use { server ->
            val client = WebDavClient("${server.baseUrl}/dav")
            val pipeline = BackupPipeline(File("."), BackupProviders(), { BackupTarget.WebDav(client, retention = 1) }, clock = { now })
            assertFalse(pipeline.run("manual").success)
            assertFalse(old in touched)
            assertFalse(leftover in touched)
        }
    }

    @Test
    fun `网站配置导出失败会中止恢复前快照及合并`() = runBlocking<Unit> {
        val root = Files.createTempDirectory("olfact-site-fail").toFile()
        try {
            val sites = object : ListSection<SiteConfigRecord> {
                override fun exportItems(): List<SiteConfigRecord> = throw java.io.IOException("读取网站配置失败")
                override fun importItems(items: List<SiteConfigRecord>, options: MergeOptions): MergeReport =
                    error("不应合并")
            }
            val pipeline = BackupPipeline(root, BackupProviders(siteConfigs = sites), { BackupTarget.Local(root) })
            val bytes = pipeline.exportBytes(BackupData())
            assertFalse(pipeline.run("manual").success)
            val result = pipeline.restoreWithPreRestoreSnapshot({ bytes.inputStream() }, root)
            assertTrue(result.error.orEmpty().contains("读取网站配置失败"))
            assertTrue(root.listFiles()!!.isEmpty())
        } finally { root.deleteRecursively() }
    }

    @Test
    fun `WebDAV 上传中断不会留下正式备份名`() = runBlocking<Unit> {
        val files = ConcurrentHashMap<String, ByteArray>()
        MiniHttpServer { req ->
            val path = req.path.substringBefore('?')
            when (req.method.uppercase()) {
                "MKCOL" -> MiniHttpServer.Response(201)
                "PUT" -> {
                    if (path.endsWith(".part")) {
                        MiniHttpServer.Response(500)
                    } else {
                        files[path] = req.body
                        MiniHttpServer.Response(201)
                    }
                }
                else -> MiniHttpServer.Response(405)
            }
        }.start().use { server ->
            val root = Files.createTempDirectory("olfact-backup-dav-fail").toFile()
            try {
                val client = WebDavClient("${server.baseUrl}/dav")
                val pipeline = BackupPipeline(
                    workDir = root,
                    providers = BackupProviders(),
                    targetProvider = { BackupTarget.WebDav(client, dir = "olfact", retention = 0) }
                )
                val result = pipeline.run("manual")
                assertFalse(result.success)
                assertTrue("失败的上传不能产生正式备份名", files.isEmpty())
            } finally {
                root.deleteRecursively()
            }
        }
    }

    @Test
    fun `恢复旧pre-restore快照会保护源文件并轮换其余快照`() = runBlocking<Unit> {
        val root = Files.createTempDirectory("olfact-backup-protect-source").toFile()
        try {
            val sourceTime = 1_700_000_000_000L
            val otherTime = 1_700_000_060_000L
            val newTime = 1_700_000_120_000L
            val pipeline = BackupPipeline(
                workDir = root,
                providers = BackupProviders(),
                targetProvider = { BackupTarget.Local(root, retention = 2) },
                clock = { newTime },
            )
            val archive = pipeline.exportBytes()
            val source = File(root, BackupPipeline.preRestoreFileName(sourceTime)).also { it.writeBytes(archive) }
            val other = File(root, BackupPipeline.preRestoreFileName(otherTime)).also { it.writeBytes(archive) }

            val result = pipeline.restoreWithPreRestoreSnapshot(
                open = { ByteArrayInputStream(archive) },
                snapshotDir = root,
                sourceFile = source,
                options = MergeOptions(overwriteSettings = true),
            )

            assertEquals(null, result.error)
            assertEquals(BackupPipeline.preRestoreFileName(newTime), result.preRestoreBackup)
            assertTrue("受保护的旧源快照不能被轮换删除", source.isFile)
            assertEquals("读回源文件仍是原来的备份", archive.size, source.length().toInt())
            assertTrue("本次新快照已写出", File(root, result.preRestoreBackup!!).isFile)
            assertFalse("新快照 + 受保护源已占满保留位，其余旧快照应被清理", other.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `无效备份失败不创建或轮换恢复前快照`() = runBlocking<Unit> {
        val root = Files.createTempDirectory("olfact-backup-invalid-no-rotate").toFile()
        try {
            val first = File(root, BackupPipeline.preRestoreFileName(1_700_000_000_000L)).also { it.writeText("old-1") }
            val second = File(root, BackupPipeline.preRestoreFileName(1_700_000_060_000L)).also { it.writeText("old-2") }
            val pipeline = BackupPipeline(
                workDir = root,
                providers = BackupProviders(),
                targetProvider = { BackupTarget.Local(root, retention = 2) },
                clock = { 1_700_000_120_000L },
            )

            val result = pipeline.restoreWithPreRestoreSnapshot(
                open = { ByteArrayInputStream("not a backup".toByteArray()) },
                snapshotDir = root,
            )

            assertTrue(result.error != null)
            assertTrue(first.isFile)
            assertTrue(second.isFile)
            assertEquals(setOf(first.name, second.name), root.listFiles()!!.map { it.name }.toSet())
        } finally {
            root.deleteRecursively()
        }
    }
}
