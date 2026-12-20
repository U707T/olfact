package cn.olfact.core.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckTest {

    @Test
    fun parseGitHubLatestRelease() {
        val json = """
            {
              "url": "https://api.github.com/repos/U707T/olfact/releases/1",
              "html_url": "https://github.com/U707T/olfact/releases/tag/v1.0.0-rc28",
              "tag_name": "v1.0.0-rc28",
              "body": "rc28 更新\n- 首页壁纸",
              "draft": false
            }
        """.trimIndent()
        val release = UpdateCheck.parseLatest(json)
        assertNotNull(release)
        assertEquals("1.0.0-rc28", release!!.version)
        assertEquals("https://github.com/U707T/olfact/releases/tag/v1.0.0-rc28", release.url)
        assertEquals("rc28 更新\n- 首页壁纸", release.notes)
    }

    @Test
    fun parseRejectsInvalidPayloads() {
        assertNull(UpdateCheck.parseLatest(null))
        assertNull(UpdateCheck.parseLatest(""))
        assertNull(UpdateCheck.parseLatest("not json"))
        assertNull(UpdateCheck.parseLatest("""{"message":"API rate limit exceeded"}"""))
        assertNull(UpdateCheck.parseLatest("""{"tag_name":""}"""))
    }

    @Test
    fun normalizeVersion() {
        assertEquals("1.0.0-rc28", UpdateCheck.normalizeVersion("v1.0.0-rc28"))
        assertEquals("1.0.0-rc28", UpdateCheck.normalizeVersion(" V1.0.0-rc28 "))
        assertEquals("1.0.0-rc28", UpdateCheck.normalizeVersion("1.0.0-rc28"))
        assertEquals("", UpdateCheck.normalizeVersion(null))
    }

    @Test
    fun rcNumberComparesNumerically() {
        assertTrue(UpdateCheck.isNewer("1.0.0-rc9", "1.0.0-rc10"))
        assertFalse(UpdateCheck.isNewer("1.0.0-rc10", "1.0.0-rc9"))
        assertFalse(UpdateCheck.isNewer("1.0.0-rc28", "1.0.0-rc28"))
    }

    @Test
    fun stableReleaseBeatsPreRelease() {
        assertTrue(UpdateCheck.isNewer("1.0.0-rc28", "1.0.0"))
        assertFalse(UpdateCheck.isNewer("1.0.0", "1.0.0-rc28"))
        assertTrue(UpdateCheck.isNewer("1.0.0-rc28", "1.1.0-rc1"))
    }

    @Test
    fun numericSegmentsCompareByValue() {
        assertTrue(UpdateCheck.isNewer("1.0.0-rc28", "1.0.1-rc1"))
        assertTrue(UpdateCheck.isNewer("1.0.9", "1.0.10"))
        assertTrue(UpdateCheck.isNewer("1.9.0", "1.10.0"))
        assertFalse(UpdateCheck.isNewer("2.0.0", "1.99.99"))
    }

    @Test
    fun invalidVersionsNeverNotify() {
        assertFalse(UpdateCheck.isNewer("", "1.0.0"))
        assertFalse(UpdateCheck.isNewer("1.0.0", ""))
        assertFalse(UpdateCheck.isNewer("abc", "def"))
        assertEquals(0, UpdateCheck.compare("", ""))
    }

    @Test
    fun preReleaseNaturalOrder() {
        assertTrue(UpdateCheck.compare("1.0.0-beta9", "1.0.0-beta10") < 0)
        assertTrue(UpdateCheck.compare("1.0.0-alpha", "1.0.0-beta") < 0)
        assertEquals(0, UpdateCheck.compare("v1.0.0", "1.0.0"))
    }

    @Test
    fun autoCheckInterval() {
        assertTrue(UpdateCheck.shouldAutoCheck(0L, 1_000L))
        val now = 10_000_000_000L
        assertFalse(UpdateCheck.shouldAutoCheck(now, now + 1_000L))
        assertTrue(UpdateCheck.shouldAutoCheck(now, now + UpdateCheck.AUTO_CHECK_INTERVAL_MS))
        // 时钟被调回过去：不做无谓的限流等待，允许查一次。
        assertTrue(UpdateCheck.shouldAutoCheck(now, now - 1_000L))
    }

    @Test
    fun releaseListPicksHighestNonDraftVersion() {
        // /releases/latest 只返回正式版；rc 版只能从列表里按版本号挑。
        val json = """
            [
              {"tag_name":"v1.0.0-rc9","html_url":"https://github.com/U707T/olfact/releases/tag/v1.0.0-rc9","body":"old","draft":false,"prerelease":true},
              {"tag_name":"v1.0.0-rc32","html_url":"https://github.com/U707T/olfact/releases/tag/v1.0.0-rc32","body":"rc32 更新","draft":false,"prerelease":true},
              {"tag_name":"v1.0.0-rc10","html_url":"https://github.com/U707T/olfact/releases/tag/v1.0.0-rc10","body":"mid","draft":false,"prerelease":true},
              {"tag_name":"v2.0.0-rc1","html_url":"https://github.com/U707T/olfact/releases/tag/v2.0.0-rc1","body":"draft","draft":true,"prerelease":true}
            ]
        """.trimIndent()
        val release = UpdateCheck.parseReleaseList(json)
        assertNotNull(release)
        assertEquals("1.0.0-rc32", release!!.version)
        assertEquals("rc32 更新", release.notes)
        assertEquals("https://github.com/U707T/olfact/releases/tag/v1.0.0-rc32", release.url)
        // 已是最新时 isNewer 不应提示更新。
        assertFalse(UpdateCheck.isNewer("1.0.0-rc32", release.version))
    }

    @Test
    fun releaseListRejectsEmptyOrDraftOnly() {
        assertNull(UpdateCheck.parseReleaseList(null))
        assertNull(UpdateCheck.parseReleaseList(""))
        assertNull(UpdateCheck.parseReleaseList("[]"))
        assertNull(UpdateCheck.parseReleaseList("""[{"tag_name":"v2.0.0","draft":true}]"""))
        assertNull(UpdateCheck.parseReleaseList("""{"message":"Not Found"}"""))
    }

    @Test
    fun releaseWithNullBodyHasNoNotes() {
        // GitHub 对没有正文的 Release 返回 "body": null；不能被当成正文 "null" 显示。
        assertNull(UpdateCheck.parseLatest("""{"tag_name":"v1.0.0-rc32","body":null}""")!!.notes)
        assertNull(UpdateCheck.parseReleaseList("""[{"tag_name":"v1.0.0-rc32","body":null}]""")!!.notes)
    }

    @Test
    fun releaseListUrlOnlyRewritesDefaultShape() {
        assertEquals(
            "https://api.github.com/repos/U707T/olfact/releases?per_page=30",
            UpdateCheck.releaseListUrl("https://api.github.com/repos/U707T/olfact/releases/latest")
        )
        // 自定义更新源（非该形状）不自动改写，避免破坏用户配置。
        assertNull(UpdateCheck.releaseListUrl("https://updates.example/releases/latest"))
        assertNull(UpdateCheck.releaseListUrl("https://api.github.com/repos/U707T/olfact/releases"))
    }
}
