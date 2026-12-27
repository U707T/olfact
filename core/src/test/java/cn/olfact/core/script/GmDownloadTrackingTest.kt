package cn.olfact.core.script

import cn.olfact.core.api.DownloadCenter
import cn.olfact.core.api.DownloadState
import cn.olfact.core.api.DownloadTask
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/**
 * GM_download 跟踪：onloadstart / onprogress / onload / onerror / onabort 与 abort 取消。
 * 纯 JVM，用假的 DownloadCenter 推任务状态。
 */
class GmDownloadTrackingTest {

    private class FakeDownloadCenter : DownloadCenter {
        private val lock = Any()
        private var nextId = 0
        private val items = ArrayList<DownloadTask>()
        val removed = ArrayList<Pair<String, Boolean>>()

        override fun enqueue(
            url: String,
            name: String?,
            pageUrl: String,
            referer: String,
            userAgent: String?,
            mimeType: String?,
            headers: Map<String, String>
        ) {
            synchronized(lock) {
                val id = "task-${++nextId}"
                items.add(
                    DownloadTask(
                        id = id,
                        name = name ?: url.substringAfterLast('/'),
                        url = url,
                        state = DownloadState.QUEUED,
                        pageUrl = pageUrl
                    )
                )
            }
        }

        override fun tasks(): List<DownloadTask> = synchronized(lock) { items.toList() }

        override fun pause(id: String) = Unit
        override fun resume(id: String) = Unit
        override fun remove(id: String, deleteFile: Boolean) {
            synchronized(lock) {
                removed.add(id to deleteFile)
                items.removeAll { it.id == id }
            }
        }

        override fun clearFinished() = Unit
        override val changes: Flow<Unit> = MutableStateFlow(Unit)

        fun update(id: String, transform: (DownloadTask) -> DownloadTask) = synchronized(lock) {
            val index = items.indexOfFirst { it.id == id }
            if (index >= 0) items[index] = transform(items[index])
        }
    }

    private fun args(vararg items: JsonElement): String = JsonArray(items.toList()).toString()

    /** 页面侧 `__async` 传的是对象数组：rawArg(0) 是 details 对象本身，不是 JSON 字符串。 */
    private fun detailsArg(json: String): String = "[$json]"

