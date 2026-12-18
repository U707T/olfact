package cn.olfact.core.script

import cn.olfact.core.api.DownloadCenter
import cn.olfact.core.api.DownloadTask
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * rc28 F 组：GM_download 参数校验与入队（纯 JVM，不碰 Android / 真实下载器）。
 */
class GmDownloadBridgeTest {

    private class FakeCenter(
        private val fail: Boolean = false
    ) : DownloadCenter {
        data class Call(
            val url: String,
            val name: String?,
            val pageUrl: String,
            val referer: String,
            val headers: Map<String, String>
        )

        val calls = ArrayList<Call>()

        override fun enqueue(
            url: String,
            name: String?,
            pageUrl: String,
            referer: String,
            userAgent: String?,
            mimeType: String?,
            headers: Map<String, String>
        ) {
            if (fail) throw IllegalStateException("磁盘已满")
            calls.add(Call(url, name, pageUrl, referer, headers))
        }

        override fun tasks(): List<DownloadTask> = emptyList()
        override fun pause(id: String) = Unit
        override fun resume(id: String) = Unit
        override fun remove(id: String, deleteFile: Boolean) = Unit
        override fun clearFinished() = Unit
        override val changes: Flow<Unit> = emptyFlow()
    }

    @Test
    fun `缺少 url 时返回错误文案而不是抛异常`() {
        val error = ScriptDownloadBridge.enqueueFromJson("""{"name":"a.mp4"}""", FakeCenter())
        assertNotNull(error)
        assertTrue(error!!.contains("url"))
    }

    @Test
    fun `只接受 http 与 https 直链`() {
        val blob = ScriptDownloadBridge.enqueueFromJson("""{"url":"blob:https://x.test/1"}""", FakeCenter())
        assertTrue(blob.orEmpty().contains("http"))
        val ftp = ScriptDownloadBridge.enqueueFromJson("""{"url":"ftp://x.test/a.mp4"}""", FakeCenter())
        assertTrue(ftp.orEmpty().contains("http"))
        val data = ScriptDownloadBridge.enqueueFromJson("""{"url":"data:text/plain,hi"}""", FakeCenter())
        assertTrue(data.orEmpty().contains("http"))
    }

    @Test
    fun `合法参数入队并带 name referer headers`() {
        val center = FakeCenter()
        val details = """
            {
              "url": "https://cdn.example/video.mp4",
              "name": "我的视频.mp4",
              "pageUrl": "https://site.example/watch/1",
              "referer": "https://site.example/watch/1",
              "headers": {"Cookie": "sid=1", "X-Test": "ok"}
            }
        """.trimIndent()
        val error = ScriptDownloadBridge.enqueueFromJson(details, center)
        assertNull("入队成功不能返回错误", error)
        val call = center.calls.single()
        assertEquals("https://cdn.example/video.mp4", call.url)
        assertEquals("我的视频.mp4", call.name)
        assertEquals("https://site.example/watch/1", call.pageUrl)
        assertEquals("https://site.example/watch/1", call.referer)
        assertEquals("sid=1", call.headers["Cookie"])
    }

    @Test
    fun `没有下载服务时返回错误字符串`() {
        val error = ScriptDownloadBridge.enqueueFromJson("""{"url":"https://cdn.example/a.mp4"}""", null)
        assertNotNull(error)
        assertTrue(error!!.contains("下载服务"))
    }

    @Test
    fun `下载中心抛异常时转成错误文案`() {
        val error = ScriptDownloadBridge.enqueueFromJson(
            """{"url":"https://cdn.example/a.mp4"}""",
            FakeCenter(fail = true)
        )
        assertTrue(error.orEmpty().contains("磁盘已满"))
    }

    @Test
    fun `文件名去掉路径与控制字符`() {
        assertEquals("a.mp4", ScriptDownloadBridge.sanitizeName("../../etc/a.mp4"))
        assertEquals("b.mp4", ScriptDownloadBridge.sanitizeName("C:\\tmp\\b.mp4"))
        assertNull(ScriptDownloadBridge.sanitizeName(".."))
        assertNull(ScriptDownloadBridge.sanitizeName("   "))
        assertNull(ScriptDownloadBridge.sanitizeName(null))
        assertEquals(120, ScriptDownloadBridge.sanitizeName("x".repeat(300))!!.length)
    }

    @Test
    fun `非字符串 header 被忽略`() {
        val center = FakeCenter()
        val parsed = ScriptDownloadBridge.parse(
            """{"url":"https://cdn.example/a","headers":{"A":"1","B":2,"C":null}}"""
        )
        assertTrue(parsed is ScriptDownloadBridge.ParseResult.Ok)
        assertEquals(mapOf("A" to "1"), (parsed as ScriptDownloadBridge.ParseResult.Ok).request.headers)
        ScriptDownloadBridge.enqueueFromJson("""{"url":"https://cdn.example/a"}""", center)
        assertEquals(1, center.calls.size)
    }

    @Test
    fun `页面地址缺省时用当前页兜底`() {
        val parsed = ScriptDownloadBridge.parse(
            """{"url":"https://cdn.example/a.mp4"}""",
            fallbackPageUrl = "https://page.example/1"
        ) as ScriptDownloadBridge.ParseResult.Ok
        assertEquals("https://page.example/1", parsed.request.pageUrl)
        assertEquals("https://page.example/1", parsed.request.referer)
    }
}
