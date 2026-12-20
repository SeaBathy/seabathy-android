package au.opendepth.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartFrameTest {

    private val density = 3
    private fun dp(value: Int) = value * density

    private val screenWidth = dp(850)
    private val statusBar = dp(24)
    private val gap = dp(6)
    private val rail = HelmRules.railWidth(dp(HelmRules.RAIL_WIDTH_DP), 0, 0, RailSide.LEFT)

    /** The sea values box at the top right: its span on screen. */
    private val boxLeft = screenWidth - dp(10) - dp(160)
    private val boxRight = screenWidth - dp(10)

    @Test
    fun `beside the rail the box and banner sit just under the status bar`() {
        // Beside a left rail, the only top view is the coordinates label next to the rail.
        val label = FrameMath.Span(rail + dp(6), statusBar + dp(6), rail + dp(6) + dp(190), statusBar + dp(26))
        assertEquals(statusBar + gap, FrameMath.below(statusBar, listOf(label), boxLeft, boxRight, gap))
        // With nothing at the top at all.
        assertEquals(statusBar + gap, FrameMath.below(statusBar, emptyList(), boxLeft, boxRight, gap))
    }

    @Test
    fun `with the top bar the box sits under the bar's foot as before`() {
        val barFoot = statusBar + dp(52)
        val bar = FrameMath.Span(0, 0, screenWidth, barFoot)
        assertEquals(barFoot + gap, FrameMath.below(barFoot, listOf(bar), boxLeft, boxRight, gap))
        // Under the tide chip when that is up, at the same corner.
        val chip = FrameMath.Span(screenWidth - dp(130), barFoot + gap, screenWidth - dp(10), barFoot + gap + dp(40))
        assertEquals(chip.bottom + gap, FrameMath.below(barFoot, listOf(bar, chip), boxLeft, boxRight, gap))
    }

    @Test
    fun `views that do not share the width are ignored`() {
        // The coordinates label beside a left rail is far from the box at the right.
        val label = FrameMath.Span(rail, statusBar, rail + dp(200), statusBar + dp(30))
        assertFalse(FrameMath.overlaps(label, boxLeft, boxRight))
        assertEquals(statusBar + gap, FrameMath.below(statusBar, listOf(label), boxLeft, boxRight, gap))
        // A full-width banner (the offline test) pushes it down.
        val banner = FrameMath.Span(rail, statusBar, screenWidth, statusBar + dp(70))
        assertTrue(FrameMath.overlaps(banner, boxLeft, boxRight))
        assertEquals(banner.bottom + gap, FrameMath.below(statusBar, listOf(label, banner), boxLeft, boxRight, gap))
        // Touching edges are not sharing.
        assertFalse(FrameMath.overlaps(FrameMath.Span(0, 0, boxLeft, dp(400)), boxLeft, boxRight))
        // A view not laid out yet (no width) is kept clear of everything.
        assertTrue(FrameMath.overlaps(label, 0, 0))
    }

    @Test
    fun `nothing sits above the base`() {
        val high = FrameMath.Span(0, 0, screenWidth, dp(4))
        assertEquals(statusBar + gap, FrameMath.below(statusBar, listOf(high), boxLeft, boxRight, gap))
    }

    @Test
    fun `the Clear structure chip stacks under the anchor, track and catch chips`() {
        val barFoot = statusBar + dp(52)
        val bar = FrameMath.Span(0, 0, screenWidth, barFoot)
        val chipLeft = dp(10)
        val chipRight = chipLeft + dp(140)
        // The column holding the Catch chip, at the same top-left spot under the bar.
        val column = FrameMath.Span(chipLeft, barFoot, chipLeft + dp(110), barFoot + dp(6) + dp(36))
        val top = FrameMath.below(barFoot, listOf(bar, column), chipLeft, chipRight, dp(8))
        assertEquals(column.bottom + dp(8), top)
        assertTrue(top >= column.bottom)
        // With no chip in the column (it has no height), it sits under the bar as before.
        val empty = FrameMath.Span(chipLeft, barFoot, chipLeft, barFoot)
        assertEquals(barFoot + dp(8), FrameMath.below(barFoot, listOf(bar, empty), chipLeft, chipRight, dp(8)))
    }

    @Test
    fun `cards across the chart clear the rail on its side`() {
        val base = dp(8)
        assertEquals(base + rail to base, HelmRules.sideMargins(base, base, RailSide.LEFT, rail))
        assertEquals(base to base + rail, HelmRules.sideMargins(base, base, RailSide.RIGHT, rail))
        // With the top bar, nothing changes.
        assertEquals(base to base, HelmRules.sideMargins(base, base, null, rail))
        // A rail under a 3-button navigation bar on the left is that much wider.
        val wide = HelmRules.railWidth(dp(HelmRules.RAIL_WIDTH_DP), dp(48), 0, RailSide.LEFT)
        assertEquals(base + dp(56) + dp(48) to base, HelmRules.sideMargins(base, base, RailSide.LEFT, wide))
    }
}
