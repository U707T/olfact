package cn.olfact.app.ui.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class SelectionOverlayPositionTest {

    @Test
    fun placesBelowSelectionToAvoidNativeToolbar() {
        val p = SelectionOverlayPosition.place(
            left = 100f, top = 300f, right = 200f, bottom = 340f,
            scale = 1f, containerWidth = 1000, containerHeight = 2000,
            buttonSize = 40, gap = 8
        )
        assertEquals(130, p.x)
        assertEquals(348, p.y)
    }

    @Test
    fun fallsBelowSelectionNearTop() {
        val p = SelectionOverlayPosition.place(
            left = 0f, top = 10f, right = 20f, bottom = 30f,
            scale = 1f, containerWidth = 1000, containerHeight = 2000,
            buttonSize = 40, gap = 8
        )
        assertEquals(0, p.x)
        assertEquals(38, p.y)
    }

    @Test
    fun appliesWebViewScale() {
        val p = SelectionOverlayPosition.place(
            left = 100f, top = 300f, right = 200f, bottom = 340f,
            scale = 2f, containerWidth = 1000, containerHeight = 2000,
            buttonSize = 40, gap = 8
        )
        assertEquals(280, p.x)
        assertEquals(688, p.y)
    }

    @Test
    fun clampsInsideContainer() {
        val p = SelectionOverlayPosition.place(
            left = 990f, top = 1990f, right = 1000f, bottom = 2000f,
            scale = 1f, containerWidth = 1000, containerHeight = 2000,
            buttonSize = 40, gap = 8
        )
        assertEquals(960, p.x)
        assertEquals(1942, p.y)
    }

    @Test
    fun invalidScaleFallsBackToOne() {
        val p = SelectionOverlayPosition.place(
            left = 100f, top = 300f, right = 200f, bottom = 340f,
            scale = 0f, containerWidth = 1000, containerHeight = 2000,
            buttonSize = 40, gap = 8
        )
        assertEquals(130, p.x)
        assertEquals(348, p.y)
    }
}
