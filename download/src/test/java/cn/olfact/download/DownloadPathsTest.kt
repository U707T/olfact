package cn.olfact.download

import android.content.ContextWrapper
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadPathsTest {
    @get:Rule val temp = TemporaryFolder()
    private fun context() = object : ContextWrapper(null) {
        override fun getFilesDir(): File = temp.root
        override fun getExternalFilesDir(type: String?): File = File(temp.root, "downloads")
    }

    @Test fun `nested download directories remain supported`() {
        val target = DownloadPaths.resolveTarget(context(), DownloadSpec("https://example.com/file.bin",
            fileName = "file", subDir = "movies/series"))
        assertEquals(File(temp.root, "downloads/olfact/movies/series/file.bin").canonicalFile, target.canonicalFile)
    }

    @Test fun `simultaneous targets reserve distinct names before system downloads create files`() {
        val context = context()
        val spec = DownloadSpec("https://example.com/file.bin", fileName = "file")
        val first = DownloadPaths.resolveTarget(context, spec)
        val next = DownloadPaths.resolveTarget(context, spec, setOf(first))
        assertEquals("file.bin", first.name)
        assertEquals("file(1).bin", next.name)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `parent traversal cannot write outside the download directory`() {
        DownloadPaths.resolveTarget(context(), DownloadSpec("https://example.com/file.bin", fileName = "file", subDir = "../../files"))
    }

    @Test fun `only complete local playlists identify segment files including escaped discontinuities`() {
        val root = DownloadPaths.downloadsRoot(context()).canonicalFile
        val folder = File(root, "my film.segments").apply { mkdirs() }
        val playlist = File(root, "my film.m3u8")
        val spec = DownloadSpec("https://example.com/index.m3u8", fileName = "my film")
        val record = DownloadRecord("id", spec, DownloadEngine.M3U8, DownloadStatus.COMPLETED)
        val text = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n" +
            "#EXT-X-DISCONTINUITY\n#EXTINF:1.000,\nmy%20film.segments/0000.ts\n#EXT-X-ENDLIST\n"
        playlist.writeText(text)
        assertEquals(listOf(File(folder, "0000.ts")), DownloadPaths.unmergedSegments(record, playlist))
        assertTrue(DownloadPaths.unmergedSegments(record.copy(engine = DownloadEngine.CHUNKED), playlist).isEmpty())
        playlist.writeText(text.replace("0000.ts", "other.ts"))
        assertTrue(DownloadPaths.unmergedSegments(record, playlist).isEmpty())
        playlist.writeText(text.substringBefore("#EXT-X-ENDLIST"))
        assertTrue(DownloadPaths.unmergedSegments(record, playlist).isEmpty())
    }
}
