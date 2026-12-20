package cn.olfact.web.browser

import android.webkit.WebView

/**
 * 长按命中结果。B5 用它弹原版那套菜单（复制链接 / 新标签打开 / 下载图片 / 嗅探媒体）。
 */
data class LongPressTarget(
    val kind: Kind,
    val url: String? = null,
    val text: String? = null,
    val imageUrl: String? = null,
    /**
     * 这次命中是否**真的落在图片上**（`hitTestResult.type == IMAGE_TYPE`）。
     *
     * 长按菜单据此决定给「图片 7 项」，不再靠 URL 后缀猜：`https://picsum.photos/200`、
     * `.../image?id=123`、无后缀 CDN / `data:image/...` 这类地址只有内核命中类型才认得出来
     * （审计 P1-7）。图片被链接包住时（`IMAGE_ANCHOR_TYPE`）额外数据是链接地址而不是图片地址，
     * 这里不置位，仍按链接处理。
     */
    val isImage: Boolean = false
) {
    enum class Kind { LINK, IMAGE, IMAGE_LINK, TEXT, OTHER }

    companion object {
        fun from(result: WebView.HitTestResult?): LongPressTarget? {
            if (result == null) return null
            return from(result.type, result.extra)
        }

        /**
         * 按 `HitTestResult` 的 type/extra 映射。抽成纯函数是为了单测能覆盖图片判定，
         * 不依赖真机 WebView（真机入口 [from] 只是取字段后委托到这里）。
         */
        internal fun from(type: Int, extra: String?): LongPressTarget? = when (type) {
            WebView.HitTestResult.SRC_ANCHOR_TYPE, WebView.HitTestResult.ANCHOR_TYPE ->
                LongPressTarget(Kind.LINK, url = extra)
            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE, WebView.HitTestResult.IMAGE_ANCHOR_TYPE ->
                LongPressTarget(Kind.IMAGE_LINK, url = extra, imageUrl = extra)
            WebView.HitTestResult.IMAGE_TYPE ->
                LongPressTarget(Kind.IMAGE, imageUrl = extra, isImage = true)
            WebView.HitTestResult.EDIT_TEXT_TYPE ->
                LongPressTarget(Kind.TEXT, text = extra)
            else ->
                if (extra.isNullOrBlank()) null else LongPressTarget(Kind.OTHER, text = extra)
        }
    }
}

/** 下载请求，交给 download 模块。 */
data class DownloadRequest(
    val url: String,
    val userAgent: String?,
    val contentDisposition: String?,
    val mimeType: String?,
    val contentLength: Long,
    val pageUrl: String?
)
