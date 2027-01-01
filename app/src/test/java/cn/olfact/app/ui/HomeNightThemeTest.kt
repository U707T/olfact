package cn.olfact.app.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import cn.olfact.app.R
import cn.olfact.app.data.BookmarkStore
import cn.olfact.app.data.HomeLayoutStore
import cn.olfact.app.data.HomeShortcutStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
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
 * 首页夜间配色回归（values-night/colors_home.xml + drawable-night/home_chevron.xml）：
 *
 * 旧实现里 `home_card_bg` 没有夜间值（日间浅蓝 #80DCE3EE 直接叠在深色页面上），
 * 编辑条写死 #F2FFFFFF、壁纸遮罩写死 #59FFFFFF、统计卡箭头是深色 —— 夜间会出现
 * 「浅色卡片/白条 + 浅色文字」。本测试锁定夜间 token 与实际渲染，并出图
 * `home-night.png` / `home-edit-night.png`。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h780dp-night-xxhdpi")
class HomeNightThemeTest {

    private lateinit var context: Context
    private lateinit var activity: FragmentActivity

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(HomeLayoutStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        HomeShortcutStore.clearCacheForTests()
        BookmarkStore.clearForTests()
        File(context.filesDir, "home_shortcuts.json").delete()
        activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
    }

    @Test
    fun nightHomeUsesDarkTokensAndCompactEditBar() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val nightMask = app.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        assertEquals(
            "测试应运行在 night 资源限定符下",
            Configuration.UI_MODE_NIGHT_YES,
            nightMask
        )

        // 1) 夜间 token：深色卡片底、深色编辑条、半透明黑遮罩、灰描边。
        assertEquals(0xCC26262A.toInt(), ContextCompat.getColor(app, R.color.home_card_bg))
        assertEquals(0xF21C1C1E.toInt(), ContextCompat.getColor(app, R.color.home_edit_bar_bg))
        assertEquals(0xFF3A3A3C.toInt(), ContextCompat.getColor(app, R.color.home_search_stroke))
        assertEquals(0x66000000, ContextCompat.getColor(app, R.color.home_wallpaper_scrim))

        // 2) 卡片 drawable 实际解析成夜间底色（不是日间 #80DCE3EE）。
        val card = ContextCompat.getDrawable(app, R.drawable.bg_home_card) as GradientDrawable
        assertEquals(
            "夜间诗词/统计卡底色应为深色",
            0xCC26262A.toInt(),
            card.color?.defaultColor
        )
        // drawable-night/home_chevron.xml：统计卡行尾箭头夜间应为浅色（日间是 #CC575B66）。
        val chevron = ContextCompat.getDrawable(app, R.drawable.home_chevron)!!
        val chevronBitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        chevron.setBounds(0, 0, 96, 96)
        chevron.draw(Canvas(chevronBitmap))
        var brightestRed = 0
        for (y in 0 until 96) for (x in 0 until 96) {
            brightestRed = maxOf(brightestRed, android.graphics.Color.red(chevronBitmap.getPixel(x, y)))
        }
        assertTrue("夜间统计卡箭头应为浅色（最亮 R=$brightestRed，日间约 87）", brightestRed >= 150)

        // 3) 渲染首页：浅色文字 + 深色卡片。
        val container = FrameLayout(activity).apply { id = 0x2003 }
        activity.setContentView(container)
        activity.supportFragmentManager.beginTransaction()
            .add(0x2003, HomeFragment())
            .commitNow()
        shadowOf(Looper.getMainLooper()).idle()
        val quote = activity.findViewById<TextView>(R.id.quoteText)
        assertEquals(
            "夜间正文应为浅色（uikit_text_primary night）",
            ContextCompat.getColor(activity, R.color.text_primary),
            quote.currentTextColor
        )
        layoutAndDraw("home-night.png")

        // 4) 编辑态：底栏用日/夜 token（非固定白底），仍是单行紧凑高度。
        val row = activity.findViewById<LinearLayout>(R.id.shortcuts).getChildAt(0) as ViewGroup
        row.getChildAt(0).performLongClick()
        shadowOf(Looper.getMainLooper()).idle()
        layoutAndDraw("home-edit-night.png")
        val bar = activity.findViewById<View>(R.id.editBar)
        val density = activity.resources.displayMetrics.density
        assertEquals(View.VISIBLE, bar.visibility)
        // bg_home_edit_bar 是「token 背景 + 顶部 1dp 分隔线」两层 LayerDrawable；
        // 第一层底色在夜间必须解析成深色，而不是旧 layout 里写死的 #F2FFFFFF。
        val layers = bar.background as? android.graphics.drawable.LayerDrawable
        assertTrue("编辑条背景应为带顶部分隔线的 LayerDrawable", layers != null)
        assertEquals(2, layers!!.numberOfLayers)
        val editBg = layers.getDrawable(0) as GradientDrawable
        assertEquals(
            "夜间编辑条底色应为深色 token",
            0xF21C1C1E.toInt(),
            editBg.color?.defaultColor
        )
        assertTrue(
            "夜间单行编辑条高度 <= 70dp，实际 ${bar.height / density}dp",
            bar.height in (48 * density).toInt()..(70 * density).toInt()
        )
    }

    private fun layoutAndDraw(name: String) {
        val metrics = activity.resources.displayMetrics
        val decor = activity.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.EXACTLY)
        )
        decor.layout(0, 0, metrics.widthPixels, metrics.heightPixels)
        shadowOf(Looper.getMainLooper()).idle()
        val bitmap = Bitmap.createBitmap(metrics.widthPixels, metrics.heightPixels, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bitmap))
        val dir = File("build/preview").apply { mkdirs() }
        FileOutputStream(File(dir, name)).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue(File(dir, name).isFile)
    }
}
