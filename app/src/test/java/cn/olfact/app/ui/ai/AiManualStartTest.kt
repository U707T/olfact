package cn.olfact.app.ui.ai

import android.widget.EditText
import androidx.test.core.app.ApplicationProvider
import cn.olfact.ai.AiFacade
import cn.olfact.ai.AiProvider
import cn.olfact.ai.assistant.AssistantSessionSnapshot
import cn.olfact.ai.assistant.AssistantSessionTurn
import cn.olfact.ai.summarize.Prompts
import cn.olfact.app.MainActivity
import cn.olfact.app.data.AppSettings
import cn.olfact.app.nav.Nav
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentLinkedQueue

/** 真实会话 View + 本机假 OpenAI 服务：请求次数证明进入页面不会自动调用模型。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class AiManualStartTest {
    private lateinit var server: ServerSocket
    private val requests = ConcurrentLinkedQueue<String>()

    @Before
    fun setUp() {
        AppSettings.init(ApplicationProvider.getApplicationContext())
        AppSettings.reset()
        AiSessionStore.clear(ApplicationProvider.getApplicationContext())
        requests.clear()
        server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        Thread {
            while (!server.isClosed) {
                runCatching {
                    server.accept().use { socket ->
                        val input = socket.getInputStream()
                        val headerBytes = java.io.ByteArrayOutputStream()
                        while (true) {
                            val b = input.read()
                            if (b < 0) break
                            headerBytes.write(b)
                            val text = headerBytes.toString(Charsets.ISO_8859_1)
                            if (text.endsWith("\r\n\r\n")) break
                        }
                        val headerText = headerBytes.toString(Charsets.ISO_8859_1)
                        val contentLength = headerText.lineSequence()
                            .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                            ?.substringAfter(':')?.trim()?.toInt() ?: 0
                        val body = ByteArray(contentLength)
                        var offset = 0
                        while (offset < body.size) {
                            val read = input.read(body, offset, body.size - offset)
                            if (read < 0) break
                            offset += read
                        }
                        requests += String(body, 0, offset, Charsets.UTF_8)
                        val sse = "data: {\"choices\":[{\"delta\":{\"content\":\"测试回答\"},\"finish_reason\":\"stop\"}]}\n\n" +
                            "data: [DONE]\n\n"
                        val response = sse.toByteArray()
                        val output = socket.getOutputStream()
                        output.write(
                            ("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n" +
                                "Content-Length: ${response.size}\r\nConnection: close\r\n\r\n").toByteArray(),
                        )
                        output.write(response)
                        output.flush()
                    }
                }
            }
        }.apply {
            isDaemon = true
            name = "ai-manual-start-test"
            start()
        }
    }

    @After
    fun tearDown() {
        server.close()
        AiSessionStore.clear(ApplicationProvider.getApplicationContext())
        AppSettings.reset()
    }

    @Test
    fun summaryStartsOnlyOnClickAndNextInputIsChat() {
        val (activity, fragment) = open(AiMode.SUMMARY)
        assertEquals("进入总结只预填，不能请求", 0, requests.size)
        assertNotNull(findText(fragment.requireView(), "开始总结"))

        findText(fragment.requireView(), "开始总结")!!.performClick()
        awaitRequest(fragment, 1)
        val first = JSONObject(requests.first()).getJSONArray("messages")
        assertEquals(Prompts.directSummary("中文", 8), first.getJSONObject(0).getString("content"))
        assertEquals("总结当前网页", first.getJSONObject(first.length() - 1).getString("content"))

        findViews(fragment.requireView(), EditText::class.java).single().setText("继续追问")
        findViews(fragment.requireView(), android.widget.ImageView::class.java)
            .single { it.contentDescription == "发送" }.performClick()
        awaitRequest(fragment, 2)
        val second = JSONObject(requests.last()).getJSONArray("messages")
        assertTrue("首轮消费后必须走 CHAT 系统提示", second.getJSONObject(0).getString("content").contains("AI 助手"))
        assertEquals("继续追问", second.getJSONObject(second.length() - 1).getString("content"))
        activity.destroy()
    }

    @Test
    fun translationsWaitForExplicitStartAndKeepTranslationMode() {
        for (mode in listOf(AiMode.TRANSLATE_PAGE, AiMode.TRANSLATE_SELECTION)) {
            // 上一轮的会话会被持久化；新入口要按空会话进入，否则已有历史会正确抑制入口任务。
            AiSessionStore.clear(ApplicationProvider.getApplicationContext())
            val before = requests.size
            val (activity, fragment) = open(mode)
            assertEquals("进入 $mode 不得请求", before, requests.size)
            findText(fragment.requireView(), "开始翻译")!!.performClick()
            awaitRequest(fragment, before + 1)
            val messages = JSONObject(requests.last()).getJSONArray("messages")
            assertTrue(
                "$mode 发送不能退化成 CHAT",
                messages.getJSONObject(0).getString("content").contains("翻译"),
            )
            activity.destroy()
        }
    }

    @Test
    fun pendingSummarySurvivesRecreationWithoutRequest() {
        val (activity, original) = open(AiMode.SUMMARY)
        assertEquals(0, requests.size)
        activity.recreate()
        settle(activity.get())
        val restored = Nav.current() as AiAssistantFragment
        assertTrue(restored !== original)
        assertEquals("重建不能重新自动启动", 0, requests.size)
        assertNotNull(findText(restored.requireView(), "开始总结"))
        val input = findViews(restored.requireView(), EditText::class.java).single()
        assertEquals("总结当前网页", input.text.toString())

        findText(restored.requireView(), "开始总结")!!.performClick()
        awaitRequest(restored, 1)
        val messages = JSONObject(requests.first()).getJSONArray("messages")
        assertEquals(Prompts.directSummary("中文", 8), messages.getJSONObject(0).getString("content"))
        activity.destroy()
    }

    @Test
    fun restoredHistoryDoesNotSendDuplicateEntryTask() {
        AiSessionStore.save(
            ApplicationProvider.getApplicationContext(),
            AssistantSessionSnapshot(listOf(AssistantSessionTurn("旧问题", "旧回答"))),
        )
        val (activity, fragment) = open(AiMode.SUMMARY)
        assertEquals(0, requests.size)
        assertNull(findText(fragment.requireView(), "开始总结"))
        assertTrue(allTexts(fragment.requireView()).contains("旧回答"))
        activity.destroy()
    }

    private fun open(mode: AiMode): Pair<ActivityController<MainActivity>, AiAssistantFragment> {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        installProvider(activity.get())
        Nav.push(AiAssistantFragment.newInstance(mode, pageContext = "English article context"))
        settle(activity.get())
        return activity to (Nav.current() as AiAssistantFragment)
    }

    private fun installProvider(activity: MainActivity) {
        val provider = AiProvider(
            id = "manual-start-test",
            name = "本机测试",
            baseUrl = "http://127.0.0.1:${server.localPort}/v1",
            model = "test-model",
            maxTokens = 256,
        )
        AiFacade.get(activity).providers.upsert(provider)
        AiFacade.get(activity).providers.select(provider.id)
    }

    private fun settle(activity: MainActivity) {
        idleMain()
        activity.supportFragmentManager.executePendingTransactions()
        idleMain()
    }

    private fun awaitRequest(fragment: AiAssistantFragment, count: Int) {
        repeat(200) {
            idleMain()
            if (requests.size >= count && allTexts(fragment.requireView()).contains("测试回答")) return
            Thread.sleep(10)
        }
        assertEquals("只有显式点击之后才发出预期请求；界面=${allTexts(fragment.requireView())}", count, requests.size)
        assertTrue("固定 SSE 应完成：${allTexts(fragment.requireView())}", allTexts(fragment.requireView()).contains("测试回答"))
    }
}
