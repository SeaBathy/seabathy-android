package au.opendepth.app.conditions

import au.opendepth.app.nav.TemperatureUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tanh
import kotlin.random.Random

class FrontLinesTest {

    // Off Sydney, 0.01 degree cells (about 1 km), 100 by 100.
    private val size = 100
    private val south = -34.5
    private val west = 151.5
    private val grid = GeoGrid(DoubleArray(size) { south + it * 0.01 }, DoubleArray(size) { west + it * 0.01 })

    /** Distance in km from a line running diagonally through the middle of the grid, positive to the north-east. */
    private fun across(i: Int): Double {
        val x = (i % size - size / 2) * 0.01 * 111.195 * cos(Math.toRadians(-33.0))
        val y = (i / size - size / 2) * 0.01 * 111.195
        return (x + y) / sqrt(2.0)
    }

    /** Sea temperature stepping up by [delta] °C across the diagonal, over about 3 km. */
    private fun tempFront(delta: Double) = SatelliteGrid(
        SatelliteKind.SEA_TEMP, grid, 0L, FloatArray(grid.size) { (20 + delta / 2 * tanh(across(it) / 1.5)).toFloat() }
    )

    /** Chlorophyll [ratio] times as much on one side of the diagonal as the other. */
    private fun chlFront(ratio: Double) = SatelliteGrid(
        SatelliteKind.CHLOROPHYLL, grid, 0L,
        FloatArray(grid.size) { 10.0.pow(log10(0.3) + log10(ratio) / 2 * tanh(across(it) / 1.5)).toFloat() }
    )

    @Test
    fun `a sharp temperature step is one major front of its size`() {
        val fronts = FrontLines.find(tempFront(1.5), FrontLines.Kind.TEMP)
        assertEquals(1, fronts.size)
        val front = fronts.single()
        assertEquals(FrontLines.Grade.MAJOR, front.grade)
        assertEquals(1.5, front.delta, 0.15)
        // Along the diagonal, within a cell or two of it.
        for (k in 0 until front.size) {
            val lng = front.points[2 * k]
            val lat = front.points[2 * k + 1]
            val x = (lng - west - size / 2 * 0.01) * 111.195 * cos(Math.toRadians(-33.0))
            val y = (lat - south - size / 2 * 0.01) * 111.195
            assertTrue(kotlin.math.abs((x + y) / sqrt(2.0)) < 2.5)
        }
        // Most of the way across the grid.
        val first = hypot(front.points[0] - front.points[front.points.size - 2], front.points[1] - front.points[front.points.size - 1])
        assertTrue(first > 0.8)
        assertEquals(String.format(Locale.US, "%.1f°", front.delta), FrontLines.label(front, TemperatureUnit.CELSIUS))
        assertEquals("front1", FrontLines.mapKind(front))
    }

    @Test
    fun `smaller steps are graded medium and minor, and the slightest left out`() {
        assertEquals(listOf(FrontLines.Grade.MEDIUM), FrontLines.find(tempFront(0.6), FrontLines.Kind.TEMP).map { it.grade }.distinct())
        val minor = FrontLines.find(tempFront(0.3), FrontLines.Kind.TEMP)
        assertEquals(listOf(FrontLines.Grade.MINOR), minor.map { it.grade }.distinct())
        assertEquals("", FrontLines.label(minor.first(), TemperatureUnit.CELSIUS))
        assertEquals("front3", FrontLines.mapKind(minor.first()))
        assertTrue(FrontLines.find(tempFront(0.15), FrontLines.Kind.TEMP).isEmpty())
    }

    @Test
    fun `flat water with satellite noise has no fronts`() {
        val random = Random(7)
        val sat = SatelliteGrid(SatelliteKind.SEA_TEMP, grid, 0L, FloatArray(grid.size) { 21f + (random.nextFloat() - 0.5f) * 0.04f })
        assertTrue(FrontLines.find(sat, FrontLines.Kind.TEMP).isEmpty())
    }

    @Test
    fun `a coast is no front, and fronts stop short of it`() {
        // Land down the western 20 columns, with the same temperature at sea up to it.
        val flat = SatelliteGrid(SatelliteKind.SEA_TEMP, grid, 0L, FloatArray(grid.size) { if (it % size < 20) Float.NaN else 22f })
        assertTrue(FrontLines.find(flat, FrontLines.Kind.TEMP).isEmpty())
        val step = tempFront(1.5)
        val coast = SatelliteGrid(SatelliteKind.SEA_TEMP, grid, 0L, FloatArray(grid.size) { if (it % size < 20) Float.NaN else step.values[it] })
        val fronts = FrontLines.find(coast, FrontLines.Kind.TEMP)
        assertTrue(fronts.isNotEmpty())
        for (f in fronts) for (k in 0 until f.size) assertTrue(f.points[2 * k] > grid.lngs[20] + 1e-9)
    }

