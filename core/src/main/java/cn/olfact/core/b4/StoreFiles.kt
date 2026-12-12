package cn.olfact.core.b4

import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import okio.FileSystem
import okio.Path.Companion.toOkioPath

fun writeAtomicTextFile(file: File, text: String) = StoreFiles.writeAtomic(file, text)

/** 订阅清单 / 脚本索引 / 备份状态共用的原子文件读写。 */
internal object StoreFiles {

    /** 坏档归档保留份数：够排查即可，不跟正常数据抢空间。 */
    private const val MAX_CORRUPT_ARCHIVES = 3

    fun ensureDir(dir: File): Boolean = dir.isDirectory || dir.mkdirs()

    fun readText(file: File): String? {
        if (!file.isFile) return null
        return try {
            file.readText(StandardCharsets.UTF_8)
        } catch (t: Throwable) {
            B4Log.w("StoreFiles", "读取失败 ${file.name}", t)
            null
        }
    }

    /** 写完并同步同目录临时文件后再原子替换，失败时保留旧文件。 */
    fun writeAtomic(target: File, text: String) = writeAtomic(target) {
        it.write(text.toByteArray(StandardCharsets.UTF_8))
    }

    fun writeAtomic(target: File, write: (OutputStream) -> Unit) {
        val parent = target.parentFile ?: throw IOException("no parent: $target")
        if (!ensureDir(parent) && !parent.isDirectory) throw IOException("无法创建目录 $parent")
        val tmp = File.createTempFile("olfact-", ".tmp", parent)
        try {
            FileOutputStream(tmp).use { out ->
                // ZIP writer may close its stream; keep the descriptor open until sync succeeds.
                write(object : FilterOutputStream(out) {
                    override fun write(bytes: ByteArray, offset: Int, length: Int) = out.write(bytes, offset, length)
                    override fun close() = flush()
                })
                out.fd.sync()
            }
            FileSystem.SYSTEM.atomicMove(tmp.toOkioPath(), target.toOkioPath())
        } finally {
            tmp.delete()
        }
    }

    fun deleteQuietly(file: File?): Boolean {
        if (file == null) return false
        return try {
            !file.exists() || file.deleteRecursively()
        } catch (t: Throwable) {
            false
        }
    }

    /**
     * 坏档改名归档：`<原名>.corrupt.<时间戳>`。
     *
     * 索引解析失败时不能直接当空内容继续——下一次写入就是整份覆盖，旧条目永久丢失。
     * 先把原文件挪开，让用户至少还能手工捞回来。返回归档文件；文件不存在或归档失败返回 null，
     * 调用方据此决定提示文案。
     *
     * 归档文件只留最近 [MAX_CORRUPT_ARCHIVES] 份：坏档只在排查时有用，不该跟着进程不停重启
     * 无限增长（每次启动读坏都会再归档一份）。
     */
    fun quarantine(file: File, stamp: Long = System.currentTimeMillis()): File? {
        if (!file.isFile) return null
        return try {
            pruneOldArchives(file, keep = MAX_CORRUPT_ARCHIVES - 1)
            val archive = File(file.parentFile, "${file.name}.corrupt.$stamp")
            if (file.renameTo(archive)) {
                archive
            } else {
                file.copyTo(archive, overwrite = true)
                file.delete()
                archive
            }
        } catch (t: Throwable) {
            B4Log.w("StoreFiles", "坏档归档失败：${file.name}", t)
            null
        }
    }

    /** 删掉超量的旧归档，只留最近的 [keep] 份（按归档时间戳倒序）。 */
    private fun pruneOldArchives(file: File, keep: Int) {
        val parent = file.parentFile ?: return
        val prefix = "${file.name}.corrupt."
        val old = parent.listFiles { f -> f.isFile && f.name.startsWith(prefix) } ?: return
        if (old.size < keep) return
        old.sortedByDescending { it.name }.drop(keep).forEach { runCatching { it.delete() } }
    }

    fun sizeOf(file: File): Long = try {
        if (file.isFile) file.length() else 0L
    } catch (t: Throwable) {
        0L
    }
}
