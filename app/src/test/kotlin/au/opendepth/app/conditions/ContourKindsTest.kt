package au.opendepth.app.conditions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.hypot

class ContourKindsTest {

    @Test
    fun `the temperature, eddy and label layers never take a front`() {
        for (front in ContourKinds.FRONTS) {
            assertTrue(front !in ContourKinds.TEMPERATURE)
            assertTrue(front !in ContourKinds.LINES)
            assertTrue(front !in ContourKinds.COLD)
            assertTrue(front !in ContourKinds.EDDY_POINTS)
        }
        // And each front kind is drawn by exactly one of the front layers.
        assertTrue(ContourKinds.TEMP_FRONTS.intersect(ContourKinds.CHL_FRONTS.toSet()).isEmpty())
        assertEquals(6, ContourKinds.FRONTS.toSet().size)
    }

    @Test
    fun `front kinds follow the grade`() {
        assertEquals("front1", ContourKinds.front(FrontLines.Kind.TEMP, FrontLines.Grade.MAJOR))
        assertEquals("front2", ContourKinds.front(FrontLines.Kind.TEMP, FrontLines.Grade.MEDIUM))
        assertEquals("chl3", ContourKinds.front(FrontLines.Kind.CHL, FrontLines.Grade.MINOR))
    }

    @Test
    fun `temperature breaks are unchanged by the shared gradient`() {
        // Off the Whitsundays, a 5 by 5 patch with land and an uneven step.
        val lats = doubleArrayOf(-20.6, -20.55, -20.5, -20.45, -20.4)
        val lngs = doubleArrayOf(149.0, 149.05, 149.1, 149.15, 149.2)
        val grid = GeoGrid(lats, lngs)
        val values = floatArrayOf(
            24.0f, 24.2f, 24.9f, 25.1f, Float.NaN,
            23.8f, 24.1f, 24.7f, Float.NaN, Float.NaN,
            23.5f, 23.9f, 24.6f, 25.0f, 25.2f,
            23.1f, Float.NaN, 24.2f, 24.8f, 25.0f,
            22.9f, 23.0f, 23.9f, 24.4f, 24.9f
        )
        val breaks = temperatureBreaks(SatelliteGrid(SatelliteKind.SEA_TEMP, grid, 3L, values))
        val expected = oldBreaks(grid, values)
        assertEquals(3L, breaks.dateMillis)
        for (i in values.indices) {
            if (expected[i].isNaN()) assertTrue(breaks.values[i].isNaN()) else assertEquals(expected[i], breaks.values[i], 1e-6f)
        }
    }

    /** temperatureBreaks as it was before the gradient was shared with the front lines. */
    private fun oldBreaks(grid: GeoGrid, values: FloatArray): FloatArray {
        val out = FloatArray(grid.size) { Float.NaN }
        fun at(r: Int, c: Int): Float = if (r < 0 || c < 0 || r >= grid.rows || c >= grid.cols) Float.NaN else values[grid.index(r, c)]
        fun slope(here: Float, lo: Float, hi: Float, loAt: Double, hereAt: Double, hiAt: Double): Double = when {
            !lo.isNaN() && !hi.isNaN() && hiAt > loAt -> (hi - lo) / (hiAt - loAt)
            !hi.isNaN() && hiAt > hereAt -> (hi - here) / (hiAt - hereAt)
            !lo.isNaN() && hereAt > loAt -> (here - lo) / (hereAt - loAt)
            else -> 0.0
        }
        for (r in 0 until grid.rows) {
            val kmPerLng = 111.195 * cos(Math.toRadians(grid.lats[r]))
            for (c in 0 until grid.cols) {
                val here = at(r, c)
                if (here.isNaN()) continue
                val north = slope(here, at(r - 1, c), at(r + 1, c),
                    grid.lats[(r - 1).coerceAtLeast(0)], grid.lats[r], grid.lats[(r + 1).coerceAtMost(grid.rows - 1)]) / 111.195
                val east = slope(here, at(r, c - 1), at(r, c + 1),
                    grid.lngs[(c - 1).coerceAtLeast(0)], grid.lngs[c], grid.lngs[(c + 1).coerceAtMost(grid.cols - 1)]) / kmPerLng
                out[grid.index(r, c)] = hypot(north, east).toFloat()
            }
        }
        return out
    }
}
