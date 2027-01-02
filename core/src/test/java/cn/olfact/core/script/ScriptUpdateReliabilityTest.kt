package cn.olfact.core.script

import cn.olfact.core.testutil.MiniHttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** 更新文本/完整正文的边界，以及下载期间发生本地修改时的提交保护。 */
class ScriptUpdateReliabilityTest {
    private val roots = ArrayList<java.io.File>()

    @After
    fun cleanup() {
        roots.forEach { it.deleteRecursively() }
    }

    private fun store(): ScriptStore = ScriptStore(Files.createTempDirectory("olfact-update-reliability").toFile().also(roots::add))

    private fun script(version: String, update: String, download: String? = null, body: String = "MARKER_$version();"): String = buildString {
        append("// ==UserScript==\n")
        append("// @name reliability\n// @namespace audit\n// @version ").append(version).append('\n')
        if (update.isNotBlank()) append("// @updateURL ").append(update).append('\n')
        if (download != null) append("// @downloadURL ").append(download).append('\n')
        append("// ==/UserScript==\n").append(body).append('\n')
    }

    @Test
    fun `meta 更新优先取远端 downloadURL 并安装完整正文`() {
        lateinit var server: MiniHttpServer
        server = MiniHttpServer { req ->
            val text = when (req.path) {
                "/update.meta.js" -> script("2.0", "/ignored", server.baseUrl + "/full.user.js", body = "")
                "/full.user.js" -> script("2.0", server.baseUrl + "/update.meta.js", body = "REMOTE_V2();")
                else -> return@MiniHttpServer MiniHttpServer.Response(404)
            }
            MiniHttpServer.Response(200, text.toByteArray())
        }.start()
        val store = store()
        val installed = store.install(script("1.0", server.baseUrl + "/update.meta.js"))!!.meta
        try {
            val result = runBlocking { store.checkAndInstallUpdate(installed, OkHttpClient()) }
            assertEquals(ScriptStore.UpdateStatus.UPDATED, result.status)
            assertEquals("2.0", store.find(installed.id)?.version)
            assertTrue(store.body(installed.id)!!.contains("REMOTE_V2();"))
            assertFalse(store.body(installed.id)!!.contains("MARKER_1.0"))
        } finally { server.close() }
    }

    @Test
    fun `meta 未声明下载地址时使用本地 downloadURL`() {
        lateinit var server: MiniHttpServer
        server = MiniHttpServer { req ->
            val text = if (req.path == "/update.meta.js") {
                script("2.0", server.baseUrl + "/update.meta.js", body = "")
            } else {
                script("2.0", server.baseUrl + "/update.meta.js", body = "LOCAL_FALLBACK();")
            }
            MiniHttpServer.Response(200, text.toByteArray())
        }.start()
        val store = store()
        val installed = store.install(script("1.0", server.baseUrl + "/update.meta.js", server.baseUrl + "/full.user.js"))!!.meta
        try {
            val result = runBlocking { store.checkAndInstallUpdate(installed, OkHttpClient()) }
            assertEquals(ScriptStore.UpdateStatus.UPDATED, result.status)
            assertTrue(store.body(installed.id)!!.contains("LOCAL_FALLBACK();"))
        } finally { server.close() }
    }

    @Test
    fun `只有 meta 或完整正文下载失败均不覆盖旧脚本`() {
        val server = MiniHttpServer { req ->
            when (req.path) {
                "/only.meta.js" -> MiniHttpServer.Response(200, script("2.0", "", body = "").toByteArray())
                else -> MiniHttpServer.Response(503)
            }
        }.start()
        val store = store()
        val old = script("1.0", server.baseUrl + "/only.meta.js", body = "KEEP_ORIGINAL();")
        val installed = store.install(old)!!.meta
        try {
            val noBody = runBlocking { store.checkAndInstallUpdate(installed, OkHttpClient()) }
            assertEquals(ScriptStore.UpdateStatus.FAILED, noBody.status)
            assertTrue(store.body(installed.id)!!.contains("KEEP_ORIGINAL();"))
            val failed = store.save(installed, old.replace("/only.meta.js", "/missing.meta.js"))
            val failedBody = runBlocking { store.checkAndInstallUpdate(failed, OkHttpClient()) }
            assertEquals(ScriptStore.UpdateStatus.FAILED, failedBody.status)
            assertTrue(store.body(installed.id)!!.contains("KEEP_ORIGINAL();"))
        } finally { server.close() }
    }

    @Test
    fun `更新下载期间删除不会复活`() = withSlowUpdate { store, installed, result, worker, release, server ->
        assertTrue(store.delete(installed.id))
        release.countDown()
        worker.join(5_000)
        assertFalse(worker.isAlive)
        assertEquals(ScriptStore.UpdateStatus.FAILED, result.get().status)
        assertEquals(0, store.count())
        assertNull(store.body(installed.id))
        server.close()
    }

    @Test
    fun `更新下载期间停用不重新启用`() = withSlowUpdate { store, installed, result, worker, release, server ->
        assertTrue(store.setEnabled(installed.id, false))
        release.countDown()
        worker.join(5_000)
        assertEquals(ScriptStore.UpdateStatus.FAILED, result.get().status)
        assertFalse(store.find(installed.id)!!.enabled)
        assertTrue(store.body(installed.id)!!.contains("MARKER_1.0"))
        server.close()
    }

    @Test
    fun `更新下载期间编辑不被旧响应覆盖`() = withSlowUpdate { store, installed, result, worker, release, server ->
        store.save(store.find(installed.id)!!, "LOCAL_EDIT();")
        release.countDown()
        worker.join(5_000)
        assertEquals(ScriptStore.UpdateStatus.FAILED, result.get().status)
        assertEquals("LOCAL_EDIT();", store.body(installed.id))
        assertEquals("1.0", store.find(installed.id)?.version)
        server.close()
    }

    private fun withSlowUpdate(test: (ScriptStore, UserScript, AtomicReference<ScriptStore.UpdateResult>, Thread, CountDownLatch, MiniHttpServer) -> Unit) {
        val store = store()
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        val server = MiniHttpServer { req ->
            arrived.countDown()
            release.await(5, TimeUnit.SECONDS)
            MiniHttpServer.Response(200, script("2.0", req.path, body = "STALE_REMOTE();").toByteArray())
        }.start()
        val installed = store.install(script("1.0", server.baseUrl + "/update.user.js"))!!.meta
        val result = AtomicReference<ScriptStore.UpdateResult>()
        val worker = thread(name = "slow-userscript-update") {
            result.set(runBlocking { store.checkAndInstallUpdate(installed, OkHttpClient()) })
        }
        try {
            assertTrue(arrived.await(3, TimeUnit.SECONDS))
            test(store, installed, result, worker, release, server)
        } finally {
            release.countDown()
            worker.join(5_000)
            server.close()
        }
    }
}
