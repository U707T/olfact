package cn.olfact.ai

import cn.olfact.ai.summarize.ReadabilityExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadabilityExtractorTest {

    private val html = """
        <html>
        <head>
          <title>测试文章 - 示例站</title>
          <meta property="og:site_name" content="示例站">
          <style>body{color:red}</style>
          <script>var x = "<p>假段落</p>";</script>
        </head>
        <body>
          <nav>首页 关于 登录</nav>
          <article>
            <h1>真正的标题</h1>
            <p>第一段正文，包含足够多的字符来通过长度门槛，用于测试正文抽取是否正常工作。</p>
            <p>第二段正文，同样包含足够多的字符，确保打分时会保留这一段落。</p>
            <p>短</p>
          </article>
          <footer>版权所有</footer>
        </body>
        </html>
    """.trimIndent()

    @Test
    fun `抽取标题与正文`() {
        val article = ReadabilityExtractor.extract(html, "https://example.com/a")
        assertEquals("测试文章 - 示例站", article.title)
        assertEquals("示例站", article.siteName)
        assertTrue(article.text.contains("第一段正文"))
        assertTrue(article.text.contains("第二段正文"))
        assertFalse("script 内容不应出现", article.text.contains("假段落"))
        assertFalse("导航不应出现", article.text.contains("登录"))
        assertFalse("页脚不应出现", article.text.contains("版权所有"))
        assertFalse("过短段落应被丢弃", article.text.contains("短"))
    }

    @Test
    fun `没有 p 标签时退回全文`() {
        val article = ReadabilityExtractor.extract("<html><body><div>纯文本内容</div></body></html>")
        assertTrue(article.text.contains("纯文本内容"))
    }

    @Test
    fun `短段落正文不会被唯一的长邮箱段落挤掉`() {
        val html = """
            <html><head><title>九三阅兵完整视频（收藏版）</title></head><body>
            <div class="article">
              <p>转存！骄傲！</p>
              <p>阅兵完整视频来了</p>
              <p class="videoP"><div class="video-js vjs-paused" role="region" aria-label="Video Player">
                <video src="https://media.bjnews.com.cn/video/out/x.m3u8"></video>
                <span class="vjs-control-text">Video Player is loading.</span>
                <span>Play Video Play Mute Current Time 0:00 / Duration 54:13</span>
              </div></p>
              <p>Beginning of dialog window. Escape will cancel and close the window.</p>
              <p>End of dialog window.</p>
              <p>今天的中国</p>
              <p>江山壮丽、人民豪迈</p>
              <p>更无惧任何风浪</p>
              <p>让我们一起铭记历史</p>
              <p>从伟大胜利走向伟大复兴</p>
              <p>编辑 辛婧</p>
              <p>新京报报料邮箱：82708677@bjnews.com.cn</p>
            </div>
            </body></html>
        """.trimIndent()
        val article = ReadabilityExtractor.extract(html, "https://m.bjnews.com.cn/detail/1756872866129887.html")
        assertTrue("短正文应保留：${article.text}", article.text.contains("转存！骄傲！"))
        assertTrue("短正文应保留：${article.text}", article.text.contains("阅兵完整视频来了"))
        assertTrue("短正文应保留：${article.text}", article.text.contains("今天的中国"))
        assertTrue("短正文应保留：${article.text}", article.text.contains("江山壮丽、人民豪迈"))
        assertTrue("短正文应保留：${article.text}", article.text.contains("从伟大胜利走向伟大复兴"))
        assertTrue("长邮箱段落也不应丢：${article.text}", article.text.contains("新京报报料邮箱"))
        assertFalse("video 标签不应出现在正文：${article.text}", article.text.contains("<video"))
        assertFalse("Video.js 控件文案不应进入正文：${article.text}", article.text.contains("Video Player is loading"))
        assertFalse("Video.js 弹窗无障碍文案不应进入正文：${article.text}", article.text.contains("dialog window"))
    }

    @Test
    fun `实体解码`() {
        assertEquals("A & B < C", ReadabilityExtractor.decodeEntities("A &amp; B &lt; C"))
        assertEquals("你好", ReadabilityExtractor.decodeEntities("&#20320;&#22909;"))
    }
}
