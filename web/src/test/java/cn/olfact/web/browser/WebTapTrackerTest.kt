package cn.olfact.web.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebTapTrackerTest {
    @Test fun `a small movement within slop is still a tap`() {
        val tracker = WebTapTracker(8f)
        tracker.down(100f, 100f)
        tracker.move(105f, 103f)
        assertTrue(tracker.up(105f, 103f))
    }

    @Test fun `a drag never becomes a tap even when the finger returns`() {
        val tracker = WebTapTracker(8f)
        tracker.down(100f, 100f)
        tracker.move(120f, 100f)
        tracker.move(100f, 100f)
        assertFalse(tracker.up(100f, 100f))
    }

    @Test fun `cancelled and multi touch gestures are not taps`() {
        val tracker = WebTapTracker(8f)
        tracker.down(10f, 10f)
        tracker.pointerDown()
        assertFalse(tracker.up(10f, 10f))

        tracker.down(10f, 10f)
        tracker.cancel()
        assertFalse(tracker.up(10f, 10f))
    }

    @Test fun `up without a down is ignored and a new down resets state`() {
        val tracker = WebTapTracker(8f)
        assertFalse(tracker.up(10f, 10f))

        tracker.down(10f, 10f)
        tracker.move(30f, 10f)
        tracker.down(50f, 50f)
        assertTrue(tracker.up(54f, 53f))
    }
}
