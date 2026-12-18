package cn.olfact.core.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeWallpaperTest {

    @Test
    fun normalizeMode() {
        assertEquals(HomeWallpaper.MODE_DEFAULT, HomeWallpaper.normalizeMode(null))
        assertEquals(HomeWallpaper.MODE_DEFAULT, HomeWallpaper.normalizeMode(""))
        assertEquals(HomeWallpaper.MODE_DEFAULT, HomeWallpaper.normalizeMode("whatever"))
        assertEquals(HomeWallpaper.MODE_CUSTOM, HomeWallpaper.normalizeMode(" CUSTOM "))
        assertEquals(HomeWallpaper.MODE_RANDOM, HomeWallpaper.normalizeMode("random"))
    }

    @Test
    fun modeLabelAndEnabled() {
        assertEquals("默认", HomeWallpaper.modeLabel(null))
        assertEquals("自定义", HomeWallpaper.modeLabel("custom"))
        assertEquals("随机", HomeWallpaper.modeLabel("random"))
        assertFalse(HomeWallpaper.enabled("default"))
        assertTrue(HomeWallpaper.enabled("custom"))
        assertTrue(HomeWallpaper.enabled("random"))
    }

    @Test
    fun pickRandomWithoutFilesReturnsNull() {
        assertNull(HomeWallpaper.pickRandom(emptyList(), null, 0))
        assertNull(HomeWallpaper.pickRandom(listOf("", "  "), null, 0))
    }

    @Test
    fun pickRandomSingleFileAlwaysSame() {
        assertEquals("a.jpg", HomeWallpaper.pickRandom(listOf("a.jpg"), "a.jpg", 7))
    }

    @Test
    fun pickRandomAvoidsPreviousWhenPossible() {
        val files = listOf("a.jpg", "b.jpg", "c.jpg")
        for (seed in 0..9) {
            val picked = HomeWallpaper.pickRandom(files, "b.jpg", seed)
            assertNotNull(picked)
            assertTrue(picked != "b.jpg")
        }
    }

    @Test
    fun pickRandomFallsBackWhenOnlyPreviousExists() {
        assertEquals("a.jpg", HomeWallpaper.pickRandom(listOf("a.jpg"), "a.jpg", 3))
    }

    @Test
    fun pickRandomIsStableForSameSeed() {
        val files = listOf("a.jpg", "b.jpg", "c.jpg")
        assertEquals(
            HomeWallpaper.pickRandom(files, null, 4),
            HomeWallpaper.pickRandom(files, null, 4)
        )
        // 负数随机源也不能抛（Random.nextInt 不会为负，但上层可能传入任意整型）。
        assertNotNull(HomeWallpaper.pickRandom(files, null, -1))
    }

    @Test
    fun iconPaletteDefaultIsNull() {
        assertNull(HomeWallpaper.iconPalette(null))
        assertNull(HomeWallpaper.iconPalette(""))
        assertNull(HomeWallpaper.iconPalette("readable"))
    }

    @Test
    fun iconPalettePresets() {
        val light = HomeWallpaper.iconPalette("light")
        assertNotNull(light)
        assertTrue(HomeWallpaper.isLight(light!!.circleArgb))
        assertFalse(HomeWallpaper.isLight(light.glyphArgb))

        val dark = HomeWallpaper.iconPalette("dark")
        assertNotNull(dark)
        assertFalse(HomeWallpaper.isLight(dark!!.circleArgb))
        assertTrue(HomeWallpaper.isLight(dark.glyphArgb))

        assertEquals("浅色", HomeWallpaper.iconColorLabel("light"))
        assertEquals("深色", HomeWallpaper.iconColorLabel("dark"))
        assertEquals("默认", HomeWallpaper.iconColorLabel(""))
    }

    @Test
    fun iconPaletteCustomColorChoosesReadableGlyph() {
        val pale = HomeWallpaper.iconPalette("#FFFFFF")
        assertNotNull(pale)
        assertTrue(HomeWallpaper.isLight(pale!!.circleArgb))
        assertFalse(HomeWallpaper.isLight(pale.glyphArgb))

        val deep = HomeWallpaper.iconPalette("#101010")
        assertNotNull(deep)
        assertFalse(HomeWallpaper.isLight(deep!!.circleArgb))
        assertTrue(HomeWallpaper.isLight(deep.glyphArgb))
    }

    @Test
    fun parseColor() {
        assertEquals(0xFFFF0000.toInt(), HomeWallpaper.parseColor("#FF0000"))
        assertEquals(0xFFFF0000.toInt(), HomeWallpaper.parseColor("#F00"))
        assertEquals(0x80FF0000.toInt(), HomeWallpaper.parseColor("#80FF0000"))
        assertEquals(0xFFFF0000.toInt(), HomeWallpaper.parseColor(" #ff0000 "))
        assertNull(HomeWallpaper.parseColor("FF0000"))
        assertNull(HomeWallpaper.parseColor("#GGGGGG"))
        assertNull(HomeWallpaper.parseColor("#FF00"))
    }

    @Test
    fun formatColorRoundTrip() {
        assertEquals("#FF0000", HomeWallpaper.formatColor(0xFFFF0000.toInt()))
        assertEquals("#80FF0000", HomeWallpaper.formatColor(0x80FF0000.toInt()))
        assertEquals("#80FF0000", HomeWallpaper.iconColorLabel("#80ff0000"))
    }
}
