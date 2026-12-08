package au.opendepth.app.map

import au.opendepth.app.model.ChartColours
import au.opendepth.app.model.ChartFineLines
import au.opendepth.app.model.ChartSpec
import au.opendepth.app.nav.DepthUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ChartLevelsTest {

    /** The soft style with fine lines waiting until zoomed in close (no longer the default). */
    private val metres = ChartSpec(fineLines = ChartFineLines.CLOSE)

    // ---------------------------------------------------------------- the lines

    @Test
    fun `auto is a line every metre in the shallows, wider past 50 m`() {
        val depths = ChartLevels.lineDepths(metres, 70.0)
        assertEquals((1..50).map { it.toDouble() } + listOf(55.0, 60.0, 65.0, 70.0), depths)
    }

    @Test
    fun `auto keeps widening in deep water, as on a paper chart`() {
        val depths = ChartLevels.lineDepths(metres, 1200.0)
        assertTrue(210.0 in depths && 205.0 !in depths)
        assertTrue(550.0 in depths && 510.0 !in depths)
        assertTrue(1100.0 in depths && 1050.0 !in depths)
    }

    @Test
    fun `a spacing gives its multiples, and a list exactly its depths`() {
        assertEquals(listOf(5.0, 10.0, 15.0, 20.0), ChartLevels.lineDepths(metres.copy(lines = "5"), 22.0))
        assertEquals(listOf(2.0, 5.0, 10.0, 20.0), ChartLevels.lineDepths(metres.copy(lines = "2, 5, 10, 20, 50"), 30.0))
        assertEquals(listOf(2.0, 5.0, 10.0), ChartLevels.lineDepths(metres.copy(lines = "10 5;2"), 30.0))
        // The same spacing everywhere when it is not to widen.
        assertTrue(ChartLevels.lineDepths(metres.copy(lines = "2", widerInDeep = false), 80.0).contains(62.0))
    }

    @Test
    fun `lines stay within the line depths`() {
        val depths = ChartLevels.lineDepths(metres.copy(lines = "5", linesFrom = 10.0, linesTo = 30.0), 100.0)
        assertEquals(listOf(10.0, 15.0, 20.0, 25.0, 30.0), depths)
    }

    @Test
    fun `feet and fathoms have their own round numbers`() {
        val feet = ChartSpec.defaultsFor(DepthUnit.FEET)
        assertEquals(listOf(5.0, 10.0, 15.0), ChartLevels.lineDepths(feet, 16.0))
        val fathoms = ChartSpec.defaultsFor(DepthUnit.FATHOMS)
        assertEquals(listOf(1.0, 2.0, 3.0), ChartLevels.lineDepths(fathoms, 3.5))
    }

    @Test
    fun `settings that cannot make a chart say why`() {
        for (bad in listOf("five", "0", "-2")) {
            try {
                ChartLevels.lineDepths(metres.copy(lines = bad), 50.0)
                fail("'$bad' was taken")
            } catch (expected: ChartLevels.SpecError) {
                assertTrue(expected.message!!.startsWith("Lines every"))
            }
        }
        try {
            ChartLevels.lineDepths(metres.copy(lines = "0.1", widerInDeep = false), 1000.0)
            fail("ten thousand lines were taken")
        } catch (expected: ChartLevels.SpecError) {
            assertTrue(expected.message!!.contains("wider spacing"))
        }
    }

    @Test
    fun `lines every 5 m are bold, and so are the wider ones in deep water`() {
        val plan = ChartLevels.plan(metres, -2.0, 70.0)
        fun level(d: Double) = plan.levels.first { it.depth == d }
        assertTrue(level(5.0).bold)
        assertFalse(level(3.0).bold)
        assertTrue(level(55.0).bold)
        // The shoreline, where the file has ground above zero.
        assertTrue(level(0.0).bold)
        // Fine lines wait until zoomed in close, when asked to.
        assertTrue(level(3.0).fine)
        assertFalse(level(5.0).fine)
    }

    // ---------------------------------------------------------------- the colours

    @Test
    fun `the soft chart style steps at every line and is white from 20 m`() {
        val plan = ChartLevels.plan(metres, -3.0, 40.0)
        val bands = plan.bands
        assertEquals(0xFFEF73, bands[0].colour) // land
        assertEquals(0.0, bands[1].from, 0.0)
        assertEquals(0x9CCD00, bands[1].colour) // the drying strip
        assertEquals(1.5, bands[2].from, 0.0)
        assertEquals(0x20B4FC, bands[2].colour) // strongest blue first
        assertEquals(ChartLevels.WHITE, bands.last().colour)
        assertEquals(20.0, bands.last().from, 0.0)
        // Lighter with depth.
        val blues = bands.filter { it.from >= 1.5 && it.colour != ChartLevels.WHITE }.map { (it.colour!! shr 16) and 0xFF }
        assertEquals(blues, blues.sorted())
        // Every colour edge is one of the chart's lines.
        val depths = plan.levels.map { it.depth }
        for (band in bands.drop(1)) assertTrue("no line at ${band.from}", depths.any { kotlin.math.abs(it - band.from) < 1e-9 })
    }

    @Test
    fun `the paper chart style has its four bands, each on a line`() {
        val spec = metres.copy(colours = ChartColours.PAPER, lines = "5")
        val plan = ChartLevels.plan(spec, 0.5, 30.0)
        assertEquals(listOf(0.0, 1.5, 2.0, 5.0, 10.0), plan.bands.drop(1).map { it.from })
        assertEquals(0xD4EAEE, ChartLevels.colourAt(plan.bands, 25.0))
        // 2 m is not every 5 m, but is a colour edge, so it gets a line.
        assertNotNull(plan.levels.firstOrNull { it.depth == 2.0 })
        // No ground above zero here, so no land colour.
        assertNull(plan.bands[0].colour)
    }

    @Test
    fun `the safety depth turns shallower water red, with a bold line`() {
        val plan = ChartLevels.plan(metres.copy(safetyDepth = 4.0), -1.0, 30.0)
        assertEquals(ChartLevels.SHALLOW, ChartLevels.colourAt(plan.bands, 3.0))
        assertEquals(0x9CCD00, ChartLevels.colourAt(plan.bands, 1.0)) // the drying strip stays green
        assertTrue(ChartLevels.colourAt(plan.bands, 4.5) != ChartLevels.SHALLOW)
        assertTrue(plan.levels.first { it.depth == 4.0 }.safety)
    }

    @Test
    fun `a highlighted range is drawn in its own colour`() {
        val plan = ChartLevels.plan(metres.copy(highlightFrom = 10.0, highlightTo = 20.0), -1.0, 40.0)
        assertEquals(ChartSpec.DEFAULT_HIGHLIGHT, ChartLevels.colourAt(plan.bands, 15.0))
        assertTrue(ChartLevels.colourAt(plan.bands, 25.0) != ChartSpec.DEFAULT_HIGHLIGHT)
    }

    @Test
    fun `water outside the line depths can be left clear`() {
        val spec = metres.copy(lines = "5", linesTo = 20.0, onlyWithinLines = true)
        val plan = ChartLevels.plan(spec, -1.0, 60.0)
        assertNull(ChartLevels.colourAt(plan.bands, 30.0))
        assertNotNull(ChartLevels.colourAt(plan.bands, 12.0))
        assertNotNull(ChartLevels.colourAt(plan.bands, 1.0)) // the drying strip still shows
        // The line depths start at the surface, so the shallows keep their colours.
        assertNotNull(ChartLevels.colourAt(plan.bands, 3.0))
    }

    @Test
    fun `lines only, with no colour areas`() {
        val plan = ChartLevels.plan(metres.copy(areas = false), -1.0, 20.0)
        assertTrue(plan.bands.isEmpty())
        assertTrue(plan.levels.isNotEmpty())
    }

    @Test
    fun `zoomed out the colours step only at the bold lines`() {
        val plan = ChartLevels.plan(metres, -1.0, 30.0)
        val out = plan.zoomedOutBands!!
        val steps = out.filter { it.from >= 1.5 }.map { it.from }
        assertEquals(listOf(1.5, 5.0, 10.0, 15.0, 20.0), steps)
        assertNull(ChartLevels.plan(metres.copy(fineLines = ChartFineLines.ALWAYS), -1.0, 30.0).zoomedOutBands)
    }

    @Test
    fun `custom colours are read, with the drying strip as min`() {
        val (drying, water) = ChartLevels.parseCustom("min:83B295, 0:73b6ef, 5:#BAD5E1")
        assertEquals(0x83B295, drying)
        assertEquals(listOf(0.0 to 0x73B6EF, 5.0 to 0xBAD5E1), water)
        for (bad in listOf("5-BAD5E1", "5:BAD5", "deep:BAD5E1")) {
            try {
                ChartLevels.parseCustom(bad)
                fail("'$bad' was taken")
            } catch (expected: ChartLevels.SpecError) {
                assertTrue(expected.message!!.startsWith("Custom colours"))
            }
        }
    }

    // ---------------------------------------------------------------- labels

    @Test
    fun `depths are written as on a chart`() {
        assertEquals("5", ChartLevels.label(5.0))
        assertEquals("1.5", ChartLevels.label(1.5))
        assertEquals("0.25", ChartLevels.label(0.25))
        // Soundings to a tenth, never rounded deeper.
        assertEquals("4.3", ChartLevels.soundingLabel(4.39))
        assertEquals("5", ChartLevels.soundingLabel(5.04))
        assertEquals("31", ChartLevels.soundingLabel(31.9))
        assertEquals("#0A0B0C", ChartLevels.hex(0x0A0B0C))
    }
}
