package cn.olfact.app.ui.theme

import android.content.Context
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import cn.olfact.app.R
import cn.olfact.app.data.AppSettings
import cn.olfact.app.data.K
import cn.olfact.app.ui.settings.Row
import cn.olfact.app.ui.settings.SettingsSpecs
import cn.olfact.core.uikit.accentColor
import cn.olfact.core.uikit.accentSoftColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 主题色不是只做一个选项：每个色卡都要能解析到不同且有效的强调色，并进入设置页。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThemePaletteTest {

    private lateinit var app: Context

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        AppSettings.init(app)
        AppSettings.reset()
    }

    @Test
    fun allPalettesResolveToDistinctAccentThemeColors() {
        val resolved = ThemePalette.entries.map { palette ->
            val themed = androidx.appcompat.view.ContextThemeWrapper(app, palette.styleRes)
            val accent = themed.accentColor()
            assertEquals(
                "主题样式应把 olfactAccent 指向该色卡资源：${palette.id}",
                ContextCompat.getColor(themed, palette.colorRes),
                accent
            )
            assertEquals(
                "主题样式应把 olfactAccentSoft 指向该色卡浅底：${palette.id}",
                ContextCompat.getColor(themed, palette.softRes),
                themed.accentSoftColor()
            )
            assertNotEquals(
                "强调色不能退回页面底色：${palette.id}",
                ContextCompat.getColor(themed, cn.olfact.core.R.color.uikit_page_bg),
                accent
            )
            accent
        }
        assertEquals("应提供 14 款主题色（原版 + 13 款可选）", 14, resolved.size)
        assertEquals("14 款主题色应互不重复", 14, resolved.toSet().size)
    }

    @Test
    fun appearancePageExposesThemeColorAndSelectionRoundTrips() {
        val rows = SettingsSpecs.build("appearance").sections.flatMap { it.rows }
        val row = rows.filterIsInstance<Row.Nav>().firstOrNull { it.title == "主题色" }
        assertNotNull("外观设置里应有独立的主题色入口", row)
        assertTrue(row!!.summaryProvider?.invoke().orEmpty().contains("原版"))

        AppSettings.set(K.THEME_COLOR, ThemePalette.TEAL.id)
        assertEquals(ThemePalette.TEAL, ThemePalette.current())
        assertEquals(ThemePalette.DEFAULT, ThemePalette.fromId("not-a-theme"))
        assertEquals(ThemePalette.DEFAULT, ThemePalette.fromId(null))
        AppSettings.set(K.THEME_COLOR, ThemePalette.DEFAULT.id)
    }
}
