package cn.olfact.app.ui.offline

import android.os.Handler
import android.os.Looper
import cn.olfact.app.data.ActiveSurface
import cn.olfact.app.data.BrowserSession
import cn.olfact.app.data.OfflinePageStore
import cn.olfact.app.nav.Nav
import org.json.JSONTokener

/**
 * 「保存当前网页」的统一入口（工具箱 / 离线页面页头与空态共用）。
 *
 * 流程与审计 P1-5 的建议一致：
 * 1. 在当前渲染器上执行 outerHTML（主线程 `evaluateJavascript`）；
 * 2. 异步把 HTML 写到 `filesDir/offline/`（不阻塞 UI）；
 * 3. 成功 toast「已保存到离线页面」。
 *
 * 明确不做的：不打包图片/CSS/字体，也不存 MHTML。页面里的远程资源仍按原 URL 加载，
 * UI 里（离线页面页脚 + 工具箱说明）必须讲清楚，避免用户以为断网也能完整打开。
 */
object OfflinePageSaver {

    /** 取当前页 HTML；try/catch 防止跨域/被改写页面直接抛错导致回调不回来。 */
    const val SNAPSHOT_JS =
        "(function(){try{return document.documentElement?document.documentElement.outerHTML:'';}" +
            "catch(e){return '';}})()"

    private val main = Handler(Looper.getMainLooper())

    /**
     * 保存当前页。
     *
     * @param onSaved 主线程回调（保存成功且已落盘）。离线页面列表用它刷新。
     * @return false 表示当场就失败（没有页面/渲染器未就绪），错误已 toast。
     */
    fun saveCurrentPage(onSaved: (() -> Unit)? = null): Boolean {
        val tab = BrowserSession.current()
        val url = tab?.url.orEmpty()
        if (url.isBlank()) {
            Nav.toast("当前没有打开的网页")
            return false
        }
        val surface = ActiveSurface.current
        if (surface == null) {
            // 有标签但没有活的渲染器（例如刚恢复会话、首页还没进浏览器）：
            // 说清楚是「页面没准备好」，不要报成「没有网页」。
            Nav.toast("当前页面还没准备好，请稍后再试")
            return false
        }
        val context = Nav.context()
        if (context == null) {
            Nav.toast("当前页面不可用")
            return false
        }
        val appContext = context.applicationContext
        val title = tab?.title
        surface.evaluateJavascript(SNAPSHOT_JS) { raw ->
            val html = runCatching { JSONTokener(raw).nextValue() as? String }
                .getOrNull()
                .orEmpty()
            val reason = if (html.isBlank()) "页面内容为空，无法保存" else OfflinePageStore.validate(url, html)
            if (reason != null) {
                Nav.toast(reason)
                return@evaluateJavascript
            }
            // 写盘是 IO：放到后台线程，完成后回主线程提示（Toast/Looper 必须在主线程）。
            Thread {
                val page = OfflinePageStore.save(appContext, title, url, html)
                main.post {
                    if (page != null) {
                        Nav.toast("已保存到离线页面")
                        onSaved?.invoke()
                    } else {
                        Nav.toast("保存失败，请检查存储空间")
                    }
                }
            }.apply {
                name = "offline-save"
                isDaemon = true
            }.start()
        }
        return true
    }
}
