package cn.olfact.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * 外部协议（intent://、market://…）交给系统。
 *
 * [allowOpenApp] 由调用方按站点配置传入（站点级「允许唤起应用」覆盖全局
 * `ui.allow_open_app`）；不传时读全局开关。http(s) 永远放行——这个开关只管
 * 「网页能不能拉起别的应用」，不是网页跳转总开关。
 */
internal fun openExternal(
    context: Context,
    url: String,
    allowOpenApp: Boolean = AppSettings.get(K.ALLOW_OPEN_APP)
): Boolean {
    // 「允许网页打开应用」关闭时，只放行 http(s)，其它 scheme（intent://、market://…）一律不拉起。
    if (!allowOpenApp && !url.startsWith("http://") && !url.startsWith("https://")) {
        return false
    }
    return runCatching {
        val intent = if (url.startsWith("intent:", ignoreCase = true)) {
            Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
        } else Intent(Intent.ACTION_VIEW, Uri.parse(url))
        val scheme = intent.data?.scheme?.lowercase() ?: return false
        if (scheme in setOf("javascript", "data", "file", "content", "intent")) return false
        intent.action = Intent.ACTION_VIEW
        intent.addCategory(Intent.CATEGORY_BROWSABLE)
        intent.component = null
        intent.selector = null
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        context.startActivity(intent)
        true
    }.getOrElse {
        android.widget.Toast.makeText(context, "没有可用的应用打开此链接", android.widget.Toast.LENGTH_SHORT).show()
        false
    }
}
