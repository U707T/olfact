package cn.olfact.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 下载策略纯函数（免确认 / 强提示 / 外部下载器回退 / 大小解析 / 转存命名）。
 * 这些分支以前散在界面层，没有单测；这轮集中到 [DownloadPolicy] 后全部覆盖。
 */
class DownloadPolicyTest {

    @Test
    fun `下载器档位解析`() {
        assertEquals(DownloaderKind.BUILTIN, DownloadPolicy.parseKind("builtin"))
        assertEquals(DownloaderKind.SYSTEM, DownloadPolicy.parseKind(" SYSTEM "))
        assertEquals(DownloaderKind.EXTERNAL, DownloadPolicy.parseKind("external"))
        // 无法识别 / 空值一律回内置：不能让「设置写坏」变成没有下载器。
        assertEquals(DownloaderKind.BUILTIN, DownloadPolicy.parseKind(""))
        assertEquals(DownloaderKind.BUILTIN, DownloadPolicy.parseKind(null))
        assertEquals(DownloaderKind.BUILTIN, DownloadPolicy.parseKind("magnet"))
        assertEquals("external", DownloaderKind.EXTERNAL.id)
    }

    @Test
    fun `网页下载免确认分支`() {
        // no_confirm = false（默认）→ 需要弹「温馨提示」
        assertTrue(DownloadPolicy.needsWebConfirm(noConfirm = false))
        assertFalse(DownloadPolicy.needsWebConfirm(noConfirm = true))
    }

    @Test
    fun `外部下载器选择与回退`() {
        val installed = setOf("com.dv.adm", "com.xunlei.downloadprovider")
        // 1. 用户选的装了 → 用它
        assertEquals(
            "com.dv.adm",
            DownloadPolicy.chooseExternal("com.dv.adm", { it in installed })
        )
        // 2. 用户选的没装 → 退到任意已装的（按候选顺序）
        assertEquals(
            "com.dv.adm",
            DownloadPolicy.chooseExternal("idm.internet.download.manager", { it in installed })
        )
        // 3. 一个都没有 → null，调用方回退内置并提示
        assertNull(DownloadPolicy.chooseExternal("com.dv.adm", { false }))
        // 4. 没配置（空串）→ 直接用第一个已装的
        assertEquals(
            "com.xunlei.downloadprovider",
            DownloadPolicy.chooseExternal("", { it == "com.xunlei.downloadprovider" })
        )
    }

    @Test
    fun `完成提示强度`() {
        assertEquals(CompletionAlert.STRONG, DownloadPolicy.completionAlert(true, true))
        assertEquals(CompletionAlert.NOTIFICATION, DownloadPolicy.completionAlert(false, true))
        // 关掉下载通知时，强提示也不该打扰用户
        assertEquals(CompletionAlert.SILENT, DownloadPolicy.completionAlert(true, false))
        assertEquals(CompletionAlert.SILENT, DownloadPolicy.completionAlert(false, false))
    }

    @Test
    fun `从响应头解析大小`() {
        assertEquals(58_699_748L, DownloadPolicy.sizeFromHeaders("58699748", null))
        assertEquals(12345L, DownloadPolicy.sizeFromHeaders(null, "bytes 0-1/12345"))
        // HEAD 被拒、Content-Range 是 * 时无法得知大小
        assertEquals(-1L, DownloadPolicy.sizeFromHeaders(null, "bytes 0-1/*"))
        assertEquals(-1L, DownloadPolicy.sizeFromHeaders("0", null))
        assertEquals(-1L, DownloadPolicy.sizeFromHeaders("abc", null))
        // Content-Length 缺失时用 Content-Range 兜底
        assertEquals(999L, DownloadPolicy.sizeFromHeaders(null, "bytes 0-0/999"))
    }

    @Test
    fun `安装包判定与清理条件`() {
        assertTrue(DownloadPolicy.isApk("app.apk", null))
        assertTrue(DownloadPolicy.isApk("APP.APK", "application/octet-stream"))
        assertTrue(DownloadPolicy.isApk("noext", "application/vnd.android.package-archive"))
        assertFalse(DownloadPolicy.isApk("video.mp4", "video/mp4"))
        assertFalse(DownloadPolicy.isApk(null, null))

        // 开关关 / 不是 apk / 文件不在，都不清理
        assertTrue(DownloadPolicy.shouldCleanupApk(true, "app.apk", null, fileExists = true))
        assertFalse(DownloadPolicy.shouldCleanupApk(false, "app.apk", null, fileExists = true))
        assertFalse(DownloadPolicy.shouldCleanupApk(true, "a.mp4", "video/mp4", fileExists = true))
        assertFalse(DownloadPolicy.shouldCleanupApk(true, "app.apk", null, fileExists = false))
    }

    @Test
    fun `转存条件`() {
        assertTrue(DownloadPolicy.shouldTransfer(true, "content://tree/a", true))
        assertTrue("没选目录时走 MediaStore 兜底", DownloadPolicy.shouldTransfer(true, "", true))
        assertFalse("开关没开不转存", DownloadPolicy.shouldTransfer(false, "content://tree/a", true))
        assertFalse("文件不在不转存", DownloadPolicy.shouldTransfer(true, "content://tree/a", false))
    }

    @Test
    fun `公开目录重名去重`() {
        val existing = mutableSetOf("video.mp4")
        assertEquals("other.mp4", DownloadPolicy.uniqueDisplayName("other.mp4") { it in existing })
        assertEquals("video(1).mp4", DownloadPolicy.uniqueDisplayName("video.mp4") { it in existing })
        existing += "video(1).mp4"
        assertEquals("video(2).mp4", DownloadPolicy.uniqueDisplayName("video.mp4") { it in existing })
        // 没有扩展名 / 空名字也要能去重
        existing += "noext"
        assertEquals("noext(1)", DownloadPolicy.uniqueDisplayName("noext") { it in existing })
        assertEquals("download", DownloadPolicy.uniqueDisplayName(" ") { false })
    }

    @Test
    fun `合并后重命名计划`() {
        // remux 失败降级成 ts：计划名是 mp4 时必须改成 .ts
        assertEquals("/tmp/a.ts", DownloadPolicy.renamePlan("/tmp/a.mp4", "ts"))
        // 已经一致 → 不改
        assertNull(DownloadPolicy.renamePlan("/tmp/a.mp4", "mp4"))
        assertNull(DownloadPolicy.renamePlan(null, "mp4"))
        assertNull(DownloadPolicy.renamePlan("/tmp/a.ts", null))
        // 没有扩展名的计划名直接补上
        assertEquals("/tmp/a.ts", DownloadPolicy.renamePlan("/tmp/a", "ts"))
    }
}
