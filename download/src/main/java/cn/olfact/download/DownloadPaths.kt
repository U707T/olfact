package cn.olfact.download

import android.content.Context
import android.os.Environment
import cn.olfact.download.util.Files
import java.io.File

/**
 * 下载目录。默认放应用专属外部目录（免存储权限），
 * 系统 DownloadManager 走它自己的公共 Downloads；两边都可用时由调用方选择。
 */
object DownloadPaths {

    fun downloadsRoot(context: Context): File {
        val external = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        return File(external ?: File(context.filesDir, "downloads"), "olfact")
    }

    fun tempRoot(context: Context): File = File(context.cacheDir, "downloads/tmp")

    fun resolveTarget(context: Context, spec: DownloadSpec, reserved: Set<File> = emptySet()): File {
        val downloads = downloadsRoot(context).canonicalFile
        val root = if (spec.subDir.isBlank()) downloads else File(downloads, spec.subDir).canonicalFile
        require(root == downloads || root.path.startsWith(downloads.path + File.separator)) { "下载子目录超出下载目录" }
        val extension = Files.extensionOf(spec.url, spec.mimeType)
        val base = Files.sanitizeFileName(spec.fileName.ifBlank { "video" }, "video")
        val plain = File(root, Files.ensureExtension(base, extension))
        // 文件名已存在时也走 uniqueFile：不能因为 allowDuplicate=false 就覆盖旧文件。
        // allowDuplicate=false 只用于「同 URL 活跃任务去重」，不代表允许覆盖磁盘文件。
        if (spec.allowDuplicate || plain.exists() || plain in reserved) {
            return Files.uniqueFile(root, base, extension, reserved)
        }
        return plain
    }

    /**
     * 单个任务的临时目录。
     *
     * recordId 来自 queue.json（可能损坏），直接拼进路径的话，
     * `remove()` 里的 `deleteRecursively()` 会顺着 `../..` 删到应用私有目录外面。
     */
    fun workDir(context: Context, recordId: String): File =
        File(tempRoot(context), safeId(recordId))

    private fun safeId(id: String): String =
        id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifEmpty { "task" }

    /**
     * 把记录里的 filePath 还原成可删除的文件。
     *
     * 三形态：
     * - `content://…`：系统 DownloadManager 的产物，要用 ContentResolver 删；
     * - 绝对路径：自研下载器写的成品；
     * - 相对路径（如 `olfact/video.mp4`）：系统下载器入队时用的 subPath，
     *   相对于外部 `Download/` 目录。
     */
    fun resolveExisting(context: Context, path: String): File? {
        if (path.isBlank()) return null
        return File(path).takeIf { it.isAbsolute } ?: File(downloadsRoot(context).parentFile, path)
    }

    /** 只识别内置下载器写出的本地列表；不遍历目录，也不把列表中的路径直接交给文件系统。 */
    internal fun unmergedSegments(record: DownloadRecord, playlist: File): List<File> {
        if (record.engine != DownloadEngine.M3U8 || record.status != DownloadStatus.COMPLETED ||
            playlist.extension != "m3u8" || !playlist.isFile) return emptyList()
        val folder = File(playlist.parentFile, playlist.nameWithoutExtension + ".segments")
        if (!folder.isDirectory || folder.canonicalFile != folder) return emptyList()
        val files = mutableListOf<File>()
        val encoded = java.net.URLEncoder.encode(folder.name, "UTF-8").replace("+", "%20")
        // 兼容旧版未转义的目录名；路径只能来自本地生成规则，不能来自任意 URI。
        fun matches(path: String?, name: String) = path == "$encoded/$name" || path == "${folder.name}/$name"
        playlist.bufferedReader().use { reader ->
            // 关闭自动重命名时，合并后的大文件也可能以 .m3u8 结尾。
            for (char in "#EXTM3U\n") if (reader.read() != char.code) return emptyList()
            val version = reader.readLine()
            if (version != "#EXT-X-VERSION:3" && version != "#EXT-X-VERSION:6") return emptyList()
            if (reader.readLine()?.startsWith("#EXT-X-TARGETDURATION:") != true) return emptyList()
            if (version == "#EXT-X-VERSION:6") {
                val map = reader.readLine() ?: return emptyList()
                if (map != "#EXT-X-MAP:URI=\"$encoded/init.mp4\"" &&
                    map != "#EXT-X-MAP:URI=\"${folder.name}/init.mp4\"") return emptyList()
                files += File(folder, "init.mp4")
            }
            var index = 0
            while (true) {
                var line = reader.readLine() ?: return emptyList()
                if (line == "#EXT-X-ENDLIST") {
                    if (index == 0 || reader.readLine() != null) return emptyList()
                    break
                }
                if (line == "#EXT-X-DISCONTINUITY") line = reader.readLine() ?: return emptyList()
                if (!line.startsWith("#EXTINF:")) return emptyList()
                val name = index.toString().padStart(4, '0') + if (version == "#EXT-X-VERSION:6") ".m4s" else ".ts"
                if (!matches(reader.readLine(), name)) return emptyList()
                files += File(folder, name)
                index++
            }
            if (record.segmentsTotal > 0 && record.segmentsTotal != index) return emptyList()
        }
        return files
    }

    fun plannedName(spec: DownloadSpec): String {
        val extension = Files.extensionOf(spec.url, spec.mimeType)
        val base = Files.sanitizeFileName(spec.fileName.ifBlank { "video" }, "video")
        return Files.ensureExtension(base, extension)
    }
}
