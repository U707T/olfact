package cn.olfact.core.script

/**
 * 纯 Kotlin Base64 编码器（无 Android 依赖、无 API 级别限制）。
 *
 * 为什么不用 `android.util.Base64`：脚本模块的 JVM 回归（core/tools、Gradle 单测）不加载 Android 运行时。
 * 为什么不用 `java.util.Base64`：它是 API 26+，本项目 minSdk 24，在 24/25 设备上会抛
 * `NoClassDefFoundError`（lint NewApi 会直接拦发布）。这里自带一个最小实现。
 */
internal object Base64Codec {

    private const val TABLE = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    fun encode(bytes: ByteArray): String {
        val out = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else -1
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else -1
            out.append(TABLE[b0 shr 2])
            out.append(
                when {
                    b1 < 0 -> TABLE[(b0 and 0x03) shl 4]
                    else -> TABLE[((b0 and 0x03) shl 4) or (b1 shr 4)]
                }
            )
            when {
                b1 < 0 -> out.append('=')
                b2 < 0 -> {
                    out.append(TABLE[(b1 and 0x0F) shl 2])
                    out.append('=')
                }
                else -> {
                    out.append(TABLE[((b1 and 0x0F) shl 2) or (b2 shr 6)])
                    out.append(TABLE[b2 and 0x3F])
                }
            }
            i += 3
        }
        return out.toString()
    }
}
