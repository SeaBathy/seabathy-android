package au.opendepth.app.map

import au.opendepth.app.model.DepthRampSettings
import au.opendepth.app.model.GeoBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenRampFitTest {

    /** [n] depths spread evenly from [shallow] to [deep]. */
    private fun spread(n: Int, shallow: Double, deep: Double) =
        FloatArray(n) { i -> (shallow + (deep - shallow) * i / (n - 1)).toFloat() }

    @Test
    fun `the deepest one percent on screen is left out`() {
        // A bay from 5 to 25 m, and one deep hole (half a percent of the screen) at 200 m.
        val values = spread(2000, -5.0, -25.0) + FloatArray(10) { -200f }
        val (shallow, deep) = ScreenRampFit.fitRange(values)!!
        assertEquals(-5.0, shallow, 0.0)
        assertTrue("deep=$deep", deep >= -26.0 && deep <= -24.0)
    }

    @Test
    fun `over water the shallow end stays at or above the surface side, land or not`() {
        val water = spread(500, -12.0, -30.0)
        val (shallow, deep) = ScreenRampFit.fitRange(water)!!
        assertTrue(shallow <= 0.0)
        assertEquals(-12.0, shallow, 0.0)
        assertTrue(deep < shallow)

        // An island on screen: the colours start at the surface, not on the hilltop.
        val withLand = water + FloatArray(80) { 25f }
        assertEquals(0.0, ScreenRampFit.fitRange(withLand)!!.first, 0.0)
    }

    @Test
    fun `a wide screen is fitted to the whole metre, as a whole layer is`() {
        val values = spread(1000, -3.4, -48.6)
        val fitted = ScreenRampFit.fitRange(values)!!
        val histogram = au.opendepth.app.geotiff.DepthHistogram.of(values)!!
        assertEquals(OverlayLayerController.fitRange(histogram.highest, histogram.lowest, histogram), fitted)
        assertEquals(0.0, fitted.first % 1.0, 0.0)
        assertEquals(0.0, fitted.second % 1.0, 0.0)
    }

    @Test
    fun `a shallow screen is fitted to the half metre`() {
        val (shallow, deep) = ScreenRampFit.fitRange(spread(1000, -2.3, -7.3))!!
        assertEquals(-2.0, shallow, 0.0)
        assertEquals(-7.5, deep, 0.0)
    }

    @Test
    fun `a nearly flat screen still gets a metre of colours`() {
        val (shallow, deep) = ScreenRampFit.fitRange(spread(500, -20.1, -20.3))!!
        assertEquals(1.0, shallow - deep, 1e-9)
        assertNull(ScreenRampFit.fitRange(FloatArray(10) { -4f }))
        assertNull(ScreenRampFit.fitRange(FloatArray(10) { Float.NaN }))
    }

    @Test
    fun `a ten percent change is let be, twenty is made`() {
        assertFalse(ScreenRampFit.worthChanging(0.0, -100.0, 0.0 to -110.0))
        assertFalse(ScreenRampFit.worthChanging(0.0, -100.0, -10.0 to -100.0))
        assertTrue(ScreenRampFit.worthChanging(0.0, -100.0, 0.0 to -120.0))
        assertTrue(ScreenRampFit.worthChanging(0.0, -100.0, -20.0 to -100.0))

        val following = DepthRampSettings(shallowMetres = 0.0, deepMetres = -100.0, fitToScreen = true)
        val tenPercent = cells(spread(1000, 0.0, -110.0))
        val twentyPercent = cells(spread(1000, 0.0, -121.0))
        assertEquals(following, ScreenRampFit.refit(following, tenPercent))
        val refitted = ScreenRampFit.refit(following, twentyPercent)
        assertEquals(0.0, refitted.shallowMetres, 0.0)
        assertTrue("deep=${refitted.deepMetres}", refitted.deepMetres <= -118.0)
        assertTrue(refitted.fitToScreen)
    }

    @Test
    fun `colours that don't follow the screen are left as they are`() {
        val fixed = DepthRampSettings(shallowMetres = 0.0, deepMetres = -100.0)
        assertEquals(fixed, ScreenRampFit.refit(fixed, cells(spread(1000, -2.0, -12.0))))
    }

    @Test
    fun `Auto turns the light to the deep water on screen`() {
        val cols = 30
        val rows = 20
        // Deepening to the east, 20 m in a kilometre.
        val values = FloatArray(cols * rows) { i -> (-10.0 - 0.02 * (i % cols) * 10.0).toFloat() }
        val auto = DepthRampSettings(lightAuto = true)
        val lit = ScreenRampFit.refit(auto, ScreenRampFit.Cells(values, cols, rows, 10.0, 10.0))
        assertEquals(90, lit.lightDegrees)
        assertTrue(lit.lightAuto)
        // Fitting the range is a separate choice.
        assertEquals(auto.shallowMetres, lit.shallowMetres, 0.0)

        // A flat screen keeps the light as it was.
        val flat = ScreenRampFit.Cells(FloatArray(cols * rows) { -10f }, cols, rows, 10.0, 10.0)
        assertEquals(lit, ScreenRampFit.refit(lit, flat))
    }

    @Test
    fun `the cells on screen are cut from the grid read with a margin`() {
        // 10 x 8 cells a quarter of a degree apart, from 150 E, 30 S (north row first).
        val grid = DepthContours.Grid(FloatArray(80) { it.toFloat() }, 10, 8, "test", object : DepthContours.Placement {
            override fun lng(x: Double) = 150.0 + x * 0.25
            override fun lat(y: Double) = -30.0 - y * 0.25
            override fun col(lng: Double) = (lng - 150.0) / 0.25
            override fun row(lat: Double) = (-30.0 - lat) / 0.25
        })
        val cells = ScreenRampFit.cellsWithin(grid, GeoBounds(150.5, -31.25, 151.25, -30.25), 9000.0, 11000.0)
        assertNotNull(cells)
        cells!!
        assertEquals(4, cells.cols)
        assertEquals(5, cells.rows)
        // Row 1, columns 2 to 5, first.
        assertEquals(12f, cells.values[0], 0f)
        assertEquals(15f, cells.values[3], 0f)
        assertEquals(52f, cells.values[16], 0f)
        assertEquals(9000.0, cells.cellX, 0.0)
    }

    @Test
    fun `a change from the colours sheet keeps what was fitted while it follows`() {
        val onLayer = DepthRampSettings(shallowMetres = -3.0, deepMetres = -18.0, fitToScreen = true, lightAuto = true, lightFrom = 135)
        // The sheet still has the range and light it opened with, and a new palette.
        val fromSheet = DepthRampSettings(paletteId = "ocean", shallowMetres = 0.0, deepMetres = -60.0, fitToScreen = true, lightAuto = true, lightFrom = 0)
        val merged = ScreenRampFit.fromSheet(onLayer, fromSheet)
        assertEquals("ocean", merged.paletteId)
        assertEquals(-3.0, merged.shallowMetres, 0.0)
        assertEquals(-18.0, merged.deepMetres, 0.0)
        assertEquals(135, merged.lightFrom)

        // A range set in the sheet (following turned off) is taken as set.
        val fixed = fromSheet.copy(fitToScreen = false, lightAuto = false, lightFrom = 90)
        assertEquals(fixed, ScreenRampFit.fromSheet(onLayer, fixed))
        // Following just turned on: the sheet's range stands until the first fit.
        val turnedOn = DepthRampSettings(shallowMetres = 0.0, deepMetres = -60.0, fitToScreen = true)
        assertEquals(turnedOn, ScreenRampFit.fromSheet(DepthRampSettings(shallowMetres = 0.0, deepMetres = -60.0), turnedOn))
        assertEquals(fromSheet, ScreenRampFit.fromSheet(null, fromSheet))
    }

    @Test
    fun `the open sheet shows a refit only for what it still follows`() {
        val refitted = DepthRampSettings(shallowMetres = -2.0, deepMetres = -14.0, fitToScreen = true, lightAuto = true, lightFrom = 90)
        // Still following both, with a new palette not handed on yet: the range and light are taken, the palette kept.
        val following = DepthRampSettings(paletteId = "ocean", shallowMetres = 0.0, deepMetres = -40.0, fitToScreen = true, lightAuto = true)
        val shown = ScreenRampFit.toSheet(following, refitted)
        assertEquals("ocean", shown.paletteId)
        assertEquals(-2.0, shown.shallowMetres, 0.0)
        assertEquals(-14.0, shown.deepMetres, 0.0)
        assertEquals(90, shown.lightDegrees)
        assertTrue(shown.fitToScreen && shown.lightAuto)

        // A slider just moved (so Fixed) and a light just picked: the refit, made before them, changes nothing.
        val setByHand = following.copy(shallowMetres = -5.0, fitToScreen = false, lightAuto = false, lightFrom = 180)
        assertEquals(setByHand, ScreenRampFit.toSheet(setByHand, refitted))
    }

    @Test
    fun `following the boat, the screen is fitted again only after a real move`() {
        val ramp = DepthRampSettings(fitToScreen = true)
        val last = ScreenRampFit.Seen(153.0, -28.2, 153.6, -27.6, 11.0, ramp)
        // A boat length on: not yet.
        val nudged = last.copy(west = 153.01, east = 153.61)
        assertFalse(nudged.movedOnFrom(last, followingBoat = true))
        // A third of the screen.
        assertTrue(last.copy(west = 153.25, east = 153.85).movedOnFrom(last, followingBoat = true))
        assertTrue(last.copy(south = -27.95, north = -27.35).movedOnFrom(last, followingBoat = true))
        assertFalse(last.copy(west = 153.1, east = 153.7).movedOnFrom(last, followingBoat = true))
        // Half a zoom level.
        assertTrue(last.copy(zoom = 11.5).movedOnFrom(last, followingBoat = true))
        assertFalse(last.copy(zoom = 11.3).movedOnFrom(last, followingBoat = true))
        // Not following, any move counts; the very same view doesn't.
        assertTrue(nudged.movedOnFrom(last, followingBoat = false))
        assertFalse(last.copy().movedOnFrom(last, followingBoat = false))
    }

    private fun cells(values: FloatArray) = ScreenRampFit.Cells(values, values.size, 1, 10.0, 10.0)
}
