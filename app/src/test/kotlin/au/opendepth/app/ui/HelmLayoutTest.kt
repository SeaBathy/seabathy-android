package au.opendepth.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HelmLayoutTest {

    /** A phone on its side is about 360-430 dp tall; a tablet on its side 600 dp and more. */
    private val phoneSideways = 392
    private val tabletSideways = 800
    private val phoneUpright = 850

    @Test
    fun `automatic uses the rail only on a phone on its side`() {
        assertTrue(HelmRules.useRail(SidewaysLayout.AUTO, landscape = true, screenHeightDp = phoneSideways))
        assertFalse(HelmRules.useRail(SidewaysLayout.AUTO, landscape = true, screenHeightDp = tabletSideways))
        assertFalse(HelmRules.useRail(SidewaysLayout.AUTO, landscape = false, screenHeightDp = phoneUpright))
        assertFalse(HelmRules.useRail(SidewaysLayout.AUTO, landscape = false, screenHeightDp = 400))
        // Right at the limit counts as a tablet; an unknown height (0) never uses the rail.
        assertFalse(HelmRules.useRail(SidewaysLayout.AUTO, landscape = true, screenHeightDp = HelmRules.PHONE_HEIGHT_DP))
        assertTrue(HelmRules.useRail(SidewaysLayout.AUTO, landscape = true, screenHeightDp = HelmRules.PHONE_HEIGHT_DP - 1))
        assertFalse(HelmRules.useRail(SidewaysLayout.AUTO, landscape = true, screenHeightDp = 0))
    }

    @Test
    fun `always uses the rail whenever sideways, phone or tablet`() {
        assertTrue(HelmRules.useRail(SidewaysLayout.ALWAYS, landscape = true, screenHeightDp = phoneSideways))
        assertTrue(HelmRules.useRail(SidewaysLayout.ALWAYS, landscape = true, screenHeightDp = tabletSideways))
        assertFalse(HelmRules.useRail(SidewaysLayout.ALWAYS, landscape = false, screenHeightDp = phoneUpright))
        assertFalse(HelmRules.useRail(SidewaysLayout.ALWAYS, landscape = false, screenHeightDp = 1200))
    }

    @Test
    fun `top bar always never uses the rail`() {
        for (landscape in listOf(true, false)) {
            for (height in listOf(phoneSideways, tabletSideways, phoneUpright)) {
                assertFalse(HelmRules.useRail(SidewaysLayout.NEVER, landscape, height))
            }
        }
    }

    @Test
    fun `settings read back from their saved keys, unknown ones fall back`() {
        for (value in SidewaysLayout.entries) assertEquals(value, SidewaysLayout.fromKey(value.key))
        for (value in RailSide.entries) assertEquals(value, RailSide.fromKey(value.key))
        assertEquals(SidewaysLayout.AUTO, SidewaysLayout.fromKey(null))
        assertEquals(SidewaysLayout.AUTO, SidewaysLayout.fromKey("sideways"))
        assertEquals(RailSide.LEFT, RailSide.fromKey(null))
        assertEquals(RailSide.LEFT, RailSide.fromKey("top"))
    }

    @Test
    fun `the rail mirrors from one side to the other`() {
        val rail = 168
        assertEquals(24 + rail to 24, HelmRules.sideMargins(24, 24, RailSide.LEFT, rail))
        assertEquals(24 to 24 + rail, HelmRules.sideMargins(24, 24, RailSide.RIGHT, rail))
        assertEquals(24 to 30, HelmRules.sideMargins(24, 30, null, rail))
        // The rail runs under the bar or cutout on its own side only.
        assertEquals(168 + 63, HelmRules.railWidth(168, edgeLeft = 63, edgeRight = 0, side = RailSide.LEFT))
        assertEquals(168, HelmRules.railWidth(168, edgeLeft = 63, edgeRight = 0, side = RailSide.RIGHT))
        assertEquals(168 + 48, HelmRules.railWidth(168, edgeLeft = 0, edgeRight = 48, side = RailSide.RIGHT))
    }

    @Test
    fun `man overboard is last and the rest scroll above it`() {
        assertEquals(RailButton.MOB, HelmRules.ORDER.last())
        assertEquals(
            listOf(RailButton.MENU, RailButton.GPS, RailButton.WAYPOINT, RailButton.ROUTE, RailButton.MEASURE),
            HelmRules.SCROLLING
        )
        assertFalse(RailButton.MOB in HelmRules.SCROLLING)
    }

    @Test
    fun `full size buttons when the rail is tall enough`() {
        val plan = HelmRules.plan(availableDp = 392 - 24 - 8)
        assertEquals(HelmRules.BUTTON_DP, plan.buttonDp)
        assertFalse(plan.scrolls)
        assertEquals(HelmRules.SCROLLING.size * plan.slotDp, plan.listDp)
    }

    @Test
    fun `a 320 dp tall screen keeps buttons at least 44 dp with MOB in view`() {
        // Status bar 24 dp, the rail's own padding 8 dp.
        val plan = HelmRules.plan(availableDp = 320 - 24 - 8)
        assertTrue(plan.buttonDp >= 44)
        assertFalse(plan.scrolls)
        assertTrue(plan.listDp + plan.slotDp <= 320 - 24 - 8)
        // And with a 48 dp navigation bar under it too: the list scrolls, MOB keeps its place.
        val available = 320 - 24 - 8 - 48
        val short = HelmRules.plan(availableDp = available)
        assertTrue(short.buttonDp >= 44)
        assertTrue(short.scrolls)
        assertTrue(short.listDp + short.slotDp <= available)
        assertTrue(short.listDp >= short.slotDp)
    }

    @Test
    fun `every height gives buttons of at least 44 dp and MOB always fits`() {
        for (available in 100..700) {
            val plan = HelmRules.plan(available)
            assertTrue(plan.buttonDp in HelmRules.MIN_BUTTON_DP..HelmRules.BUTTON_DP)
            if (available >= 2 * plan.slotDp) assertTrue("at $available", plan.listDp + plan.slotDp <= available)
            if (!plan.scrolls) assertEquals(HelmRules.SCROLLING.size * plan.slotDp, plan.listDp)
        }
    }
}
