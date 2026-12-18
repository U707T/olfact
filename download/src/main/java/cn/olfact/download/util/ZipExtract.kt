package cn.olfact.download.util

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/**
 * ZIP 解压（文件管理页「解压 ZIP」的内核）。
 *
 * 为什么单独抽成纯 JVM 类：
 * - 解压是**不可信输入**处理，必须能被单测覆盖（Zip Slip / 压缩炸弹 / 坏包）；
 * - 不碰 Android API，app 层只负责线程、进度提示与目录跳转。
 *
 * 防护策略：
 * 1. **Zip Slip**：条目名规范化后必须仍落在目标目录内（canonical path 前缀校验），
 *    出现 `..` / 绝对路径 / 盘符一律整包拒绝——半信半疑地"跳过这一条"会让用户以为解压成功；
 * 2. **压缩炸弹**：单文件上限、总解压上限、条目数上限，超限整包失败并清理；
 * 3. **失败清理**：异常时删除解压目录，不留半成品（否则下次解压会混入残缺文件）。
 */
object ZipExtract {

    /** 解压限制。默认值面向手机端：单文件 512MB、总计 2GB、5000 个条目。 */
    data class Limits(
        val maxEntries: Int = 5_000,
        val maxFileBytes: Long = 512L * 1024 * 1024,
        val maxTotalBytes: Long = 2L * 1024 * 1024 * 1024,
        /** 条目名长度上限，防超长名字把文件系统搞崩。 */
        val maxNameLength: Int = 512,
    )

    data class Result(
        val destination: File,
        val files: Int,
        val dirs: Int,
        val totalBytes: Long,
    )

    /** 解压失败（中文原因可直接展示给用户）。 */
    class ZipExtractException(message: String, cause: Throwable? = null) : IOException(message, cause)

    /**
     * 解压 [zip] 到 [destDir]（不存在则创建）。
     *
     * @throws ZipExtractException 坏包 / 非法路径 / 超过限制；抛出前已清理 [destDir]
     */
    fun extract(zip: File, destDir: File, limits: Limits = Limits()): Result {
        if (!zip.isFile || zip.length() <= 0L) throw ZipExtractException("压缩包不存在或为空")
        val root = destDir.canonicalFile
        if (root.exists() && root.list()?.isNotEmpty() == true) {
            // 调用方应选一个空目录/新目录；已存在的非空目录里解压会混入旧文件，容易误判"解压成功"。
            throw ZipExtractException("目标目录已存在且不为空")
        }
        val createdRoot = !root.exists()
        root.mkdirs()
        if (!root.isDirectory) throw ZipExtractException("无法创建解压目录")

        var files = 0
        var dirs = 0
        var totalBytes = 0L
        var entryCount = 0
        try {
            ZipInputStream(zip.inputStream().buffered()).use { zis ->
                while (true) {
                    val entry = nextEntry(zis) ?: break
                    entryCount++
                    if (entryCount > limits.maxEntries) {
                        throw ZipExtractException("压缩包条目过多（超过 ${limits.maxEntries} 个）")
                    }
                    val name = safeEntryPath(entry.name, limits) ?: continue
                    val target = File(root, name)
                    val canonical = target.canonicalFile
                    if (!isInside(root, canonical)) {
                        throw ZipExtractException("压缩包包含非法路径（$name），已拒绝解压")
                    }
                    if (entry.isDirectory) {
                        if (!canonical.isDirectory && !canonical.mkdirs()) {
                            throw ZipExtractException("无法创建目录（$name）")
                        }
                        dirs++
                        continue
                    }
                    canonical.parentFile?.mkdirs()
                    val copied = copyLimited(zis, canonical, limits, totalBytes)
                    totalBytes += copied
                    if (totalBytes > limits.maxTotalBytes) {
                        throw ZipExtractException(
                            "解压后总大小超过上限（${limits.maxTotalBytes / 1024 / 1024}MB）"
                        )
                    }
                    files++
                }
            }
            if (entryCount == 0) throw ZipExtractException("不是有效的 ZIP 压缩包或压缩包为空")
        } catch (e: ZipExtractException) {
            cleanup(root, createdRoot)
            throw e
        } catch (e: ZipException) {
            cleanup(root, createdRoot)
            throw ZipExtractException("压缩包损坏：${e.message ?: "无法读取"}", e)
        } catch (e: IOException) {
            cleanup(root, createdRoot)
            throw ZipExtractException("解压失败：${e.message ?: "读写错误"}", e)
        } catch (t: Throwable) {
            cleanup(root, createdRoot)
            throw ZipExtractException("解压失败：${t.message ?: t.javaClass.simpleName}", t)
        }
        return Result(root, files, dirs, totalBytes)
    }

    /**
     * 校验并规范化条目名。
     *
     * @return 安全的相对路径（`a/b.txt`）；目录条目返回去掉尾部 `/` 的名字；
     *         空条目 / `.` 返回 null（调用方跳过）
     * @throws ZipExtractException 名字非法（绝对路径、盘符、`..`、超长）
     */
    fun safeEntryPath(raw: String, limits: Limits = Limits()): String? {
        // ZIP 规范用 `/`；Windows 打的包偶尔带 `\`，统一成 `/` 再判断。
        val name = raw.replace('\\', '/').trim()
        if (name.isEmpty()) return null
        if (name.length > limits.maxNameLength) throw ZipExtractException("压缩包内条目名过长")
        // 绝对路径（/x、C:/x）直接拒绝：一旦被 File(root, name) 解析就会跳出目标目录。
        if (name.startsWith("/")) throw ZipExtractException("压缩包包含绝对路径条目（$raw）")
        if (name.length >= 2 && name[1] == ':' && name[0].isLetter()) {
            throw ZipExtractException("压缩包包含盘符路径条目（$raw）")
        }
        val parts = name.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty()) return null
        if (parts.any { it == ".." }) throw ZipExtractException("压缩包包含向上跳转路径（$raw）")
        return parts.joinToString("/")
    }

    /** canonical 路径必须在 root 内（root 自身也算）。 */
    fun isInside(root: File, target: File): Boolean {
        val base = root.canonicalPath
        val path = target.canonicalPath
        return path == base || path.startsWith(base + File.separator)
    }

    private fun nextEntry(zis: ZipInputStream): java.util.zip.ZipEntry? = try {
        zis.nextEntry
    } catch (e: ZipException) {
        throw ZipExtractException("压缩包损坏：${e.message ?: "无法读取条目"}", e)
    }

    /** 逐块复制，单文件超限立刻中断（不写满磁盘再判断）。 */
    private fun copyLimited(
        input: InputStream,
        target: File,
        limits: Limits,
        alreadyTotal: Long
    ): Long {
        var written = 0L
        target.outputStream().buffered().use { out ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                written += read
                if (written > limits.maxFileBytes) {
                    throw ZipExtractException(
                        "单个文件超过上限（${limits.maxFileBytes / 1024 / 1024}MB）：${target.name}"
                    )
                }
                if (alreadyTotal + written > limits.maxTotalBytes) {
                    throw ZipExtractException(
                        "解压后总大小超过上限（${limits.maxTotalBytes / 1024 / 1024}MB）"
                    )
                }
                out.write(buffer, 0, read)
            }
        }
        return written
    }

    /** 失败清理：只删自己创建的目录；调用方已存在的目录只删本次写入的条目。 */
    private fun cleanup(root: File, createdRoot: Boolean) {
        runCatching { if (createdRoot) root.deleteRecursively() else root.listFiles()?.forEach { it.deleteRecursively() } }
    }
}
