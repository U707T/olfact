package cn.olfact.app.ui.sheet

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import cn.olfact.app.ui.bookmark.BookmarksFragment
import cn.olfact.app.ui.browser.NetworkLogFragment
import cn.olfact.app.data.BookmarkStore
import cn.olfact.app.data.FavoriteStore
import cn.olfact.app.data.HistoryStore
import cn.olfact.app.data.ScriptAdapter
import cn.olfact.core.api.OlfactServices
import cn.olfact.core.api.ScriptStore
import cn.olfact.core.script.GmValueStore
import cn.olfact.app.ui.download.DownloadListFragment
import cn.olfact.app.ui.history.HistoryFragment
import cn.olfact.app.ui.player.FavoritesFragment
import cn.olfact.app.ui.settings.SettingsFragment
import cn.olfact.app.ui.settings.pages.ScriptFragment
import cn.olfact.app.ui.settings.pages.SiteConfigsFragment
import cn.olfact.app.ui.tools.ToolsFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * 用 Robolectric 把一级菜单页真实 Fragment 渲染成 PNG（`app/build/preview/page-*.png`），
 * 不接真机也能检查面板位置、页头、搜索条与列表卡片。
 *
 * 页面依赖的部分 Android 服务在单测环境不可用，渲染失败的页面会记录到
 * `app/build/preview/failures.txt`，不影响其它页面出图。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class PrimaryPagesRenderTest {

    private val failures = StringBuilder()
    private val dir = File("build/preview").apply { mkdirs() }

    private fun shot(name: String, factory: () -> Fragment) {
        runCatching {
            val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
            val container = FrameLayout(activity).apply { id = CONTAINER_ID }
            activity.setContentView(container)
            val fragment = factory()
            activity.supportFragmentManager.beginTransaction()
                .add(CONTAINER_ID, fragment)
                .commitNow()
            shadowOf(Looper.getMainLooper()).idle()

            val root: View = activity.window.decorView
            root.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY)
            )
            root.layout(0, 0, 1080, 2340)
            shadowOf(Looper.getMainLooper()).idle()

            val bitmap = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            FileOutputStream(File(dir, "page-$name.png")).use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }.onFailure {
            failures.appendLine("$name: ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    /** 给「有数据」的页面准备样例数据，避免预览图全是空态、看不出条目细节。 */
    private fun seed() {
        val ctx: android.content.Context =
            androidx.test.core.app.ApplicationProvider.getApplicationContext()
        listOf(
            "GitHub · olfact" to "https://github.com/U707T/olfact",
            "嗅觉浏览器 6.82 参考截图与界面说明" to "https://example.com/docs/olfact/ui/primary-pages",
            "Kotlin 协程指南" to "https://kotlinlang.org/docs/coroutines-guide.html",
            "Android Developers · 下载管理器" to "https://developer.android.com/reference/android/app/DownloadManager",
            "MDN Web Docs" to "https://developer.mozilla.org/zh-CN/docs/Web"
        ).forEach { (title, url) -> HistoryStore.record(ctx, title, url) }

        listOf(
            "嗅觉浏览器项目主页" to "https://github.com/U707T/olfact",
            "Kotlin 官方文档" to "https://kotlinlang.org/docs/home.html",
            "Android 开发者指南" to "https://developer.android.com/guide"
        ).forEach { (title, url) -> BookmarkStore.add(ctx, title, url) }

        listOf(
            "示例视频 · 第一集" to "https://example.com/media/ep1.mp4",
            "示例视频 · 第二集" to "https://example.com/media/ep2.mp4",
            "示例播客" to "https://example.com/media/podcast.mp3"
        ).forEach { (title, url) -> FavoriteStore.add(ctx, title, url, mediaType = "video/mp4") }
    }

    /** 插件预览用三份样例脚本（两份启用、一份停用），只写 Robolectric 的临时目录。 */
    private fun seedScripts(ctx: android.content.Context): ScriptStore {
        val store = cn.olfact.core.script.ScriptStore(File(ctx.filesDir, "preview-userscripts"))
        val scripts = listOf(
            Triple(
                "github.com_GitHub 增强", "https://github.com/*", "1.2.0"
            ),
            Triple(
                "bilibili.com_Bilibili 清爽", "https://www.bilibili.com/*", "2.0.1"
            ),
            Triple(
                "example.com_示例插件", "https://example.com/*", "0.9.0"
            )
        )
        scripts.forEach { (name, match, version) ->
            store.install(
                """
                // ==UserScript==
                // @name         $name
                // @namespace    https://example.com/preview/$version
                // @version      $version
                // @description  一级页渲染预览样例
                // @match        $match
                // @run-at       document-end
                // ==/UserScript==
                (function () { /* preview */ })();
                """.trimIndent()
            )
        }
        store.list().getOrNull(2)?.let { store.setEnabled(it.id, false) }
        return ScriptAdapter(store, GmValueStore(File(ctx.filesDir, "preview-gm")))
    }

    @Test
    fun renderPrimaryPages() {
        // 这个用例的产物会作为人工验收预览；先删掉上一次的失败记录，避免把旧结果当成本次结果。
        File(dir, "failures.txt").delete()
        seed()
        shot("history") { HistoryFragment() }
        val ctx: android.content.Context =
            androidx.test.core.app.ApplicationProvider.getApplicationContext()
        val previousStore = OlfactServices.scriptStore
        OlfactServices.scriptStore = seedScripts(ctx)
        shot("plugin") { ScriptFragment() }
        OlfactServices.scriptStore = previousStore
        shot("settings") { SettingsFragment() }
        shot("bookmark") { BookmarksFragment() }
        shot("favorites") { FavoritesFragment() }
        shot("tools") { ToolsFragment() }
        shot("sites") { SiteConfigsFragment.newInstance() }
        shot("networklog") { NetworkLogFragment() }
        shot("download") { DownloadListFragment() }

        if (failures.isNotEmpty()) {
            File(dir, "failures.txt").writeText(failures.toString())
        }
        assertEquals("有页面未渲出：见 build/preview/failures.txt", "", failures.toString())
        listOf(
            "history", "plugin", "settings", "bookmark", "favorites",
            "tools", "sites", "networklog", "download"
        ).forEach { name ->
            assertTrue("缺少页面预览：page-$name.png", File(dir, "page-$name.png").isFile)
        }
    }

    private companion object {
        const val CONTAINER_ID = 0x0F0F01
    }
}
