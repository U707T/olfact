package cn.olfact.app.ui.sheet

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import cn.olfact.core.uikit.SheetPageView
import cn.olfact.core.uikit.EmptyView
import cn.olfact.core.uikit.sheetCard
import java.io.File
import java.io.FileOutputStream

/**
 * 一级页外壳的「渲染预览」：用 Robolectric 原生图形把 SheetPageView 画成 PNG，
 * 方便不接真机也能核对面板位置、圆角、页头与条目间距。
 *
 * 产物：`app/build/preview/` 目录下的 PNG（不进版本库）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-xxhdpi")
class SheetRenderPreviewTest {

    /** 空态动作是居中的按钮，不是贴在父布局左侧的一行绿色标签。 */
    @Test
    fun emptyViewActionIsACenteredWrapContentButton() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val empty = EmptyView(activity).apply { setAction("新增") {} }
        val action = empty.getChildAt(2) as TextView
        assertEquals("新增", action.text.toString())
        assertEquals(Gravity.CENTER_HORIZONTAL, action.gravity and Gravity.HORIZONTAL_GRAVITY_MASK)
        assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, action.layoutParams.width)
    }

    /** 点面板空白处不能穿透到遮罩关闭页面；点顶部遮罩仍应返回。 */
    @Test
    fun panelConsumesTouchAndScrimStillGoesBack() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val sheet = SheetPageView(activity).apply { animateEnter = false }
        activity.setContentView(sheet)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        sheet.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY)
        )
        sheet.layout(0, 0, 1080, 2340)
        var backs = 0
        sheet.onBack = { backs++ }

        fun tap(x: Int, y: Int) {
            val t = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x.toFloat(), y.toFloat(), 0)
            sheet.dispatchTouchEvent(down)
            down.recycle()
            val up = MotionEvent.obtain(t, t + 20, MotionEvent.ACTION_UP, x.toFloat(), y.toFloat(), 0)
            sheet.dispatchTouchEvent(up)
            up.recycle()
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }

        tap(540, 400) // 白色面板内部
        assertEquals("点面板不应触发关闭", 0, backs)
        tap(540, 100) // 顶部遮罩
        assertEquals("点遮罩应返回上一级", 1, backs)
    }

    private fun render(name: String, build: (Activity, SheetPageView) -> Unit) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val sheet = SheetPageView(activity).apply { animateEnter = false }
        build(activity, sheet)
        activity.setContentView(sheet)
        shadowOf(android.os.Looper.getMainLooper()).idle()

        val w = 1080
        val h = 2340
        sheet.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        sheet.layout(0, 0, w, h)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        sheet.draw(Canvas(bitmap))
        val dir = File("build/preview").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        assertTrue(bitmap.width == w && bitmap.height == h)
    }

    @Test
    fun historySheet() {
        render("history") { ctx, sheet ->
            val d = ctx.resources.displayMetrics.density
            fun dp(v: Int) = (v * d).toInt()
            sheet.header.title = "历史记录"
            sheet.header.addTextAction("删除") {}
            sheet.searchInline("搜索", heightDp = 28, radiusDp = 14)

            val column = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(0xFFEEF2F5.toInt())
                setPadding(dp(5), dp(5), dp(5), dp(24))
            }
            fun header(text: String) {
                column.addView(TextView(ctx).apply {
                    this.text = text
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(0xFF838383.toInt())
                    setPadding(dp(7), dp(10), dp(7), dp(2))
                })
            }
            fun row(title: String, url: String) {
                val card = sheetCard(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(5), dp(5), dp(5), dp(5))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = dp(6)
                        marginStart = dp(5)
                        marginEnd = dp(5)
                    }
                }
                card.addView(TextView(ctx).apply {
                    text = title
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
                    setTextColor(0xFF333333.toInt())
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                card.addView(TextView(ctx).apply {
                    text = url
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTextColor(0xFF888888.toInt())
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(5), 0, 0)
                })
                column.addView(card)
            }
            header("今天")
            row("GitHub · olfact", "https://github.com/U707T/olfact")
            row("嗅觉浏览器 6.82 参考截图与界面说明", "https://example.com/docs/olfact/ui")
            row("Kotlin 协程指南", "https://kotlinlang.org/docs/coroutines-guide.html")
            header("昨天")
            row("Android Developers", "https://developer.android.com/guide")
            row("MDN Web Docs", "https://developer.mozilla.org/zh-CN/")
            sheet.body.addView(
                column,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
        }
    }

    /** 设置首页：灰面板、194dp、白卡 10dp/15dp、行 46dp（8+30+8）。 */
    @Test
    fun settingsSheet() {
        render("settings") { ctx, sheet ->
            val d = ctx.resources.displayMetrics.density
            fun dp(v: Int) = (v * d).toInt()
            sheet.panelTopDp = 194
            sheet.panelBackgroundRes = cn.olfact.core.R.drawable.uikit_bg_sheet_gray
            sheet.header.visibility = View.GONE
            sheet.searchBelow("搜索设置", heightDp = 28, radiusDp = 14)

            val column = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(15), dp(8), dp(15), dp(24))
            }
            val entries = listOf(
                listOf("基本设置", "外观 / 手势", "下载相关", "广告拦截", "嗅探和播放器"),
                listOf("奇妙工具箱", "数据备份", "更多设置"),
                listOf("关于")
            )
            entries.forEach { group ->
                val card = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    background = GradientDrawable().apply {
                        cornerRadius = dp(10).toFloat()
                        setColor(0xFFFFFFFF.toInt())
                    }
                    setPadding(0, dp(5), 0, dp(5))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(15) }
                }
                group.forEach { label ->
                    val row = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(15), dp(8), dp(8), dp(8))
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(7) }
                    }
                    row.addView(ImageView(ctx).apply {
                        setImageResource(cn.olfact.core.R.drawable.uikit_ic_settings)
                        setPadding(dp(3), dp(3), dp(3), dp(3))
                    }, LinearLayout.LayoutParams(dp(30), dp(30)))
                    row.addView(TextView(ctx).apply {
                        text = label
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                        setTextColor(0xFF222222.toInt())
                        setPadding(dp(12), 0, 0, 0)
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    row.addView(ImageView(ctx).apply {
                        setImageResource(cn.olfact.core.R.drawable.uikit_ic_arrow_right)
                    }, LinearLayout.LayoutParams(dp(30), dp(30)))
                    card.addView(row)
                }
                column.addView(card)
            }
            sheet.body.addView(
                column,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
        }
    }
}
