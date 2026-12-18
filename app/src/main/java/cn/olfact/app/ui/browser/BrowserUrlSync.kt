package cn.olfact.app.ui.browser

/**
 * 一次主框架 URL 通知后标签应保存的地址。
 *
 * WebView 的 pushState/replaceState/hash 路由只会触发 doUpdateVisitedHistory，不会重新
 * onPageStarted；重定向的最终地址也可能只在 onPageFinished/doUpdateVisitedHistory 出现。
 * 空值不能擦掉最后一次有效地址。
 */
internal fun applyVisitedUrl(previous: String, reportedUrl: String?): String =
    reportedUrl?.takeIf { it.isNotBlank() } ?: previous

/**
 * 地址条当前应显示的文字。地址条展开编辑期间不回写页面地址，避免覆盖用户输入或移动光标。
 * 返回 null 表示保留输入框现有内容。
 */
internal fun addressTextAfterUrlEvent(
    currentText: String,
    addressVisible: Boolean,
    reportedUrl: String
): String? = if (addressVisible || reportedUrl.isBlank()) null else reportedUrl

/**
 * 离屏/后台 WebView 仍可能完成重定向或 SPA pushState，此时没有前台 host 回调可写 `tab.url`。
 * 只有标签仍停在该 Surface 上次报告的地址时，才说明它是“落后于后台导航”；若标签已被
 * 首页搜索等入口改成另一个新目标，则保持新目标，不能被旧 Surface 的迟到事件改回去。
 */
internal fun backgroundTabUrlAfterVisit(
    tabUrl: String,
    previousReportedUrl: String?,
    reportedUrl: String?
): String {
    if (reportedUrl.isNullOrBlank()) return tabUrl
    return if (tabUrl == previousReportedUrl.orEmpty()) reportedUrl else tabUrl
}

/** 新建/换绑渲染器时是否需要把请求地址真正 load 进已有的 WebView。 */
internal data class SurfaceBindDecision(val url: String, val load: Boolean)

/**
 * 解析 `tab.url`（请求地址）与已缓存 Surface 的实际 `view.url`：
 *
 * - 没有复用缓存：按请求地址创建/加载；
 * - 复用且地址一致：以 WebView 的实际地址为准，不重载，保住滚动/表单/SPA 状态；
 * - 复用但 `tab.url` 为空而页面有实际地址：采用实际地址，不重新打开空白页；
 * - 复用但两者是不同的非空地址：`tab.url` 是新的导航目标（例如首页搜索通过
 *   `openInCurrent` 修改当前标签后重新进入浏览器），必须加载新目标。
 */
internal fun decideSurfaceBind(
    requestedUrl: String?,
    actualSurfaceUrl: String?,
    surfaceReused: Boolean
): SurfaceBindDecision {
    val requested = requestedUrl.orEmpty()
    val actual = actualSurfaceUrl.orEmpty()
    if (!surfaceReused) return SurfaceBindDecision(requested, requested.isNotBlank())
    return when {
        requested.isBlank() -> SurfaceBindDecision(actual, false)
        actual.isBlank() || actual != requested -> SurfaceBindDecision(requested, true)
        else -> SurfaceBindDecision(actual, false)
    }
}