    private fun waitFor(timeoutMs: Long = 5000, hit: () -> String?): String? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            hit()?.let { return it }
            Thread.sleep(30)
        }
        return null
    }

    private fun <T> withBridge(block: (GmBridge, MutableList<String>) -> T): T {
        val dir = Files.createTempDirectory("olfact-gm-download").toFile()
        val events = CopyOnWriteArrayList<String>()
        val bridge = GmBridge(
            values = GmValueStore(dir),
            http = OkHttpClient(),
            emit = { events.add(it) }
        )
        try {
            return block(bridge, events)
        } finally {
            bridge.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun `成功下载按 loadstart progress onload 顺序回传`() = withBridge { bridge, events ->
        val center = FakeDownloadCenter()
        bridge.downloadCenter = { center }
        val details = """{"url":"https://cdn.example/a.mp4","name":"a.mp4","pageUrl":"https://site.example/1"}"""
        val raw = bridge.dispatch(
            "s1", "call-1", "download", detailsArg(details),
            emit = { events.add(it) }
        )
        assertEquals("入队成功应返回空串", "", raw)

        val start = waitFor { events.firstOrNull { it.contains("__olfactGmEvent") && it.contains("""readyState\":1""") } }
        assertNotNull("入队后应回传 onloadstart", start)
        val task = center.tasks().single()
        center.update(task.id) { it.copy(state = DownloadState.RUNNING, doneBytes = 40, totalBytes = 100) }
        val progress = waitFor {
            events.firstOrNull { it.contains("__olfactGmEvent") && it.contains("""readyState\":3""") }
        }
        assertNotNull("运行中应回传 onprogress", progress)
        assertTrue(progress!!.contains("""loaded\":40"""))
        assertTrue(progress.contains("""total\":100"""))
        assertTrue(progress.contains("""lengthComputable\":true"""))

        center.update(task.id) { it.copy(state = DownloadState.DONE, doneBytes = 100, totalBytes = 100) }
        val finish = waitFor { events.firstOrNull { it.contains("__olfactGmResolve") } }
        assertNotNull("完成后应回传 onload", finish)
        assertTrue(finish!!.contains("\"call-1\""))
        assertFalse("成功结果不能带 error", finish.contains("error"))
        assertTrue(events.indexOf(start) < events.indexOf(progress))
        assertTrue(events.indexOf(progress) < events.indexOf(finish))
        assertTrue(waitFor { if (bridge.pendingDownloadCount() == 0) "ok" else null } != null)
    }

    @Test
    fun `失败任务回传 onerror 与错误文案`() = withBridge { bridge, events ->
        val center = FakeDownloadCenter()
        bridge.downloadCenter = { center }
        bridge.dispatch(
            "s1", "call-2", "download", detailsArg("""{"url":"https://cdn.example/b.zip"}"""),
            emit = { events.add(it) }
        )
        val task = center.tasks().single()
        center.update(task.id) { it.copy(state = DownloadState.RUNNING, doneBytes = 5, totalBytes = 50) }
        center.update(task.id) { it.copy(state = DownloadState.FAILED, error = "连接断开") }
        val finish = waitFor { events.firstOrNull { it.contains("__olfactGmResolve") } }
        assertNotNull("失败应回传 onerror", finish)
        assertTrue(finish!!.contains("error"))
        assertTrue(finish.contains("连接断开"))
        assertTrue(waitFor { if (bridge.pendingDownloadCount() == 0) "ok" else null } != null)
    }

    @Test
    fun `abort 取消已入队下载并回传 onabort`() = withBridge { bridge, events ->
        val center = FakeDownloadCenter()
        bridge.downloadCenter = { center }
        val emit: (String) -> Unit = { events.add(it) }
        bridge.dispatch(
            "s1", "call-3", "download", detailsArg("""{"url":"https://cdn.example/big.zip"}"""),
            emit = emit
        )
        val task = center.tasks().single()
        // 入队后立刻 abort（此时轮询线程可能还没发现任务 id）：轮询线程仍应把任务移除。
        bridge.dispatch("s1", "", "downloadAbort", args(JsonPrimitive("call-3")), emit = emit)
        val abortEvent = waitFor {
            events.firstOrNull { it.contains("__olfactGmEvent") && it.contains("aborted") }
        }
        assertNotNull("abort 后应回传 onabort", abortEvent)
        val removed = waitFor { if (center.removed.isNotEmpty()) "ok" else null }
        assertNotNull("abort 应移除下载队列记录", removed)
        assertEquals(task.id, center.removed.single().first)
        assertFalse("abort 只删记录不删文件", center.removed.single().second)
        assertTrue(waitFor { if (bridge.pendingDownloadCount() == 0) "ok" else null } != null)
        // 取消后不再回传最终结果。
        Thread.sleep(400)
        assertTrue(events.none { it.contains("__olfactGmResolve") })
    }

    @Test
    fun `重名任务已完成后再次下载不会误匹配旧记录`() = withBridge { bridge, events ->
        val center = FakeDownloadCenter()
        bridge.downloadCenter = { center }
        val emit: (String) -> Unit = { events.add(it) }
        val details = """{"url":"https://cdn.example/same.mp4"}"""
        // 先放一条同 URL 的旧完成记录。
        center.enqueue(details, null, "", "", null, null, emptyMap())
        val old = center.tasks().single()
        center.update(old.id) { it.copy(state = DownloadState.DONE, doneBytes = 1, totalBytes = 1) }

        bridge.dispatch("s1", "call-4", "download", detailsArg(details), emit = emit)
        val fresh = center.tasks().first { it.id != old.id }
        // 新任务仍在排队，不能因为旧记录 DONE 就立刻回调 onload。
        Thread.sleep(500)
        assertTrue("旧完成记录不能触发本次 onload", events.none { it.contains("__olfactGmResolve") })
        center.update(fresh.id) { it.copy(state = DownloadState.DONE, doneBytes = 2, totalBytes = 2) }
        val finish = waitFor { events.firstOrNull { it.contains("__olfactGmResolve") } }
        assertNotNull(finish)
        assertTrue(finish!!.contains("same.mp4"))
    }

    @Test
    fun `参数非法时异步调用回传 onerror 且同步返回错误文案`() = withBridge { bridge, events ->
        val center = FakeDownloadCenter()
        bridge.downloadCenter = { center }
        val raw = bridge.dispatch(
            "s1", "call-bad", "download", detailsArg("""{"url":"ftp://x.test/a"}"""),
            emit = { events.add(it) }
        )
        assertTrue(raw.contains("http"))
        val finish = waitFor { events.firstOrNull { it.contains("__olfactGmResolve") } }
        assertNotNull("校验失败也要让页面拿到 onerror", finish)
        assertTrue(finish!!.contains("error"))
        assertTrue(center.tasks().isEmpty())
        assertEquals(0, bridge.pendingDownloadCount())
    }

    @Test
    fun `prelude 的 GM_download 使用异步事件与真实 abort`() = withBridge { bridge, _ ->
        val js = bridge.wrap(UserScript(id = "dl", name = "dl-test"), "void 0;")
        assertTrue(js.contains("""__async("download""""))
        assertTrue(js.contains("""__call("downloadAbort""""))
        assertTrue(js.contains("onloadstart"))
        assertTrue(js.contains("onprogress"))
        assertTrue(js.contains("onabort"))
        assertFalse(js.contains("下载中心没有取消接口"))
    }
}
