package cn.olfact.web.browser

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserClientHistoryTest {

    private class RecordingEvents : BrowserEvents {
        val visited = ArrayList<Pair<String, String>>()

        override fun onPageVisited(url: String, title: String) {
            visited += url to title
        }

        override fun onTitleChanged(tabId: String, title: String) = Unit

        override fun onProgress(tabId: String, progress: Int) = Unit
    }

    private fun request(url: String, mainFrame: Boolean = true): WebResourceRequest =
        object : WebResourceRequest {
            override val url: Uri = Uri.parse(url)
            override val isForMainFrame: Boolean = mainFrame
            override val method: String = "GET"
            override val requestHeaders: Map<String, String>? = emptyMap()
        }

    private val errors = ArrayList<String>()

    private fun client(events: RecordingEvents, incognito: Boolean = false) = BrowserClient(
        tabId = "tab",
        configProvider = { BrowserConfig() },
        incognito = incognito,
        events = events,
        onError = { code, _, url -> errors += "$code $url" }
    )

    @Test
    fun `successful main frame visit is recorded once`() {
        val events = RecordingEvents()
        val client = client(events)
        val view = WebView(Context())

        client.onPageStarted(view, "https://example.com/a", null)
        client.onPageFinished(view, "https://example.com/a")

        assertEquals(listOf("https://example.com/a" to "page title"), events.visited)
    }

    @Test
    fun `failed main frame navigation is not recorded as a visit`() {
        val events = RecordingEvents()
        val client = client(events)
        val view = WebView(Context())

        client.onPageStarted(view, "https://wrong.invalid/", null)
        client.onReceivedError(
            view,
            request("https://wrong.invalid/"),
            WebResourceError(-2, "ERR_NAME_NOT_RESOLVED")
        )
        // Chromium 在错误页之后仍会回调 onPageFinished。
        client.onPageFinished(view, "https://wrong.invalid/")

        assertEquals(emptyList<Pair<String, String>>(), events.visited)
        assertEquals(listOf("-2 https://wrong.invalid/"), errors)
    }

    @Test
    fun `subresource errors do not suppress history for the successful page`() {
        val events = RecordingEvents()
        val client = client(events)
        val view = WebView(Context())

        client.onPageStarted(view, "https://example.com/", null)
        client.onReceivedError(
            view,
            request("https://cdn.example.com/missing.js", mainFrame = false),
            WebResourceError(-2, "ERR_NAME_NOT_RESOLVED")
        )
        client.onPageFinished(view, "https://example.com/")

        assertEquals(listOf("https://example.com/" to "page title"), events.visited)
        assertEquals(emptyList<String>(), errors)
    }

    @Test
    fun `navigation after a failed load records the successful page`() {
        val events = RecordingEvents()
        val client = client(events)
        val view = WebView(Context())

        client.onPageStarted(view, "https://wrong.invalid/", null)
        client.onReceivedError(view, request("https://wrong.invalid/"), WebResourceError(-2, "offline"))
        client.onPageFinished(view, "https://wrong.invalid/")
        client.onPageStarted(view, "https://example.com/ok", null)
        client.onPageFinished(view, "https://example.com/ok")

        assertEquals(listOf("https://example.com/ok" to "page title"), events.visited)
    }

    @Test
    fun `incognito visits stay unrecorded even after success`() {
        val events = RecordingEvents()
        val client = client(events, incognito = true)
        val view = WebView(Context())

        client.onPageStarted(view, "https://example.com/", null)
        client.onPageFinished(view, "https://example.com/")

        assertEquals(emptyList<Pair<String, String>>(), events.visited)
    }
}
