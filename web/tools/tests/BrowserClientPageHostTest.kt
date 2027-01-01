package cn.olfact.web.tools

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import cn.olfact.core.api.AdBlockHook
import cn.olfact.web.browser.BrowserClient
import cn.olfact.web.browser.BrowserConfig
import cn.olfact.web.browser.BrowserView
import cn.olfact.web.browser.SiteConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 站点级配置统一按「当前页面 host」查询的回归（平台边界替身；真机 WebView 行为以 CI/设备为准）。
 *
 * 旧实现把整条页面 URL 传给 `siteConfigProvider`，由 `SiteConfig.normalizeHost(fullUrl)` 归一。
 * 对普通 URL 结果相同，但 `https://host?x=1`（无路径）会归一成 `host?x=1`、带 userinfo 的
 * `https://user:pass@host/` 会截成 `user`，站点级「关闭广告拦截」等开关因此查不到。现在页面
 * 切换时缓存 `Page.host`，子资源请求与页面级判断都直接传 host（同时省掉每请求一次 URL 归一化）。
 */
class BrowserClientPageHostTest {

    private fun request(url: String): WebResourceRequest = object : WebResourceRequest {
        override val url: Uri = Uri.parse(url)
        override val isForMainFrame: Boolean = false
        override val method: String = "GET"
        override val requestHeaders: Map<String, String>? = emptyMap()
    }

    @Test
    fun `subresource requests pass page host to site config provider`() {
        val seen = ArrayList<String>()
        val view = WebView(Context())
        val client = BrowserClient(
            tabId = "tab",
            configProvider = { BrowserConfig() },
            siteConfigProvider = { value ->
                seen += value
                null
            }
        )
        client.onPageStarted(view, "https://page.example/watch?token=secret#part", null)
        client.shouldInterceptRequest(view, request("https://cdn.example/a.js"))
        client.shouldInterceptRequest(view, request("https://cdn.example/b.png"))
        assertEquals(listOf("page.example", "page.example"), seen)
        assertTrue("传给 provider 的必须是 host，不是整条 URL", seen.none { it.contains("://") || it.contains('/') })
    }

    @Test
    fun `page url without path or with userinfo still resolves by host`() {
        val seen = ArrayList<String>()
        val view = WebView(Context())
        val client = BrowserClient(
            tabId = "tab",
            configProvider = { BrowserConfig() },
            siteConfigProvider = { value ->
                seen += value
                null
            }
        )
        // 旧实现（整条 URL 交 normalizeHost）会得到 "page.example?x=1" 与 "user"，查不到站点配置。
        client.onPageStarted(view, "https://page.example?x=1", null)
        client.shouldInterceptRequest(view, request("https://cdn.example/a.js"))
        client.onPageStarted(view, "https://user:pass@page.example/watch", null)
        client.shouldInterceptRequest(view, request("https://cdn.example/b.js"))
        assertEquals(listOf("page.example", "page.example"), seen)
    }

    @Test
    fun `site adblock disabled by host skips blocking and cosmetic css`() {
        val blocked = ArrayList<String>()
        var cosmeticCalls = 0
        val hook = object : AdBlockHook {
            override fun shouldBlock(url: String, pageHost: String): Boolean {
                blocked += pageHost
                return true
            }

            override fun shouldBlock(url: String, pageHost: String, type: String): Boolean {
                blocked += pageHost
                return true
            }

            override fun cosmeticCss(pageHost: String): String {
                cosmeticCalls++
                return ".ad{display:none}"
            }

            override fun recordBlocked() {}
        }
        val view = BrowserView(Context())
        val client = BrowserClient(
            tabId = "tab",
            configProvider = { BrowserConfig() },
            adblock = hook,
            siteConfigProvider = { host -> SiteConfig(host = host, adBlockEnabled = false) }
        )
        client.onPageStarted(view, "https://page.example/watch", null)
        assertNull(
            "站点关闭拦截后不应短路子资源请求",
            client.shouldInterceptRequest(view, request("https://cdn.example/ads.js"))
        )
        assertTrue(blocked.isEmpty())
        client.onPageFinished(view, "https://page.example/watch")
        assertEquals("站点关闭拦截时也不注入元素隐藏 CSS", 0, cosmeticCalls)
    }

    @Test
    fun `site adblock enabled by host still blocks subresources`() {
        val blocked = ArrayList<String>()
        val hook = object : AdBlockHook {
            override fun shouldBlock(url: String, pageHost: String): Boolean = false
            override fun shouldBlock(url: String, pageHost: String, type: String): Boolean {
                blocked += "$pageHost|$type|$url"
                return true
            }

            override fun cosmeticCss(pageHost: String): String = ""
            override fun recordBlocked() {}
        }
        val view = WebView(Context())
        val client = BrowserClient(
            tabId = "tab",
            configProvider = { BrowserConfig() },
            adblock = hook,
            siteConfigProvider = { host -> SiteConfig(host = host, adBlockEnabled = true) }
        )
        client.onPageStarted(view, "https://page.example/watch", null)
        val response = client.shouldInterceptRequest(view, request("https://cdn.example/ads.js"))
        assertTrue("启用的站点拦截应返回拦截响应", response != null)
        assertEquals(1, blocked.size)
        assertTrue("拦截钩子仍应收到页面 host", blocked.single().startsWith("page.example|"))
    }
}
