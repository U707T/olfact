package cn.olfact.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI
import java.util.Locale
import java.util.Random

/**
 * `HistoryStore` 的可记录 URL 判定回归。
 *
 * 性能优化把旧的 `java.net.URI(url).scheme ?: 冒号前缀` 换成「冒号前缀白名单」；
 * 这里用**旧实现原样**做参照，对固定边界样例 + 随机拼接串逐例比对，确保 scheme 大小写、
 * `file:`、空白/非 ASCII/异常转义、超长 URL 等语义完全一致。
 */
class HistoryUrlRuleTest {

    /** 优化前的旧实现，作为等价性参照保留。 */
    private fun legacyRecordable(url: String): Boolean {
        if (url.isBlank() || url.length > 16_384) return false
        val scheme = runCatching { URI(url).scheme }.getOrNull()
            ?: url.substringBefore(':', "").takeIf { it.isNotBlank() }
        return scheme?.lowercase(Locale.ROOT) in setOf("http", "https", "file")
    }

    private val edgeCases = listOf(
        "https://example.com/a",
        "http://example.com",
        "HTTPS://Example.COM/Path?q=1#f",
        "file:///sdcard/a.html",
        "FILE://host/share",
        "file:",
        "file",
        "filex:",
        "ftp://example.com/x",
        "javascript:alert(1)",
        "data:text/html,hi",
        "mailto:a@b.c",
        "about:blank",
        "chrome://settings",
        "intent://x",
        "//example.com",
        "example.com/path",
        "http",
        "http:",
        ":http",
        ":",
        "http://",
        "https:",
        " http://example.com",
        "http://exa mple.com",
        "https://example.com/中文",
        "https://example.com/%ZZ",
        "HTTP://x",
        "http ://x",
        "1http://x",
        "h-t+t.p://x",
        "http\u0000://x",
        "http\t://x",
        "http\n://x",
        "htt p://x",
        "http\u00e9://x",
        "https://example.com/?a=1&b=2",
        "https://example.com#frag",
        "a:b",
        "a:",
        "http:foo",
        "http+unix://%2Ftmp%2Fsock",
        "https://example.com/" + "a".repeat(20_000),
        "https://example.com/" + "a".repeat(16_300),
        ""
    )

    @Test
    fun fixedEdgeCasesMatchLegacyUriRule() {
        edgeCases.forEach { url ->
            assertEquals("url=${url.take(80)}", legacyRecordable(url), isRecordableHistoryUrl(url))
        }
        assertFalse(isRecordableHistoryUrl("   "))
        assertFalse(isRecordableHistoryUrl(""))
        assertFalse(isRecordableHistoryUrl("https://example.com/" + "a".repeat(16_384)))
        assertTrue(isRecordableHistoryUrl("https://example.com/" + "a".repeat(16_300)))
    }

    @Test
    fun randomizedStringsMatchLegacyUriRule() {
        val random = Random(20270102L)
        val pieces = listOf(
            "http", "https", "HTTP", "HTTPS", "file", "FILE", "ftp", "javascript", "data",
            ":", "//", "/", " ", "\t", "\n", "example.com", "a", "1", "中", "é", "%", "%20", "%ZZ",
            "?", "#", "-", "+", ".", "@", "[", "]", "\\", "|", "~", ""
        )
        val generated = (0 until 4000).map {
            buildString {
                repeat(1 + random.nextInt(9)) { append(pieces[random.nextInt(pieces.size)]) }
            }
        }
        val all = edgeCases + generated
        all.forEach { url ->
            val expected = legacyRecordable(url)
            val actual = isRecordableHistoryUrl(url)
            assertEquals("url=$url", expected, actual)
        }
    }
}
