package cn.olfact.core.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeShortcutIconExtractorTest {

    @Test
    fun extractsIconLinksResolvesRelativeUrlsAndKeepsPriority() {
        val html = """
            <html><head>
              <link rel="icon" href="/favicon-32.png" sizes="32x32">
              <link rel="apple-touch-icon" href="//cdn.example.com/apple.png" sizes="180x180">
              <link rel="stylesheet" href="/site.css">
              <link rel="shortcut icon" href="https://static.example.com/shortcut.ico">
              <link rel="mask-icon" href="/mask.svg">
              <link rel="icon" type="image/svg+xml" href="/favicon.svg">
              <link rel="alternate icon" type="image/png" href="/favicon.png">
              <meta property="og:image" content="/social.jpg">
            </head></html>
        """.trimIndent()
        val list = HomeShortcutIconExtractor.extract(html, "https://example.com/a/b?q=1")
        assertEquals(
            listOf(
                "https://cdn.example.com/apple.png",
                "https://example.com/favicon-32.png",
                "https://static.example.com/shortcut.ico",
                "https://example.com/favicon.png",
                "https://example.com/favicon.ico"
            ),
            list.map { it.url }
        )
        assertFalse("SVG / mask-icon 无法用 BitmapFactory 预览，不应进入候选", list.any { it.url.endsWith(".svg") })
        assertTrue(list[0].title.contains("Apple"))
        assertTrue(list[1].title.contains("32x32"))
        assertTrue(list[3].title.contains("PNG"))
        assertTrue(list.last().title.contains("favicon.ico"))
    }

    @Test
    fun svgOnlyIconFallsBackToRasterFaviconInsteadOfBrokenPreview() {
        // GitHub 首页的真实声明形态：PNG + SVG 两种 favicon，外加 SVG mask-icon。
        val html = """
            <link rel="fluid-icon" href="https://github.com/fluidicon.png" title="GitHub">
            <link rel="mask-icon" href="https://github.githubassets.com/assets/pinned-octocat-093da3e6fa40.svg" color="#000000">
            <link rel="alternate icon" class="js-site-favicon" type="image/png" href="https://github.githubassets.com/favicons/favicon.png">
            <link rel="icon" class="js-site-favicon" type="image/svg+xml" href="https://github.githubassets.com/favicons/favicon.svg" data-base-href="https://github.githubassets.com/favicons/favicon">
            <meta name="twitter:image" content="https://images.example/OG_image.jpg">
        """.trimIndent()
        val list = HomeShortcutIconExtractor.extract(html, "https://github.com/")
        assertEquals(
            listOf("https://github.githubassets.com/favicons/favicon.png", "https://github.com/favicon.ico"),
            list.map { it.url }
        )
        assertTrue(list.first().title.contains("PNG"))
    }

    @Test
    fun ignoresUnsafeSchemesAndEntitiesAreDecoded() {
        val html = """
            <link rel='icon' href='data:image/png;base64,AAAA'>
            <link rel="icon" href="javascript:alert(1)">
            <link rel="apple-touch-icon" href="/i.png?x=1&amp;y=2">
        """.trimIndent()
        val list = HomeShortcutIconExtractor.extract(html, "https://example.com/")
        assertEquals("https://example.com/i.png?x=1&y=2", list.first().url)
        assertFalse(list.any { it.url.startsWith("data:") || it.url.startsWith("javascript:") })
    }

    @Test
    fun deduplicatesSameUrlAndFallsBackWithoutHtml() {
        val list = HomeShortcutIconExtractor.extract(
            """<link rel="icon" href="/favicon.ico"><link rel="shortcut icon" href="/favicon.ico">""",
            "https://example.com/path/to/page"
        )
        assertEquals(1, list.size)
        assertEquals("https://example.com/favicon.ico", list.single().url)
        val empty = HomeShortcutIconExtractor.extract(null, "https://example.com/path")
        assertEquals("https://example.com/favicon.ico", empty.single().url)
        assertTrue(HomeShortcutIconExtractor.extract("", "").isEmpty())
    }

    @Test
    fun ogImageOnlyAppearsWhenPageHasNoExplicitIcon() {
        val html = """<meta property="og:image" content="https://cdn.example.com/cover.jpg">"""
        val list = HomeShortcutIconExtractor.extract(html, "https://example.com/")
        assertTrue(list.any { it.url == "https://cdn.example.com/cover.jpg" })
        // 有显式 icon 时不再把大图当图标候选。
        val withIcon = """<link rel="icon" href="/i.png">$html"""
        assertFalse(
            HomeShortcutIconExtractor.extract(withIcon, "https://example.com/")
                .any { it.url.contains("cover.jpg") }
        )
    }
}
