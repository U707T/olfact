package cn.olfact.download.transfer

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import cn.olfact.download.DownloadPolicy
import java.io.File
import java.io.IOException

/**
 * 「自动转存公开目录」（原版 17）。
 *
 * 两条路径：
 * 1. 用户用 SAF 选过目录（`dl.transfer_tree_uri`）→ 通过 DocumentsContract 在**用户选的目录**
 *    里创建文件并复制（Android 11+ 也能用，不需要存储权限）；
 * 2. 没选目录 / SAF 失败 → MediaStore.Downloads 兜底，落到系统「下载/olfact」下。
 *
 * 为什么不用 `File` 直接写公共目录：Android 10+ 分区存储后应用无权直接写
 * `/storage/emulated/0/Download`，只能走 SAF 或 MediaStore。
 */
object PublicTransfer {

    /** 转存结果：目标 uri + 实际显示名（重名时被加了 `(1)`）。 */
    data class Result(val uri: String, val displayName: String, val usedTree: Boolean)

    /**
     * 复制 [source] 到 tree uri 对应的目录。
     * @throws IOException 失败原因（上层转成中文提示）
     */
    fun copyToTree(
        context: Context,
        treeUri: Uri,
        source: File,
        desiredName: String,
        mimeType: String?
    ): Result {
        if (!source.isFile || source.length() <= 0L) throw IOException("源文件不存在或为空")
        val resolver = context.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri)
        )
        val existing = existingTreeNames(context, treeUri)
        val name = DownloadPolicy.uniqueDisplayName(desiredName) { it in existing }
        val mime = mimeType?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
        val target = DocumentsContract.createDocument(resolver, parent, mime, name)
            ?: throw IOException("无法在所选目录创建文件")
        try {
            resolver.openOutputStream(target)?.use { out ->
                source.inputStream().use { input -> input.copyTo(out, 64 * 1024) }
            } ?: throw IOException("无法写入所选目录")
        } catch (t: Throwable) {
            runCatching { DocumentsContract.deleteDocument(resolver, target) }
            throw if (t is IOException) t else IOException(t.message ?: "写入失败", t)
        }
        return Result(target.toString(), name, true)
    }

    /** MediaStore（API 29+）/ 旧公共 Downloads 目录兜底。 */
    fun copyToMediaStore(
        context: Context,
        source: File,
        desiredName: String,
        mimeType: String?
    ): Result {
        if (!source.isFile || source.length() <= 0L) throw IOException("源文件不存在或为空")
        val mime = mimeType?.takeIf { it.isNotBlank() } ?: guessMime(source.name)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            copyViaMediaStore(context, source, desiredName, mime)
        } else {
            copyToLegacyDownloads(context, source, desiredName)
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun copyViaMediaStore(
        context: Context,
        source: File,
        desiredName: String,
        mime: String
    ): Result {
        val resolver = context.contentResolver
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        // 同一目录下重名时 MediaStore 会自动改名，这里先自己做一次，保证返回的名字可信。
        val existing = existingMediaNames(context)
        val name = DownloadPolicy.uniqueDisplayName(desiredName) { it in existing }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/olfact")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("系统下载目录不可写")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                source.inputStream().use { input -> input.copyTo(out, 64 * 1024) }
            } ?: throw IOException("无法写入系统下载目录")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw if (t is IOException) t else IOException(t.message ?: "写入失败", t)
        }
        return Result(uri.toString(), name, false)
    }

    /** Android 9 及以下：直接写公共 Downloads（需要存储权限，失败时回退应用外部目录）。 */
    private fun copyToLegacyDownloads(context: Context, source: File, desiredName: String): Result {
        val publicRoot = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "olfact")
        val target = runCatching {
            publicRoot.mkdirs()
            val name = DownloadPolicy.uniqueDisplayName(desiredName) { File(publicRoot, it).exists() }
            val file = File(publicRoot, name)
            source.inputStream().use { input -> file.outputStream().use { input.copyTo(it, 64 * 1024) } }
            file
        }.getOrElse { error ->
            // 没给存储权限 / 分区存储限制：退回应用自己的外部目录，至少用户能用文件管理器找到。
            val fallbackRoot = File(
                context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir,
                "olfact"
            )
            fallbackRoot.mkdirs()
            val name = DownloadPolicy.uniqueDisplayName(desiredName) { File(fallbackRoot, it).exists() }
            val file = File(fallbackRoot, name)
            runCatching {
                source.inputStream().use { input -> file.outputStream().use { input.copyTo(it, 64 * 1024) } }
            }.getOrElse { throw IOException(error.message ?: "写入公共目录失败") }
            file
        }
        return Result(target.absolutePath, target.name, false)
    }

    /** 已存在的 SAF 子文件名（用于重名去重）。查询失败返回空集合，不阻塞复制。 */
    private fun existingTreeNames(context: Context, treeUri: Uri): Set<String> {
        val resolver = context.contentResolver
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri)
        )
        val out = HashSet<String>()
        runCatching {
            resolver.query(
                childrenUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                val column = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    if (column >= 0) cursor.getString(column)?.let { out.add(it) }
                }
            }
        }
        return out
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun existingMediaNames(context: Context): Set<String> {
        val out = HashSet<String>()
        runCatching {
            context.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                arrayOf(Environment.DIRECTORY_DOWNLOADS + "/olfact%"),
                null
            )?.use { cursor ->
                val column = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    if (column >= 0) cursor.getString(column)?.let { out.add(it) }
                }
            }
        }
        return out
    }

    private fun guessMime(name: String): String =
        android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
}
