package cn.olfact.app.ui.shortcut

import android.os.Looper
import android.content.Context
import android.graphics.Bitmap
import android.view.View
import androidx.test.core.app.ApplicationProvider
import cn.olfact.core.home.HomeShortcutIconCandidate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket

/**
 * 从网址提取 icon 的真实链路：本地 HTTP 服务（含 302）→ HTML 解析 → 候选 → 选择回调。
 * 不访问外网；图标预览使用非 http URL 让 Shared loader 走同步失败降级，避免测试网络抖动。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class ShortcutIconPipelineTest {

    private var server: ServerSocket? = null

    @After
    fun tearDown() {
        runCatching { server?.close() }
        server = null
    }

    @Test
    fun fetchCandidatesFollowsRedirectAndParsesPageIcons() {
        val html = """
            <html><head>
              <link rel="apple-touch-icon" href="/apple.png" sizes="180x180">
              <link rel="icon" href="/favicon.png">
            </head></html>
        """.trimIndent()
        val port = startServer(html)
        val base = "http://127.0.0.1:$port"
        val list = ShortcutIconFetcher.fetch("$base/redirect")
        assertEquals(
            listOf(
                "$base/apple.png",
                "$base/favicon.png",
                "$base/favicon.ico",
                "$base/apple-touch-icon.png",
                "$base/apple-touch-icon-precomposed.png"
            ),
            list.map { it.url }
        )
    }

    @Test
    fun validateDropsBrokenCandidatesAndSortsByRealResolution() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val small = png(16, 16)
        val big = png(64, 64)
        val port = startServer("", extra = mapOf("/small.png" to small, "/big.png" to big))
        val base = "http://127.0.0.1:$port"
        val candidates = listOf(
            HomeShortcutIconCandidate("$base/small.png", "小图"),
            HomeShortcutIconCandidate("$base/missing.png", "不存在"),
            HomeShortcutIconCandidate("$base/big.png", "大图")
        )
        val valid = ShortcutIconFetcher.validate(context, candidates, "$base/page")
        // 有更大的候选时，16×16 的小图标会被过滤（选中后首页会糊成一团）。
        assertEquals(listOf("$base/big.png"), valid.map { it.url })
        assertEquals(64, valid[0].width)
        assertTrue("真实分辨率应写进标题", valid[0].title.contains("64×64"))
        // 整页只有小图标时仍然返回（总比没有强）。
        val onlySmall = ShortcutIconFetcher.validate(
            context,
            listOf(HomeShortcutIconCandidate("$base/small.png", "小图")),
            "$base/page"
        )
        assertEquals(listOf("$base/small.png"), onlySmall.map { it.url })
    }

    @Test
    fun pickerDeliversSelectedCandidateAndDismisses() {
        val activity = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val png = ByteArrayOutputStream().use { out ->
            Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                .compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
        val port = startServer("", png)
        var picked: String? = null
        val candidate = HomeShortcutIconCandidate("http://127.0.0.1:$port/icon.png", "站点图标 · 64×64")
        val dialog = ShortcutIconPicker.show(activity, "https://example.com", listOf(candidate)) {
            picked = it
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(dialog.isShowing)
        val row = dialog.window!!.decorView.findViewWithTag<View>(
            ShortcutIconPicker.TAG_ROW_PREFIX + "0"
        )!!
        assertNotNull("每个候选都应带可点击行", row)
        var attempts = 0
        while (!row.isEnabled && attempts < 60) {
            Thread.sleep(50)
            shadowOf(Looper.getMainLooper()).idle()
            attempts++
        }
        assertTrue("预览加载成功后候选才可点选", row.isEnabled)
        row.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(candidate.url, picked)
        assertFalse("采用后选择器应关闭", dialog.isShowing)
    }

    private fun png(width: Int, height: Int): ByteArray =
        ByteArrayOutputStream().use { out ->
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                .compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }

    /** 不依赖 com.sun.net.httpserver（Android 编译类路径不可见），用最小 HTTP/1.1 假服务。 */
    private fun startServer(
        html: String,
        iconPng: ByteArray? = null,
        extra: Map<String, ByteArray> = emptyMap()
    ): Int {
        val socket = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        socket.soTimeout = 5_000
        server = socket
        Thread {
            while (!socket.isClosed) {
                try {
                    socket.accept().use { client ->
                        val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.US_ASCII))
                        val requestLine = reader.readLine().orEmpty()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val path = requestLine.split(" ").getOrNull(1).orEmpty()
                        val out = BufferedOutputStream(client.getOutputStream())
                        val extraBody = extra[path]
                        when {
                            extraBody != null -> {
                                out.write(
                                    ("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\n" +
                                        "Content-Length: ${extraBody.size}\r\nConnection: close\r\n\r\n")
                                        .toByteArray()
                                )
                                out.write(extraBody)
                            }
                            path == "/redirect" -> {
                                out.write(
                                    "HTTP/1.1 302 Found\r\nLocation: /page\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                        .toByteArray()
                                )
                            }
                            path == "/page" -> {
                                val body = html.toByteArray(Charsets.UTF_8)
                                out.write(
                                    ("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=UTF-8\r\n" +
                                        "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n")
                                        .toByteArray()
                                )
                                out.write(body)
                            }
                            path == "/icon.png" -> {
                                val body = iconPng ?: ByteArray(0)
                                out.write(
                                    ("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\n" +
                                        "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n")
                                        .toByteArray()
                                )
                                out.write(body)
                            }
                            else -> {
                                out.write(
                                    "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                        .toByteArray()
                                )
                            }
                        }
                        out.flush()
                    }
                } catch (_: Throwable) {
                    if (socket.isClosed) break
                }
            }
        }.apply { isDaemon = true; name = "shortcut-icon-test-server" }.start()
        return socket.localPort
    }
}