    @Test
    fun `chlorophyll fronts are graded by how many times as much there is`() {
        val major = FrontLines.find(chlFront(2.5), FrontLines.Kind.CHL)
        assertEquals(1, major.size)
        assertEquals(FrontLines.Grade.MAJOR, major.single().grade)
        assertEquals(2.5, major.single().delta, 0.2)
        assertEquals("×2.5", FrontLines.label(major.single(), TemperatureUnit.CELSIUS))
        assertEquals("chl1", FrontLines.mapKind(major.single()))
        val minor = FrontLines.find(chlFront(1.3), FrontLines.Kind.CHL)
        assertEquals(listOf(FrontLines.Grade.MINOR), minor.map { it.grade }.distinct())
        assertEquals("chl3", FrontLines.mapKind(minor.first()))
    }

    @Test
    fun `fronts stay inside the area`() {
        val s = -34.3
        val n = -33.8
        val w = 151.7
        val e = 152.2
        val fronts = FrontLines.find(tempFront(1.5), FrontLines.Kind.TEMP, s, w, n, e)
        assertTrue(fronts.isNotEmpty())
        for (f in fronts) for (k in 0 until f.size) {
            assertTrue(f.points[2 * k] in w..e)
            assertTrue(f.points[2 * k + 1] in s..n)
        }
    }

    @Test
    fun `the label is in the user's degrees`() {
        val front = FrontLines.find(tempFront(1.5), FrontLines.Kind.TEMP).single()
        assertEquals(String.format(Locale.US, "%.1f°", front.delta * 9 / 5), FrontLines.label(front, TemperatureUnit.FAHRENHEIT))
    }

    @Test
    fun `grades`() {
        assertEquals(FrontLines.Grade.MAJOR, FrontLines.grade(FrontLines.Kind.TEMP, 1.0))
        assertEquals(FrontLines.Grade.MEDIUM, FrontLines.grade(FrontLines.Kind.TEMP, 0.99))
        assertEquals(FrontLines.Grade.MINOR, FrontLines.grade(FrontLines.Kind.TEMP, 0.25))
        assertNull(FrontLines.grade(FrontLines.Kind.TEMP, 0.24))
        assertEquals(FrontLines.Grade.MAJOR, FrontLines.grade(FrontLines.Kind.CHL, 2.0))
        assertEquals(FrontLines.Grade.MEDIUM, FrontLines.grade(FrontLines.Kind.CHL, 1.5))
        assertEquals(FrontLines.Grade.MINOR, FrontLines.grade(FrontLines.Kind.CHL, 1.25))
        assertNull(FrontLines.grade(FrontLines.Kind.CHL, 1.2))
    }

    @Test
    fun `which fronts each map gets`() {
        val both = listOf(FrontLines.Kind.TEMP, FrontLines.Kind.CHL)
        assertEquals(listOf(FrontLines.Kind.TEMP), FrontMode.WITH_MAPS.kindsOver(ColourChoice.SEA_TEMP_BREAKS))
        assertEquals(listOf(FrontLines.Kind.TEMP), FrontMode.WITH_MAPS.kindsOver(ColourChoice.SEA_TEMP_SATELLITE))
        assertEquals(listOf(FrontLines.Kind.CHL), FrontMode.WITH_MAPS.kindsOver(ColourChoice.CHLOROPHYLL))
        assertTrue(FrontMode.WITH_MAPS.kindsOver(ColourChoice.WIND).isEmpty())
        assertEquals(both, FrontMode.ALWAYS.kindsOver(ColourChoice.WIND))
        assertTrue(FrontMode.OFF.kindsOver(ColourChoice.SEA_TEMP_BREAKS).isEmpty())
        assertEquals(FrontMode.WITH_MAPS, FrontMode.of(null))
        assertEquals(FrontMode.WITH_MAPS, FrontMode.of("nonsense"))
        assertEquals(FrontMode.ALWAYS, FrontMode.of("ALWAYS"))
    }

    @Test
    fun `the map's lines carry each front's kind and label`() {
        val sats = mapOf(SatelliteKind.SEA_TEMP to tempFront(1.5), SatelliteKind.CHLOROPHYLL to chlFront(2.5))
        val lines = FrontLines.mapLines(FrontMode.ALWAYS, ColourChoice.WIND, sats, -90.0, -180.0, 90.0, 180.0, TemperatureUnit.CELSIUS)
        assertEquals(listOf("front1", "chl1"), lines.map { it.second.first })
        assertTrue(lines[0].second.second.endsWith("°"))
        assertTrue(lines[1].second.second.startsWith("×"))
        assertTrue(FrontLines.mapLines(FrontMode.OFF, ColourChoice.SEA_TEMP_BREAKS, sats, -90.0, -180.0, 90.0, 180.0, TemperatureUnit.CELSIUS).isEmpty())
        // No chlorophyll saved: just the temperature front.
        val tempOnly = mapOf(SatelliteKind.SEA_TEMP to tempFront(1.5))
        assertEquals(listOf("front1"), FrontLines.mapLines(FrontMode.ALWAYS, ColourChoice.WIND, tempOnly, -90.0, -180.0, 90.0, 180.0, TemperatureUnit.CELSIUS).map { it.second.first })
    }

    @Test
    fun `simplifying keeps the ends and the corners`() {
        val points = doubleArrayOf(0.0, 0.0, 1.0, 0.001, 2.0, 0.0, 2.0, 1.0)
        val out = FrontLines.simplify(points, 0.01)
        assertEquals(listOf(0.0, 0.0, 2.0, 0.0, 2.0, 1.0), out.toList())
    }
}
