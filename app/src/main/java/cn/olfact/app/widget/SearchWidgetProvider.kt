package cn.olfact.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import cn.olfact.app.MainActivity
import cn.olfact.app.R

/**
 * 桌面搜索小部件（P1-15 / I4，原版 `SearchAppWidget`）。
 *
 * 行为：桌面上的「嗅觉浏览器」搜索条，点一下打开应用首页并聚焦搜索框。
 * 收不到输入法/WebView，所以小部件本身不承载输入，只做入口（RemoteViews 的限制）。
 *
 * 首页聚焦靠 intent 额外字段 [EXTRA_FOCUS_SEARCH]：
 * MainActivity 收到后 `Nav.openHome()` 并调用 `HomeFragment.focusSearch()`。
 * 这段分发逻辑在 B 组名下的 `MainActivity.kt`，E 组不改，已在交付报告里给出要加的代码。
 *
 * manifest 需要 lead 添加的 receiver 与 meta-data 见交付报告（本组不碰 AndroidManifest.xml）。
 */
class SearchWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        appWidgetIds.forEach { id ->
            runCatching { appWidgetManager.updateAppWidget(id, buildViews(context)) }
        }
    }

    companion object {
        /** 点击小部件时带给 MainActivity 的额外字段：打开首页并聚焦搜索框。 */
        const val EXTRA_FOCUS_SEARCH = "cn.olfact.widget.EXTRA_FOCUS_SEARCH"

        private const val REQUEST_CODE = 0x0F1A

        /** 小部件的固定视图（布局里没有动态内容，所有字段都是静态的）。 */
        fun buildViews(context: Context): RemoteViews =
            RemoteViews(context.packageName, R.layout.widget_search).apply {
                setOnClickPendingIntent(R.id.widget_search_root, clickPendingIntent(context))
            }

        /** 点击后打开的 intent：主界面 + 聚焦搜索标记；`CLEAR_TOP` 避免重复压 Activity。 */
        fun clickIntent(context: Context): Intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_FOCUS_SEARCH, true)
        }

        private fun clickPendingIntent(context: Context): PendingIntent =
            PendingIntent.getActivity(
                context,
                REQUEST_CODE,
                clickIntent(context),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
    }
}
