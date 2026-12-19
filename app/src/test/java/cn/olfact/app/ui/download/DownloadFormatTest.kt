package cn.olfact.app.ui.download

import cn.olfact.core.api.DownloadState
import cn.olfact.core.api.DownloadTask
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadFormatTest {
    private fun task(name: String, savePath: String, mimeType: String? = null) = DownloadTask(
        id = "task",
        name = name,
        url = "https://example.test/download",
        state = DownloadState.DONE,
        savePath = savePath,
        mimeType = mimeType
    )

    @Test
    fun contentUriUsesTaskNameExtensionInsteadOfProviderId() {
        val task = task(
            name = "季度报告.pdf",
            savePath = "content://downloads/my_downloads/527",
            mimeType = "application/pdf"
        )

        assertEquals("pdf", DownloadFormat.fileExtension(task))
        assertEquals(DownloadFormat.Kind.DOC, DownloadFormat.kindOf(task))
    }

    @Test
    fun contentUriWithDotInQueryDoesNotLeakIntoExtension() {
        val task = task(
            name = "clip.mp4",
            savePath = "content://downloads/my_downloads/52?filename=original.mkv",
            mimeType = "video/mp4"
        )

        assertEquals("mp4", DownloadFormat.fileExtension(task))
    }

    @Test
    fun localPathStillTakesPrecedenceForTheDisplayedExtension() {
        val task = task(name = "untitled", savePath = "/storage/Download/archive.zip")

        assertEquals("zip", DownloadFormat.fileExtension(task))
        assertEquals(DownloadFormat.Kind.ARCHIVE, DownloadFormat.kindOf(task))
    }
}
